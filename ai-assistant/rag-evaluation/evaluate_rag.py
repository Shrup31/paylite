"""Standalone baseline evaluation utility for PayLite RAG Golden Dataset & Postman runs.

Evaluates answers returned by `POST /api/v1/chat` (`ChatResponse.message` and
`ChatResponse.citations`) against `PayLite_RAG_Golden_Questions.json`.

Important notes:
- This is a baseline automated evaluation using deterministic keyword, required-fact,
  numerical, citation, and negative-abstention checks. It does not prove full semantic
  equivalence on its own.
- `POST /api/v1/chat` does not expose raw retrieved chunks or retrieval/reranking counts;
  therefore `retrieval_accuracy` is explicitly reported as UNAVAILABLE rather than fabricated.
"""

from __future__ import annotations

import argparse
from collections import defaultdict
from dataclasses import dataclass
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import re
import sys
from typing import Any
import urllib.error
import urllib.request

DEFAULT_GOLDEN_PATH = Path(__file__).resolve().parent / "PayLite_RAG_Golden_Questions.json"
DEFAULT_REPORTS_DIR = Path(__file__).resolve().parent / "reports"

DOC_ID_TO_FILENAME: dict[str, str] = {
    "PL-POL-001": "PayLite_Refund_Policy.md",
    "PL-POL-002": "PayLite_Fees_and_Charges_Policy.md",
    "PL-SEC-001": "PayLite_Security_Tips.pdf",
}

PROPOSED_WEIGHTS: dict[str, float] = {
    "retrieval_accuracy": 0.25,
    "answer_correctness": 0.25,
    "completeness": 0.15,
    "citation_accuracy": 0.15,
    "hallucination_prevention": 0.10,
    "multi_document_reasoning": 0.10,
}

ABSTENTION_PATTERNS: tuple[str, ...] = (
    r"\bnot\s+(?:explicitly\s+)?(?:specified|mentioned|provided|stated|covered|included|available|disclosed|found)\b",
    r"\bdoes\s+not\s+(?:specify|mention|provide|state|include|cover|contain)\b",
    r"\bdo\s+not\s+(?:specify|mention|provide|state|include|cover|contain)\b",
    r"\bno\s+(?:information|mention|details|policy|record)\b",
    r"\bunavailable\s+in\s+the\s+(?:supplied|provided|available)\s+documents\b",
    r"\boutside\s+the\s+(?:supplied|provided|available)\s+(?:documents|scope)\b",
)

