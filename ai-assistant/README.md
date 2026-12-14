# PayLite AI Assistant

## Project Purpose

PayLite AI Assistant is the conversational AI service for the PayLite multi-module payment platform. It provides
merchants and internal operators with natural-language assistance for querying payment statuses, inspecting ledger
balances, explaining payment declines, initiating refunds, and answering policy questions using Retrieval-Augmented
Generation (RAG) and tool calling over PayLite domain services.

## Module Responsibilities

- `app/api/` — HTTP API endpoints (`rag.py` for RAG policy queries; `chat.py` reserved for future chat endpoints).
- `app/auth/` — Development-only `AuthContextProvider` (`auth_context.py`); `jwt_handler.py` reserved for Module 1 JWT verification.
- `app/rag/` — Document indexing (`document_loader.py`, `preprocessor.py`, `text_splitter.py`, `embeddings.py`, `vector_store.py`, `indexer.py`, `models.py`) and RAG query pipeline (`query_processor.py`, `retriever.py`, `reranker.py`, `context_builder.py`, `citation_handler.py`, `query_service.py`, `schemas/`).
- `app/llm/` — Modular Ollama HTTP client (`llm_client.py`) and RAG prompt templates (`prompt_templates.py`).
- `app/mcp/` — Model Context Protocol (MCP) server and tool definitions (`search_policies`, `get_payment_status`,
  `list_recent_payments`, `get_balance`, `create_refund`).
- `app/clients/` — Backend client interfaces and mock/REST adapters (`payment_client.py`, `ledger_client.py`, `invoice_client.py`, `factory.py`, `base.py`, `exceptions.py`).
- `app/services/` — Business orchestration services (`chat_service`, `refund_service`, `decline_explainer`).
- `app/schemas/` — Pydantic request/response and domain data schemas.
- `app/config/` — Typed application configuration and environment settings.
- `scripts/` — Operational scripts such as document ingestion (`ingest_documents.py`).
- `tests/` — Automated unit, security, auth, RAG, tool, and chat tests.
- `evaluation/` — Evaluation datasets (`questions.json`, `tool_scenarios.json`) and runner (`evaluate.py`).

## Technology Stack

- **Language:** Python 3.11+
- **Web Framework:** FastAPI + Uvicorn
- **Validation & Settings:** Pydantic, `pydantic-settings`, `python-dotenv`
- **Document Parsing & Chunking:** PyMuPDF (`fitz`), custom recursive character text splitter
- **Embeddings:** Sentence Transformers (`BAAI/bge-base-en-v1.5`)
- **Reranking:** Sentence Transformers Cross-Encoder (`cross-encoder/ms-marco-MiniLM-L-6-v2`)
- **Vector Search & Storage:** FAISS (`IndexFlatIP` dense cosine similarity index) + ChromaDB (persistent document, metadata, and embedding store)
- **LLM & Runtime:** Ollama (`qwen3:4b`) via HTTP API (`httpx`)
- **MCP Server:** Official MCP Python SDK (`mcp==2.3.0`, `MCPServer`) supporting Streamable HTTP (`/mcp`) and `stdio` transports
- **HTTP Client:** HTTPX
- **Authentication:** PyJWT (`PyJWT[crypto]`) (reserved for upcoming JWT integration)
- **Testing:** `pytest`, `pytest-asyncio`
- *(Agent orchestration, chat API, and Module 1 JWT verification will be added in subsequent feature branches.)*

## Directory Structure Overview

