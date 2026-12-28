"""Pytest suite for the PayLite RAG Document Indexing Pipeline."""

import hashlib
import os
from pathlib import Path
from typing import Any, Sequence

import pymupdf
import numpy as np
import pytest

from app.config.settings import Settings
from app.rag.document_loader import (
    CorruptedDocumentError,
    DocumentLoader,
    EmptyDocumentError,
    UnsupportedFileFormatError,
)
from app.rag.embeddings import EmbeddingGenerator, EmbeddingValidationError
from app.rag.indexer import IndexingService
from app.rag.models import ChunkMetadata, FileType, IndexingStatus
from app.rag.preprocessor import TextPreprocessor
from app.rag.text_splitter import RecursiveTextSplitter
from app.rag.vector_store import ChromaVectorStore, FaissIndexStore


class DeterministicFakeModel:
    """Fast deterministic SentenceTransformer stand-in for unit tests."""

    def __init__(self, dim: int = 32, unnormalized: bool = False) -> None:
        self.dim = dim
        self.unnormalized = unnormalized
        self.encode_calls: int = 0

    def get_sentence_embedding_dimension(self) -> int:
        return self.dim

    def encode(
        self,
        sentences: Sequence[str],
        batch_size: int = 32,
        normalize_embeddings: bool = True,
        convert_to_numpy: bool = True,
        show_progress_bar: bool = False,
    ) -> np.ndarray:
        self.encode_calls += 1
        vectors: list[np.ndarray] = []
        for text in sentences:
            digest = hashlib.sha256(text.encode("utf-8")).digest()
            seed = int.from_bytes(digest[:4], "little")
            rng = np.random.default_rng(seed)
            vec = rng.normal(size=self.dim).astype(np.float32)
            if self.unnormalized:
                vec = vec * 5.0
            elif normalize_embeddings:
                vec = vec / np.linalg.norm(vec)
            vectors.append(vec)
        return np.vstack(vectors)


def _create_sample_pdf(path: Path, pages: list[str]) -> Path:
    doc = pymupdf.open()
    for page_text in pages:
        page = doc.new_page()
        page.insert_text((72, 72), page_text)
    doc.save(str(path))
    doc.close()
    return path


def _make_test_settings(tmp_path: Path) -> Settings:
    return Settings(
        embedding_model="BAAI/bge-base-en-v1.5",
        embedding_batch_size=8,
        chunk_size=250,
        chunk_overlap=50,
        chroma_persist_dir=tmp_path / "chroma",
        chroma_collection="test_paylite_policies",
        faiss_index_dir=tmp_path / "faiss",
        policy_document_dir=tmp_path / "policies",
    )


# ---------------------------------------------------------------------------
# Feature A: Document Loading
# ---------------------------------------------------------------------------


def test_load_pdf_preserves_page_numbers(tmp_path: Path) -> None:
    pdf_path = _create_sample_pdf(
        tmp_path / "refund_guide.pdf",
        [
            "Page one introduces PayLite refund timelines.",
            "Page two explains chargeback and settlement rules.",
        ],
    )
    loader = DocumentLoader()
    doc = loader.load_file(pdf_path)

    assert doc.source == "refund_guide.pdf"
    assert doc.file_type == FileType.PDF
    assert len(doc.pages) == 2
    assert doc.pages[0].page_number == 1
    assert "Page one" in doc.pages[0].text
    assert doc.pages[1].page_number == 2
    assert "Page two" in doc.pages[1].text


def test_load_markdown_preserves_structure_and_null_page(tmp_path: Path) -> None:
    md_path = tmp_path / "fees.md"
    md_path.write_text(
        "# Fees Policy\n\n**Version:** 1.2\n\n- Standard fee: ₹15 (1.5%)\n",
        encoding="utf-8",
    )
    loader = DocumentLoader()
    doc = loader.load_file(md_path)

    assert doc.source == "fees.md"
    assert doc.file_type == FileType.MARKDOWN
    assert doc.document_version == "1.2"
    assert len(doc.pages) == 1
    assert doc.pages[0].page_number is None
    assert "₹15" in doc.pages[0].text


