"""Tests for context construction and citation validation."""

from app.rag.citation_handler import CitationHandler
from app.rag.context_builder import ContextBuilder
from app.rag.models import FileType
from app.rag.schemas.retrieval import RerankedChunk


def _reranked(
    chunk_id: str,
    source: str,
    file_type: FileType,
    text: str,
    page_number: int | None = None,
    rerank_score: float = 0.9,
) -> RerankedChunk:
    return RerankedChunk(
        chunk_id=chunk_id,
        document_id="doc_1",
        source=source,
        file_type=file_type,
        page_number=page_number,
        chunk_index=0,
        text=text,
        retrieval_score=0.8,
        rerank_score=rerank_score,
    )


def test_context_builder_formats_deduplicates_and_respects_limits() -> None:
    chunks = [
        _reranked("c1", "PayLite_Refund_Policy.md", FileType.MARKDOWN, "Refunds take 5-7 days.", None),
        _reranked("c1", "PayLite_Refund_Policy.md", FileType.MARKDOWN, "Refunds take 5-7 days.", None),
        _reranked("c2", "PayLite_Fees.md", FileType.MARKDOWN, "Refunds   take  5-7 days.", None),
        _reranked("c3", "PayLite_Security_Tips.pdf", FileType.PDF, "Use MFA for admin logins.", 3),
        _reranked("c4", "notes.txt", FileType.TEXT, "Extra text that exceeds chunk limit.", None),
    ]

    builder = ContextBuilder(max_context_chunks=2)
    built = builder.build_context(chunks)

    assert len(built.selected_chunks) == 2
    assert list(built.source_map.keys()) == [1, 2]
    assert "[Source 1]\nDocument: PayLite_Refund_Policy.md\nPage: N/A\nChunk ID: c1" in built.context_text
    assert "[Source 2]\nDocument: PayLite_Security_Tips.pdf\nPage: 3\nChunk ID: c3" in built.context_text
    assert "Extra text" not in built.context_text


def test_context_builder_character_limit() -> None:
    chunks = [
        _reranked("c1", "doc1.md", FileType.MARKDOWN, "First short passage.", None),
        _reranked("c2", "doc2.md", FileType.MARKDOWN, "Second passage " * 20, None),
    ]
    builder = ContextBuilder(max_context_chunks=5, max_context_characters=120)
    built = builder.build_context(chunks)

    assert len(built.selected_chunks) == 1
    assert len(built.context_text) <= 120


def test_citation_validation_rejects_invalid_and_preserves_metadata() -> None:
    chunks = [
        _reranked("c1", "PayLite_Security_Tips.pdf", FileType.PDF, "Security rules.", 4),
        _reranked("c2", "PayLite_Refund_Policy.md", FileType.MARKDOWN, "Refund rules.", None),
        _reranked("c3", "notes.txt", FileType.TEXT, "TXT policy note.", None),
    ]
    built = ContextBuilder(max_context_chunks=5).build_context(chunks)
    handler = CitationHandler()

    # Includes duplicate ref (1), invalid ref (99), bool (True), non-int ("bad"), valid PDF/MD/TXT refs.
    citations = handler.validate_citations([1, 99, True, "bad", 1, 2, 3], built.source_map)

    assert len(citations) == 3
    assert citations[0].source == "PayLite_Security_Tips.pdf"
    assert citations[0].page_number == 4
    assert citations[0].chunk_id == "c1"
    assert citations[0].source_reference == 1

    assert citations[1].source == "PayLite_Refund_Policy.md"
    assert citations[1].page_number is None
    assert citations[1].source_reference == 2

    assert citations[2].source == "notes.txt"
    assert citations[2].page_number is None
    assert citations[2].source_reference == 3

    assert handler.validate_citations([], built.source_map) == []