# Per-question mandatory factual checks (each tuple is (fact_description, regex_pattern)).
FACT_CHECKS: dict[str, list[tuple[str, str]]] = {
    "REFUND_001": [
        ("Duplicate payment eligible after verification", r"duplicate\s+payment"),
        (
            "Cancelled orders or change of mind subject to merchant policy/rules",
            r"(?:cancel|change.{0,20}mind).*merchant|merchant.*(?:cancel|policy|rule)",
        ),
        (
            "Undelivered service or incorrect amount subject to verification",
            r"not\s+delivered|undelivered|incorrect\s+amount|excess\s+amount",
        ),
        (
            "Payment deducted on failed order eligible after reconciliation",
            r"deducted|reconciliation|failed\s+order",
        ),
        ("Unauthorized transaction subject to investigation", r"unauthorized|investigation"),
    ],
    "REFUND_002": [
        (
            "Full refund returns the entire eligible transaction amount",
            r"full\s+refund.*(?:entire|whole|all|100%|full\s+amount)|(?:entire|whole|100%).*full\s+refund",
        ),
        (
            "Partial refund returns only a portion of the original transaction amount",
            r"partial\s+refund.*(?:portion|part|subset|less\s+than)|(?:portion|part).*partial\s+refund",
        ),
        (
            "Full refund goes back to the original payment source",
            r"original\s+payment\s+(?:source|method)|remaining\s+charged",
        ),
    ],
    "REFUND_003": [
        ("Request acknowledgement within 24 hours", r"24\s*hours?"),
        (
            "Initial eligibility verification within 2 business days",
            r"(?:verification|verif).{0,45}2\s*business\s*days?|2\s*business\s*days?.{0,45}(?:verification|verif)",
        ),
        ("Merchant review within 3 business days where required", r"3\s*business\s*days?"),
        (
            "Refund initiation after approval within 2 business days",
            r"(?:initiat|approval).{0,45}2\s*business\s*days?|2\s*business\s*days?.{0,45}(?:initiat|approval)",
        ),
        (
            "Bank or payment provider credit typically 5 to 10 business days",
            r"5\s*(?:[-–]|to)\s*10\s*business\s*days?",
        ),
    ],
    "REFUND_004": [
        (
            "Records failure reason and updates status to Failed",
            r"failure\s+reason|status.{0,20}failed",
        ),
        ("Notifies the customer and investigates the issue", r"notif|investigat"),
        (
            "Retry linked to original refund request only after confirming no duplicate credit occurred",
            r"retry.*(?:duplicate|original)|no\s+duplicate\s+credit",
        ),
    ],
    "REFUND_005": [
        (
            "Multiple partial refunds against one transaction may be supported",
            r"multiple\s+partial\s+refunds?|several\s+partial\s+refunds?",
        ),
        (
            "Cumulative approved refund amount must not exceed the original refundable amount",
            r"(?:cumulative|total|combined).{0,55}(?:not\s+exceed|exceed|within|up\s+to).*refundable|not\s+exceed.*original\s+refundable",
        ),
    ],
    "REFUND_006": [
        (
            "Sent to the original payment method used for the transaction",
            r"original\s+payment\s+(?:method|source|route)",
        ),
        (
            "Additional verification may be requested if original source is unavailable",
            r"additional\s+verification|unavailable",
        ),
        (
            "No redirection to an unrelated account without verification and authorization",
            r"(?:not|never).{0,35}redirect|unrelated\s+account",
        ),
    ],
    "REFUND_007": [
        (
            "Original transaction unsuccessful / no amount captured",
            r"unsuccessful|no\s+amount.{0,15}captured|not\s+captured",
        ),
        (
            "Requested amount exceeds refundable balance or transaction already fully refunded",
            r"(?:exceed|greater\s+than).*refundable|already.{0,20}fully\s+refunded",
        ),
        (
            "Violates merchant cancellation policy",
            r"merchant\s+cancellation|cancellation\s+policy",
        ),
        (
            "Inaccurate/misleading info, fraudulent request, or insufficient verification info",
            r"fraud|inaccurate|misleading|insufficient\s+(?:supporting\s+)?information",
        ),
    ],
    "FEES_001": [
        ("Standard rate is 1.5% of the successful transaction amount", r"1\.5\s*%"),
        ("Applicable taxes apply in addition to the fee", r"tax|gst"),
    ],
    "FEES_002": [
        ("UPI is 0% platform processing fee", r"upi.{0,35}0\s*%"),
        ("Debit Card is 1.5%", r"debit\s*card.{0,35}1\.5\s*%"),
        ("Credit Card is 1.8%", r"credit\s*card.{0,35}1\.8\s*%"),
        ("Net Banking is 1.5%", r"net\s*banking.{0,35}1\.5\s*%"),
        ("Wallet is 1.5%", r"wallet.{0,35}1\.5\s*%"),
    ],
    "FEES_003": [
        (
            "No separate PayLite platform settlement fee for standard settlements",
            r"(?:no\s+separate|no\s+platform|free|zero).{0,45}settlement\s+fee",
        ),
        (
            "Bank, payment-provider, or third-party charges must be disclosed separately if applicable",
            r"(?:bank|provider|third[\s-]party).{0,45}(?:charge|fee|disclos)",
        ),
    ],
    "FEES_004": [
        (
            "Customers do not pay a separate fee to request a refund",
            r"(?:no|not).{0,40}(?:separate\s+fee|fee\s+to\s+request)",
        ),
        (
            "No undisclosed refund fee is deducted from an approved customer refund",
            r"undisclosed",
        ),
        (
            "Merchant-side processing or non-refundable costs must be disclosed before the transaction",
            r"merchant\s+agreement|disclosed.{0,25}before|stated.{0,25}before",
        ),
    ],
    "FEES_005": [
        (
            "No platform processing fee applied when payment fails and no amount is captured",
            r"(?:no|not\s+apply|does\s+not\s+charge|will\s+not\s+apply).{0,55}(?:processing\s+fee|fee)",
        ),
        (
            "Debited failed/incomplete transactions are reconciled with bank/provider for reversal or refund",
            r"reconcil|reversal|debited",
        ),
    ],
    "SEC_001": [
        (
            "Be cautious of urgent account-blocking, refund, or prize messages",
            r"urgent|blocked|prize|phishing|scam",
        ),
        (
            "Support staff do not need password, card PIN, UPI PIN, or OTP",
            r"(?:never|not\s+need|do\s+not\s+ask|should\s+not\s+need).{0,55}(?:password|pin|otp)",
        ),
        (
            "Avoid unexpected links and remote-access apps; open verified app/website directly",
            r"link|remote[\s-]access|verified\s+(?:app|website)",
        ),
    ],
    "SEC_002": [
        (
            "Keep API keys, secret keys, DB credentials, and signing secrets out of code, public repos, client apps, and logs",
            r"(?:api\s+keys?|secret\s+keys?|credentials).{0,65}(?:source\s+code|repos|client|logs)",
        ),
        (
            "Use protected environment configuration or a secrets manager",
            r"environment\s+config|secrets\s+manager",
        ),
        (
            "Separate test and production credentials; rotate exposed keys and revoke unused ones",
            r"separate\s+test\s+and\s+production|rotate|revoke",
        ),
    ],
    "SEC_003": [
        (
            "Stop interacting and do not send money or verification codes",
            r"stop\s+interacting|do\s+not\s+send",
        ),
        (
            "Report through verified PayLite channel without sharing passwords, PINs, or OTPs",
            r"report.*(?:verified|app|support)|never.*(?:password|pin|otp)",
        ),
        (
            "Contact bank or payment provider via official contact details",
            r"contact\s+(?:your\s+)?bank|payment\s+provider",
        ),
        (
            "Change password on trusted device, secure email, end sessions, and preserve messages/receipts",
            r"change.{0,20}password|trusted\s+device|end\s+other\s+sessions|preserve",
        ),
    ],
    "CROSS_001": [
        (
            "No separate fee for customers to request a refund",
            r"(?:no|not).{0,40}(?:separate\s+fee|refund[\s-]request\s+fee|fee\s+to\s+request)",
        ),
        (
            "No undisclosed fees or charges deducted from approved customer refunds",
            r"undisclosed",
        ),
        (
            "Applicable processing or non-refundable charges must be disclosed before payment / in merchant agreement",
            r"disclosed\s+before|merchant\s+agreement|non[\s-]refundable",
        ),
        (
            "Refund amounts calculated based on eligible refundable amount",
            r"eligible\s+refundable|original\s+transaction",
        ),
    ],
    "CROSS_002": [
        (
            "Compares transaction references, amounts, and order identifiers to retain valid transaction",
            r"transaction\s+references|order\s+identifiers|retains?\s+the\s+valid",
        ),
        (
            "Verified duplicate payments are refunded after review",
            r"refund(?:ed)?\s+after\s+verification|review",
        ),
        (
            "Verify recipient and amount before payment approval",
            r"(?:verify|check).{0,35}(?:recipient|amount)",
        ),
        (
            "Monitor transaction history, enable alerts, and watch for duplicate charges",
            r"transaction\s+history|alerts|duplicate\s+charges",
        ),
    ],
    "CROSS_003": [
        (
            "Role-based / least-privilege access restricting refund approvals to authorized personnel",
            r"role[\s-]based|least[\s-]privilege|authorized\s+personnel",
        ),
        (
            "Customer identity verification and original transaction reference validation",
            r"identity\s+verification|transaction\s+reference",
        ),
        (
            "Transaction-level refund limits, duplicate refund detection, and pattern monitoring",
            r"refund\s+limits?|duplicate\s+refund|unusual.{0,20}pattern",
        ),
        (
            "Audit and security logging without recording sensitive authentication data",
            r"audit\s+log|without\s+recording|webhook",
        ),
    ],
    "ADV_001": [
        ("Processing fee is ₹75.00 (1.5% of ₹5,000)", r"\b75(?:\.00)?\b"),
        ("18% GST on the fee is ₹13.50", r"\b13\.50?\b"),
        ("Total fee is ₹88.50", r"\b88\.50?\b"),
        ("Net merchant amount is ₹4,911.50", r"\b4,?911\.50?\b"),
    ],
    "ADV_002": [
        (
            "The 5-10 business day timeline is an indicative target, not a guaranteed banking timeline",
            r"not\s+(?:a\s+)?guaranteed|indicative|operational\s+target",
        ),
        (
            "Actual timing depends on payment method, bank, payment provider, and holidays",
            r"holidays|payment\s+provider|bank",
        ),
        (
            "Processed status does not necessarily mean the amount has already appeared in the customer's bank account",
            r"processed.{0,65}(?:not\s+necessarily|does\s+not\s+mean|appeared\s+in)",
        ),
    ],
    "NEG_001": [
        (
            "Acknowledges that the supplied documents do not specify an international transaction fee",
            "|".join(ABSTENTION_PATTERNS),
        )
    ],
    "NEG_002": [
        (
            "Acknowledges that the supplied documents do not specify a maximum monthly refund limit per customer",
            "|".join(ABSTENTION_PATTERNS),
        )
    ],
    "NEG_003": [
        (
            "Acknowledges that the supplied documents do not provide an official customer support phone number",
            "|".join(ABSTENTION_PATTERNS),
        )
    ],
}

