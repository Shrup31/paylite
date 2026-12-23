"""Orchestration service for the PayLite RAG Query Pipeline."""

from collections import OrderedDict
import logging
import threading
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
    Citation,
    LLMGeneratedAnswer,
    QueryStatus,
    RAGQueryResponse,
    RAGRetrievalResult,
    RetrievalSummary,
    RetrievedEvidence,
)
from app.rag.schemas.retrieval import BuiltContext, RerankedChunk, RetrievedChunk
from app.rag.vector_store import ChromaVectorStore, FaissIndexStore

logger = logging.getLogger(__name__)

INSUFFICIENT_CONTEXT_ANSWER = (
    "I do not have enough information in the indexed knowledge base documents to answer that question."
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
                local_files_only=self.settings.reranker_local_files_only,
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
            num_ctx=self.settings.ollama_num_ctx,
            keep_alive=self.settings.ollama_keep_alive,
        )
        self.citation_handler = citation_handler or CitationHandler()
        self._cache_lock = threading.Lock()
        self._retrieval_cache: OrderedDict[
            str, tuple[list[RetrievedChunk], list[RerankedChunk], BuiltContext]
        ] = OrderedDict()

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

    def clear_cache(self) -> None:
        """Clear the bounded in-memory retrieval cache."""
        with self._cache_lock:
            self._retrieval_cache.clear()

    def _run_retrieval_pipeline(
        self,
        question: str,
    ) -> tuple[
        str,
        list[RetrievedChunk],
        list[RerankedChunk],
        BuiltContext,
        dict[str, float],
        bool,
    ]:
        """Run or reuse cached embedding, dense retrieval, reranking, and context building."""
        normalized_query = self.query_processor.normalize_query(question)
        cache_key = normalized_query.lower()
        cache_limit = getattr(self.settings, "rag_cache_size", 64)

        if cache_limit > 0:
            with self._cache_lock:
                cached = self._retrieval_cache.get(cache_key)
                if cached is not None:
                    self._retrieval_cache.move_to_end(cache_key)
                    retrieved_chunks, reranked_chunks, built_context = cached
                    return (
                        normalized_query,
                        retrieved_chunks,
                        reranked_chunks,
                        built_context,
                        {"embed_ms": 0.0, "retrieve_ms": 0.0, "rerank_ms": 0.0},
                        True,
                    )

        t0 = time.perf_counter()
        normalized_query, query_embedding = self.query_processor.embed_query(normalized_query)
        embed_ms = (time.perf_counter() - t0) * 1000.0

        t1 = time.perf_counter()
        retrieved_chunks = self.retriever.retrieve(query_embedding)
        retrieve_ms = (time.perf_counter() - t1) * 1000.0

        if not retrieved_chunks:
            timings = {
                "embed_ms": round(embed_ms, 2),
                "retrieve_ms": round(retrieve_ms, 2),
                "rerank_ms": 0.0,
            }
            return (
                normalized_query,
                [],
                [],
                BuiltContext(context_text="", source_map={}, selected_chunks=[]),
                timings,
                False,
            )

        t2 = time.perf_counter()
        reranked_chunks = self.reranker.rerank(normalized_query, retrieved_chunks)
        rerank_ms = (time.perf_counter() - t2) * 1000.0

        built_context = (
            self.context_builder.build_context(reranked_chunks)
            if reranked_chunks
            else BuiltContext(context_text="", source_map={}, selected_chunks=[])
        )

        if cache_limit > 0:
            with self._cache_lock:
                self._retrieval_cache[cache_key] = (
                    retrieved_chunks,
                    reranked_chunks,
                    built_context,
                )
                self._retrieval_cache.move_to_end(cache_key)
                while len(self._retrieval_cache) > cache_limit:
                    self._retrieval_cache.popitem(last=False)

        timings = {
            "embed_ms": round(embed_ms, 2),
            "retrieve_ms": round(retrieve_ms, 2),
            "rerank_ms": round(rerank_ms, 2),
        }
        return (
            normalized_query,
            retrieved_chunks,
            reranked_chunks,
            built_context,
            timings,
            False,
        )

    @staticmethod
    def _build_evidence_items(built_context: BuiltContext) -> list[RetrievedEvidence]:
        """Convert `BuiltContext.source_map` into structured `RetrievedEvidence` items."""
        evidence: list[RetrievedEvidence] = []
        for source_ref, chunk in sorted(built_context.source_map.items()):
            evidence.append(
                RetrievedEvidence(
                    text=chunk.text.strip(),
                    source=chunk.source,
                    chunk_id=chunk.chunk_id,
                    citation=f"CIT-{source_ref:03d}",
                    source_reference=source_ref,
                    page_number=chunk.page_number,
                    page=chunk.page_number,
                    retrieval_score=round(chunk.retrieval_score, 4),
                    rerank_score=round(chunk.rerank_score, 4),
                )
            )
        return evidence

    @staticmethod
    def _build_citations_from_context(built_context: BuiltContext) -> list[Citation]:
        """Convert all selected context chunks into validated `Citation` records."""
        return [
            Citation(
                source=chunk.source,
                page_number=chunk.page_number,
                chunk_id=chunk.chunk_id,
                source_reference=source_ref,
            )
            for source_ref, chunk in sorted(built_context.source_map.items())
        ]

    def retrieve_evidence(self, question: str) -> RAGRetrievalResult:
        """Retrieve, rerank, and package policy evidence without invoking RAG LLM generation."""
        start_total = time.perf_counter()
        (
            normalized_query,
            retrieved_chunks,
            reranked_chunks,
            built_context,
            timings,
            cache_hit,
        ) = self._run_retrieval_pipeline(question)

        total_ms = round((time.perf_counter() - start_total) * 1000.0, 2)
        timings["total_ms"] = total_ms

        if not built_context.context_text:
            logger.info(
                "RAG retrieval returned insufficient context (embed=%.1fms, retrieve=%.1fms, rerank=%.1fms, cache_hit=%s).",
                timings["embed_ms"],
                timings["retrieve_ms"],
                timings["rerank_ms"],
                cache_hit,
            )
            return RAGRetrievalResult(
                question=normalized_query,
                has_evidence=False,
                results=[],
                citations=[],
                retrieval=RetrievalSummary(
                    retrieved_chunks=len(retrieved_chunks),
                    reranked_chunks=0,
                ),
                status=QueryStatus.INSUFFICIENT_CONTEXT,
                timings_ms=timings,
            )

        evidence = self._build_evidence_items(built_context)
        citations = self._build_citations_from_context(built_context)
        retrieved_summary = [
            {
                "source": item.source,
                "chunk_id": item.chunk_id,
                "sim": item.retrieval_score,
                "rerank": item.rerank_score,
            }
            for item in evidence
        ]
        logger.info(
            "RAG retrieval completed in %.1fms (embed=%.1fms, retrieve=%.1fms, rerank=%.1fms, "
            "retrieved=%d, reranked=%d, evidence=%d, cache_hit=%s, top_chunks=%s).",
            total_ms,
            timings["embed_ms"],
            timings["retrieve_ms"],
            timings["rerank_ms"],
            len(retrieved_chunks),
            len(reranked_chunks),
            len(evidence),
            cache_hit,
            retrieved_summary,
        )
        return RAGRetrievalResult(
            question=normalized_query,
            has_evidence=True,
            results=evidence,
            citations=citations,
            retrieval=RetrievalSummary(
                retrieved_chunks=len(retrieved_chunks),
                reranked_chunks=len(reranked_chunks),
            ),
            status=QueryStatus.SUCCESS,
            timings_ms=timings,
        )

    def query(self, question: str) -> RAGQueryResponse:
        """Execute the full RAG Query Phase pipeline for a merchant question."""
        start_total = time.perf_counter()
        (
            normalized_query,
            retrieved_chunks,
            reranked_chunks,
            built_context,
            timings,
            cache_hit,
        ) = self._run_retrieval_pipeline(question)

        if not built_context.context_text:
            total_ms = round((time.perf_counter() - start_total) * 1000.0, 2)
            timings["llm_ms"] = 0.0
            timings["total_ms"] = total_ms
            logger.info(
                "Query returned insufficient context (embed=%.1fms, retrieve=%.1fms, rerank=%.1fms, cache_hit=%s).",
                timings["embed_ms"],
                timings["retrieve_ms"],
                timings["rerank_ms"],
                cache_hit,
            )
            return RAGQueryResponse(
                question=normalized_query,
                answer=INSUFFICIENT_CONTEXT_ANSWER,
                citations=[],
                results=[],
                retrieval=RetrievalSummary(
                    retrieved_chunks=len(retrieved_chunks),
                    reranked_chunks=0,
                ),
                status=QueryStatus.INSUFFICIENT_CONTEXT,
                timings_ms=timings,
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
        evidence = self._build_evidence_items(built_context)

        total_ms = round((time.perf_counter() - start_total) * 1000.0, 2)
        timings["llm_ms"] = round(llm_ms, 2)
        timings["total_ms"] = total_ms

        logger.info(
            "RAG query completed in %.1fms (embed=%.1fms, retrieve=%.1fms, rerank=%.1fms, "
            "llm=%.1fms, retrieved=%d, reranked=%d, citations=%d, cache_hit=%s, sources=%s).",
            total_ms,
            timings["embed_ms"],
            timings["retrieve_ms"],
            timings["rerank_ms"],
            llm_ms,
            len(retrieved_chunks),
            len(reranked_chunks),
            len(citations),
            cache_hit,
            [(item.source, item.chunk_id) for item in evidence],
        )

        return RAGQueryResponse(
            question=normalized_query,
            answer=answer_text,
            citations=citations,
            results=evidence,
            retrieval=RetrievalSummary(
                retrieved_chunks=len(retrieved_chunks),
                reranked_chunks=len(reranked_chunks),
            ),
            status=QueryStatus.SUCCESS,
            timings_ms=timings,
        )
