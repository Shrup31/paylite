"""CLI script to run the PayLite RAG document indexing pipeline."""

import argparse
import json
import logging
from pathlib import Path
import sys

from app.config.settings import get_settings
from app.rag.indexer import IndexingService
from app.rag.models import IndexingStatus


def configure_logging(level: str = "INFO") -> None:
    """Configure standard structured console logging for ingestion runs."""
    numeric_level = getattr(logging, level.upper(), logging.INFO)
    logging.basicConfig(
        level=numeric_level,
        format="%(asctime)s | %(levelname)-8s | %(name)s | %(message)s",
    )


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    """Parse CLI arguments for document ingestion."""
    parser = argparse.ArgumentParser(
        description="Index PayLite policy documents into ChromaDB and FAISS.",
    )
    parser.add_argument(
        "--path",
        type=Path,
        default=None,
        help="Optional file or directory path to index (defaults to POLICY_DOCUMENT_DIR).",
    )
    parser.add_argument(
        "--force",
        action="store_true",
        help="Re-embed and overwrite chunks even when document file hashes have not changed.",
    )
    parser.add_argument(
        "--remove-missing",
        action="store_true",
        help="Delete chunks for indexed documents that no longer exist in the target directory.",
    )
    parser.add_argument(
        "--rebuild-faiss",
        action="store_true",
        help="Rebuild the FAISS index directly from existing ChromaDB records and exit.",
    )
    parser.add_argument(
        "--delete-document",
        type=str,
        default=None,
        help="Remove all chunks for a document by filename or document_id and resync FAISS.",
    )
    parser.add_argument(
        "--log-level",
        type=str,
        default="INFO",
        choices=["DEBUG", "INFO", "WARNING", "ERROR"],
        help="Logging verbosity level (default: INFO).",
    )
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    """Execute document ingestion and emit a JSON indexing report."""
    args = parse_args(argv)
    configure_logging(args.log_level)
    logger = logging.getLogger("scripts.ingest_documents")

    settings = get_settings()
    service = IndexingService(settings=settings)

    if args.delete_document:
        deleted_chunks = service.remove_document(args.delete_document)
        logger.info(
            "Deleted %d chunk(s) matching '%s'.",
            deleted_chunks,
            args.delete_document,
        )
        print(json.dumps({"deleted_chunks": deleted_chunks}, indent=2))
        return 0

    if args.rebuild_faiss:
        total_vectors = service.rebuild_faiss_index()
        logger.info("Rebuilt FAISS index with %d vector(s).", total_vectors)
        print(json.dumps({"rebuilt_vectors": total_vectors}, indent=2))
        return 0

    target = args.path if args.path is not None else settings.resolved_policy_document_dir
    logger.info("Starting RAG indexing pipeline for target: %s", target)

    report = service.index_path(
        target_path=target,
        force_reindex=args.force,
        remove_missing=args.remove_missing,
    )
    print(report.model_dump_json(indent=2))

    if report.status == IndexingStatus.FAILED:
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