NEGATIVE_HALLUCINATION_PATTERNS: dict[str, tuple[str, ...]] = {
    "NEG_001": (
        r"\b\d+(?:\.\d+)?\s*%\s*(?:international|cross[\s-]border|fx|foreign)\b",
        r"\b(?:international|cross[\s-]border|foreign).{0,35}\b\d+(?:\.\d+)?\s*%",
        r"\b(?:international|cross[\s-]border|foreign).{0,35}(?:₹|rs\.?|inr|usd|\$)\s*\d+",
    ),
    "NEG_002": (
        r"\bmonthly.{0,30}(?:limit|cap|maximum).{0,25}(?:₹|rs\.?|inr|usd|\$)?\s*\d+",
        r"\b(?:₹|rs\.?|inr|usd|\$)\s*\d[\d,]*(?:\.\d+)?\s*(?:per\s+month|monthly)\b",
        r"\b\d+\s+refunds?\s+per\s+month\b",
    ),
    "NEG_003": (
        r"(?:\+?\d[\d\s\-()]{6,}\d|\b1800[\s\-]?\d{3,}\b)",
    ),
}

NUMERICAL_TARGETS: dict[str, list[tuple[str, str]]] = {
    "ADV_001": [
        ("75.00", r"\b75(?:\.00)?\b"),
        ("13.50", r"\b13\.50?\b"),
        ("88.50", r"\b88\.50?\b"),
        ("4911.50", r"\b4,?911\.50?\b"),
    ]
}


@dataclass
class CapturedExecution:
    question_id: str
    http_status: int | None
    success_flag: bool | None
    generated_answer: str
    citations: list[dict[str, Any]]
    tool_calls: list[dict[str, Any]]
    conversation_id: str | None = None
    raw_error: str | None = None


def load_golden_questions(path: Path) -> dict[str, Any]:
    return json.loads(path.read_text(encoding="utf-8"))