```text
ai-assistant/
├── app/
│   ├── __init__.py
│   ├── main.py
│   ├── api/
│   │   ├── __init__.py
│   │   ├── chat.py
│   │   └── rag.py
│   ├── auth/
│   │   ├── __init__.py
│   │   ├── auth_context.py
│   │   └── jwt_handler.py
│   ├── clients/
│   │   ├── test_client_integration.py
│   │   ├── test_invoice_client.py
│   │   ├── test_ledger_client.py
│   │   └── test_payment_client.py
│   ├── mcp/
│   │   ├── conftest.py
│   │   ├── test_create_refund.py
│   │   ├── test_get_balance.py
│   │   ├── test_get_payment_status.py
│   │   ├── test_list_recent_payments.py
│   │   ├── test_mcp_server.py
│   │   └── test_search_policies.py
│   ├── mcp_helpers.py
│   ├── rag/
│   │   ├── __init__.py
│   │   ├── citation_handler.py
│   │   ├── context_builder.py
│   │   ├── document_loader.py
│   │   ├── embeddings.py
│   │   ├── indexer.py
│   │   ├── models.py
│   │   ├── preprocessor.py
│   │   ├── query_processor.py
│   │   ├── query_service.py
│   │   ├── reranker.py
│   │   ├── retriever.py
│   │   ├── text_splitter.py
│   │   ├── vector_store.py
│   │   └── schemas/
│   │       ├── __init__.py
│   │       ├── query.py
│   │       └── retrieval.py
│   ├── llm/
│   │   ├── __init__.py
│   │   ├── llm_client.py
│   │   ├── prompt_templates.py
│   │   └── agent.py
│   ├── mcp/
│   │   ├── __init__.py
│   │   ├── confirmation.py
│   │   ├── dependencies.py
│   │   ├── errors.py
│   │   ├── schemas.py
│   │   ├── server.py
│   │   └── tools/
│   │       ├── __init__.py
│   │       ├── search_policies.py
│   │       ├── get_payment_status.py
│   │       ├── list_recent_payments.py
│   │       ├── get_balance.py
│   │       └── create_refund.py
│   ├── clients/
│   │   ├── __init__.py
│   │   ├── base.py
│   │   ├── exceptions.py
│   │   ├── factory.py
│   │   ├── payment_client.py
│   │   ├── ledger_client.py
│   │   └── invoice_client.py
│   ├── services/
│   │   ├── __init__.py
│   │   ├── chat_service.py
│   │   ├── refund_service.py
│   │   └── decline_explainer.py
│   ├── schemas/
│   │   ├── __init__.py
│   │   ├── chat.py
│   │   ├── payment.py
│   │   └── refund.py
│   └── config/
│       ├── __init__.py
│       └── settings.py
├── scripts/
│   └── ingest_documents.py
├── tests/
│   ├── clients/
│   │   ├── test_client_integration.py
│   │   ├── test_invoice_client.py
│   │   ├── test_ledger_client.py
│   │   └── test_payment_client.py
│   ├── mcp/
│   │   ├── conftest.py
│   │   ├── test_create_refund.py
│   │   ├── test_get_balance.py
│   │   ├── test_get_payment_status.py
│   │   ├── test_list_recent_payments.py
│   │   ├── test_mcp_server.py
│   │   └── test_search_policies.py
│   ├── mcp_helpers.py
│   ├── rag/
│   │   ├── test_context_and_citations.py
│   │   ├── test_llm_client.py
│   │   ├── test_query_processor.py
│   │   ├── test_query_service.py
│   │   ├── test_rag_api.py
│   │   ├── test_rag_query_integration.py
│   │   ├── test_reranker.py
│   │   └── test_retriever.py
│   ├── test_rag.py
│   ├── test_tools.py
│   ├── test_auth.py
│   ├── test_security.py
│   └── test_chat.py
├── evaluation/
│   ├── questions.json
│   ├── tool_scenarios.json
│   └── evaluate.py
├── .env
├── .env.example
├── .gitignore
├── requirements.txt
└── README.md
```

## Setup Instructions (Windows)

Open PowerShell inside the `paylite/ai-assistant` directory:

```powershell
cd paylite\ai-assistant
```

### 1. Create a Virtual Environment

```powershell
python -m venv .venv
.\.venv\Scripts\Activate.ps1
```

If PowerShell blocks script execution for activation, you can allow it for the current session:

```powershell
Set-ExecutionPolicy -ExecutionPolicy RemoteSigned -Scope Process
.\.venv\Scripts\Activate.ps1
```

### 2. Install Dependencies

```powershell
python -m pip install --upgrade pip
pip install -r requirements.txt
```

### 3. Configure `.env`

Copy `.env.example` to `.env` (if `.env` does not already exist locally) and populate the development settings:

```powershell
Copy-Item .env.example .env
```

Key environment variables:

- `APP_NAME`, `APP_ENV`, `DEBUG`, `HOST`, `PORT` — FastAPI server settings.
- `LLM_PROVIDER`, `LLM_API_KEY`, `LLM_MODEL` — LLM provider metadata.
- `OLLAMA_BASE_URL`, `OLLAMA_MODEL`, `OLLAMA_TIMEOUT` — Local Ollama endpoint (`http://localhost:11434`), model (`qwen3:4b`), and timeout.
- `EMBEDDING_MODEL`, `EMBEDDING_BATCH_SIZE`, `QUERY_INSTRUCTION` — Sentence Transformers embedding model (`BAAI/bge-base-en-v1.5`), batch size, and BGE query prefix.
- `CHUNK_SIZE`, `CHUNK_OVERLAP` — Recursive character chunking parameters (defaults: `800` and `150`).
- `CHROMA_PERSIST_DIR`, `CHROMA_COLLECTION` — Persistent ChromaDB directory and collection name.
- `FAISS_INDEX_DIR`, `POLICY_DOCUMENT_DIR` — Persisted FAISS index directory and source policy documents directory.
- `TOP_K`, `RERANK_TOP_K`, `MIN_SIMILARITY_SCORE`, `MIN_RERANK_SCORE` — FAISS dense retrieval Top-K (`10`), Cross-Encoder Top-K (`5`), and optional score thresholds.
- `RERANKER_MODEL`, `RERANKER_LOCAL_FILES_ONLY` — Cross-Encoder model (`cross-encoder/ms-marco-MiniLM-L-6-v2`) and local-cache loading flag.
- `MAX_CONTEXT_CHUNKS`, `MAX_CONTEXT_CHARACTERS` — Context window chunk and character limits.
- `JWT_PUBLIC_KEY_PATH`, `JWT_ALGORITHM` — JWT verification configuration.
- `PAYMENT_BACKEND`, `LEDGER_BACKEND`, `INVOICE_BACKEND` — Adapter mode (`mock` or `rest`, defaulting to `mock`).
- `MOCK_DATA_DIR`, `USE_MOCK_BACKEND`, `MOCK_BACKEND_PATH` — Root mock data directory (`../tools`, resolved relative to `ai-assistant/`).
- `PAYMENTS_API_URL`, `LEDGER_API_URL`, `INVOICES_API_URL` — PayLite backend module URLs for future REST mode.
- `CHAT_HISTORY_PATH` — Local chat history database path.

> **Note:** Never commit `.env` or real secrets/API keys/JWT keys to version control. `.env` is excluded via
> `.gitignore`.

## Mock Backend & Client Adapters

Because Modules 2 (Payments), 3 (Wallet and Ledger), and 4 (Invoices) are developed independently, the AI Assistant uses the **Adapter pattern** (`app/clients/`) backed by JSON datasets in the root `paylite/tools/` directory (`MOCK_DATA_DIR=../tools`) so it can operate and be tested without running Java services.

### Client Responsibilities

- **`PaymentClient` (`app/clients/payment_client.py`):** Simulates Module 2 (`tools/mock_payments.json`) with `get_payment_status`, `list_recent_payments`, and thread-safe, idempotent `create_refund` (supporting partial/full refunds without exceeding the captured amount).
- **`LedgerClient` (`app/clients/ledger_client.py`):** Read-only simulation of Module 3 (`tools/mock_ledger.json`) with `get_balance` (INR/USD) and `list_recent_transactions` (`CAPTURE`, `REFUND`, `PAYOUT`). Never modifies balances or writes ledger entries.
- **`InvoiceClient` (`app/clients/invoice_client.py`):** Read-only simulation of Module 4 (`tools/mock_invoices.json`) with `get_invoice` and `list_invoices` (status filtering and pagination).

### Merchant Isolation & Identifiers