def test_load_txt_document(tmp_path: Path) -> None:
    txt_path = tmp_path / "notes.txt"
    txt_path.write_text("Settlement takes T+2 business days.\n", encoding="utf-8")

    loader = DocumentLoader()
    doc = loader.load_file(txt_path)

    assert doc.source == "notes.txt"
    assert doc.file_type == FileType.TEXT
    assert len(doc.pages) == 1
    assert doc.pages[0].page_number is None
    assert "T+2 business days" in doc.pages[0].text


def test_unsupported_file_format_raises_error(tmp_path: Path) -> None:
    bad_file = tmp_path / "policy.docx"
    bad_file.write_text("unsupported content", encoding="utf-8")

    loader = DocumentLoader()
    with pytest.raises(UnsupportedFileFormatError):
        loader.load_file(bad_file)


def test_empty_and_corrupted_documents(tmp_path: Path) -> None:
    loader = DocumentLoader()

    empty_md = tmp_path / "empty.md"
    empty_md.write_text("", encoding="utf-8")
    with pytest.raises(EmptyDocumentError):
        loader.load_file(empty_md)

    whitespace_txt = tmp_path / "blank.txt"
    whitespace_txt.write_text("   \n\n\t  ", encoding="utf-8")
    with pytest.raises(EmptyDocumentError):
        loader.load_file(whitespace_txt)

    corrupted_pdf = tmp_path / "broken.pdf"
    corrupted_pdf.write_bytes(b"%PDF-1.4\nnot-a-valid-pdf-body")
    with pytest.raises(CorruptedDocumentError):
        loader.load_file(corrupted_pdf)

    corrupted_txt = tmp_path / "binary.txt"
    corrupted_txt.write_bytes(b"\xff\xfe\x00\x00invalid-utf8")
    with pytest.raises(CorruptedDocumentError):
        loader.load_file(corrupted_txt)


# ---------------------------------------------------------------------------
# Feature B: Text Preprocessing
# ---------------------------------------------------------------------------


def test_text_preprocessor_cleans_artifacts_and_preserves_unicode() -> None:
    raw = (
        "# PAYLITE – FEES\x00\r\n\r\n\r\n\r\n"
        "- Processing   fee:  ₹1,000 at 1.5%\u200b   \r\n"
        "  - GST:   18%\ufffd\r\n"
    )
    preprocessor = TextPreprocessor()
    cleaned = preprocessor.clean(raw)

    assert "\x00" not in cleaned
    assert "\u200b" not in cleaned
    assert "\ufffd" not in cleaned
    assert "\n\n\n" not in cleaned
    assert "# PAYLITE – FEES" in cleaned
    assert "- Processing fee: ₹1,000 at 1.5%" in cleaned
    assert "  - GST: 18%" in cleaned


# ---------------------------------------------------------------------------
# Feature C & D: Recursive Chunking & Metadata Management
# ---------------------------------------------------------------------------


def test_recursive_chunking_short_and_long_with_overlap() -> None:
    splitter = RecursiveTextSplitter(chunk_size=120, chunk_overlap=30)

    short_text = "Short policy note that fits in one chunk."
    assert splitter.split_text(short_text) == [short_text]

    long_text = (
        "Section one explains standard merchant refund timelines across online cards. "
        "Customers receive updates via email notifications.\n\n"
        "Section two covers duplicate payment verification and reconciliation rules. "
        "Approved refunds settle within five to seven business days.\n\n"
        "Section three details chargeback escalation procedures for disputed orders."
    )
    chunks = splitter.split_text(long_text)

    assert len(chunks) >= 3
    for chunk in chunks:
        assert chunk.strip() != ""
        assert len(chunk) <= 120

    # Consecutive chunks should share trailing/leading overlapping words.
    for prev_chunk, next_chunk in zip(chunks, chunks[1:]):
        tail_words = prev_chunk.split()[-3:]
        assert any(word in next_chunk for word in tail_words)


