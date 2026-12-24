"""Local Ragas evaluation engine using Ollama (qwen3:4b)."""

from __future__ import annotations

import asyncio
from dataclasses import dataclass, field
import logging
import math
from typing import Any

import instructor
from openai import AsyncOpenAI
import ragas
# from ragas.embeddings import HuggingFaceEmbeddings
from ragas.llms import llm_factory
from ragas.metrics.collections import (
    # AnswerRelevancy,
    ContextPrecision,
    ContextRecall,
    # FactualCorrectness,
    Faithfulness,
)
import requests

from config.settings import EvaluationSettings

logger = logging.getLogger(__name__)

# Temporarily enabled metrics.
REQUIRED_METRICS: tuple[str, ...] = (
    "faithfulness",
    "context_precision",
    "context_recall",
)


class RagasEvaluationError(RuntimeError):
    """Raised when Ollama or Ragas evaluation fails critically."""


@dataclass(frozen=True)
class RagasEvaluationOutput:
    """Outputs and metadata produced by running Ragas across the generated dataset."""

    metric_rows: list[dict[str, float | None]]
    metric_errors: list[dict[str, str]] = field(default_factory=list)
    ragas_version: str = ragas.__version__
    llm_model: str = ""
    embedding_model: str = ""
    embedding_dimension: int = 0


def _ollama_model_matches(
    configured_model: str,
    installed_models: list[str],
) -> bool:
    """Match configured Ollama model name with or without :latest tag."""

    target = configured_model.strip()

    if not target:
        return False

    for candidate in installed_models:
        name = candidate.strip()

        if name == target:
            return True

        if ":" not in target and name == f"{target}:latest":
            return True

        if target.endswith(":latest") and name == target[:-7]:
            return True

    return False


def check_ollama_ready(settings: EvaluationSettings) -> list[str]:
    """Verify local Ollama is reachable and the configured model is installed."""

    tags_url = f"{settings.ollama_native_base_url}/api/tags"

    try:
        response = requests.get(
            tags_url,
            timeout=min(settings.api_timeout, 10.0),
        )

    except requests.RequestException as exc:
        raise RagasEvaluationError(
            f"Local Ollama service is unreachable at '{tags_url}': {exc}. "
            "Start Ollama locally (e.g. `ollama serve`) and try again."
        ) from exc

    if response.status_code != 200:
        raise RagasEvaluationError(
            f"Ollama health endpoint '{tags_url}' "
            f"returned HTTP {response.status_code}."
        )

    try:
        payload = response.json()

    except ValueError as exc:
        raise RagasEvaluationError(
            f"Ollama endpoint '{tags_url}' returned invalid JSON: {exc}"
        ) from exc

    models = [
        item.get("name", "")
        for item in payload.get("models", [])
        if isinstance(item, dict)
        and isinstance(item.get("name"), str)
    ]

    if not _ollama_model_matches(settings.ollama_model, models):
        raise RagasEvaluationError(
            f"Configured Ollama model '{settings.ollama_model}' "
            "is not installed locally. "
            f"Available models: {models or ['none']}. "
            f"Run: ollama pull {settings.ollama_model}"
        )

    return models


# ------------------------------------------------------------------
# Embeddings are not required for the three temporarily enabled
# metrics. Keeping this code commented allows easy restoration.
# ------------------------------------------------------------------

# def _build_local_embeddings(
#     settings: EvaluationSettings,
# ) -> tuple[HuggingFaceEmbeddings, int]:
#     """Load the local SentenceTransformer embedding model."""
#
#     try:
#         embeddings = HuggingFaceEmbeddings(
#             model=settings.embedding_model,
#             use_api=False,
#             normalize_embeddings=True,
#             local_files_only=settings.embedding_local_files_only,
#         )
#
#         sample_vec = embeddings.embed_text(
#             "PayLite embedding health check"
#         )
#
#         dimension = len(sample_vec)
#
#         if dimension <= 0:
#             raise RagasEvaluationError(
#                 f"Invalid embedding dimension: {dimension}"
#             )
#
#         logger.info(
#             "Loaded local embedding model '%s' (dimension=%d).",
#             settings.embedding_model,
#             dimension,
#         )
#
#         return embeddings, dimension
#
#     except Exception as exc:
#         raise RagasEvaluationError(
#             f"Failed to initialize embedding model: {exc}"
#         ) from exc


