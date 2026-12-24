"""Read-only CLI script to inspect stored ChromaDB chunks for a PayLite document."""

from __future__ import annotations

import argparse
from dataclasses import dataclass
import json
from pathlib import Path
import sys
from typing import Any

import chromadb
from chromadb.api.models.Collection import Collection

from app.config.settings import get_settings

DEFAULT_BATCH_SIZE = 500
DIVIDER_HEAVY = "=" * 56
DIVIDER_LIGHT = "-" * 56


@dataclass(frozen=True)
class ChunkRecord:
    """In-memory representation of a stored ChromaDB chunk record."""

    chunk_id: str
    text: str
    metadata: dict[str, Any]

    @property
    def char_count(self) -> int:
        """Return exact character length of the stored chunk text."""
        return len(self.text)

    @property
    def source(self) -> str | None:
        """Return stored original filename from metadata, if present."""
        value = self.metadata.get("source")
        return str(value) if value is not None else None

    @property
    def document_id(self) -> str | None:
        """Return stored document ID from metadata, if present."""
        value = self.metadata.get("document_id")
        return str(value) if value is not None else None

    @property
    def file_hash(self) -> str | None:
        """Return stored SHA-256 file hash from metadata, if present."""
        value = self.metadata.get("file_hash")
        return str(value) if value is not None else None


class InspectionError(Exception):
    """Raised when read-only ChromaDB inspection cannot proceed."""


def _configure_stdio_utf8() -> None:
    """Ensure stdout/stderr can print Unicode document text cleanly on Windows."""
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            try:
                stream.reconfigure(encoding="utf-8", errors="replace")
            except Exception:
                pass


def _safe_chunk_index(value: Any) -> int:
    """Convert metadata `chunk_index` to int for sorting, defaulting to max int."""
    if isinstance(value, bool):
        return sys.maxsize
    if isinstance(value, int):
        return value
    if isinstance(value, str) and value.strip().lstrip("-").isdigit():
        return int(value.strip())
    return sys.maxsize


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    """Parse CLI arguments for read-only chunk inspection."""
    parser = argparse.ArgumentParser(
        description=(
            "Inspect all stored ChromaDB chunks and metadata for a specific "
            "PayLite policy document (read-only)."
        ),
    )
    parser.add_argument(
        "--file",
        required=True,
        type=str,
        help="Original document filename to inspect (matches metadata field 'source').",
    )
    parser.add_argument(
        "--chunk",
        type=int,
        default=None,
        help="Optional 1-based chunk number to display exclusively.",
    )
    parser.add_argument(
        "--json",
        action="store_true",
        dest="as_json",
        help="Output document summary and complete chunk contents as JSON.",
    )
    parser.add_argument(
        "--batch-size",
        type=int,
        default=DEFAULT_BATCH_SIZE,
        help=f"Pagination batch size for ChromaDB queries (default: {DEFAULT_BATCH_SIZE}).",
    )
    return parser.parse_args(argv)


def open_existing_collection() -> tuple[Collection, Path, str]:
    """Connect read-only to the existing ChromaDB persistence directory and collection.

    Never creates a new persistence directory, database file, or collection.
    """
    try:
        settings = get_settings()
    except Exception as exc:
        raise InspectionError(f"Failed to load application settings: {exc}") from exc

    persist_dir = settings.resolved_chroma_persist_dir
    collection_name = settings.chroma_collection

    if not persist_dir.exists() or not persist_dir.is_dir():
        raise InspectionError(
            f"ChromaDB persistence directory does not exist: '{persist_dir}'."
        )

    sqlite_file = persist_dir / "chroma.sqlite3"
    if not sqlite_file.exists() or not sqlite_file.is_file():
        raise InspectionError(
            f"Existing ChromaDB database not found at '{persist_dir}'."
        )

    try:
        client = chromadb.PersistentClient(path=str(persist_dir))
        collection = client.get_collection(name=collection_name)
    except Exception as exc:
        raise InspectionError(
            f"Failed to open existing ChromaDB collection '{collection_name}': {exc}"
        ) from exc

    return collection, persist_dir, collection_name