def test_metadata_generation_pdf_and_markdown(tmp_path: Path) -> None:
    loader = DocumentLoader()
    splitter = RecursiveTextSplitter(chunk_size=150, chunk_overlap=30)

    md_path = tmp_path / "PayLite_Refund_Policy.md"
    md_path.write_text(
        "# Refund Policy\n\n" + ("Refund eligibility requires transaction verification. " * 6),
        encoding="utf-8",
    )
    md_doc = loader.load_file(md_path)
    md_chunks = splitter.split_document(md_doc)

    assert len(md_chunks) >= 2
    for idx, chunk in enumerate(md_chunks):
        assert chunk.metadata.source == "PayLite_Refund_Policy.md"
        assert chunk.metadata.file_type == FileType.MARKDOWN
        assert chunk.metadata.page_number is None
        assert chunk.metadata.page_start is None
        assert chunk.metadata.page_end is None
        assert chunk.metadata.chunk_index == idx
        assert chunk.metadata.total_chunks == len(md_chunks)
        assert chunk.metadata.char_count == len(chunk.text)
        assert chunk.metadata.file_hash == md_doc.file_hash

        chroma_meta = chunk.metadata.to_chroma_metadata()
        assert "page_number" not in chroma_meta
        assert "page_start" not in chroma_meta
        assert "page_end" not in chroma_meta
        assert "text" not in chroma_meta
        assert all(isinstance(v, (str, int, float, bool)) for v in chroma_meta.values())

    pdf_path = _create_sample_pdf(
        tmp_path / "policy.pdf",
        ["First page refund summary text.", "Second page fee breakdown text."],
    )
    pdf_doc = loader.load_file(pdf_path)
    pdf_chunks = splitter.split_document(pdf_doc)
    assert len(pdf_chunks) == 1
    assert pdf_chunks[0].metadata.page_number == 1
    assert pdf_chunks[0].metadata.page_start == 1
    assert pdf_chunks[0].metadata.page_end == 2
    assert "First page refund summary text." in pdf_chunks[0].text
    assert "Second page fee breakdown text." in pdf_chunks[0].text
    chroma_pdf_meta = pdf_chunks[0].metadata.to_chroma_metadata()
    assert chroma_pdf_meta["page_number"] == 1
    assert chroma_pdf_meta["page_start"] == 1
    assert chroma_pdf_meta["page_end"] == 2


