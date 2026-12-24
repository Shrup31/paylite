"""CSV and JSON evaluation report generation."""

from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, timezone
import json
import math
from pathlib import Path
from typing import Any

import pandas as pd

from evaluation.dataset_builder import FailedQuestionRecord

METRIC_COLUMNS: tuple[str, ...] = (
    "faithfulness",
    "answer_relevancy",
    "context_precision",
    "context_recall",
    "factual_correctness",
)


@dataclass(frozen=True)
class GeneratedReportPaths:
    """File paths of generated evaluation artifacts."""

    csv_path: Path
    json_path: Path
    summary_path: Path


def _sanitize_score(value: Any) -> float | None:
    """Convert numeric values cleanly while preserving missing/NaN as None (never 0)."""
    if value is None:
        return None
    if isinstance(value, bool):
        return None
    try:
        numeric = float(value)
    except (TypeError, ValueError):
        return None
    if math.isnan(numeric) or math.isinf(numeric):
        return None
    return round(numeric, 6)


def generate_reports(
    *,
    dataset_records: list[dict[str, Any]],
    metric_rows: list[dict[str, Any]],
    failures: list[FailedQuestionRecord],
    total_questions: int,
    reports_dir: Path,
    llm_model: str,
    embedding_model: str,
    ragas_version: str,
    metric_name_aliases: dict[str, str] | None = None,
) -> GeneratedReportPaths:
    """Write `evaluation_results.csv`, `evaluation_results.json`, and `evaluation_summary.json`."""
    if len(dataset_records) != len(metric_rows):
        raise ValueError(
            f"Mismatch between dataset records ({len(dataset_records)}) "
            f"and Ragas metric rows ({len(metric_rows)})."
        )

    reports_dir.mkdir(parents=True, exist_ok=True)
    aliases = metric_name_aliases or {}

    combined_results: list[dict[str, Any]] = []
    csv_rows: list[dict[str, Any]] = []
    scores_by_metric: dict[str, list[float]] = {metric: [] for metric in METRIC_COLUMNS}
    missing_counts: dict[str, int] = {metric: 0 for metric in METRIC_COLUMNS}

    for record, raw_scores in zip(dataset_records, metric_rows):
        normalized_scores: dict[str, float | None] = {}
        for metric_key in METRIC_COLUMNS:
            raw_key = aliases.get(metric_key, metric_key)
            val = raw_scores.get(raw_key)
            if val is None and metric_key in raw_scores:
                val = raw_scores.get(metric_key)
            clean_val = _sanitize_score(val)
            normalized_scores[metric_key] = clean_val
            if clean_val is None:
                missing_counts[metric_key] += 1
            else:
                scores_by_metric[metric_key].append(clean_val)

        result_entry = {
            "question_id": record["id"],
            "user_input": record["user_input"],
            "response": record["response"],
            "reference": record["reference"],
            "retrieved_contexts": list(record["retrieved_contexts"]),
            "metrics": normalized_scores,
        }
        combined_results.append(result_entry)

        csv_rows.append(
            {
                "Question ID": record["id"],
                "Question": record["user_input"],
                "Generated answer": record["response"],
                "Reference answer": record["reference"],
                "Retrieved contexts": json.dumps(
                    record["retrieved_contexts"], ensure_ascii=False
                ),
                "Faithfulness": normalized_scores["faithfulness"],
                "Answer relevancy": normalized_scores["answer_relevancy"],
                "Context precision": normalized_scores["context_precision"],
                "Context recall": normalized_scores["context_recall"],
                "Factual correctness": normalized_scores["factual_correctness"],
            }
        )

    csv_path = reports_dir / "evaluation_results.csv"
    df = pd.DataFrame(csv_rows)
    df.to_csv(csv_path, index=False, encoding="utf-8-sig")

    failure_dicts = [
        {
            "question_id": f.id,
            "user_input": f.user_input,
            "reference": f.reference,
            "error_type": f.error_type,
            "error": f.error,
        }
        for f in failures
    ]

    json_path = reports_dir / "evaluation_results.json"
    json_payload = {
        "evaluation_timestamp": datetime.now(timezone.utc).isoformat(),
        "total_questions": total_questions,
        "successfully_evaluated_questions": len(combined_results),
        "failed_questions_count": len(failure_dicts),
        "results": combined_results,
        "failed_questions": failure_dicts,
    }
    json_path.write_text(
        json.dumps(json_payload, indent=2, ensure_ascii=False) + "\n",
        encoding="utf-8",
    )

    average_scores: dict[str, float | None] = {}
    valid_counts: dict[str, int] = {}
    for metric_key in METRIC_COLUMNS:
        vals = scores_by_metric[metric_key]
        valid_counts[metric_key] = len(vals)
        average_scores[metric_key] = (
            round(sum(vals) / len(vals), 6) if vals else None
        )

    summary_path = reports_dir / "evaluation_summary.json"
    summary_payload = {
        "evaluation_timestamp": json_payload["evaluation_timestamp"],
        "total_questions": total_questions,
        "successfully_evaluated_questions": len(combined_results),
        "failed_questions": len(failure_dicts),
        "failed_question_ids": [f.id for f in failures],
        "average_scores": average_scores,
        "valid_score_counts": valid_counts,
        "missing_score_counts": missing_counts,
        "llm_model": llm_model,
        "embedding_model": embedding_model,
        "ragas_version": ragas_version,
        "note": (
            "Initial questions.json reference answers are placeholders and must be "
            "verified against indexed PayLite policy documents before treating scores "
            "as final ground-truth benchmarks."
        ),
    }
    summary_path.write_text(
        json.dumps(summary_payload, indent=2, ensure_ascii=False) + "\n",
        encoding="utf-8",
    )

    return GeneratedReportPaths(
        csv_path=csv_path,
        json_path=json_path,
        summary_path=summary_path,
    )
