"""Persistent ChromaDB document store and FAISS vector similarity index."""

import json
import logging
import os
from pathlib import Path
from typing import Any, Sequence

import chromadb
import faiss
import numpy as np

from app.rag.models import TextChunk

logger = logging.getLogger(__name__)


class VectorStoreError(Exception):
    """Raised when ChromaDB or FAISS storage operations fail."""


class ChromaVectorStore:
    """Persistent ChromaDB collection storing chunk text, metadata, and embeddings."""

    def __init__(
        self,
        persist_dir: Path | str,
        collection_name: str = "paylite_policies",
    ) -> None:
        self.persist_dir = Path(persist_dir)
        self.collection_name = collection_name
        self.persist_dir.mkdir(parents=True, exist_ok=True)

        self.client = chromadb.PersistentClient(path=str(self.persist_dir))
        self.collection = self.client.get_or_create_collection(
            name=self.collection_name,
            metadata={"hnsw:space": "cosine"},
        )

    def upsert_chunks(
        self,
        chunks: Sequence[TextChunk],
        embeddings: np.ndarray,
        batch_size: int = 100,
    ) -> int:
        """Insert or update chunks with embeddings and scalar metadata in batches."""
        if not chunks:
            return 0

        if embeddings.ndim != 2 or embeddings.shape[0] != len(chunks):
            raise VectorStoreError(
                f"Chunk count ({len(chunks)}) does not match embedding shape {embeddings.shape}."
            )

        total = len(chunks)
        for start in range(0, total, batch_size):
            end = min(start + batch_size, total)
            batch_chunks = chunks[start:end]
            batch_embeddings = embeddings[start:end].tolist()

            self.collection.upsert(
                ids=[chunk.chunk_id for chunk in batch_chunks],
                documents=[chunk.text for chunk in batch_chunks],
                embeddings=batch_embeddings,
                metadatas=[chunk.metadata.to_chroma_metadata() for chunk in batch_chunks],
            )

        logger.debug(
            "Upserted %d chunk(s) into ChromaDB collection '%s'.",
            total,
            self.collection_name,
        )
        return total

    def get_by_ids(self, chunk_ids: Sequence[str]) -> list[dict[str, Any]]:
        """Retrieve stored chunk records by their deterministic chunk IDs."""
        if not chunk_ids:
            return []

        result = self.collection.get(
            ids=list(chunk_ids),
            include=["documents", "metadatas"],
        )
        returned_ids = result.get("ids") or []
        documents = result.get("documents") or []
        metadatas = result.get("metadatas") or []

        by_id: dict[str, dict[str, Any]] = {}
        for idx, cid in enumerate(returned_ids):
            by_id[cid] = {
                "chunk_id": cid,
                "text": documents[idx] if idx < len(documents) else "",
                "metadata": metadatas[idx] if idx < len(metadatas) else {},
            }

        return [by_id[cid] for cid in chunk_ids if cid in by_id]

    def get_all_records(self, include_embeddings: bool = False) -> dict[str, Any]:
        """Retrieve all stored chunk IDs, texts, metadata, and optional embeddings."""
        includes = ["documents", "metadatas"]
        if include_embeddings:
            includes.append("embeddings")
        return self.collection.get(include=includes)

    def get_document_hashes(self) -> dict[str, str]:
        """Return a mapping of `document_id -> file_hash` for currently stored documents."""
        result = self.collection.get(include=["metadatas"])
        metadatas = result.get("metadatas") or []
        hashes: dict[str, str] = {}
        for meta in metadatas:
            if not meta:
                continue
            doc_id = meta.get("document_id")
            file_hash = meta.get("file_hash")
            if doc_id and file_hash:
                hashes[str(doc_id)] = str(file_hash)
        return hashes

    def get_document_sources(self) -> dict[str, str]:
        """Return a mapping of `document_id -> source` for currently stored documents."""
        result = self.collection.get(include=["metadatas"])
        metadatas = result.get("metadatas") or []
        sources: dict[str, str] = {}
        for meta in metadatas:
            if not meta:
                continue
            doc_id = meta.get("document_id")
            source = meta.get("source")
            if doc_id and source:
                sources[str(doc_id)] = str(source)
        return sources

    def delete_by_document_id(self, document_id: str) -> int:
        """Delete all chunks associated with `document_id` and return deleted count."""
        existing = self.collection.get(where={"document_id": document_id}, include=[])
        existing_ids = existing.get("ids") or []
        if not existing_ids:
            return 0

        self.collection.delete(where={"document_id": document_id})
        logger.debug(
            "Deleted %d chunk(s) for document_id '%s' from ChromaDB.",
            len(existing_ids),
            document_id,
        )
        return len(existing_ids)

    def delete_by_source(self, source: str) -> int:
        """Delete all chunks matching `source` filename and return deleted count."""
        existing = self.collection.get(where={"source": source}, include=[])
        existing_ids = existing.get("ids") or []
        if not existing_ids:
            return 0

        self.collection.delete(where={"source": source})
        logger.debug(
            "Deleted %d chunk(s) for source '%s' from ChromaDB.",
            len(existing_ids),
            source,
        )
        return len(existing_ids)

    def count(self) -> int:
        """Return the total number of stored chunks in the collection."""
        return int(self.collection.count())