def test_pdf_cross_page_chunking_and_page_range_metadata(tmp_path: Path) -> None:
    default_splitter = RecursiveTextSplitter()
    assert default_splitter.chunk_size == 800
    assert default_splitter.chunk_overlap == 150
    assert default_splitter.separators == ("\n\n", "\n", "__SENTENCE__", " ", "")

    page_1_lines = [
        "Section 1 explains merchant onboarding and identity verification requirements.",
        "Merchants must submit business registration documents and bank account proof.",
        "Transactions are monitored continuously for compliance and settlement accuracy.",
        "When an international card dispute occurs, the merchant receives a notice",
    ]
    page_2_lines = [
        "and must provide fulfillment evidence within seven calendar days.",
        "Section 2 covers payout holds, reserve thresholds, and dispute resolution steps.",
        "Standard payouts resume automatically once verification checks are completed.",
        "Merchants can export monthly settlement statements from the dashboard at any time.",
    ]
    pdf_path = _create_sample_pdf(
        tmp_path / "cross_page.pdf",
        ["\n".join(page_1_lines), "", "\n".join(page_2_lines)],
    )

    loader = DocumentLoader()
    preprocessor = TextPreprocessor()
    splitter = RecursiveTextSplitter(chunk_size=220, chunk_overlap=40)

    loaded_doc = preprocessor.preprocess_document(loader.load_file(pdf_path))
    chunks = splitter.split_document(loaded_doc)

    assert len(chunks) >= 3
    assert chunks[0].metadata.page_start == 1
    assert chunks[0].metadata.page_end == 1

    # Empty page 2 in the source PDF means the second non-empty page is original page 3.
    cross_page_chunks = [
        c for c in chunks if c.metadata.page_start == 1 and c.metadata.page_end == 3
    ]
    assert len(cross_page_chunks) >= 1
    assert any(
        "receives a notice" in c.text and "and must provide fulfillment evidence" in c.text
        for c in cross_page_chunks
    )

    assert chunks[-1].metadata.page_start == 3
    assert chunks[-1].metadata.page_end == 3

    reconstructed = ChunkMetadata.from_chroma_metadata(
        cross_page_chunks[0].chunk_id,
        cross_page_chunks[0].metadata.to_chroma_metadata(),
    )
    assert reconstructed.page_start == 1
    assert reconstructed.page_end == 3
    assert reconstructed.page_number == 1

    # Verify TXT remains unaffected (single document-level split, null page fields).
    txt_path = tmp_path / "plain.txt"
    txt_content = "First line of plain text.\n\nSecond line of plain text."
    txt_path.write_text(txt_content, encoding="utf-8")
    txt_doc = preprocessor.preprocess_document(loader.load_file(txt_path))
    txt_chunks = splitter.split_document(txt_doc)
    assert [c.text for c in txt_chunks] == splitter.split_text(txt_content)
    assert all(c.metadata.page_start is None and c.metadata.page_end is None for c in txt_chunks)


# ---------------------------------------------------------------------------
# Feature E: Embedding Generation
# ---------------------------------------------------------------------------


def test_embedding_dimension_and_normalization() -> None:
    fake_model = DeterministicFakeModel(dim=16, unnormalized=True)
    generator = EmbeddingGenerator(model_name="fake-bge", batch_size=2, model=fake_model)

    vectors = generator.embed_texts(["chunk one", "chunk two", "chunk three"])

    assert vectors.dtype == np.float32
    assert vectors.shape == (3, 16)
    assert generator.dimension == 16
    norms = np.linalg.norm(vectors, axis=1)
    assert np.allclose(norms, 1.0, atol=1e-5)


def test_embedding_rejects_nan_or_wrong_dimension() -> None:
    class BadNanModel:
        def get_sentence_embedding_dimension(self) -> int:
            return 4

        def encode(self, sentences: Sequence[str], **kwargs: Any) -> np.ndarray:
            return np.array([[1.0, np.nan, 0.0, 0.0]], dtype=np.float32)

    nan_gen = EmbeddingGenerator(model=BadNanModel())
    with pytest.raises(EmbeddingValidationError):
        nan_gen.embed_texts(["bad"])

    class BadDimModel:
        def get_sentence_embedding_dimension(self) -> int:
            return 4

        def encode(self, sentences: Sequence[str], **kwargs: Any) -> np.ndarray:
            return np.ones((1, 8), dtype=np.float32)

    dim_gen = EmbeddingGenerator(model=BadDimModel())
    with pytest.raises(EmbeddingValidationError):
        dim_gen.embed_texts(["wrong dim"])


# ---------------------------------------------------------------------------
# Feature F & G: ChromaDB & FAISS Persistence and Mapping
# ---------------------------------------------------------------------------


