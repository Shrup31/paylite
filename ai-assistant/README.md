# PayLite AI Assistant

## Project Purpose

PayLite AI Assistant is the conversational AI service for the PayLite multi-module payment platform. It provides merchants and internal operators with natural-language assistance for querying payment statuses, inspecting ledger balances, explaining payment declines, initiating refunds, and answering policy questions using Retrieval-Augmented Generation (RAG) and tool calling over PayLite domain services.

## Module Responsibilities

- `app/api/` — HTTP API endpoints (including chat endpoints).
- `app/auth/` — JWT verification and request authentication handling.
- `app/rag/` — Document loading (`document_loader.py`), text preprocessing (`preprocessor.py`), recursive chunking and metadata (`text_splitter.py`), embedding generation (`embeddings.py`), ChromaDB + FAISS persistence (`vector_store.py`), Pydantic RAG models (`models.py`), indexing orchestration (`indexer.py`), and retrieval (`retriever.py`, reserved for Query Phase).
- `app/llm/` — LLM client integration, prompt templates, and agent orchestration.
- `app/mcp/` — Model Context Protocol (MCP) server and tool definitions (`search_policies`, `get_payment_status`, `list_recent_payments`, `get_balance`, `create_refund`).
- `app/clients/` — Asynchronous HTTP clients communicating with PayLite backend modules (`payments`, `ledger`, `invoices`).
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
- **Vector Search & Storage:** FAISS (`IndexFlatIP` similarity index) + ChromaDB (persistent document, metadata, and embedding store)
- **HTTP Client:** HTTPX
- **Authentication:** PyJWT (`PyJWT[crypto]`)
- **Testing:** `pytest`, `pytest-asyncio`
- *(LLM, query retrieval, and MCP tool implementations will be added in their respective feature branches.)*

## Directory Structure Overview

```text
ai-assistant/
├── app/
│   ├── __init__.py
│   ├── main.py
│   ├── api/
│   │   ├── __init__.py
│   │   └── chat.py
│   ├── auth/
│   │   ├── __init__.py
│   │   └── jwt_handler.py
│   ├── rag/
│   │   ├── __init__.py
│   │   ├── document_loader.py
│   │   ├── embeddings.py
│   │   ├── indexer.py
│   │   ├── models.py
│   │   ├── preprocessor.py
│   │   ├── retriever.py
│   │   ├── text_splitter.py
│   │   └── vector_store.py
│   ├── llm/
│   │   ├── __init__.py
│   │   ├── llm_client.py
│   │   ├── prompt_templates.py
│   │   └── agent.py
│   ├── mcp/
│   │   ├── __init__.py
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
- `LLM_PROVIDER`, `LLM_API_KEY`, `LLM_MODEL` — LLM provider configuration.
- `EMBEDDING_MODEL`, `EMBEDDING_BATCH_SIZE` — Sentence Transformers embedding model (`BAAI/bge-base-en-v1.5`) and batch size.
- `CHUNK_SIZE`, `CHUNK_OVERLAP` — Recursive character chunking parameters (defaults: `800` and `150`).
- `CHROMA_PERSIST_DIR`, `CHROMA_COLLECTION` — Persistent ChromaDB directory and collection name.
- `FAISS_INDEX_DIR`, `POLICY_DOCUMENT_DIR` — Persisted FAISS index directory and source policy documents directory.
- `JWT_PUBLIC_KEY_PATH`, `JWT_ALGORITHM` — JWT verification configuration.
- `PAYMENTS_API_URL`, `LEDGER_API_URL`, `INVOICES_API_URL` — PayLite backend module URLs.
- `INTERNAL_API_TOKEN` — Internal service-to-service token.
- `USE_MOCK_BACKEND`, `MOCK_BACKEND_PATH` — Mock backend toggle and path.
- `CHAT_HISTORY_PATH` — Local chat history database path.

> **Note:** Never commit `.env` or real secrets/API keys/JWT keys to version control. `.env` is excluded via `.gitignore`.

## Shared Mock Backend Note

The shared mock backend lives in the repository root `tools/` directory (`paylite/tools/`), referenced by `MOCK_BACKEND_PATH=../tools`. Do not create a duplicate mock backend inside `ai-assistant/`.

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
pytest tests/test_rag.py -v
```

*(To also run the optional real-model integration test with `BAAI/bge-base-en-v1.5`, set `RUN_RAG_INTEGRATION_TESTS=1` before running `pytest`.)*

## Running the Application

> **Note:** This repository branch sets up the project skeleton only. The FastAPI application entrypoint (`app/main.py`) and feature modules will be implemented in subsequent feature branches.

Once `app/main.py` is implemented in a later feature branch, start the development server with:

```powershell
uvicorn app.main:app --host 127.0.0.1 --port 8000 --reload
```

## Git Branch Naming Convention

Follow feature branch naming for incremental delivery:

- `feature/<short-kebab-case-description>` (for example, `feature/ai-assistant-setup`, `feature/rag-pipeline`, `feature/mcp-tools`)
- `fix/<short-kebab-case-description>` for bug fixes
- Branch from `develop` and target `develop` for feature pull requests.
