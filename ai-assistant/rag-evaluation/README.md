# PayLite AI Assistant — RAG Golden Dataset & Postman Evaluation Framework

Standalone evaluation framework for testing PayLite Module 5 (`ai-assistant`) `POST /api/v1/chat` against **20 golden policy questions** and **3 negative out-of-scope questions** grounded in:

- `PL-POL-001` — `data/policies/PayLite_Refund_Policy.md`
- `PL-POL-002` — `data/policies/PayLite_Fees_and_Charges_Policy.md`
- `PL-SEC-001` — `data/policies/PayLite_Security_Tips.pdf`

> **Baseline Evaluation Notice:** Automated keyword, required-fact, numerical, citation, and negative-abstention checks provide a deterministic **baseline** signal, not proof of full semantic equivalence. In addition, `POST /api/v1/chat` (`ChatResponse`) does not expose raw retrieved chunks or retrieval/reranking counts, so `retrieval_accuracy` is explicitly reported as **UNAVAILABLE**.

---

## Files in `rag-evaluation/`

| File | Purpose |
| --- | --- |
| `PayLite_RAG_Golden_Questions.json` | 20 golden questions + 3 negative out-of-scope questions with expected answers, keywords, mandatory facts, source document IDs, and sections |
| `PayLite_RAG_Postman_Collection.json` | Postman Collection v2.1 containing all 23 `POST {{base_url}}/api/v1/chat` requests and automated JavaScript assertions |
| `evaluate_rag.py` | Standalone Python evaluator generating JSON and Markdown reports from Postman/Newman exports or direct `--live` runs |
| `reports/` | Output directory for `PayLite_RAG_Evaluation_Report.json` and `PayLite_RAG_Evaluation_Report.md` |

---

## API Contract Details (Discovered from `app/`)

- **Endpoint:** `POST /api/v1/chat` (router prefix `/api/v1/chat` in `app/api/chat.py`)
- **Authentication:** RS256 Bearer JWT required (`Authorization: Bearer {{access_token}}` via `get_current_auth_context`). Any valid Module 1 Merchant/Platform JWT can execute `search_policies` (`TOOL_REQUIRED_PERMISSIONS["search_policies"] = None`).
- **Request Body (`ChatRequest`):**
  ```json
  {
    "message": "What is PayLite's standard transaction processing fee?",
    "conversation_id": null
  }
  ```
  Setting `"conversation_id": null` instructs `InMemoryConversationManager.get_or_create()` to allocate a fresh UUIDv4 per request so test cases remain independent. (Passing a random client-generated UUID would trigger HTTP `404 CONVERSATION_NOT_FOUND`.)
- **Response Body (`ChatResponse`):**
  - `success` (`bool`)
  - `conversation_id` (`UUID`)
  - `message` (`str` — the generated assistant answer)
  - `tool_calls` (`[{tool_name, status}]`)
  - `citations` (`[{source, page_number, chunk_id, source_reference}]`)
  - `pending_refund` (`null` for policy Q&A)

---

## 1. Import the Postman Collection

1. Open **Postman**.
2. Click **Import** (top-left) → **Files** (or drag and drop).
3. Select:
   `paylite/ai-assistant/rag-evaluation/PayLite_RAG_Postman_Collection.json`
4. Confirm Postman imports **PayLite AI Assistant RAG Evaluation** (23 requests).

---

## 2. Configure `base_url`

1. Click the imported collection **PayLite AI Assistant RAG Evaluation** in the left sidebar.
2. Open the **Variables** tab.
3. Verify or update `base_url` (default: `http://127.0.0.1:8000`, matching `.env` `HOST=127.0.0.1` and `PORT=8000`).
4. Click **Save** (`Ctrl+S`).

---

## 3. Configure JWT Authentication (`access_token`)

`POST /api/v1/chat` requires a valid Module 1 RS256 access JWT signed by the private key matching `JWT_PUBLIC_KEY_PATH` / `JWT_PUBLIC_KEY` / `PAYLITE_JWT_PUBLIC_KEY_LOCATION`.