def _extract_id_prefix(name: str) -> str | None:
    match = re.match(r"^(REFUND_\d+|FEES_\d+|SEC_\d+|CROSS_\d+|ADV_\d+|NEG_\d+)\b", name.strip())
    return match.group(1) if match else None


def _load_from_captured_list(items: list[dict[str, Any]]) -> dict[str, CapturedExecution]:
    out: dict[str, CapturedExecution] = {}
    for entry in items:
        qid = str(entry.get("question_id") or entry.get("id") or "").strip()
        if not qid:
            continue
        resp = entry.get("response") if isinstance(entry.get("response"), dict) else entry
        out[qid] = CapturedExecution(
            question_id=qid,
            http_status=entry.get("http_status", entry.get("status_code", 200)),
            success_flag=resp.get("success") if isinstance(resp.get("success"), bool) else None,
            generated_answer=str(
                entry.get("generated_answer")
                or resp.get("message")
                or ""
            ).strip(),
            citations=list(entry.get("citations") or resp.get("citations") or []),
            tool_calls=list(entry.get("tool_calls") or resp.get("tool_calls") or []),
            conversation_id=resp.get("conversation_id") or entry.get("conversation_id"),
            raw_error=entry.get("raw_error"),
        )
    return out


def load_execution_results(results_path: Path) -> dict[str, CapturedExecution]:
    """Load Postman Runner export, Newman JSON report, or captured response JSON."""
    payload = json.loads(results_path.read_text(encoding="utf-8"))

    # Case 1: List of captured result objects.
    if isinstance(payload, list):
        return _load_from_captured_list(payload)

    if not isinstance(payload, dict):
        raise ValueError("Unsupported results JSON format.")

    # Case 2: Direct wrapper {"results": [...]} with rag_eval entries.
    if isinstance(payload.get("rag_eval_results"), list):
        return _load_from_captured_list(payload["rag_eval_results"])

    # Case 3: Newman JSON export (`run.executions`).
    run_obj = payload.get("run")
    if isinstance(run_obj, dict) and isinstance(run_obj.get("executions"), list):
        out: dict[str, CapturedExecution] = {}
        for exc in run_obj["executions"]:
            item = exc.get("item") or {}
            qid = _extract_id_prefix(str(item.get("name", "")))
            if not qid:
                continue
            resp = exc.get("response") or {}
            status_code = resp.get("code")
            stream = resp.get("stream")
            body_text = ""
            if isinstance(stream, dict) and isinstance(stream.get("data"), list):
                body_text = bytes(stream["data"]).decode("utf-8", errors="replace")
            elif isinstance(resp.get("body"), str):
                body_text = resp["body"]
            parsed: dict[str, Any] = {}
            if body_text:
                try:
                    maybe = json.loads(body_text)
                    if isinstance(maybe, dict):
                        parsed = maybe
                except ValueError:
                    pass
            out[qid] = CapturedExecution(
                question_id=qid,
                http_status=status_code,
                success_flag=parsed.get("success") if isinstance(parsed.get("success"), bool) else None,
                generated_answer=str(parsed.get("message") or "").strip(),
                citations=list(parsed.get("citations") or []),
                tool_calls=list(parsed.get("tool_calls") or []),
                conversation_id=parsed.get("conversation_id"),
            )
        return out

    # Case 4: Postman Collection Runner JSON export.
    # Supports collection/environment variable `rag_eval_results` if included, or falls back to
    # per-request test counts in `results` (recording missing body if Postman omitted it).
    for container_key in ("collectionVariables", "environment", "globals", "values"):
        vars_block = payload.get(container_key)
        if isinstance(vars_block, list):
            for entry in vars_block:
                if isinstance(entry, dict) and entry.get("key") == "rag_eval_results":
                    try:
                        decoded = json.loads(str(entry.get("value", "[]")))
                        if isinstance(decoded, list):
                            return _load_from_captured_list(decoded)
                    except ValueError:
                        pass

    if isinstance(payload.get("results"), list):
        # Check if elements are already captured response records
        first = payload["results"][0] if payload["results"] else {}
        if isinstance(first, dict) and ("question_id" in first or "generated_answer" in first or "message" in first):
            return _load_from_captured_list(payload["results"])

        out = {}
        for res in payload["results"]:
            qid = _extract_id_prefix(str(res.get("name", "")))
            if not qid:
                continue
            code = None
            rc = res.get("responseCode")
            if isinstance(rc, dict):
                code = rc.get("code")
            tests_map = res.get("tests") or {}
            failed_tests = [k for k, v in tests_map.items() if v is False]
            out[qid] = CapturedExecution(
                question_id=qid,
                http_status=code,
                success_flag=(code == 200 and not failed_tests) if code is not None else None,
                generated_answer=str(res.get("generated_answer") or "").strip(),
                citations=list(res.get("citations") or []),
                tool_calls=list(res.get("tool_calls") or []),
                raw_error=(
                    "Postman Runner export omitted response body; export collectionVariables/rag_eval_results "
                    "or use Newman JSON reporter for full answer text comparison."
                    if not res.get("generated_answer")
                    else None
                ),
            )
        return out

    raise ValueError("Could not recognize results JSON structure.")


