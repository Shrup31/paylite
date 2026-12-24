# PayLite AI Assistant — Local Ragas Evaluation Framework

Standalone, external evaluation framework for benchmarking PayLite AI Assistant's production RAG endpoint (`POST /api/v1/rag/query`) using **Ragas 0.4.4**, a local **Ollama** LLM judge (`qwen3:4b`), and local **BGE** 768-dimensional embeddings (`BAAI/bge-base-en-v1.5`).

> **Zero Production Impact:** All evaluation code, dependencies, virtual environment (`.venv`), datasets, and generated reports live exclusively inside `rag-evaluation/`. Existing PayLite RAG implementation, prompts, chunking, retrieval, vector store, and security settings remain completely untouched.

---

## 1. Architecture & Directory Structure

```text
ai-assistant/
├── app/                         # Existing PayLite FastAPI & RAG production code (unchanged)
└── rag-evaluation/
    ├── .venv/                   # Isolated Python virtual environment for Ragas
    ├── config/
    │   ├── __init__.py
    │   └── settings.py          # Loads & validates .env configuration
    ├── datasets/
    │   ├── questions.json       # Manual input: questions + reference answers
    │   └── generated_dataset.json  # Auto-generated from live POST /api/v1/rag/query
    ├── evaluation/
    │   ├── __init__.py
    │   ├── api_client.py        # Strict HTTP client for POST /api/v1/rag/query
    │   ├── dataset_builder.py   # Validates questions, collects API outputs, builds Ragas dataset
    │   ├── ragas_evaluator.py   # Ragas 0.4.4 metrics with local Ollama + local BGE embeddings
    │   └── report_generator.py  # Writes CSV, JSON, and summary reports
    ├── reports/
    │   ├── evaluation_results.csv
    │   ├── evaluation_results.json
    │   └── evaluation_summary.json
    ├── scripts/
    │   └── validate_endpoint.py # Independent FastAPI endpoint & schema verifier
    ├── run_evaluation.py        # Main end-to-end evaluation CLI
    ├── requirements.txt         # Pinned standalone evaluation dependencies
    ├── .env.example             # Environment configuration template
    ├── .gitignore
    └── README.md
```

---

## 2. Verified PayLite RAG API Contract

Inspected directly from `app/api/rag.py` and `app/rag/schemas/query.py`:

- **Endpoint:** `POST /api/v1/rag/query` (default base URL `http://127.0.0.1:8000` matching `ai-assistant/.env`)
- **Authentication:** No JWT is required on `POST /api/v1/rag/query` (unlike `/api/v1/rag/search` and `/api/v1/chat`, `query_policies` has no `get_current_auth_context` dependency).
- **Request Payload (`RAGQueryRequest`):**
  ```json
  {
    "question": "What is PayLite's refund policy?"
  }
  ```
- **Response Payload (`RAGQueryResponse`):**
  - `question` (`str`): Normalized question
  - `answer` (`str`): Generated RAG answer
  - `results` (`list[RetrievedEvidence]`): Retrieved and reranked chunks; each item includes `text` (full chunk text), `source`, `chunk_id`, `citation`, `source_reference`, `page_number`, `retrieval_score`, and `rerank_score`
  - `citations` (`list[Citation]`): Validated source citations
  - `retrieval` (`RetrievalSummary`): `retrieved_chunks` and `reranked_chunks` counts
  - `status` (`"SUCCESS" | "INSUFFICIENT_CONTEXT" | "ERROR"`)
  - `timings_ms` (`dict[str, float]`)

`evaluation/api_client.py` extracts `answer` and the exact untruncated `text` from every item in `results`, validates response types strictly, and retries only transient network errors and HTTP `5xx` responses (never HTTP `4xx`).

---

## 3. Evaluation Workflow

Running `python .\run_evaluation.py` executes 7 sequential stages:

1. **Check Ollama:** Verifies `http://localhost:11434/api/tags` is reachable and `qwen3:4b` is installed.
2. **Check FastAPI Endpoint:** Verifies `GET /health` returns HTTP `200` with `{"status": "ok"}`.
3. **Load & Validate Questions:** Reads `datasets/questions.json` and validates unique `id`, `user_input`, and `reference` fields.
4. **Collect RAG Answers & Contexts:** Calls `POST /api/v1/rag/query` for each question individually and records any failed questions separately.
5. **Generate Evaluation Dataset:** Saves validated Ragas records to `datasets/generated_dataset.json` (UTF-8). Stops with a non-zero exit code if zero valid samples remain.
6. **Run Local Ragas Evaluation:** Evaluates every sample with all 5 metrics using local Ollama (`qwen3:4b`) and local `BAAI/bge-base-en-v1.5` (768-dim) embeddings.
7. **Generate Reports:** Saves CSV, JSON, and summary JSON reports into `reports/` and prints a summary table.

---

## 4. Dataset Format & Maintenance

### Input File: `datasets/questions.json`

This is the **only** dataset file you maintain manually:

```json
[
  {
    "id": "Q001",
    "user_input": "What is PayLite's refund policy?",
    "reference": "Reference answer grounded in PayLite policy documents."
  }
]
```

- **Adding New Questions:** Append a new JSON object with a unique `"id"`, non-empty `"user_input"`, and non-empty `"reference"`. No code changes are required.
- **Updating Reference Answers:** Edit the `"reference"` field directly.
- **Ground-Truth Notice:** Reference answers must always be verified against the actual indexed PayLite documents (`data/policies/`) before treating evaluation scores (especially Context Precision, Context Recall, and Factual Correctness) as authoritative benchmarks.

### Auto-Generated File: `datasets/generated_dataset.json`

Automatically overwritten before evaluation with the live API's `response` and `retrieved_contexts`:

```json
[
  {
    "id": "Q001",
    "user_input": "What is PayLite's refund policy?",
    "retrieved_contexts": [
      "Full chunk 1 text...",
      "Full chunk 2 text..."
    ],
    "response": "Actual answer returned by PayLite RAG",
    "reference": "Reference answer from questions.json"
  }
]
```

---

## 5. Local Model & Ragas Compatibility

- **LLM Judge:** Ollama `qwen3:4b` via OpenAI-compatible endpoint `http://localhost:11434/v1`.
  - **Ragas 0.4.4 Compatibility Decision:** `ragas==0.4.4` uses `ragas.metrics.collections` (`BaseMetric` subclasses) paired with `llm_factory(..., provider="openai", client=AsyncOpenAI(...), mode=instructor.Mode.JSON_SCHEMA, max_tokens=4096, reasoning_effort="none")`.
  - `Mode.JSON_SCHEMA` uses Ollama's grammar-constrained structured output so small local models do not echo the JSON schema definition.
  - `reasoning_effort="none"` and `max_tokens=4096` prevent `qwen3:4b` thinking tokens from exhausting Ragas's default 1024-token output limit.
- **Embeddings:** `BAAI/bge-base-en-v1.5` (768 dimensions), matching PayLite's `EMBEDDING_MODEL` in `app/config/settings.py`.
  - Loaded locally via `ragas.embeddings.HuggingFaceEmbeddings(..., use_api=False, normalize_embeddings=True, local_files_only=True)` so no external embedding API calls are made.
  - If the model is not yet in your local HuggingFace cache, set `EMBEDDING_LOCAL_FILES_ONLY=false` in `.env` for the first run to cache it locally, or run PayLite's indexing/warmup once first.

---

## 6. Windows PowerShell Setup & Run Instructions

Open **PowerShell** inside `paylite\ai-assistant\rag-evaluation`:

### 1. Create the Virtual Environment

```powershell
cd C:\Users\patel\OneDrive\Desktop\PayLite\paylite\ai-assistant\rag-evaluation
python -m venv .venv
```

### 2. Activate the Virtual Environment

```powershell
.\.venv\Scripts\Activate.ps1
```

*(If PowerShell execution policy blocks activation, run `.\.venv\Scripts\python.exe` directly or `Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass`.)*

### 3. Install Dependencies

```powershell
python -m pip install --upgrade pip
pip install -r requirements.txt
```

### 4. Configure Environment Variables

```powershell
Copy-Item .env.example .env
```

Review `.env` if your FastAPI port, Ollama URL, or model differs from the defaults (`http://127.0.0.1:8000`, `http://localhost:11434/v1`, `qwen3:4b`, `BAAI/bge-base-en-v1.5`).

