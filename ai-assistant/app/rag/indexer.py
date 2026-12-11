"""Indexing orchestration service coordinating loading, chunking, embedding, and storage."""

import logging
from pathlib import Path

from app.config.settings import Settings, get_settings
from app.rag.document_loader import (
    DocumentLoadError,
    DocumentLoader,
    compute_document_id,
)
from app.rag.embeddings import EmbeddingGenerator, EmbeddingValidationError
from app.rag.models import DocumentFailure, IndexingReport, IndexingStatus
from app.rag.preprocessor import TextPreprocessor
from app.rag.text_splitter import RecursiveTextSplitter
from app.rag.vector_store import ChromaVectorStore, FaissIndexStore, VectorStoreError

logger = logging.getLogger(__name__)


class IndexingService:
    """Coordinates the end-to-end RAG document indexing workflow."""

    def __init__(
        self,
        settings: Settings | None = None,
        loader: DocumentLoader | None = None,
        preprocessor: TextPreprocessor | None = None,
        splitter: RecursiveTextSplitter | None = None,
        embedder: EmbeddingGenerator | None = None,
        chroma_store: ChromaVectorStore | None = None,
        faiss_store: FaissIndexStore | None = None,
    ) -> None:
        self.settings = settings or get_settings()
        self.loader = loader or DocumentLoader()
        self.preprocessor = preprocessor or TextPreprocessor()
        self.splitter = splitter or RecursiveTextSplitter(
            chunk_size=self.settings.chunk_size,
            chunk_overlap=self.settings.chunk_overlap,
        )
        self.embedder = embedder or EmbeddingGenerator(
            model_name=self.settings.embedding_model,
            batch_size=self.settings.embedding_batch_size,
        )
        self.chroma_store = chroma_store or ChromaVectorStore(
            persist_dir=self.settings.resolved_chroma_persist_dir,
            collection_name=self.settings.chroma_collection,
        )
        self.faiss_store = faiss_store or FaissIndexStore(
            index_dir=self.settings.resolved_faiss_index_dir,
        )

    def index_path(
        self,
        target_path: Path | str | None = None,
        *,
        force_reindex: bool = False,
        remove_missing: bool = False,
        recursive: bool = True,
    ) -> IndexingReport:
        """Index a single file or all supported documents in a directory."""
        target = (
            Path(target_path)
            if target_path is not None
            else self.settings.resolved_policy_document_dir
        )
        files = self.loader.discover_files(target, recursive=recursive)
        base_dir = target if target.is_dir() else None

        existing_hashes = self.chroma_store.get_document_hashes()
        seen_document_ids: set[str] = set()

        successful_documents = 0
        failed_documents = 0
        indexed_documents = 0
        skipped_documents = 0
        deleted_documents = 0
        total_chunks = 0
        total_embeddings = 0
        vector_dimension = 0
        failures: list[DocumentFailure] = []
        index_dirty = False

        for file_path in files:
            source_key = self.loader._resolve_source_key(file_path, base_dir)
            candidate_doc_id = compute_document_id(source_key)
            seen_document_ids.add(candidate_doc_id)

            try:
                document = self.loader.load_file(file_path, base_dir=base_dir)
                existing_hash = existing_hashes.get(document.document_id)

                if not force_reindex and existing_hash == document.file_hash:
                    skipped_documents += 1
                    successful_documents += 1
                    logger.info(
                        "Skipping unchanged document '%s' (hash=%s).",
                        document.source,
                        document.file_hash[:12],
                    )
                    continue

                cleaned_doc = self.preprocessor.preprocess_document(document)
                chunks = self.splitter.split_document(cleaned_doc)
                if not chunks:
                    raise DocumentLoadError(
                        f"No chunks generated for document '{document.source}'."
                    )

                embeddings = self.embedder.embed_texts([chunk.text for chunk in chunks])

                if existing_hash is not None or force_reindex:
                    self.chroma_store.delete_by_document_id(document.document_id)

                self.chroma_store.upsert_chunks(chunks, embeddings)

                indexed_documents += 1
                successful_documents += 1
                total_chunks += len(chunks)
                total_embeddings += int(embeddings.shape[0])
                vector_dimension = int(embeddings.shape[1])
                index_dirty = True

                logger.info(
                    "Indexed document '%s': %d chunk(s), dim=%d.",
                    document.source,
                    len(chunks),
                    vector_dimension,
                )
            except (
                DocumentLoadError,
                EmbeddingValidationError,
                VectorStoreError,
                OSError,
            ) as exc:
                failed_documents += 1
                logger.error("Failed to index '%s': %s", file_path.name, exc)
                failures.append(
                    DocumentFailure(
                        source=file_path.name,
                        source_path=str(file_path.resolve()),
                        error_type=type(exc).__name__,
                        error_message=str(exc),
                    )
                )

        if remove_missing and target.is_dir():
            missing_doc_ids = set(existing_hashes.keys()) - seen_document_ids
            for doc_id in sorted(missing_doc_ids):
                removed = self.chroma_store.delete_by_document_id(doc_id)
                if removed > 0:
                    deleted_documents += 1
                    index_dirty = True
                    logger.info(
                        "Removed %d stale chunk(s) for missing document_id '%s'.",
                        removed,
                        doc_id,
                    )

        total_stored = self.chroma_store.count()
        faiss_loaded = self.faiss_store.load()
        needs_faiss_rebuild = (
            index_dirty
            or not faiss_loaded
            or self.faiss_store.count() != total_stored
        )

        if needs_faiss_rebuild:
            fallback_dim = vector_dimension or self.faiss_store.dimension or 768
            if total_stored > 0 or fallback_dim > 0:
                self.faiss_store.rebuild_from_chroma(
                    self.chroma_store,
                    default_dimension=fallback_dim,
                )
            vector_dimension = self.faiss_store.dimension or vector_dimension
        elif vector_dimension == 0:
            vector_dimension = self.faiss_store.dimension

        if len(files) == 0:
            status = IndexingStatus.NO_DOCUMENTS
        elif failed_documents == 0:
            status = IndexingStatus.SUCCESS
        elif successful_documents > 0:
            status = IndexingStatus.PARTIAL_SUCCESS
        else:
            status = IndexingStatus.FAILED

        return IndexingReport(
            total_documents=len(files),
            successful_documents=successful_documents,
            failed_documents=failed_documents,
            indexed_documents=indexed_documents,
            skipped_documents=skipped_documents,
            deleted_documents=deleted_documents,
            total_chunks=total_chunks,
            total_embeddings=total_embeddings,
            total_stored_chunks=total_stored,
            vector_dimension=vector_dimension,
            status=status,
            failures=failures,
        )

    def remove_document(self, source_or_document_id: str) -> int:
        """Remove all indexed chunks for a document and resynchronize FAISS."""
        deleted = self.chroma_store.delete_by_document_id(source_or_document_id)
        if deleted == 0:
            deleted = self.chroma_store.delete_by_source(source_or_document_id)

        if deleted > 0:
            fallback_dim = (
                self.faiss_store.dimension
                if self.faiss_store.load() and self.faiss_store.dimension > 0
                else 768
            )
            self.faiss_store.rebuild_from_chroma(
                self.chroma_store,
                default_dimension=fallback_dim,
            )
        return deleted

    def rebuild_faiss_index(self) -> int:
        """Rebuild the persisted FAISS index directly from ChromaDB."""
        fallback_dim = (
            self.faiss_store.dimension
            if self.faiss_store.load() and self.faiss_store.dimension > 0
            else 768
        )
        return self.faiss_store.rebuild_from_chroma(
            self.chroma_store,
            default_dimension=fallback_dim,
        )