def _build_local_ollama_llm(
    settings: EvaluationSettings,
    client: AsyncOpenAI,
) -> Any:
    """Create a Ragas 0.4.x Instructor LLM using local Ollama."""

    return llm_factory(
        settings.ollama_model,
        provider="openai",
        client=client,
        mode=instructor.Mode.JSON_SCHEMA,
        max_tokens=4096,
        reasoning_effort="none",
    )


def _extract_metric_value(result: Any) -> float | None:
    """Extract a finite float score from a Ragas MetricResult."""

    value = getattr(result, "value", result)

    if value is None or isinstance(value, bool):
        return None

    numeric = float(value)

    if math.isnan(numeric) or math.isinf(numeric):
        return None

    return numeric


async def _evaluate_records_async(
    records: list[dict[str, Any]],
    settings: EvaluationSettings,
) -> tuple[
    list[dict[str, float | None]],
    list[dict[str, str]],
]:
    """Run the three enabled Ragas metrics sequentially."""

    client = AsyncOpenAI(
        base_url=settings.ollama_base_url,
        api_key="ollama",
        timeout=settings.ollama_timeout,
    )

    try:
        llm = _build_local_ollama_llm(settings, client)

        metrics_config = [
            ("faithfulness", Faithfulness(llm=llm)),
            ("context_precision", ContextPrecision(llm=llm)),
            ("context_recall", ContextRecall(llm=llm)),
        ]

        configured_names = tuple(
            name for name, _ in metrics_config
        )

        if configured_names != REQUIRED_METRICS:
            raise RagasEvaluationError(
                f"Configured metrics {configured_names} "
                f"do not match required {REQUIRED_METRICS}."
            )

        metric_rows: list[dict[str, float | None]] = []
        metric_errors: list[dict[str, str]] = []

        total = len(records)

        for idx, record in enumerate(records, start=1):

            qid = record["id"]
            user_input = record["user_input"]
            response = record["response"]
            retrieved_contexts = record["retrieved_contexts"]
            reference = record["reference"]

            logger.info(
                "[%d/%d] Scoring question %s with Ragas...",
                idx,
                total,
                qid,
            )

            row_scores: dict[str, float | None] = {}

            for metric_name, metric in metrics_config:

                try:

                    if metric_name == "faithfulness":
                        res = await metric.ascore(
                            user_input=user_input,
                            response=response,
                            retrieved_contexts=retrieved_contexts,
                        )

                    elif metric_name == "context_precision":
                        res = await metric.ascore(
                            user_input=user_input,
                            reference=reference,
                            retrieved_contexts=retrieved_contexts,
                        )

                    elif metric_name == "context_recall":
                        res = await metric.ascore(
                            user_input=user_input,
                            retrieved_contexts=retrieved_contexts,
                            reference=reference,
                        )

                    else:
                        raise RagasEvaluationError(
                            f"Unsupported metric '{metric_name}'."
                        )

                    score = _extract_metric_value(res)

                    row_scores[metric_name] = score

                    logger.info(
                        "  %s.%s = %s",
                        qid,
                        metric_name,
                        score,
                    )

                except Exception as exc:

                    logger.error(
                        "  %s.%s failed (%s): %s",
                        qid,
                        metric_name,
                        type(exc).__name__,
                        exc,
                    )

                    row_scores[metric_name] = None

                    metric_errors.append(
                        {
                            "question_id": qid,
                            "metric": metric_name,
                            "error_type": type(exc).__name__,
                            "error": str(exc),
                        }
                    )

            metric_rows.append(row_scores)

        return metric_rows, metric_errors

    finally:
        await client.close()


def evaluate_dataset(
    records: list[dict[str, Any]],
    settings: EvaluationSettings,
) -> RagasEvaluationOutput:
    """Evaluate validated PayLite RAG records using local Ollama."""

    if not records:
        raise RagasEvaluationError(
            "Cannot run Ragas evaluation on an empty dataset."
        )

    metric_rows, metric_errors = asyncio.run(
        _evaluate_records_async(records, settings)
    )

    has_any_valid_score = any(
        score is not None
        for row in metric_rows
        for score in row.values()
    )

    if not has_any_valid_score:

        first_error = (
            metric_errors[0]["error"]
            if metric_errors
            else "unknown error"
        )

        raise RagasEvaluationError(
            f"All Ragas metric evaluations failed across "
            f"{len(records)} sample(s). "
            f"First error: {first_error}"
        )

    return RagasEvaluationOutput(
        metric_rows=metric_rows,
        metric_errors=metric_errors,
        ragas_version=ragas.__version__,
        llm_model=settings.ollama_model,
        embedding_model="",
        embedding_dimension=0,
    )
