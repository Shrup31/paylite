"""Orchestration service for the PayLite RAG Query Pipeline."""

import logging
import time

from app.config.settings import Settings, get_settings
from app.llm.llm_client import LLMError, OllamaClient
from app.llm.prompt_templates import build_rag_messages
from app.rag.citation_handler import CitationHandler
from app.rag.context_builder import ContextBuilder
from app.rag.embeddings import EmbeddingGenerator
from app.rag.query_processor import QueryProcessor
from app.rag.reranker import CrossEncoderReranker
from app.rag.retriever import FaissDenseRetriever
from app.rag.schemas.query import (
    LLMGeneratedAnswer,
    QueryStatus,
    RAGQueryResponse,
    RetrievalSummary,
)
from app.rag.vector_store import ChromaVectorStore, FaissIndexStore

logger = logging.getLogger(__name__)

INSUFFICIENT_CONTEXT_ANSWER = (
    "I do not have enough information in the PayLite policy documents to answer that question."
)


class QueryService:
    """Coordinates query embedding, FAISS retrieval, ChromaDB lookup, reranking, and LLM generation."""

    def __init__(
        self,
        settings: Settings | None = None,
        query_processor: QueryProcessor | None = None,
        retriever: FaissDenseRetriever | None = None,
        reranker: CrossEncoderReranker | None = None,
        context_builder: ContextBuilder | None = None,
        llm_client: OllamaClient | None = None,
        citation_handler: CitationHandler | None = None,
    ) -> None:
        self.settings = settings or get_settings()

        if retriever is None:
            faiss_store = FaissIndexStore(index_dir=self.settings.resolved_faiss_index_dir)
            chroma_store = ChromaVectorStore(
                persist_dir=self.settings.resolved_chroma_persist_dir,
                collection_name=self.settings.chroma_collection,
            )
            self.retriever = FaissDenseRetriever(
                faiss_store=faiss_store,
                chroma_store=chroma_store,
                top_k=self.settings.top_k,
                min_similarity_score=self.settings.min_similarity_score,
                auto_load=True,
            )
        else:
            self.retriever = retriever

        if query_processor is None:
            embedder = EmbeddingGenerator(
                model_name=self.settings.embedding_model,
                batch_size=1,
            )
            expected_dim = (
                self.retriever.faiss_store.dimension
                if self.retriever.faiss_store.dimension > 0
                else None
            )
            self.query_processor = QueryProcessor(
                embedder=embedder,
                query_instruction=self.settings.query_instruction,
                expected_dimension=expected_dim,
            )
        else:
            self.query_processor = query_processor

        self.reranker = reranker or CrossEncoderReranker(
            model_name=self.settings.reranker_model,
            top_k=self.settings.rerank_top_k,
            local_files_only=self.settings.reranker_local_files_only,
            min_rerank_score=self.settings.min_rerank_score,
        )
        self.context_builder = context_builder or ContextBuilder(
            max_context_chunks=self.settings.max_context_chunks,
            max_context_characters=self.settings.max_context_characters,
        )
        self.llm_client = llm_client or OllamaClient(
            base_url=self.settings.ollama_base_url,
            model=self.settings.ollama_model,
            timeout=self.settings.ollama_timeout,
        )
        self.citation_handler = citation_handler or CitationHandler()

    def warmup(self) -> None:
        """Preload embedding and reranking models once at startup and check Ollama readiness."""
        _ = self.query_processor.embedder.dimension
        _ = self.reranker._get_model()
        try:
            self.llm_client.health_check(verify_model=True)
            logger.info(
                "Ollama readiness check passed for model '%s'.",
                self.llm_client.model,
            )
        except LLMError as exc:
            logger.warning("Ollama readiness check failed during startup: %s", exc)

    def close(self) -> None:
        """Release underlying HTTP client resources."""
        self.llm_client.close()

    def query(self, question: str) -> RAGQueryResponse:
        """Execute the full RAG Query Phase pipeline for a merchant question."""
        start_total = time.perf_counter()

        t0 = time.perf_counter()
        normalized_query, query_embedding = self.query_processor.embed_query(question)
        embed_ms = (time.perf_counter() - t0) * 1000.0

        t1 = time.perf_counter()
        retrieved_chunks = self.retriever.retrieve(query_embedding)
        retrieve_ms = (time.perf_counter() - t1) * 1000.0

        if not retrieved_chunks:
            logger.info(
                "Query returned 0 chunks from FAISS/ChromaDB (embed=%.1fms, retrieve=%.1fms).",
                embed_ms,
                retrieve_ms,
            )
            return RAGQueryResponse(
                question=normalized_query,
                answer=INSUFFICIENT_CONTEXT_ANSWER,
                citations=[],
                retrieval=RetrievalSummary(retrieved_chunks=0, reranked_chunks=0),
                status=QueryStatus.INSUFFICIENT_CONTEXT,
            )

        t2 = time.perf_counter()
        reranked_chunks = self.reranker.rerank(normalized_query, retrieved_chunks)
        rerank_ms = (time.perf_counter() - t2) * 1000.0

        if not reranked_chunks:
            logger.info(
                "All %d retrieved chunks filtered out during reranking (rerank=%.1fms).",
                len(retrieved_chunks),
                rerank_ms,
            )
            return RAGQueryResponse(
                question=normalized_query,
                answer=INSUFFICIENT_CONTEXT_ANSWER,
                citations=[],
                retrieval=RetrievalSummary(
                    retrieved_chunks=len(retrieved_chunks),
                    reranked_chunks=0,
                ),
                status=QueryStatus.INSUFFICIENT_CONTEXT,
            )

        built_context = self.context_builder.build_context(reranked_chunks)
        if not built_context.context_text:
            return RAGQueryResponse(
                question=normalized_query,
                answer=INSUFFICIENT_CONTEXT_ANSWER,
                citations=[],
                retrieval=RetrievalSummary(
                    retrieved_chunks=len(retrieved_chunks),
                    reranked_chunks=0,
                ),
                status=QueryStatus.INSUFFICIENT_CONTEXT,
            )

        t3 = time.perf_counter()
        messages = build_rag_messages(normalized_query, built_context.context_text)
        generated = self.llm_client.chat_structured(messages, LLMGeneratedAnswer)
        llm_ms = (time.perf_counter() - t3) * 1000.0

        answer_text = generated.answer.strip()
        if not answer_text:
            answer_text = INSUFFICIENT_CONTEXT_ANSWER

        citations = self.citation_handler.validate_citations(
            generated.cited_sources,
            built_context.source_map,
        )

        total_ms = (time.perf_counter() - start_total) * 1000.0
        logger.info(
            "RAG query completed in %.1fms (embed=%.1fms, retrieve=%.1fms, rerank=%.1fms, "
            "llm=%.1fms, retrieved=%d, reranked=%d, citations=%d).",
            total_ms,
            embed_ms,
            retrieve_ms,
            rerank_ms,
            llm_ms,
            len(retrieved_chunks),
            len(reranked_chunks),
            len(citations),
        )

        return RAGQueryResponse(
            question=normalized_query,
            answer=answer_text,
            citations=citations,
            retrieval=RetrievalSummary(
                retrieved_chunks=len(retrieved_chunks),
                reranked_chunks=len(reranked_chunks),
            ),
            status=QueryStatus.SUCCESS,
        )