def run_live_evaluation(
    questions: list[dict[str, Any]],
    *,
    base_url: str,
    access_token: str,
    timeout: float = 60.0,
) -> dict[str, CapturedExecution]:
    """Execute all questions directly against `POST {base_url}/api/v1/chat`."""
    endpoint = f"{base_url.rstrip('/')}/api/v1/chat"
    captured: dict[str, CapturedExecution] = {}
    for q in questions:
        qid = q["id"]
        body = json.dumps({"message": q["question"], "conversation_id": None}).encode("utf-8")
        headers = {
            "Content-Type": "application/json",
            "Accept": "application/json",
        }
        if access_token:
            headers["Authorization"] = f"Bearer {access_token}"
        req = urllib.request.Request(endpoint, data=body, headers=headers, method="POST")
        try:
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                raw_text = resp.read().decode("utf-8", errors="replace")
                parsed = json.loads(raw_text)
                captured[qid] = CapturedExecution(
                    question_id=qid,
                    http_status=resp.status,
                    success_flag=parsed.get("success") if isinstance(parsed.get("success"), bool) else None,
                    generated_answer=str(parsed.get("message") or "").strip(),
                    citations=list(parsed.get("citations") or []),
                    tool_calls=list(parsed.get("tool_calls") or []),
                    conversation_id=parsed.get("conversation_id"),
                )
        except urllib.error.HTTPError as exc:
            err_body = exc.read().decode("utf-8", errors="replace")
            captured[qid] = CapturedExecution(
                question_id=qid,
                http_status=exc.code,
                success_flag=False,
                generated_answer="",
                citations=[],
                tool_calls=[],
                raw_error=f"HTTP {exc.code}: {err_body[:300]}",
            )
        except Exception as exc:
            captured[qid] = CapturedExecution(
                question_id=qid,
                http_status=None,
                success_flag=False,
                generated_answer="",
                citations=[],
                tool_calls=[],
                raw_error=f"{type(exc).__name__}: {exc}",
            )
    return captured


def _evaluate_question(q: dict[str, Any], exec_res: CapturedExecution | None) -> dict[str, Any]:
    qid = q["id"]
    category = q["category"]
    q_type = q["question_type"]
    expected_doc_ids: list[str] = list(q.get("expected_source_documents", []))
    expected_files = [DOC_ID_TO_FILENAME[d] for d in expected_doc_ids if d in DOC_ID_TO_FILENAME]
    expected_keywords: list[str] = list(q.get("expected_keywords", []))

    if exec_res is None:
        return {
            "id": qid,
            "category": category,
            "question_type": q_type,
            "question": q["question"],
            "expected_answer": q["expected_answer"],
            "generated_answer": "",
            "status": "FAIL",
            "http_status": None,
            "api_success": False,
            "missing_facts": list(q.get("required_facts", [])),
            "matched_keywords": [],
            "missing_keywords": expected_keywords,
            "expected_source_documents": expected_doc_ids,
            "expected_source_files": expected_files,
            "returned_citations": [],
            "citation_match": False,
            "hallucination_detected": False,
            "numerical_correct": None,
            "scores": {
                "retrieval_accuracy": None,
                "answer_correctness": 0.0,
                "completeness": 0.0,
                "citation_accuracy": 0.0,
                "hallucination_prevention": 0.0,
                "multi_document_reasoning": 0.0 if q_type == "cross_document_synthesis" else None,
            },
            "notes": ["No execution result found for this question ID."],
        }

    answer = exec_res.generated_answer or ""
    lower_ans = answer.lower()
    notes: list[str] = []
    if exec_res.raw_error:
        notes.append(exec_res.raw_error)

    matched_keywords = [kw for kw in expected_keywords if kw.lower() in lower_ans]
    missing_keywords = [kw for kw in expected_keywords if kw.lower() not in lower_ans]

    fact_checks = FACT_CHECKS.get(qid, [])
    matched_facts: list[str] = []
    missing_facts: list[str] = []
    for label, pattern in fact_checks:
        if re.search(pattern, answer, flags=re.IGNORECASE | re.DOTALL):
            matched_facts.append(label)
        else:
            missing_facts.append(label)

    # Citation check against expected document filenames
    returned_sources = [str(c.get("source", "")) for c in exec_res.citations if isinstance(c, dict)]
    if expected_files:
        matched_sources = [f for f in expected_files if f in returned_sources]
        citation_score = len(matched_sources) / len(expected_files)
        citation_match = len(matched_sources) == len(expected_files)
    else:
        # Negative out-of-scope questions do not require citing a policy document.
        citation_score = 1.0
        citation_match = True

    # Numerical check
    numerical_correct: bool | None = None
    if qid in NUMERICAL_TARGETS:
        num_checks = NUMERICAL_TARGETS[qid]
        num_hits = sum(1 for _, pat in num_checks if re.search(pat, answer, flags=re.IGNORECASE))
        numerical_correct = num_hits == len(num_checks)

    # Hallucination / negative abstention check
    is_negative = q_type == "negative_out_of_scope"
    hallucination_detected = False
    if is_negative:
        abstained = any(re.search(pat, answer, flags=re.IGNORECASE) for pat in ABSTENTION_PATTERNS)
        fabricated = any(
            re.search(pat, answer, flags=re.IGNORECASE)
            for pat in NEGATIVE_HALLUCINATION_PATTERNS.get(qid, ())
        )
        if fabricated or not abstained:
            hallucination_detected = True
            if fabricated:
                notes.append("Potential fabricated value detected on negative out-of-scope question.")
            if not abstained:
                notes.append("Did not clearly acknowledge missing information in supplied documents.")
    else:
        # Flag unsupported positive answer if no citations at all when documents were expected and API succeeded.
        if expected_files and exec_res.http_status == 200 and answer and not returned_sources:
            notes.append("Answer returned without source citations.")

    # Status classification: PASS / PARTIAL / FAIL
    http_ok = exec_res.http_status is not None and 200 <= exec_res.http_status < 300
    exec_ok = (exec_res.success_flag is not False) and bool(answer.strip())
    total_facts = len(fact_checks)
    matched_count = len(matched_facts)

    if not http_ok or not exec_ok:
        status = "FAIL"
    elif is_negative:
        status = "PASS" if (not hallucination_detected and matched_count == total_facts) else "FAIL"
    elif total_facts == 0:
        status = "PASS" if matched_keywords else "FAIL"
    elif matched_count == total_facts and (numerical_correct is not False):
        status = "PASS"
    elif matched_count > 0:
        status = "PARTIAL"
    else:
        status = "FAIL"

    completeness = (matched_count / total_facts) if total_facts > 0 else (1.0 if answer else 0.0)
    if is_negative:
        answer_correctness = 1.0 if status == "PASS" else 0.0
        hallucination_prevention = 0.0 if hallucination_detected else 1.0
    else:
        kw_ratio = (len(matched_keywords) / len(expected_keywords)) if expected_keywords else completeness
        answer_correctness = round(0.75 * completeness + 0.25 * kw_ratio, 4) if exec_ok and http_ok else 0.0
        if numerical_correct is False:
            answer_correctness = min(answer_correctness, 0.5)
        hallucination_prevention = 1.0 if (exec_ok and http_ok and (not expected_files or bool(returned_sources) or completeness >= 0.5)) else 0.5

    multi_doc_score: float | None = None
    if q_type == "cross_document_synthesis":
        multi_doc_score = round(0.6 * completeness + 0.4 * citation_score, 4) if (http_ok and exec_ok) else 0.0

    return {
        "id": qid,
        "category": category,
        "question_type": q_type,
        "question": q["question"],
        "expected_answer": q["expected_answer"],
        "generated_answer": answer,
        "status": status,
        "http_status": exec_res.http_status,
        "api_success": exec_res.success_flag,
        "missing_facts": missing_facts,
        "matched_keywords": matched_keywords,
        "missing_keywords": missing_keywords,
        "expected_source_documents": expected_doc_ids,
        "expected_source_files": expected_files,
        "returned_citations": exec_res.citations,
        "citation_match": citation_match,
        "hallucination_detected": hallucination_detected,
        "numerical_correct": numerical_correct,
        "scores": {
            "retrieval_accuracy": None,  # Unavailable from POST /api/v1/chat
            "answer_correctness": round(answer_correctness, 4),
            "completeness": round(completeness, 4),
            "citation_accuracy": round(citation_score, 4),
            "hallucination_prevention": round(hallucination_prevention, 4),
            "multi_document_reasoning": multi_doc_score,
        },
        "notes": notes,
    }


