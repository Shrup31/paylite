"""Citation validation and metadata mapping for RAG answers."""

import logging
from typing import Any, Mapping, Sequence

from app.rag.schemas.query import Citation
from app.rag.schemas.retrieval import RerankedChunk

logger = logging.getLogger(__name__)


class CitationHandler:
    """Validates LLM-cited source IDs against the retrieved context source map."""

    def validate_citations(
        self,
        cited_sources: Sequence[Any],
        source_map: Mapping[int, RerankedChunk],
    ) -> list[Citation]:
        """Validate, deduplicate, and resolve cited source IDs into `Citation` objects."""
        if not cited_sources or not source_map:
            return []

        validated: list[Citation] = []
        seen_refs: set[int] = set()
        seen_chunks: set[tuple[str, int | None, str]] = set()

        for raw_ref in cited_sources:
            ref_id = self._parse_ref_id(raw_ref)
            if ref_id is None:
                logger.warning("Rejecting non-integer citation reference: %r", raw_ref)
                continue

            if ref_id in seen_refs:
                continue

            chunk = source_map.get(ref_id)
            if chunk is None:
                logger.warning(
                    "Rejecting invalid citation reference %d (not in source_map).",
                    ref_id,
                )
                continue

            dedup_key = (chunk.source, chunk.page_number, chunk.chunk_id)
            if dedup_key in seen_chunks:
                continue

            seen_refs.add(ref_id)
            seen_chunks.add(dedup_key)
            validated.append(
                Citation(
                    source=chunk.source,
                    page_number=chunk.page_number,
                    chunk_id=chunk.chunk_id,
                    source_reference=ref_id,
                )
            )

        return validated

    @staticmethod
    def _parse_ref_id(raw_ref: Any) -> int | None:
        """Parse an integer source reference ID while rejecting booleans and invalid types."""
        if isinstance(raw_ref, bool):
            return None
        if isinstance(raw_ref, int):
            return raw_ref if raw_ref >= 1 else None
        if isinstance(raw_ref, str) and raw_ref.strip().isdigit():
            val = int(raw_ref.strip())
            return val if val >= 1 else None
        return None