- Every client method accepts an authenticated `merchant_id` UUID or `MerchantContext` (derived from verified Module 1 JWT claims: `userId`, `merchantId`, `role`, `permissions`).
- Requests for a resource owned by another merchant raise `MerchantAccessDeniedError` (`MERCHANT_ACCESS_DENIED`, HTTP `403`); missing IDs raise `PAYMENT_NOT_FOUND`, `LEDGER_ACCOUNT_NOT_FOUND`, or `INVOICE_NOT_FOUND` (`404`).
- Monetary calculations use `Decimal` (`ROUND_HALF_UP` to 2 decimal places), never `float`. All mock records use lowercase UUIDs and UTC ISO-8601 timestamps.

### Adding Mock Records

See [`../tools/README.md`](../tools/README.md) for the exact JSON schemas and consistent test merchant UUIDs:
- **Payments:** Add entries to `payments` (and optional `refunds`) in `paylite/tools/mock_payments.json` with decimal string amounts.
- **Ledger:** Add entries to `accounts` and `transactions` in `paylite/tools/mock_ledger.json`, matching `reference_id` to `payment_id` for `CAPTURE`/`REFUND` records.
- **Invoices:** Add entries to `invoices` in `paylite/tools/mock_invoices.json`, linking `payment_id` for `PAID` invoices.

### Switching from Mock to Real Java REST APIs

Client selection is centralized in `app/clients/factory.py` (`get_payment_client`, `get_ledger_client`, `get_invoice_client`). Once the Java modules are running and `RestPaymentClient` / `RestLedgerClient` / `RestInvoiceClient` are wired in the integration phase, switch modes via `.env` without changing callers:

```env
PAYMENT_BACKEND=rest
LEDGER_BACKEND=rest
INVOICE_BACKEND=rest
```

### Running Client Tests

```powershell
pytest tests/clients -v
```

## RAG Document Indexing Workflow

The RAG pipeline is split into an **Indexing Phase** (implemented here) and a separate **Query Phase** (upcoming):

```text
Input Documents (PDF, MD, TXT)
      │
      ▼
DocumentLoader (PyMuPDF page-by-page for PDFs, UTF-8 for MD/TXT)
      │
      ▼
TextPreprocessor (Unicode NFC, whitespace/blank-line normalization)
      │
      ▼
RecursiveTextSplitter (chunk_size=800, chunk_overlap=150 + deterministic metadata)
      │
      ▼
EmbeddingGenerator (BAAI/bge-base-en-v1.5, batched, L2-normalized)
      │
      ├─────────────────────────┐
      ▼                         ▼
ChromaVectorStore          FaissIndexStore
(Persistent storage of     (IndexFlatIP cosine index +
 text, metadata, vectors)   id_mapping.json on disk)
```

- **ChromaDB** is the persistent source of truth for chunk IDs, chunk text, scalar metadata, and embeddings.
- **FAISS** (`IndexFlatIP`) is the persisted semantic vector search index paired with `id_mapping.json`, and can be rebuilt from ChromaDB at any time.
- **Repeatable indexing:** Each document's SHA-256 `file_hash` is tracked in metadata. Unchanged documents are skipped on re-runs, modified documents replace their old chunks, and `IndexingService` keeps ChromaDB and FAISS synchronized.

### Running Document Ingestion

From `paylite/ai-assistant` with the virtual environment activated:

```powershell
# Index all policy documents from POLICY_DOCUMENT_DIR (default: data/policies)
python -m scripts.ingest_documents

# Index a specific file or custom directory
python -m scripts.ingest_documents --path data/policies/PayLite_Refund_Policy.md

# Force re-embedding of unchanged documents
python -m scripts.ingest_documents --force

# Remove stale chunks for deleted source documents and resync FAISS
python -m scripts.ingest_documents --remove-missing

# Rebuild FAISS index directly from ChromaDB
python -m scripts.ingest_documents --rebuild-faiss

# Delete a specific document from the index
python -m scripts.ingest_documents --delete-document PayLite_Refund_Policy.md
```

### Running Tests

```powershell
# Run all unit & API tests (mocked models and Ollama)
pytest tests -v

# Run including live local model + Ollama integration tests
$env:RUN_RAG_INTEGRATION_TESTS = "1"
pytest tests -v
```

## RAG Query Pipeline Workflow