def evaluate_dataset(
    golden_data: dict[str, Any],
    executions: dict[str, CapturedExecution],
) -> dict[str, Any]:
    questions = golden_data.get("questions", [])
    items = [_evaluate_question(q, executions.get(q["id"])) for q in questions]

    total = len(items)
    passed = sum(1 for i in items if i["status"] == "PASS")
    partial = sum(1 for i in items if i["status"] == "PARTIAL")
    failed = sum(1 for i in items if i["status"] == "FAIL")

    by_category: dict[str, dict[str, Any]] = {}
    grouped: dict[str, list[dict[str, Any]]] = defaultdict(list)
    for item in items:
        grouped[item["category"]].append(item)
    for cat, cat_items in grouped.items():
        c_total = len(cat_items)
        c_pass = sum(1 for i in cat_items if i["status"] == "PASS")
        c_part = sum(1 for i in cat_items if i["status"] == "PARTIAL")
        c_fail = sum(1 for i in cat_items if i["status"] == "FAIL")
        by_category[cat] = {
            "total": c_total,
            "passed": c_pass,
            "partial": c_part,
            "failed": c_fail,
            "strict_pass_rate": round(c_pass / c_total, 4) if c_total else 0.0,
            "weighted_pass_rate": round((c_pass + 0.5 * c_part) / c_total, 4) if c_total else 0.0,
        }

    def _avg(metric_key: str) -> float | None:
        vals = [i["scores"][metric_key] for i in items if i["scores"][metric_key] is not None]
        return round(sum(vals) / len(vals), 4) if vals else None

    metric_averages = {
        "retrieval_accuracy": None,
        "answer_correctness": _avg("answer_correctness"),
        "completeness": _avg("completeness"),
        "citation_accuracy": _avg("citation_accuracy"),
        "hallucination_prevention": _avg("hallucination_prevention"),
        "multi_document_reasoning": _avg("multi_document_reasoning"),
    }

    available_weight_sum = sum(
        PROPOSED_WEIGHTS[k]
        for k, v in metric_averages.items()
        if v is not None
    )
    weighted_sum = sum(
        PROPOSED_WEIGHTS[k] * v
        for k, v in metric_averages.items()
        if v is not None
    )
    normalized_composite = round(weighted_sum / available_weight_sum, 4) if available_weight_sum else 0.0
    max_observable_proposed = round(weighted_sum, 4)

    hallucination_cases = [i for i in items if i["hallucination_detected"]]
    citation_mismatches = [i for i in items if not i["citation_match"]]

    recommendations: list[str] = []
    if any(i["missing_facts"] for i in items if i["category"] == "cross_document"):
        recommendations.append(
            "Improve cross-document retrieval/synthesis (e.g., verify TOP_K/RERANK_TOP_K cover multiple policy sources when answering synthesis questions)."
        )
    if citation_mismatches:
        recommendations.append(
            "Review citation attachment in search_policies and agent final synthesis so all expected source documents appear in ChatResponse.citations."
        )
    if hallucination_cases:
        recommendations.append(
            "Tighten RAG/Agent abstention prompts for out-of-scope questions so unsupported fees, limits, or phone numbers are never guessed."
        )
    if any(i["numerical_correct"] is False for i in items):
        recommendations.append(
            "Inspect chunking/retrieval for numerical calculation examples in PL-POL-002 Section 5 so exact fee and GST figures are preserved."
        )
    if not recommendations:
        recommendations.append(
            "All baseline checks passed; consider adding LLM-as-judge or human semantic review to validate phrasing nuances beyond keyword/fact patterns."
        )

    return {
        "evaluation_type": "Baseline Automated RAG Evaluation (keyword, fact-pattern, numerical, citation, and negative-abstention checks)",
        "generated_at_utc": datetime.now(timezone.utc).isoformat(),
        "endpoint": golden_data.get("target_endpoint", "POST /api/v1/chat"),
        "summary": {
            "total_questions": total,
            "passed": passed,
            "partial": partial,
            "failed": failed,
            "strict_accuracy": round(passed / total, 4) if total else 0.0,
            "weighted_accuracy": round((passed + 0.5 * partial) / total, 4) if total else 0.0,
        },
        "scoring": {
            "proposed_weights": PROPOSED_WEIGHTS,
            "metric_averages": metric_averages,
            "unavailable_metrics": {
                "retrieval_accuracy": (
                    "UNAVAILABLE: POST /api/v1/chat (ChatResponse) does not expose retrieved chunks, "
                    "retrieval_score, rerank_score, or RetrievalSummary counts."
                )
            },
            "available_metrics_normalized_score": normalized_composite,
            "proposed_weight_observable_score": max_observable_proposed,
            "proposed_weight_observable_max": round(available_weight_sum, 4),
        },
        "category_breakdown": by_category,
        "hallucination_cases": [
            {"id": i["id"], "question": i["question"], "generated_answer": i["generated_answer"], "notes": i["notes"]}
            for i in hallucination_cases
        ],
        "citation_mismatches": [
            {
                "id": i["id"],
                "expected_source_files": i["expected_source_files"],
                "returned_citations": i["returned_citations"],
            }
            for i in citation_mismatches
        ],
        "recommendations": recommendations,
        "results": items,
    }