def _fetch_chunks_by_source(
    collection: Collection,
    source_name: str,
    batch_size: int,
) -> list[ChunkRecord]:
    """Retrieve all chunks matching `metadata['source'] == source_name` with pagination."""
    records: list[ChunkRecord] = []
    seen_ids: set[str] = set()
    offset = 0

    while True:
        batch = collection.get(
            where={"source": source_name},
            limit=batch_size,
            offset=offset,
            include=["documents", "metadatas"],
        )
        ids = batch.get("ids") or []
        if not ids:
            break

        documents = batch.get("documents") or []
        metadatas = batch.get("metadatas") or []

        for idx, raw_id in enumerate(ids):
            chunk_id = str(raw_id)
            if chunk_id in seen_ids:
                continue
            seen_ids.add(chunk_id)

            raw_text = documents[idx] if idx < len(documents) else ""
            text = "" if raw_text is None else str(raw_text)

            raw_meta = metadatas[idx] if idx < len(metadatas) else {}
            metadata = dict(raw_meta) if isinstance(raw_meta, dict) else {}

            records.append(ChunkRecord(chunk_id=chunk_id, text=text, metadata=metadata))

        offset += len(ids)
        if len(ids) < batch_size:
            break

    records.sort(
        key=lambda item: (
            item.document_id or "",
            _safe_chunk_index(item.metadata.get("chunk_index")),
            item.chunk_id,
        )
    )
    return records


def fetch_document_chunks(
    collection: Collection,
    requested_file: str,
    batch_size: int = DEFAULT_BATCH_SIZE,
) -> tuple[list[ChunkRecord], str]:
    """Fetch all chunks for `requested_file`, falling back to basename if a path was passed."""
    try:
        chunks = _fetch_chunks_by_source(collection, requested_file, batch_size)
        resolved_source = requested_file
        if not chunks:
            candidate_name = Path(requested_file).name
            if candidate_name and candidate_name != requested_file:
                fallback_chunks = _fetch_chunks_by_source(
                    collection,
                    candidate_name,
                    batch_size,
                )
                if fallback_chunks:
                    chunks = fallback_chunks
                    resolved_source = candidate_name
        return chunks, resolved_source
    except Exception as exc:
        raise InspectionError(
            f"Failed to query ChromaDB for document '{requested_file}': {exc}"
        ) from exc


def build_json_payload(
    requested_file: str,
    matched_source: str,
    all_chunks: list[ChunkRecord],
    selected_chunks: list[tuple[int, ChunkRecord]],
    selected_chunk_number: int | None,
) -> dict[str, Any]:
    """Build a JSON-serializable inspection report."""
    found = len(all_chunks) > 0
    total_characters = sum(chunk.char_count for chunk in all_chunks)

    document_ids = sorted(
        {chunk.document_id for chunk in all_chunks if chunk.document_id}
    )
    file_hashes = sorted(
        {chunk.file_hash for chunk in all_chunks if chunk.file_hash}
    )

    return {
        "requested_file": requested_file,
        "matched_source": matched_source if found else None,
        "found": found,
        "status": "FOUND" if found else "NOT_FOUND",
        "document_id": document_ids[0] if len(document_ids) == 1 else None,
        "document_ids": document_ids,
        "file_hash": file_hashes[0] if len(file_hashes) == 1 else None,
        "file_hashes": file_hashes,
        "total_chunks": len(all_chunks),
        "total_characters": total_characters,
        "displayed_chunks": len(selected_chunks),
        "selected_chunk_number": selected_chunk_number,
        "chunks": [
            {
                "chunk_number": chunk_number,
                "chunk_id": chunk.chunk_id,
                "source": chunk.source,
                "document_id": chunk.document_id,
                "file_hash": chunk.file_hash,
                "char_count": chunk.char_count,
                "metadata": chunk.metadata,
                "text": chunk.text,
            }
            for chunk_number, chunk in selected_chunks
        ],
    }