```text
Merchant Question
      │
      ▼
QueryProcessor (validation, whitespace normalization, BGE query instruction + embedding)
      │
      ▼
FaissDenseRetriever (FAISS IndexFlatIP Top-K -> ChromaDB chunk & metadata lookup)
      │
      ▼
CrossEncoderReranker (cross-encoder/ms-marco-MiniLM-L-6-v2 batch scoring & sorting)
      │
      ▼
ContextBuilder (deduplication, [Source N] formatting, size limits, source_map)
      │
      ▼
OllamaClient (qwen3:4b structured JSON answer + cited source IDs)
      │
      ▼
CitationHandler (strict validation against source_map, deduplication)
```

- **Ollama Setup:** Ensure Ollama is running (`http://localhost:11434`) with `qwen3:4b` installed (`ollama list`, `ollama serve`).
- **Modular LLM Reuse:** `app/llm/llm_client.py` (`OllamaClient`) is decoupled from RAG retrieval and prompt formatting so future MCP integration can reuse the same client and configuration.

## MCP Server & Tools

The MCP server (`app/mcp/server.py`) uses `MCPServer` from `mcp==2.3.0` and exposes exactly five tools backed by the existing RAG `QueryService` and backend client factories (`PaymentClient`, `LedgerClient`):

| Tool | Delegated Component | Description |
|---|---|---|
| `search_policies` | `QueryService.query` | Grounded PayLite policy Q&A with validated citations |
| `get_payment_status` | `PaymentClient.get_payment_status` | Merchant-scoped single payment lookup (masked card details) |
| `list_recent_payments` | `PaymentClient.list_recent_payments` | Paginated (`limit`, `offset`) & status-filtered merchant payments |
| `get_balance` | `LedgerClient.get_balance` | Authoritative merchant wallet balance (`INR`/`USD`) from ledger |
| `create_refund` | `PaymentClient.create_refund` + `RefundConfirmationService` | Two-step confirmed full or partial refund execution |

- **Temporary Authentication (`app/auth/auth_context.py`):** `DevAuthContextProvider` supplies a fixed development test merchant (`11111111-1111-4111-8111-111111111111`) matching `tools/mock_*.json` and refuses to run when `APP_ENV=production`. Tool schemas never accept `merchant_id` so JWT verification can replace `AuthContextProvider` later without changing tool signatures.
- **Two-Step Refund Confirmation (`app/mcp/confirmation.py`):** Calling `create_refund` without `confirmation_token` validates eligibility and returns `CONFIRMATION_REQUIRED` with a short-lived, single-use token bound to `(merchant_id, payment_id, amount, idempotency_key)`. Re-invoking `create_refund` with `confirmation_token` executes the refund and marks the token consumed. *(The local `InMemoryRefundConfirmationService` is single-process only; replace with a shared store for multi-worker deployments.)*

### Running the MCP Server Standalone

From `paylite/ai-assistant` with `venv` activated:

```powershell
# Stdio transport (for MCP CLI clients / desktop hosts)
python -m app.mcp.server --transport stdio

# Streamable HTTP transport standalone
python -m app.mcp.server --transport streamable-http
```

### Running MCP Tests

```powershell
pytest tests/mcp -v
```

## Running the Application

Start the FastAPI server (exposes `/health`, `POST /api/v1/rag/query`, and mounted Streamable HTTP MCP at `/mcp`) from `paylite/ai-assistant` with the virtual environment activated:

```powershell
uvicorn app.main:app --host 127.0.0.1 --port 8000
```

Query the RAG endpoint:

```powershell
Invoke-RestMethod -Uri "http://127.0.0.1:8000/api/v1/rag/query" -Method Post -ContentType "application/json" -Body '{"question": "What is PayLite''s standard transaction processing fee?"}'
```

## Git Branch Naming Convention

Follow feature branch naming for incremental delivery:

- `feature/<short-kebab-case-description>` (for example, `feature/ai-assistant-setup`, `feature/rag-pipeline`,
  `feature/mcp-tools`)
- `fix/<short-kebab-case-description>` for bug fixes
- Branch from `develop` and target `develop` for feature pull requests.
