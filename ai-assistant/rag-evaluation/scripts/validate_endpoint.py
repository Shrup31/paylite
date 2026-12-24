"""Standalone endpoint validation script for POST /api/v1/rag/query."""

from __future__ import annotations

import argparse
import logging
from pathlib import Path
import sys

EVAL_ROOT = Path(__file__).resolve().parents[1]
if str(EVAL_ROOT) not in sys.path:
    sys.path.insert(0, str(EVAL_ROOT))

from config.settings import load_settings
from evaluation.api_client import (
    PayLiteRAGClient,
    RAGApiError,
    RAGResponseParseError,
    parse_rag_response,
)

DEFAULT_SAMPLE_QUESTION = "What is PayLite's refund policy?"


def _verify_unexpected_response_handling() -> None:
    """Verify parser rejects malformed/unexpected API payloads without silent fallbacks."""
    invalid_payloads = [
        ("non-dict payload", ["unexpected"]),
        ("missing required fields", {"answer": "hello"}),
        ("empty answer", {"status": "SUCCESS", "answer": "   ", "results": [{"text": "chunk"}]}),
        ("non-list results", {"status": "SUCCESS", "answer": "ok", "results": "bad"}),
        ("missing chunk text", {"status": "SUCCESS", "answer": "ok", "results": [{"source": "doc.md"}]}),
        ("SUCCESS with empty results", {"status": "SUCCESS", "answer": "ok", "results": []}),
        ("ERROR status", {"status": "ERROR", "answer": "failed", "results": []}),
    ]
    for label, payload in invalid_payloads:
        try:
            parse_rag_response(payload, question_id="VALIDATION_CHECK")
        except RAGResponseParseError:
            continue
        raise AssertionError(f"Expected RAGResponseParseError for {label}, but parsing succeeded.")


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Validate PayLite POST /api/v1/rag/query endpoint independently of Ragas."
    )
    parser.add_argument(
        "--question",
        default=DEFAULT_SAMPLE_QUESTION,
        help="Sample question to send to POST /api/v1/rag/query.",
    )
    args = parser.parse_args()

    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s [%(levelname)s] %(message)s",
    )

    try:
        settings = load_settings()
    except Exception as exc:
        print(f"Configuration error: {exc}", file=sys.stderr)
        return 1

    print("=" * 60)
    print("PAYLITE RAG ENDPOINT VALIDATION")
    print("=" * 60)
    print(f"Health URL : {settings.rag_health_url}")
    print(f"Query URL  : {settings.rag_query_url}")

    try:
        _verify_unexpected_response_handling()
        print("[OK] Unexpected response parser checks passed.")
    except AssertionError as exc:
        print(f"[FAIL] Unexpected response handling check failed: {exc}", file=sys.stderr)
        return 1

    with PayLiteRAGClient(settings) as client:
        try:
            health = client.check_health()
            print(f"[OK] FastAPI server reachable: {health}")
        except RAGApiError as exc:
            print(f"[FAIL] FastAPI health check failed: {exc}", file=sys.stderr)
            return 1

        try:
            result = client.query(args.question, question_id="SAMPLE_01")
        except RAGApiError as exc:
            print(f"[FAIL] Query endpoint call failed: {exc}", file=sys.stderr)
            return 1

    assert isinstance(result.answer, str) and result.answer.strip()
    assert isinstance(result.retrieved_contexts, list)
    assert all(isinstance(ctx, str) and ctx.strip() for ctx in result.retrieved_contexts)

    print("[OK] Endpoint returned valid HTTP 200 RAGQueryResponse schema (no JWT required).")
    print("-" * 60)
    print(f"Sample Question    : {result.question}")
    print(f"Status             : {result.status}")
    print(f"Retrieval Summary  : {result.retrieval}")
    print(f"Citations Count    : {len(result.citations)}")
    print(f"Contexts Extracted : {len(result.retrieved_contexts)}")
    print("-" * 60)
    print("Generated Answer:")
    print(result.answer)
    print("-" * 60)
    print("Retrieved Contexts:")
    for idx, context_text in enumerate(result.retrieved_contexts, start=1):
        meta = result.raw_results[idx - 1] if idx - 1 < len(result.raw_results) else {}
        source = meta.get("source", "unknown")
        chunk_id = meta.get("chunk_id", "unknown")
        rerank_score = meta.get("rerank_score")
        print(f"\n[{idx}] source={source} | chunk_id={chunk_id} | rerank_score={rerank_score}")
        print(context_text)

    print("=" * 60)
    print("Endpoint validation passed.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
