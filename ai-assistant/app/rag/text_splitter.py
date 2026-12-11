"""Recursive character-based text splitter with deterministic chunk metadata."""

from datetime import datetime, timezone
import re

from app.rag.models import ChunkMetadata, LoadedDocument, TextChunk

_SENTENCE_SPLIT_RE = re.compile(r"(?<=[.!?])\s+")


def _trim_to_word_boundary(text: str, max_chars: int) -> str:
    """Return a trailing slice of at most `max_chars`, preferring a word boundary."""
    if max_chars <= 0 or not text:
        return ""
    if len(text) <= max_chars:
        return text

    tail = text[-max_chars:]
    first_space = tail.find(" ")
    if 0 <= first_space < len(tail) - 1:
        trimmed = tail[first_space + 1 :].lstrip()
        if trimmed:
            return trimmed
    return tail


class RecursiveTextSplitter:
    """Splits documents recursively while preserving structure, overlap, and metadata."""

    DEFAULT_SEPARATORS: tuple[str, ...] = ("\n\n", "\n", "__SENTENCE__", " ", "")

    def __init__(
        self,
        chunk_size: int = 800,
        chunk_overlap: int = 150,
        separators: tuple[str, ...] | None = None,
    ) -> None:
        if chunk_size <= 0:
            raise ValueError(f"chunk_size must be positive, got {chunk_size}.")
        if chunk_overlap < 0:
            raise ValueError(f"chunk_overlap must be non-negative, got {chunk_overlap}.")
        if chunk_overlap >= chunk_size:
            raise ValueError(
                f"chunk_overlap ({chunk_overlap}) must be less than chunk_size ({chunk_size})."
            )

        self.chunk_size = chunk_size
        self.chunk_overlap = chunk_overlap
        self.separators = separators or self.DEFAULT_SEPARATORS

    def split_text(self, text: str) -> list[str]:
        """Split a text string into overlapping chunks up to `chunk_size` characters."""
        cleaned = text.strip()
        if not cleaned:
            return []

        if len(cleaned) <= self.chunk_size:
            return [cleaned]

        pieces = self._split_into_atomic_pieces(cleaned, sep_index=0, outer_joiner="")
        return self._merge_pieces_with_overlap(pieces)

    def split_document(
        self,
        document: LoadedDocument,
        ingested_at: str | None = None,
    ) -> list[TextChunk]:
        """Split a `LoadedDocument` into `TextChunk` items with deterministic metadata."""
        timestamp = ingested_at or datetime.now(timezone.utc).isoformat()
        raw_chunks: list[tuple[int | None, str]] = []

        for page in document.pages:
            page_chunks = self.split_text(page.text)
            for chunk_text in page_chunks:
                if chunk_text.strip():
                    raw_chunks.append((page.page_number, chunk_text))

        total_chunks = len(raw_chunks)
        if total_chunks == 0:
            return []

        chunks: list[TextChunk] = []
        for idx, (page_number, chunk_text) in enumerate(raw_chunks):
            chunk_id = f"{document.document_id}_c{idx:04d}"
            metadata = ChunkMetadata(
                chunk_id=chunk_id,
                document_id=document.document_id,
                source=document.source,
                file_type=document.file_type,
                page_number=page_number,
                chunk_index=idx,
                total_chunks=total_chunks,
                file_hash=document.file_hash,
                ingested_at=timestamp,
                document_version=document.document_version,
                char_count=len(chunk_text),
            )
            chunks.append(TextChunk(chunk_id=chunk_id, text=chunk_text, metadata=metadata))

        return chunks

    def _split_into_atomic_pieces(
        self,
        text: str,
        sep_index: int,
        outer_joiner: str,
    ) -> list[tuple[str, str]]:
        """Recursively break `text` into `(piece, joiner_before)` units <= `chunk_size`."""
        if len(text) <= self.chunk_size:
            return [(text, outer_joiner)] if text.strip() else []

        if sep_index >= len(self.separators):
            return self._char_fallback_pieces(text, outer_joiner)

        sep = self.separators[sep_index]
        if sep == "":
            return self._char_fallback_pieces(text, outer_joiner)

        if sep == "__SENTENCE__":
            raw_parts = [p for p in _SENTENCE_SPLIT_RE.split(text) if p and p.strip()]
            joiner = " "
        else:
            raw_parts = [p for p in text.split(sep) if p and p.strip()]
            joiner = sep

        if len(raw_parts) <= 1:
            return self._split_into_atomic_pieces(text, sep_index + 1, outer_joiner)

        result: list[tuple[str, str]] = []
        for idx, part in enumerate(raw_parts):
            effective_joiner = outer_joiner if idx == 0 else joiner
            if len(part) <= self.chunk_size:
                result.append((part, effective_joiner))
            else:
                result.extend(
                    self._split_into_atomic_pieces(part, sep_index + 1, effective_joiner)
                )
        return result

    def _char_fallback_pieces(
        self,
        text: str,
        outer_joiner: str,
    ) -> list[tuple[str, str]]:
        """Split unbroken strings into slices small enough to preserve overlap."""
        step = max(1, self.chunk_size - self.chunk_overlap)
        pieces: list[tuple[str, str]] = []
        for i in range(0, len(text), step):
            slice_text = text[i : i + step]
            if slice_text.strip():
                pieces.append((slice_text, outer_joiner if i == 0 else ""))
        return pieces

    def _merge_pieces_with_overlap(
        self,
        pieces: list[tuple[str, str]],
    ) -> list[str]:
        """Merge atomic pieces into chunks <= `chunk_size` maintaining `chunk_overlap`."""
        chunks: list[str] = []
        current_parts: list[tuple[str, str]] = []

        for piece, joiner in pieces:
            if not current_parts:
                current_parts.append((piece, ""))
                continue

            candidate = self._render_parts(current_parts) + joiner + piece
            if len(candidate) <= self.chunk_size:
                current_parts.append((piece, joiner))
                continue

            emitted = self._render_parts(current_parts).strip()
            if emitted:
                chunks.append(emitted)

            current_parts = self._build_overlap_seed(
                emitted=emitted,
                current_parts=current_parts,
                next_joiner=joiner,
                next_piece=piece,
            )
            if current_parts:
                overlap_joiner = joiner if joiner in ("\n\n", "\n", " ") else ""
                candidate_with_overlap = (
                    self._render_parts(current_parts) + overlap_joiner + piece
                )
                if len(candidate_with_overlap) <= self.chunk_size:
                    current_parts.append((piece, overlap_joiner))
                else:
                    current_parts = [(piece, "")]
            else:
                current_parts = [(piece, "")]

        final_chunk = self._render_parts(current_parts).strip()
        if final_chunk:
            chunks.append(final_chunk)

        return chunks

    def _build_overlap_seed(
        self,
        emitted: str,
        current_parts: list[tuple[str, str]],
        next_joiner: str,
        next_piece: str,
    ) -> list[tuple[str, str]]:
        """Select trailing context up to `chunk_overlap` chars to seed the next chunk."""
        if self.chunk_overlap == 0 or not emitted:
            return []

        max_allowed = max(0, self.chunk_size - len(next_piece) - len(next_joiner))
        target_overlap = min(self.chunk_overlap, max_allowed)
        if target_overlap <= 0:
            return []

        # Prefer keeping whole trailing pieces if they fit within target_overlap.
        kept: list[tuple[str, str]] = list(current_parts)
        while len(kept) > 1 and len(self._render_parts(kept)) > target_overlap:
            kept.pop(0)
            kept[0] = (kept[0][0], "")

        if len(kept) == 1 and len(kept[0][0]) <= target_overlap:
            return kept

        if len(kept) > 1 and len(self._render_parts(kept)) <= target_overlap:
            return kept

        overlap_text = _trim_to_word_boundary(emitted, target_overlap)
        return [(overlap_text, "")] if overlap_text else []

    @staticmethod
    def _render_parts(parts: list[tuple[str, str]]) -> str:
        """Render `(piece, joiner)` pairs back into a single text block."""
        if not parts:
            return ""
        out = [parts[0][0]]
        for piece, joiner in parts[1:]:
            out.append(joiner + piece)
        return "".join(out)
