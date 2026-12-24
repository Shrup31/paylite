"""Main entrypoint for running the local PayLite Ragas evaluation pipeline."""

from __future__ import annotations

import argparse
import json
import logging
from pathlib import Path
import sys

EVAL_ROOT = Path(__file__).resolve().parent
if str(EVAL_ROOT) not in sys.path:
    sys.path.insert(0, str(EVAL_ROOT))

from config.settings import EvaluationSettings, load_settings
from evaluation.api_client import PayLiteRAGClient, RAGApiError
from evaluation.dataset_builder import (
    DatasetValidationError,
    build_ragas_dataset,
    load_and_validate_questions,
    to_ragas_samples,
    validate_generated_records,
)
from evaluation.ragas_evaluator import (
    RagasEvaluationError,
    check_ollama_ready,
    evaluate_dataset,
)
from evaluation.report_generator import METRIC_COLUMNS, generate_reports


def _configure_logging(verbose: bool = False) -> None:
    level = logging.DEBUG if verbose else logging.INFO
    logging.basicConfig(
        level=level,
        format="%(asctime)s [%(levelname)s] %(name)s: %(message)s",
    )
    # Keep third-party HTTP debug logs quieter unless verbose is requested.
    if not verbose:
        logging.getLogger("httpx").setLevel(logging.WARNING)
        logging.getLogger("httpcore").setLevel(logging.WARNING)
        logging.getLogger("sentence_transformers").setLevel(logging.WARNING)


def _print_summary(summary_path: Path, report_paths: tuple[Path, Path, Path], metric_errors_count: int) -> None:
    summary = json.loads(summary_path.read_text(encoding="utf-8"))
    print("\n" + "=" * 60)
    print("PAYLITE RAGAS EVALUATION SUMMARY")
    print("=" * 60)
    print(f"Timestamp            : {summary['evaluation_timestamp']}")
    print(f"LLM Judge (Local)    : {summary['llm_model']}")
    print(f"Embedding Model      : {summary['embedding_model']}")
    print(f"Ragas Version        : {summary['ragas_version']}")
    print(f"Total Questions      : {summary['total_questions']}")
    print(f"Evaluated Questions  : {summary['successfully_evaluated_questions']}")
    print(f"Failed API Questions : {summary['failed_questions']}")
    if metric_errors_count:
        print(f"Metric Cell Errors   : {metric_errors_count} (stored as null, never 0)")
    print("-" * 60)
    print("Average Metric Scores:")
    for metric_key in METRIC_COLUMNS:
        avg = summary["average_scores"].get(metric_key)
        valid_n = summary["valid_score_counts"].get(metric_key, 0)
        missing_n = summary["missing_score_counts"].get(metric_key, 0)
        score_str = f"{avg:.4f}" if isinstance(avg, (int, float)) else "N/A"
        print(f"  {metric_key:<22} : {score_str} (valid={valid_n}, missing={missing_n})")
    print("-" * 60)
    print("Generated Artifacts:")
    print(f"  CSV Report     : {report_paths[0]}")
    print(f"  JSON Report    : {report_paths[1]}")
    print(f"  Summary Report : {report_paths[2]}")
    print("=" * 60)


def run(args: argparse.Namespace) -> int:
    """Execute the end-to-end 7-stage evaluation workflow."""
    print("=" * 50)
    print("PAYLITE LOCAL RAG EVALUATION")
    print("=" * 50)

    try:
        settings: EvaluationSettings = load_settings()
    except Exception as exc:
        print(f"[ERROR] Configuration validation failed: {exc}", file=sys.stderr)
        return 1

    print("\n[1/7] Checking Ollama...")
    try:
        installed_models = check_ollama_ready(settings)
        print(
            f"      Ollama reachable at {settings.ollama_base_url}; "
            f"model '{settings.ollama_model}' ready (installed: {', '.join(installed_models)})."
        )
    except RagasEvaluationError as exc:
        print(f"[ERROR] {exc}", file=sys.stderr)
        return 1

    print("[2/7] Checking FastAPI endpoint...")
    with PayLiteRAGClient(settings) as rag_client:
        try:
            health = rag_client.check_health()
            print(f"      FastAPI reachable at {settings.rag_health_url} ({health}).")
        except RAGApiError as exc:
            print(f"[ERROR] FastAPI endpoint check failed: {exc}", file=sys.stderr)
            return 1

        print("[3/7] Loading questions...")
        try:
            questions = load_and_validate_questions(settings.questions_file)
            if args.limit is not None:
                if args.limit <= 0:
                    raise DatasetValidationError("--limit must be a positive integer.")
                questions = questions[: args.limit]
            print(f"      Loaded {len(questions)} validated question(s) from {settings.questions_file}.")
        except DatasetValidationError as exc:
            print(f"[ERROR] {exc}", file=sys.stderr)
            return 1

        print("[4/7] Collecting RAG answers and contexts...")
        print("[5/7] Generating evaluation dataset...")
        try:
            built_dataset = build_ragas_dataset(
                questions=questions,
                client=rag_client,
                output_path=settings.generated_dataset_file,
            )
            validate_generated_records(built_dataset.records)
            _ = to_ragas_samples(built_dataset.records)
            print(
                f"      Generated {len(built_dataset.records)} sample(s) -> {settings.generated_dataset_file}"
                + (
                    f" ({len(built_dataset.failures)} failed)"
                    if built_dataset.failures
                    else ""
                )
            )
        except DatasetValidationError as exc:
            print(f"[ERROR] Dataset generation failed: {exc}", file=sys.stderr)
            return 1

    print("[6/7] Running Ragas evaluation...")
    try:
        ragas_output = evaluate_dataset(built_dataset.records, settings)
        print(
            f"      Ragas {ragas_output.ragas_version} completed using '{ragas_output.llm_model}' "
            f"and '{ragas_output.embedding_model}' ({ragas_output.embedding_dimension}-dim)."
        )
    except RagasEvaluationError as exc:
        print(f"[ERROR] Ragas evaluation failed: {exc}", file=sys.stderr)
        return 1

    print("[7/7] Generating reports...")
    try:
        report_paths = generate_reports(
            dataset_records=built_dataset.records,
            metric_rows=ragas_output.metric_rows,
            failures=built_dataset.failures,
            total_questions=built_dataset.total_questions,
            reports_dir=settings.reports_dir,
            llm_model=ragas_output.llm_model,
            embedding_model=ragas_output.embedding_model,
            ragas_version=ragas_output.ragas_version,
        )
    except Exception as exc:
        print(f"[ERROR] Report generation failed: {exc}", file=sys.stderr)
        return 1

    _print_summary(
        report_paths.summary_path,
        (report_paths.csv_path, report_paths.json_path, report_paths.summary_path),
        len(ragas_output.metric_errors),
    )
    print("\nEvaluation completed successfully.")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Run local Ragas evaluation against PayLite AI Assistant's POST /api/v1/rag/query."
    )
    parser.add_argument(
        "--limit",
        type=int,
        default=None,
        help="Optional limit on number of questions from datasets/questions.json to evaluate.",
    )
    parser.add_argument(
        "--verbose",
        action="store_true",
        help="Enable debug logging.",
    )
    args = parser.parse_args()
    _configure_logging(verbose=args.verbose)
    return run(args)


if __name__ == "__main__":
    raise SystemExit(main())
