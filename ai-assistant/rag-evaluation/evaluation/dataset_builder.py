"""Dataset loader, validator, and automatic Ragas dataset builder."""

from __future__ import annotations

from dataclasses import dataclass, field
import json
import logging
from pathlib import Path
from typing import Any

from evaluation.api_client import PayLiteRAGClient, RAGApiError

logger = logging.getLogger(__name__)


class DatasetValidationError(ValueError):
    """Raised when input questions or generated evaluation dataset fail validation."""


@dataclass(frozen=True)
class QuestionItem:
    """Validated input question and placeholder/reference ground truth."""

    id: str
    user_input: str
    reference: str


@dataclass(frozen=True)
class FailedQuestionRecord:
    """Details of a question that failed API querying or validation."""

    id: str
    user_input: str
    reference: str
    error_type: str
    error: str


@dataclass(frozen=True)
class BuiltEvaluationDataset:
    """Result of querying PayLite RAG across all validated input questions."""

    records: list[dict[str, Any]]
    failures: list[FailedQuestionRecord] = field(default_factory=list)
    total_questions: int = 0


def load_and_validate_questions(questions_path: Path) -> list[QuestionItem]:
    """Load and validate `datasets/questions.json`."""
    if not questions_path.exists():
        raise DatasetValidationError(f"Questions file does not exist: '{questions_path}'.")

    try:
        raw_text = questions_path.read_text(encoding="utf-8")
        data = json.loads(raw_text)
    except (OSError, UnicodeDecodeError, json.JSONDecodeError) as exc:
        raise DatasetValidationError(
            f"Failed to read valid UTF-8 JSON from '{questions_path}': {exc}"
        ) from exc

    if not isinstance(data, list) or not data:
        raise DatasetValidationError(
            f"Questions file '{questions_path}' must contain a non-empty JSON array."
        )

    items: list[QuestionItem] = []
    seen_ids: set[str] = set()

    for idx, entry in enumerate(data):
        if not isinstance(entry, dict):
            raise DatasetValidationError(
                f"Question entry at index {idx} must be a JSON object."
            )

        raw_id = entry.get("id")
        if not isinstance(raw_id, str) or not raw_id.strip():
            raise DatasetValidationError(
                f"Question entry at index {idx} is missing a non-empty string 'id'."
            )
        qid = raw_id.strip()
        if qid in seen_ids:
            raise DatasetValidationError(f"Duplicate question ID '{qid}' in '{questions_path}'.")
        seen_ids.add(qid)

        raw_question = entry.get("user_input")
        if not isinstance(raw_question, str) or not raw_question.strip():
            raise DatasetValidationError(
                f"Question '{qid}' is missing a non-empty string 'user_input'."
            )

        raw_reference = entry.get("reference")
        if not isinstance(raw_reference, str) or not raw_reference.strip():
            raise DatasetValidationError(
                f"Question '{qid}' is missing a non-empty string 'reference'."
            )

        items.append(
            QuestionItem(
                id=qid,
                user_input=raw_question.strip(),
                reference=raw_reference.strip(),
            )
        )

    logger.info("Loaded and validated %d questions from '%s'.", len(items), questions_path)
    return items


def validate_generated_records(records: list[dict[str, Any]]) -> None:
    """Validate that generated records satisfy Ragas single-turn evaluation requirements."""
    if not records:
        raise DatasetValidationError(
            "No valid evaluation samples remain after querying the RAG endpoint."
        )

    required_fields = ("id", "user_input", "retrieved_contexts", "response", "reference")
    for idx, record in enumerate(records):
        if not isinstance(record, dict):
            raise DatasetValidationError(
                f"Generated record at index {idx} must be a JSON object."
            )
        for field_name in required_fields:
            if field_name not in record:
                raise DatasetValidationError(
                    f"Generated record at index {idx} is missing required field '{field_name}'."
                )

        qid = record["id"]
        for str_field in ("id", "user_input", "response", "reference"):
            val = record[str_field]
            if not isinstance(val, str) or not val.strip():
                raise DatasetValidationError(
                    f"Generated record '{qid}' has empty or non-string '{str_field}'."
                )

        contexts = record["retrieved_contexts"]
        if not isinstance(contexts, list):
            raise DatasetValidationError(
                f"Generated record '{qid}' field 'retrieved_contexts' must be a list."
            )
        for c_idx, ctx in enumerate(contexts):
            if not isinstance(ctx, str) or not ctx.strip():
                raise DatasetValidationError(
                    f"Generated record '{qid}' retrieved_contexts[{c_idx}] must be a non-empty string."
                )


def build_ragas_dataset(
    questions: list[QuestionItem],
    client: PayLiteRAGClient,
    output_path: Path,
) -> BuiltEvaluationDataset:
    """Query the RAG endpoint for each question, build records, validate, and write JSON."""
    records: list[dict[str, Any]] = []
    failures: list[FailedQuestionRecord] = []

    for item in questions:
        try:
            api_result = client.query(item.user_input, question_id=item.id)
        except (RAGApiError, ValueError) as exc:
            logger.error("Failed collecting RAG output for %s: %s", item.id, exc)
            failures.append(
                FailedQuestionRecord(
                    id=item.id,
                    user_input=item.user_input,
                    reference=item.reference,
                    error_type=type(exc).__name__,
                    error=str(exc),
                )
            )
            continue

        records.append(
            {
                "id": item.id,
                "user_input": item.user_input,
                "retrieved_contexts": list(api_result.retrieved_contexts),
                "response": api_result.answer,
                "reference": item.reference,
            }
        )

    validate_generated_records(records)

    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_text(
        json.dumps(records, indent=2, ensure_ascii=False) + "\n",
        encoding="utf-8",
    )
    logger.info(
        "Saved %d validated evaluation records to '%s' (%d failed).",
        len(records),
        output_path,
        len(failures),
    )
    return BuiltEvaluationDataset(
        records=records,
        failures=failures,
        total_questions=len(questions),
    )


def to_ragas_samples(records: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """Extract only Ragas `SingleTurnSample` fields from generated records."""
    validate_generated_records(records)
    return [
        {
            "user_input": record["user_input"],
            "retrieved_contexts": list(record["retrieved_contexts"]),
            "response": record["response"],
            "reference": record["reference"],
        }
        for record in records
    ]
