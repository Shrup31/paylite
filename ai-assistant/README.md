# PayLite AI Assistant

## Project Purpose

PayLite AI Assistant is the conversational AI service for the PayLite multi-module payment platform. It provides
merchants and internal operators with natural-language assistance for querying payment statuses, inspecting ledger
balances, explaining payment declines, initiating refunds, and answering policy questions using Retrieval-Augmented
Generation (RAG) and tool calling over PayLite domain services.

## Module Responsibilities

- `app/api/` — HTTP API endpoints (including chat endpoints).
- `app/auth/` — JWT verification and request authentication handling.
- `app/rag/` — Document loading, text splitting, embeddings generation, vector store management, and retrieval for
  PayLite policy documents.
- `app/llm/` — LLM client integration, prompt templates, and agent orchestration.
- `app/mcp/` — Model Context Protocol (MCP) server and tool definitions (`search_policies`, `get_payment_status`,
  `list_recent_payments`, `get_balance`, `create_refund`).
- `app/clients/` — Asynchronous HTTP clients communicating with PayLite backend modules (`payments`, `ledger`,
  `invoices`).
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
- **HTTP Client:** HTTPX
- **Authentication:** PyJWT (`PyJWT[crypto]`)
- **Testing:** `pytest`, `pytest-asyncio`
- *(RAG, LLM, and MCP dependencies will be added in their respective feature branches.)*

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
│   │   ├── text_splitter.py
│   │   ├── embeddings.py
│   │   ├── vector_store.py
│   │   └── retriever.py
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
- `EMBEDDING_MODEL`, `VECTOR_STORE_PATH` — RAG embedding and vector index storage settings.
- `JWT_PUBLIC_KEY_PATH`, `JWT_ALGORITHM` — JWT verification configuration.
- `PAYMENTS_API_URL`, `LEDGER_API_URL`, `INVOICES_API_URL` — PayLite backend module URLs.
- `INTERNAL_API_TOKEN` — Internal service-to-service token.
- `USE_MOCK_BACKEND`, `MOCK_BACKEND_PATH` — Mock backend toggle and path.
- `CHAT_HISTORY_PATH` — Local chat history database path.

> **Note:** Never commit `.env` or real secrets/API keys/JWT keys to version control. `.env` is excluded via
> `.gitignore`.

## Shared Mock Backend Note

The shared mock backend lives in the repository root `tools/` directory (`paylite/tools/`), referenced by
`MOCK_BACKEND_PATH=../tools`. Do not create a duplicate mock backend inside `ai-assistant/`.

## Running the Application

> **Note:** This repository branch sets up the project skeleton only. The FastAPI application entrypoint (`app/main.py`)
> and feature modules will be implemented in subsequent feature branches.

Once `app/main.py` is implemented in a later feature branch, start the development server with:

```powershell
uvicorn app.main:app --host 127.0.0.1 --port 8000 --reload
```

## Git Branch Naming Convention

Follow feature branch naming for incremental delivery:

- `feature/<short-kebab-case-description>` (for example, `feature/ai-assistant-setup`, `feature/rag-pipeline`,
  `feature/mcp-tools`)
- `fix/<short-kebab-case-description>` for bug fixes
- Branch from `develop` and target `develop` for feature pull requests.
