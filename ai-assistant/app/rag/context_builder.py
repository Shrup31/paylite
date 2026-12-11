"""Structured context selection and formatting for RAG LLM prompts."""

import logging
import re
from typing import Sequence

from app.rag.schemas.retrieval import BuiltContext, RerankedChunk

logger = logging.getLogger(__name__)

_SPACE_NORM_RE = re.compile(r"\s+")


class ContextBuilder:
    """Selects top reranked chunks, deduplicates content, and maps source IDs."""

    def __init__(
        self,
        max_context_chunks: int = 5,
        max_context_characters: int | None = None,
    ) -> None:
        if max_context_chunks <= 0:
            raise ValueError(
                f"max_context_chunks must be positive, got {max_context_chunks}."
            )
        if max_context_characters is not None and max_context_characters <= 0:
            raise ValueError(
                f"max_context_characters must be positive, got {max_context_characters}."
            )
        self.max_context_chunks = max_context_chunks
        self.max_context_characters = max_context_characters

    def build_context(
        self,
        chunks: Sequence[RerankedChunk],
        max_chunks: int | None = None,
        max_characters: int | None = None,
    ) -> BuiltContext:
        """Select and format reranked chunks into prompt context and a source map."""
        if not chunks:
            return BuiltContext(context_text="", source_map={}, selected_chunks=[])

        chunk_limit = max_chunks if max_chunks is not None else self.max_context_chunks
        char_limit = (
            max_characters if max_characters is not None else self.max_context_characters
        )

        seen_chunk_ids: set[str] = set()
        seen_texts: set[str] = set()
        passages: list[str] = []
        source_map: dict[int, RerankedChunk] = {}
        selected_chunks: list[RerankedChunk] = []
        current_length = 0

        for chunk in chunks:
            if len(selected_chunks) >= chunk_limit:
                break

            if chunk.chunk_id in seen_chunk_ids:
                continue

            norm_text = _SPACE_NORM_RE.sub(" ", chunk.text).strip()
            if not norm_text or norm_text in seen_texts:
                continue

            source_ref = len(selected_chunks) + 1
            passage = self._format_passage(source_ref, chunk, chunk.text.strip())
            sep_len = 2 if passages else 0

            if char_limit is not None and current_length + sep_len + len(passage) > char_limit:
                if not passages:
                    truncated = self._fit_first_passage(source_ref, chunk, char_limit)
                    if truncated:
                        passages.append(truncated)
                        source_map[source_ref] = chunk
                        selected_chunks.append(chunk)
                        current_length = len(truncated)
                break

            seen_chunk_ids.add(chunk.chunk_id)
            seen_texts.add(norm_text)
            passages.append(passage)
            source_map[source_ref] = chunk
            selected_chunks.append(chunk)
            current_length += sep_len + len(passage)

        context_text = "\n\n".join(passages)
        logger.debug(
            "Built context with %d chunk(s), %d character(s).",
            len(selected_chunks),
            len(context_text),
        )
        return BuiltContext(
            context_text=context_text,
            source_map=source_map,
            selected_chunks=selected_chunks,
        )

    @staticmethod
    def _format_passage(source_ref: int, chunk: RerankedChunk, content: str) -> str:
        """Format a single context passage with its reference ID and metadata."""
        page_label = str(chunk.page_number) if chunk.page_number is not None else "N/A"
        return (
            f"[Source {source_ref}]\n"
            f"Document: {chunk.source}\n"
            f"Page: {page_label}\n"
            f"Chunk ID: {chunk.chunk_id}\n\n"
            f"Content:\n"
            f"{content}"
        )

    def _fit_first_passage(
        self,
        source_ref: int,
        chunk: RerankedChunk,
        char_limit: int,
    ) -> str | None:
        """Trim the first passage's content if needed to respect `char_limit`."""
        header = self._format_passage(source_ref, chunk, "")
        available = char_limit - len(header)
        if available <= 10:
            return None
        content = chunk.text.strip()[:available].rstrip()
        if not content:
            return None
        return self._format_passage(source_ref, chunk, content)