def test_chromadb_persistence_upsert_and_delete(tmp_path: Path) -> None:
    md_path = tmp_path / "doc.md"
    md_path.write_text("First paragraph.\n\nSecond paragraph.", encoding="utf-8")
    doc = DocumentLoader().load_file(md_path)
    chunks = RecursiveTextSplitter(chunk_size=30, chunk_overlap=5).split_document(doc)

    fake_model = DeterministicFakeModel(dim=16)
    embeddings = EmbeddingGenerator(model=fake_model).embed_texts([c.text for c in chunks])

    chroma_dir = tmp_path / "chroma_db"
    store = ChromaVectorStore(persist_dir=chroma_dir, collection_name="unit_test")
    store.upsert_chunks(chunks, embeddings)
    # Upserting again must not create duplicates.
    store.upsert_chunks(chunks, embeddings)
    assert store.count() == len(chunks)

    # Re-open persistent store and verify retrieval by ID.
    reopened = ChromaVectorStore(persist_dir=chroma_dir, collection_name="unit_test")
    records = reopened.get_by_ids([chunks[0].chunk_id])
    assert len(records) == 1
    assert records[0]["text"] == chunks[0].text
    assert records[0]["metadata"]["source"] == "doc.md"

    deleted = reopened.delete_by_document_id(doc.document_id)
    assert deleted == len(chunks)
    assert reopened.count() == 0


def test_faiss_persistence_and_chroma_mapping(tmp_path: Path) -> None:
    md_path = tmp_path / "policy.md"
    md_path.write_text("Refund window is 7 days.\n\nFees are 1.5 percent.", encoding="utf-8")
    doc = DocumentLoader().load_file(md_path)
    chunks = RecursiveTextSplitter(chunk_size=30, chunk_overlap=5).split_document(doc)

    fake_model = DeterministicFakeModel(dim=16)
    embeddings = EmbeddingGenerator(model=fake_model).embed_texts([c.text for c in chunks])

    chroma_store = ChromaVectorStore(persist_dir=tmp_path / "chroma", collection_name="map_test")
    chroma_store.upsert_chunks(chunks, embeddings)

    faiss_dir = tmp_path / "faiss"
    faiss_store = FaissIndexStore(index_dir=faiss_dir)
    chunk_ids = [c.chunk_id for c in chunks]
    faiss_store.build_from_embeddings(chunk_ids, embeddings)
    faiss_store.save()

    assert (faiss_dir / "index.faiss").exists()
    assert (faiss_dir / "id_mapping.json").exists()

    loaded_faiss = FaissIndexStore(index_dir=faiss_dir)
    assert loaded_faiss.load() is True
    assert loaded_faiss.count() == len(chunks)

    # Verify FAISS position -> chunk_id -> ChromaDB record resolution.
    mapped_id = loaded_faiss.get_chunk_id(0)
    fetched = chroma_store.get_by_ids([mapped_id])
    assert len(fetched) == 1
    assert fetched[0]["chunk_id"] == chunks[0].chunk_id
    assert fetched[0]["text"] == chunks[0].text


# ---------------------------------------------------------------------------
# Feature H & Section 6: Repeatable Indexing, Modification & Rebuild
# ---------------------------------------------------------------------------