class FaissIndexStore:
    """FAISS cosine-similarity index (`IndexFlatIP`) with persisted chunk ID mapping."""

    INDEX_FILENAME = "index.faiss"
    MAPPING_FILENAME = "id_mapping.json"

    def __init__(self, index_dir: Path | str) -> None:
        self.index_dir = Path(index_dir)
        self.index_path = self.index_dir / self.INDEX_FILENAME
        self.mapping_path = self.index_dir / self.MAPPING_FILENAME
        self.index: faiss.IndexFlatIP | None = None
        self.chunk_ids: list[str] = []
        self.dimension: int = 0

    def build_from_embeddings(
        self,
        chunk_ids: Sequence[str],
        embeddings: np.ndarray,
        dimension: int | None = None,
    ) -> None:
        """Build an `IndexFlatIP` index and positional chunk ID mapping in memory."""
        if not chunk_ids:
            self.chunk_ids = []
            if dimension is not None and dimension > 0:
                self.dimension = int(dimension)
                self.index = faiss.IndexFlatIP(self.dimension)
            else:
                self.dimension = 0
                self.index = None
            return

        arr = np.asarray(embeddings, dtype=np.float32)
        if arr.ndim != 2 or arr.shape[0] != len(chunk_ids):
            raise VectorStoreError(
                f"Chunk ID count ({len(chunk_ids)}) does not match embedding shape {arr.shape}."
            )
        if np.isnan(arr).any() or np.isinf(arr).any():
            raise VectorStoreError("Cannot add NaN or infinite vectors to FAISS index.")

        dim = int(arr.shape[1])
        index = faiss.IndexFlatIP(dim)
        index.add(np.ascontiguousarray(arr, dtype=np.float32))

        self.index = index
        self.dimension = dim
        self.chunk_ids = list(chunk_ids)

    def save(self) -> None:
        """Persist the FAISS index binary and ID mapping JSON to `index_dir`."""
        self.index_dir.mkdir(parents=True, exist_ok=True)

        if self.index is not None:
            tmp_index = self.index_dir / f"{self.INDEX_FILENAME}.tmp"
            faiss.write_index(self.index, str(tmp_index))
            os.replace(tmp_index, self.index_path)
        elif self.index_path.exists():
            self.index_path.unlink()

        payload = {
            "dimension": self.dimension,
            "total_vectors": len(self.chunk_ids),
            "chunk_ids": self.chunk_ids,
        }
        tmp_mapping = self.index_dir / f"{self.MAPPING_FILENAME}.tmp"
        tmp_mapping.write_text(json.dumps(payload, indent=2), encoding="utf-8")
        os.replace(tmp_mapping, self.mapping_path)

        logger.debug(
            "Saved FAISS index (%d vectors, dim=%d) to '%s'.",
            self.count(),
            self.dimension,
            self.index_dir,
        )

    def load(self) -> bool:
        """Load persisted FAISS index and chunk ID mapping from disk if present."""
        if not self.mapping_path.exists():
            return False

        payload = json.loads(self.mapping_path.read_text(encoding="utf-8"))
        chunk_ids = [str(cid) for cid in payload.get("chunk_ids", [])]
        dimension = int(payload.get("dimension", 0))

        if not self.index_path.exists():
            if not chunk_ids and dimension == 0:
                self.index = None
                self.chunk_ids = []
                self.dimension = 0
                return True
            raise VectorStoreError(
                f"FAISS mapping exists at '{self.mapping_path}' but '{self.index_path}' is missing."
            )

        index = faiss.read_index(str(self.index_path))
        if index.ntotal != len(chunk_ids):
            raise VectorStoreError(
                f"FAISS vector count ({index.ntotal}) does not match ID mapping count ({len(chunk_ids)})."
            )

        self.index = index
        self.chunk_ids = chunk_ids
        self.dimension = int(index.d)
        return True

    def rebuild_from_chroma(
        self,
        chroma_store: ChromaVectorStore,
        default_dimension: int = 768,
    ) -> int:
        """Rebuild the FAISS index from all embeddings persisted in ChromaDB."""
        records = chroma_store.get_all_records(include_embeddings=True)
        raw_ids = records.get("ids") or []
        raw_embeddings = records.get("embeddings")

        if not raw_ids or raw_embeddings is None or len(raw_embeddings) == 0:
            self.build_from_embeddings([], np.empty((0, 0), dtype=np.float32), dimension=default_dimension)
            self.save()
            logger.info("Rebuilt empty FAISS index (0 vectors, dim=%d).", default_dimension)
            return 0

        paired = sorted(zip(raw_ids, raw_embeddings), key=lambda item: item[0])
        sorted_ids = [str(cid) for cid, _ in paired]
        emb_array = np.asarray([vec for _, vec in paired], dtype=np.float32)

        self.build_from_embeddings(sorted_ids, emb_array)
        self.save()
        logger.info(
            "Rebuilt FAISS index from ChromaDB (%d vectors, dim=%d).",
            len(sorted_ids),
            self.dimension,
        )
        return len(sorted_ids)

    def get_chunk_id(self, position: int) -> str:
        """Return the chunk ID corresponding to a FAISS vector position."""
        if position < 0 or position >= len(self.chunk_ids):
            raise IndexError(
                f"FAISS position {position} out of bounds for index size {len(self.chunk_ids)}."
            )
        return self.chunk_ids[position]

    def count(self) -> int:
        """Return the total number of vectors currently indexed in FAISS."""
        if self.index is None:
            return 0
        return int(self.index.ntotal)