### 5. Start Ollama and Verify `qwen3:4b`

In a terminal:

```powershell
ollama list
```

If `qwen3:4b` is not listed, pull it once:

```powershell
ollama pull qwen3:4b
```

If Ollama is not already running as a background service:

```powershell
ollama serve
```

### 6. Start the Existing PayLite FastAPI Application

In a separate PowerShell window (using the main `ai-assistant` environment, **not** `rag-evaluation\.venv`):

```powershell
cd C:\Users\patel\OneDrive\Desktop\PayLite\paylite\ai-assistant
.\venv\Scripts\uvicorn.exe app.main:app --host 127.0.0.1 --port 8000
```

Wait until `/health` responds with `{"status": "ok"}`.

### 7. Validate the Endpoint (Independent of Ragas)

In your `rag-evaluation` PowerShell window:

```powershell
python .\scripts\validate_endpoint.py
```

### 8. Run the Full Ragas Evaluation

```powershell
python .\run_evaluation.py
```

Optional flags:

- `python .\run_evaluation.py --limit 3` — Evaluate only the first 3 questions (useful for quick smoke tests).
- `python .\run_evaluation.py --verbose` — Enable debug logging.

### 9. Inspect Generated Files

```powershell
Get-Content .\datasets\generated_dataset.json -TotalCount 40
Get-Content .\reports\evaluation_summary.json
Import-Csv .\reports\evaluation_results.csv | Format-Table "Question ID", Faithfulness, "Answer relevancy", "Context precision", "Context recall", "Factual correctness"
```

---

## 7. Interpreting Ragas Metrics & Reports

### Metrics Implemented (`ragas.metrics.collections`)

| Metric | Inputs Used | What It Measures (0.0 – 1.0) |
| --- | --- | --- |
| **Faithfulness** | `user_input`, `response`, `retrieved_contexts` | Fraction of claims in the generated answer supported by the retrieved contexts (hallucination check). |
| **Answer Relevancy** | `user_input`, `response` (+ BGE embeddings) | How directly and completely the generated answer addresses the user's question. |
| **Context Precision** | `user_input`, `reference`, `retrieved_contexts` | Whether relevant retrieved chunks are ranked higher than irrelevant chunks. |
| **Context Recall** | `user_input`, `retrieved_contexts`, `reference` | How well the retrieved contexts cover all facts present in the reference answer. |
| **Factual Correctness** | `response`, `reference` | F1 overlap of factual claims between the generated answer and the reference answer. |

### Generated Report Files (`reports/`)

- `reports/evaluation_results.csv` — Spreadsheet-friendly per-question table (`Question ID`, `Question`, `Generated answer`, `Reference answer`, `Retrieved contexts`, and all 5 metric scores).
- `reports/evaluation_results.json` — Structured per-question results, full retrieved context lists, and any failed question details.
- `reports/evaluation_summary.json` — Aggregate run metadata: `total_questions`, `successfully_evaluated_questions`, `failed_questions`, `average_scores`, `valid_score_counts`, `missing_score_counts`, `evaluation_timestamp`, `llm_model`, `embedding_model`, and `ragas_version`.

Missing or failed per-cell metric scores are explicitly recorded as `null` (empty cell in CSV) and excluded from averages rather than silently converted to `0.0`.

---

## 8. Known Limitations of Local LLM-Based Evaluation

1. **4B Judge Model Variance:** `qwen3:4b` is lightweight enough to run locally, which means claim decomposition and NLI scoring (especially on `FactualCorrectness` and `Faithfulness` for long bulleted answers) can be stricter or noisier than larger judge models.
2. **Sequential Evaluation Speed:** Calls to local Ollama run sequentially to prevent timeouts and KV-cache contention on local hardware; evaluating 20 questions across 5 metrics typically takes several minutes.
3. **Reference Dependence:** `Context Precision`, `Context Recall`, and `Factual Correctness` depend directly on the completeness and phrasing of `reference` answers in `datasets/questions.json`.

*(Note: Pre-existing Postman/baseline files `evaluate_rag.py` and `PayLite_RAG_Golden_Questions.json` in `rag-evaluation/` are left intact and independent of this Ragas framework.)*