def test_repeatable_modified_and_rebuild_indexing(tmp_path: Path) -> None:
    settings = _make_test_settings(tmp_path)
    policy_dir = settings.resolved_policy_document_dir
    policy_dir.mkdir(parents=True, exist_ok=True)
    policy_file = policy_dir / "refund_rules.md"
    policy_file.write_text(
        "# Refund Rules\n\n" + ("Customers can request refunds within 7 days. " * 12),
        encoding="utf-8",
    )

    fake_model = DeterministicFakeModel(dim=16)
    service = IndexingService(
        settings=settings,
        embedder=EmbeddingGenerator(model=fake_model),
    )

    # 1. Initial ingestion
    first_report = service.index_path()
    assert first_report.status == IndexingStatus.SUCCESS
    assert first_report.indexed_documents == 1
    assert first_report.total_stored_chunks >= 2
    initial_calls = fake_model.encode_calls
    initial_chunks = first_report.total_stored_chunks

    # 2. Repeated ingestion (unchanged file -> skipped without re-embedding)
    second_report = service.index_path()
    assert second_report.status == IndexingStatus.SUCCESS
    assert second_report.skipped_documents == 1
    assert second_report.indexed_documents == 0
    assert fake_model.encode_calls == initial_calls
    assert service.chroma_store.count() == initial_chunks
    assert service.faiss_store.count() == initial_chunks

    # 3. Modified document shrinks -> old chunks replaced, no stale chunks remain
    policy_file.write_text("# Refund Rules\n\nUpdated short rule.", encoding="utf-8")
    third_report = service.index_path()
    assert third_report.status == IndexingStatus.SUCCESS
    assert third_report.indexed_documents == 1
    assert third_report.total_stored_chunks == 1
    assert service.chroma_store.count() == 1
    assert service.faiss_store.count() == 1

    # 4. Rebuild FAISS from ChromaDB after deleting FAISS files
    (settings.resolved_faiss_index_dir / "index.faiss").unlink()
    (settings.resolved_faiss_index_dir / "id_mapping.json").unlink()
    rebuilt_count = service.rebuild_faiss_index()
    assert rebuilt_count == 1
    reloaded = FaissIndexStore(settings.resolved_faiss_index_dir)
    assert reloaded.load() is True
    assert reloaded.count() == 1


def test_partial_failure_and_empty_index(tmp_path: Path) -> None:
    settings = _make_test_settings(tmp_path)
    policy_dir = settings.resolved_policy_document_dir
    policy_dir.mkdir(parents=True, exist_ok=True)
    (policy_dir / "valid.txt").write_text("Valid PayLite settlement policy.", encoding="utf-8")
    (policy_dir / "ignored.csv").write_text("col1,col2\n1,2\n", encoding="utf-8")

    service = IndexingService(
        settings=settings,
        embedder=EmbeddingGenerator(model=DeterministicFakeModel(dim=16)),
    )
    report = service.index_path()

    assert report.status == IndexingStatus.PARTIAL_SUCCESS
    assert report.total_documents == 2
    assert report.successful_documents == 1
    assert report.failed_documents == 1
    assert service.chroma_store.count() == 1
    assert service.faiss_store.count() == 1

    # Removing the valid document leaves a clean empty index.
    deleted = service.remove_document("valid.txt")
    assert deleted == 1
    assert service.chroma_store.count() == 0
    assert service.faiss_store.count() == 0


# ---------------------------------------------------------------------------
# Integration Test with Real BAAI/bge-base-en-v1.5 Model & Policy Docs
# ---------------------------------------------------------------------------


def test_integration_real_model_indexing_on_paylite_policies(tmp_path: Path) -> None:
    """Verify full indexing pipeline with BAAI/bge-base-en-v1.5 when enabled/cached."""
    if os.environ.get("RUN_RAG_INTEGRATION_TESTS") != "1":
        pytest.skip("Set RUN_RAG_INTEGRATION_TESTS=1 to run the real embedding model test.")

    project_policies = Path(__file__).resolve().parents[1] / "data" / "policies"
    settings = Settings(
        embedding_model="BAAI/bge-base-en-v1.5",
        embedding_batch_size=16,
        chunk_size=800,
        chunk_overlap=150,
        chroma_persist_dir=tmp_path / "chroma_real",
        chroma_collection="real_policies",
        faiss_index_dir=tmp_path / "faiss_real",
        policy_document_dir=project_policies,
    )

    service = IndexingService(settings=settings)
    report = service.index_path()

    expected_docs = len([p for p in project_policies.rglob("*") if p.is_file()])
    assert report.status == IndexingStatus.SUCCESS
    assert report.total_documents == expected_docs
    assert report.successful_documents == expected_docs
    assert report.failed_documents == 0
    assert report.vector_dimension == 768
    assert report.total_stored_chunks == report.total_chunks
    assert service.faiss_store.count() == report.total_stored_chunks