1. Obtain a short-lived RS256 access token at runtime from Module 1 (`POST http://127.0.0.1:8081/api/v1/auth/login`) or your local test token generator (keep tokens out of Git).
2. In the collection's **Variables** tab, paste the JWT into the **Current value** of `access_token` (do not commit tokens into **Initial value**).
3. Save the collection (`Ctrl+S`). All 23 requests automatically send `Authorization: Bearer {{access_token}}`.

---

## 4. Select and Run All 23 Questions in Collection Runner

1. Start the AI Assistant backend (in PowerShell from `paylite\ai-assistant`):
   ```powershell
   .\venv\Scripts\uvicorn.exe app.main:app --host 127.0.0.1 --port 8000
   ```
   Ensure Ollama (`http://localhost:11434`, model `qwen3:4b`) is running before executing `/api/v1/chat`.
2. In Postman, select **PayLite AI Assistant RAG Evaluation** → click **Run** (or open **Runner**).
3. Confirm all 23 requests (`REFUND_001` through `NEG_003`) are checked in order.
4. Click **Run PayLite AI Assistant RAG Evaluation**.

---

## 5. Export Execution Results

### Option A: Newman CLI (Recommended for full response body capture)

Postman's GUI Runner export omits full HTTP response bodies by default. Running with Newman exports every response body cleanly for `evaluate_rag.py`:

```powershell
cd paylite\ai-assistant
newman run .\rag-evaluation\PayLite_RAG_Postman_Collection.json `
  --env-var "base_url=http://127.0.0.1:8000" `
  --env-var "access_token=$env:PAYLITE_ACCESS_TOKEN" `
  --reporters cli,json `
  --reporter-json-export .\rag-evaluation\reports\newman_results.json
```

### Option B: Postman Collection Runner GUI Export

1. After the Collection Runner finishes, click **Export Results**.
2. Save the JSON file (for example, `rag-evaluation\reports\postman_results.json`).
3. Note: each request's Postman test script also writes detailed per-question records (including `generated_answer` and `citations`) into the collection variable `rag_eval_results` and logs `RAG_EVAL_RESULT:...` to the Postman Console. If your Postman Runner export omits response bodies, export the collection variable `rag_eval_results` JSON or use Option A (Newman) / Option C (`--live`).

### Option C: Direct Python Evaluation (`--live`)

You can also evaluate the live `/api/v1/chat` endpoint directly from PowerShell:

```powershell
cd paylite\ai-assistant
$env:PAYLITE_ACCESS_TOKEN = "<your-short-lived-rs256-jwt>"
.\venv\Scripts\python.exe .\rag-evaluation\evaluate_rag.py --live --base-url http://127.0.0.1:8000
```

---

## 6. Run `evaluate_rag.py`

From `paylite\ai-assistant` in PowerShell:

```powershell
.\venv\Scripts\python.exe .\rag-evaluation\evaluate_rag.py `
  --golden .\rag-evaluation\PayLite_RAG_Golden_Questions.json `
  --results .\rag-evaluation\reports\newman_results.json
```

Generated reports:
- `rag-evaluation\reports\PayLite_RAG_Evaluation_Report.json`
- `rag-evaluation\reports\PayLite_RAG_Evaluation_Report.md`

---

## 7. Interpreting the Final Report

- **Statuses:**
  - `PASS`: HTTP `200`, `success: true`, non-empty `message`, all mandatory facts satisfied (and for `ADV_001`, all numerical values `75.00`, `13.50`, `88.50`, `4911.50` match; for `NEG_001`–`NEG_003`, explicitly abstains without fabricating figures or phone numbers).
  - `PARTIAL`: Valid non-empty answer with at least one mandatory fact matched, but one or more mandatory facts missing.
  - `FAIL`: Request failed (`!= 200` / `success: false`), empty answer, zero mandatory facts matched, or negative test hallucination/non-abstention.
- **Scoring Weights:**
  - Retrieval Accuracy (`25%`): **UNAVAILABLE** (not exposed by `POST /api/v1/chat`).
  - Answer Correctness (`25%`), Completeness (`15%`), Citation Accuracy (`15%`), Hallucination Prevention (`10%`), Multi-Document Reasoning (`10%`): scored from observable outputs, with both an observable normalized score (over the available `75%`) and proposed-weight composite score reported.