def render_text_report(
    requested_file: str,
    matched_source: str,
    all_chunks: list[ChunkRecord],
    selected_chunks: list[tuple[int, ChunkRecord]],
    selected_chunk_number: int | None,
) -> str:
    """Render the human-readable inspection report without truncating chunk text."""
    found = len(all_chunks) > 0
    total_characters = sum(chunk.char_count for chunk in all_chunks)

    lines: list[str] = [
        DIVIDER_HEAVY,
        "PAYLITE RAG - DOCUMENT CHUNK INSPECTOR",
        DIVIDER_HEAVY,
        "",
        f"Document: {requested_file}",
    ]

    if found and matched_source != requested_file:
        lines.append(f"Matched source metadata: {matched_source}")

    lines.append(f"Total matching chunks: {len(all_chunks)}")

    if found and selected_chunk_number is not None:
        lines.append(f"Displaying chunk: {selected_chunk_number} of {len(all_chunks)}")

    if not found:
        lines.extend(
            [
                "",
                f"No stored chunks matched source='{requested_file}'.",
            ]
        )
    else:
        for chunk_number, chunk in selected_chunks:
            metadata_json = json.dumps(chunk.metadata, indent=4, ensure_ascii=False)
            lines.extend(
                [
                    "",
                    DIVIDER_LIGHT,
                    f"CHUNK {chunk_number}",
                    DIVIDER_LIGHT,
                    "",
                    f"Chunk ID: {chunk.chunk_id}",
                    f"Original filename: {chunk.source if chunk.source is not None else 'N/A'}",
                    f"Document ID: {chunk.document_id if chunk.document_id is not None else 'N/A'}",
                    f"File hash: {chunk.file_hash if chunk.file_hash is not None else 'N/A'}",
                    "",
                    "Metadata:",
                    metadata_json,
                    "",
                    f"Character count: {chunk.char_count}",
                    "",
                    "Complete text:",
                    chunk.text,
                ]
            )

    lines.extend(
        [
            "",
            DIVIDER_HEAVY,
            "DOCUMENT INSPECTION SUMMARY",
            DIVIDER_HEAVY,
            "",
            f"Document: {requested_file}",
            f"Total chunks: {len(all_chunks)}",
            f"Total characters: {total_characters:,}",
        ]
    )

    if found and selected_chunk_number is not None and selected_chunks:
        _, chosen = selected_chunks[0]
        lines.append(
            f"Displayed chunk: {selected_chunk_number} ({chosen.char_count:,} characters)"
        )

    lines.extend(
        [
            f"Status: {'FOUND' if found else 'NOT FOUND'}",
            DIVIDER_HEAVY,
        ]
    )
    return "\n".join(lines)


def _emit_error(message: str, as_json: bool) -> int:
    """Emit an error message in plain text or JSON and return exit code 1."""
    if as_json:
        print(json.dumps({"status": "ERROR", "error": message}, indent=2, ensure_ascii=False))
    else:
        print(f"Error: {message}", file=sys.stderr)
    return 1


def main(argv: list[str] | None = None) -> int:
    """Run read-only ChromaDB chunk inspection for the requested document."""
    _configure_stdio_utf8()
    args = parse_args(argv)

    requested_file = args.file.strip()
    if not requested_file:
        return _emit_error("--file must be a non-empty document filename.", args.as_json)

    if args.batch_size < 1:
        return _emit_error("--batch-size must be at least 1.", args.as_json)

    if args.chunk is not None and args.chunk < 1:
        return _emit_error("--chunk must be a positive integer starting at 1.", args.as_json)

    try:
        collection, _, _ = open_existing_collection()
        all_chunks, matched_source = fetch_document_chunks(
            collection=collection,
            requested_file=requested_file,
            batch_size=args.batch_size,
        )
    except InspectionError as exc:
        return _emit_error(str(exc), args.as_json)

    if all_chunks and args.chunk is not None:
        if args.chunk > len(all_chunks):
            return _emit_error(
                f"Requested chunk {args.chunk} is out of range for '{matched_source}' "
                f"(total matching chunks: {len(all_chunks)}).",
                args.as_json,
            )
        selected_chunks = [(args.chunk, all_chunks[args.chunk - 1])]
    else:
        selected_chunks = [
            (idx, chunk) for idx, chunk in enumerate(all_chunks, start=1)
        ]

    if args.as_json:
        payload = build_json_payload(
            requested_file=requested_file,
            matched_source=matched_source,
            all_chunks=all_chunks,
            selected_chunks=selected_chunks,
            selected_chunk_number=args.chunk if all_chunks else None,
        )
        print(json.dumps(payload, indent=2, ensure_ascii=False))
    else:
        print(
            render_text_report(
                requested_file=requested_file,
                matched_source=matched_source,
                all_chunks=all_chunks,
                selected_chunks=selected_chunks,
                selected_chunk_number=args.chunk if all_chunks else None,
            )
        )

    return 0


if __name__ == "__main__":
    sys.exit(main())