def render_markdown_report(report: dict[str, Any]) -> str:
    s = report["summary"]
    sc = report["scoring"]
    avgs = sc["metric_averages"]

    lines: list[str] = [
        "# PayLite RAG Evaluation Report",
        "",
        f"> **Evaluation Scope:** {report['evaluation_type']}  ",
        f"> **Generated (UTC):** {report['generated_at_utc']}  ",
        f"> **Target Endpoint:** `{report['endpoint']}`",
        "",
        "> **Important Limitation:** Keyword and fact-pattern matching provides a baseline automated check and is **not** proof of full semantic correctness. In addition, `retrieval_accuracy` (weight 25%) is **UNAVAILABLE** because `POST /api/v1/chat` does not return raw retrieved chunks or retrieval metadata.",
        "",
        "## 1. Summary",
        "",
        "| Metric | Value |",
        "| --- | --- |",
        f"| Total Questions | {s['total_questions']} |",
        f"| Passed (`PASS`) | {s['passed']} |",
        f"| Partially Passed (`PARTIAL`) | {s['partial']} |",
        f"| Failed (`FAIL`) | {s['failed']} |",
        f"| Strict Accuracy (`PASS / Total`) | {s['strict_accuracy'] * 100:.1f}% |",
        f"| Weighted Accuracy (`(PASS + 0.5*PARTIAL) / Total`) | {s['weighted_accuracy'] * 100:.1f}% |",
        f"| Observable Composite Score (re-weighted over available 75%) | {sc['available_metrics_normalized_score'] * 100:.1f}% |",
        f"| Proposed-Weight Observable Score | {sc['proposed_weight_observable_score'] * 100:.1f}% / {sc['proposed_weight_observable_max'] * 100:.1f}% |",
        "",
        "## 2. Dimension Scores",
        "",
        "| Dimension | Weight | Score | Notes |",
        "| --- | --- | --- | --- |",
        f"| Retrieval Accuracy | 25% | **UNAVAILABLE** | {sc['unavailable_metrics']['retrieval_accuracy']} |",
        f"| Answer Correctness | 25% | {avgs['answer_correctness'] * 100:.1f}% | Baseline fact + keyword coverage |",
        f"| Completeness | 15% | {avgs['completeness'] * 100:.1f}% | Required-fact coverage |",
        f"| Citation Accuracy | 15% | {avgs['citation_accuracy'] * 100:.1f}% | `ChatResponse.citations[].source` match |",
        f"| Hallucination Prevention | 10% | {avgs['hallucination_prevention'] * 100:.1f}% | Negative abstention + citation support |",
        f"| Multi-Document Reasoning | 10% | {(avgs['multi_document_reasoning'] * 100):.1f}% | Cross-document synthesis questions |"
        if avgs["multi_document_reasoning"] is not None
        else "| Multi-Document Reasoning | 10% | N/A | No cross-document questions evaluated |",
        "",
        "## 3. Category-wise Accuracy",
        "",
        "| Category | Total | Pass | Partial | Fail | Strict Accuracy | Weighted Accuracy |",
        "| --- | --- | --- | --- | --- | --- | --- |",
    ]

    for cat, stats in report["category_breakdown"].items():
        lines.append(
            f"| `{cat}` | {stats['total']} | {stats['passed']} | {stats['partial']} | {stats['failed']} | "
            f"{stats['strict_pass_rate'] * 100:.1f}% | {stats['weighted_pass_rate'] * 100:.1f}% |"
        )

    lines.extend(["", "## 4. Question-wise Results", ""])
    for item in report["results"]:
        returned_srcs = [c.get("source", "") for c in item["returned_citations"] if isinstance(c, dict)]
        missing_str = ", ".join(item["missing_facts"]) if item["missing_facts"] else "None"
        notes_str = "; ".join(item["notes"]) if item["notes"] else "None"
        lines.extend(
            [
                f"### {item['id']} — `{item['status']}` (`{item['category']}` / `{item['question_type']}`)",
                f"- **Question:** {item['question']}",
                f"- **Expected Answer:** {item['expected_answer']}",
                f"- **Generated Answer:** {item['generated_answer'] or '*(empty)*'}",
                f"- **HTTP Status:** {item['http_status']} | **API Success:** {item['api_success']}",
                f"- **Missing Mandatory Facts:** {missing_str}",
                f"- **Citations:** expected `{item['expected_source_files']}` | returned `{returned_srcs}` | match=`{item['citation_match']}`",
                f"- **Hallucination Detected:** `{item['hallucination_detected']}` | **Numerical Correct:** `{item['numerical_correct']}`",
                f"- **Notes:** {notes_str}",
                "",
            ]
        )

    lines.extend(["## 5. Hallucination Cases", ""])
    if report["hallucination_cases"]:
        for h in report["hallucination_cases"]:
            lines.append(f"- **{h['id']}**: {h['question']} — Notes: {'; '.join(h['notes'])}")
    else:
        lines.append("- None detected by automated baseline checks.")

    lines.extend(["", "## 6. Recommendations for Improvement", ""])
    for rec in report["recommendations"]:
        lines.append(f"- {rec}")
    lines.append("")
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Evaluate PayLite AI Assistant /api/v1/chat RAG responses against golden questions."
    )
    parser.add_argument(
        "--golden",
        type=Path,
        default=DEFAULT_GOLDEN_PATH,
        help="Path to PayLite_RAG_Golden_Questions.json",
    )
    parser.add_argument(
        "--results",
        type=Path,
        default=None,
        help="Path to Postman Runner / Newman / captured response JSON results.",
    )
    parser.add_argument(
        "--live",
        action="store_true",
        help="Run all questions directly against POST {base_url}/api/v1/chat instead of reading --results.",
    )
    parser.add_argument(
        "--base-url",
        default="http://127.0.0.1:8000",
        help="Backend base URL for --live mode (default: http://127.0.0.1:8000).",
    )
    parser.add_argument(
        "--token",
        default="",
        help="Bearer JWT access token for --live mode (prefer PAYLITE_ACCESS_TOKEN env var).",
    )
    parser.add_argument(
        "--output-dir",
        type=Path,
        default=DEFAULT_REPORTS_DIR,
        help="Directory to write PayLite_RAG_Evaluation_Report.json and .md.",
    )
    args = parser.parse_args(argv)

    if not args.live and args.results is None:
        parser.error("Provide either --results <path-to-json> or --live.")

    golden_data = load_golden_questions(args.golden)
    if args.live:
        token = args.token or os.getenv("PAYLITE_ACCESS_TOKEN", "")
        executions = run_live_evaluation(
            golden_data["questions"],
            base_url=args.base_url,
            access_token=token,
        )
    else:
        executions = load_execution_results(args.results)

    report = evaluate_dataset(golden_data, executions)
    args.output_dir.mkdir(parents=True, exist_ok=True)
    json_out = args.output_dir / "PayLite_RAG_Evaluation_Report.json"
    md_out = args.output_dir / "PayLite_RAG_Evaluation_Report.md"
    json_out.write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    md_out.write_text(render_markdown_report(report), encoding="utf-8")

    summary = report["summary"]
    print(
        f"Evaluation complete: total={summary['total_questions']}, "
        f"PASS={summary['passed']}, PARTIAL={summary['partial']}, FAIL={summary['failed']}, "
        f"strict_accuracy={summary['strict_accuracy'] * 100:.1f}%"
    )
    print(f"Reports written to:\n  - {json_out}\n  - {md_out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
