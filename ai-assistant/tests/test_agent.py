"""Unit and integration tests for PayLiteAgent orchestration and tool execution."""

from pathlib import Path
import shutil

import pytest

from app.agent.agent import PayLiteAgent
from app.agent.conversation_manager import InMemoryConversationManager
from app.agent.prompt_templates import (
    AGENT_SYSTEM_PROMPT,
    FINAL_SYNTHESIS_SYSTEM_PROMPT,
)
from app.agent.tool_selector import AgentDecision, FinalAgentResponse
from app.auth.auth_context import StaticAuthContextProvider
from app.clients.ledger_client import MockLedgerClient
from app.clients.payment_client import MockPaymentClient
from app.config.settings import Settings
from app.mcp.client import MCPToolExecutionError, PayLiteMCPClient
from app.mcp.dependencies import MCPDependencies
from app.mcp.server import create_mcp_server
from app.rag.schemas.query import (
    Citation,
    QueryStatus,
    RAGQueryResponse,
    RAGRetrievalResult,
    RetrievalSummary,
    RetrievedEvidence,
)
from tests.mcp_helpers import MERCHANT_1_ID, StubQueryService, make_auth_context

ROOT_TOOLS = Path(__file__).resolve().parents[2] / "tools"


class SequenceLLMClient:
    """Mock OllamaClient returning scripted AgentDecision/FinalAgentResponse objects in sequence."""

    def __init__(self, decisions: list[AgentDecision | FinalAgentResponse]) -> None:
        self._decisions = list(decisions)
        self.calls: int = 0
        self.schemas: list[type] = []
        self.last_messages: list[dict] = []

    def chat_structured(self, messages, schema_model, **kwargs):
        self.schemas.append(schema_model)
        self.last_messages = list(messages)
        idx = min(self.calls, len(self._decisions) - 1)
        self.calls += 1
        return self._decisions[idx]


@pytest.fixture()
def agent_env(tmp_path: Path):
    tools_dir = tmp_path / "tools"
    tools_dir.mkdir(parents=True, exist_ok=True)
    for name in ("mock_payments.json", "mock_ledger.json", "mock_invoices.json"):
        shutil.copy2(ROOT_TOOLS / name, tools_dir / name)

    rag_stub = StubQueryService(
        response=RAGQueryResponse(
            question="How long does a refund take?",
            answer="Approved refunds take 5 to 7 business days.",
            citations=[
                Citation(
                    source="PayLite_Refund_Policy.md",
                    page_number=None,
                    chunk_id="c0b59e8ec8802434_c0005",
                    source_reference=1,
                )
            ],
            retrieval=RetrievalSummary(retrieved_chunks=5, reranked_chunks=3),
            status=QueryStatus.SUCCESS,
        )
    )
    auth = make_auth_context(MERCHANT_1_ID)
    deps = MCPDependencies(
        settings=Settings(mock_data_dir=tools_dir),
        query_service=rag_stub,
        payment_client=MockPaymentClient(tools_dir / "mock_payments.json"),
        ledger_client=MockLedgerClient(tools_dir / "mock_ledger.json"),
        auth_provider=StaticAuthContextProvider(auth),
    )
    server = create_mcp_server(deps=deps)
    mcp_client = PayLiteMCPClient(transport="in_memory", server=server)
    conv_manager = InMemoryConversationManager(history_limit=20)
    return mcp_client, conv_manager, auth


@pytest.mark.asyncio
async def test_agent_selects_tools_and_answers_from_real_mcp_results(agent_env) -> None:
    mcp_client, conv_manager, auth = agent_env
    async with mcp_client:
        # 1. Balance query -> get_balance
        llm = SequenceLLMClient(
            [
                AgentDecision(action="tool_call", tool_name="get_balance", arguments={"currency": "INR"}),
                AgentDecision(action="final_response", response="Your available INR balance is 2128.00."),
            ]
        )
        agent = PayLiteAgent(llm_client=llm, mcp_client=mcp_client, conversation_manager=conv_manager)
        conv = conv_manager.get_or_create(None, auth)
        res = await agent.run(user_message="What is my current balance?", conversation=conv, auth=auth)
        assert res.success is True
        assert [t.tool_name for t in res.tool_calls] == ["get_balance"]
        assert "2128.00" in res.message

        # 2. Policy query -> search_policies with preserved citations
        llm_policy = SequenceLLMClient(
            [
                AgentDecision(
                    action="tool_call",
                    tool_name="search_policies",
                    arguments={"query": "How long does a refund take?"},
                ),
                AgentDecision(
                    action="final_response",
                    response="Refunds take 5 to 7 business days per PayLite_Refund_Policy.md.",
                ),
            ]
        )
        agent.llm_client = llm_policy
        res_policy = await agent.run(
            user_message="How long does a refund take?",
            conversation=conv_manager.get_history(conv.conversation_id, auth),
            auth=auth,
        )
        assert res_policy.success is True
        assert [t.tool_name for t in res_policy.tool_calls] == ["search_policies"]
        assert len(res_policy.citations) == 1
        assert res_policy.citations[0].source == "PayLite_Refund_Policy.md"

        # 3. Specific payment status -> get_payment_status
        llm_pay = SequenceLLMClient(
            [
                AgentDecision(
                    action="tool_call",
                    tool_name="get_payment_status",
                    arguments={"payment_id": "a1000000-0000-4000-8000-000000000001"},
                ),
                AgentDecision(action="final_response", response="Payment is CAPTURED."),
            ]
        )
        agent.llm_client = llm_pay
        res_pay = await agent.run(
            user_message="What is the status of payment a1000000-0000-4000-8000-000000000001?",
            conversation=conv_manager.get_or_create(None, auth),
            auth=auth,
        )
        assert [t.tool_name for t in res_pay.tool_calls] == ["get_payment_status"]

        # 4. Greeting -> no tool calls
        llm_greet = SequenceLLMClient(
            [AgentDecision(action="final_response", response="Hello! How can I help with PayLite today?")]
        )
        agent.llm_client = llm_greet
        res_greet = await agent.run(
            user_message="Hello",
            conversation=conv_manager.get_or_create(None, auth),
            auth=auth,
        )
        assert res_greet.tool_calls == []
        assert "Hello" in res_greet.message


@pytest.mark.asyncio
async def test_agent_multi_tool_and_missing_info(agent_env) -> None:
    mcp_client, conv_manager, auth = agent_env
    async with mcp_client:
        # Multi-tool: balance + recent payments
        llm_multi = SequenceLLMClient(
            [
                AgentDecision(action="tool_call", tool_name="get_balance", arguments={"currency": "INR"}),
                AgentDecision(
                    action="tool_call",
                    tool_name="list_recent_payments",
                    arguments={"limit": 1, "offset": 0},
                ),
                AgentDecision(
                    action="final_response",
                    response="Your INR balance is 2128.00 and your latest payment is AUTHORIZED (600.00 INR).",
                ),
            ]
        )
        agent = PayLiteAgent(llm_client=llm_multi, mcp_client=mcp_client, conversation_manager=conv_manager)
        res = await agent.run(
            user_message="What is my balance and latest payment?",
            conversation=conv_manager.get_or_create(None, auth),
            auth=auth,
        )
        assert res.success is True
        assert [t.tool_name for t in res.tool_calls] == ["get_balance", "list_recent_payments"]

        # Missing info -> asks user directly without calling tools
        agent.llm_client = SequenceLLMClient(
            [AgentDecision(action="final_response", response="Please provide the payment ID you want to check.")]
        )
        res_ask = await agent.run(
            user_message="Check payment status",
            conversation=conv_manager.get_or_create(None, auth),
            auth=auth,
        )
        assert res_ask.tool_calls == []
        assert "payment ID" in res_ask.message


@pytest.mark.asyncio
async def test_agent_rejects_unknown_tools_malformed_args_and_loop_limit(agent_env) -> None:
    mcp_client, conv_manager, auth = agent_env
    async with mcp_client:
        # Unknown tool rejected
        agent = PayLiteAgent(
            llm_client=SequenceLLMClient(
                [AgentDecision(action="tool_call", tool_name="hack_system", arguments={})]
            ),
            mcp_client=mcp_client,
            conversation_manager=conv_manager,
        )
        res_unknown = await agent.run(
            user_message="Hack",
            conversation=conv_manager.get_or_create(None, auth),
            auth=auth,
        )
        assert res_unknown.success is False
        assert res_unknown.error_code == "INVALID_TOOL_CALL"
        assert res_unknown.tool_calls == []

        # Malformed args rejected
        agent.llm_client = SequenceLLMClient(
            [AgentDecision(action="tool_call", tool_name="get_payment_status", arguments={})]
        )
        res_bad_args = await agent.run(
            user_message="Check status",
            conversation=conv_manager.get_or_create(None, auth),
            auth=auth,
        )
        assert res_bad_args.success is False
        assert res_bad_args.error_code == "INVALID_TOOL_CALL"

        # Exceeding max_tool_calls stops cleanly
        agent_limited = PayLiteAgent(
            llm_client=SequenceLLMClient(
                [
                    AgentDecision(action="tool_call", tool_name="get_balance", arguments={"currency": "INR"}),
                    AgentDecision(action="tool_call", tool_name="get_balance", arguments={"currency": "USD"}),
                    AgentDecision(action="tool_call", tool_name="list_recent_payments", arguments={"limit": 1}),
                ]
            ),
            mcp_client=mcp_client,
            conversation_manager=conv_manager,
            max_tool_calls=2,
        )
        res_limit = await agent_limited.run(
            user_message="Do everything",
            conversation=conv_manager.get_or_create(None, auth),
            auth=auth,
        )
        assert res_limit.success is False
        assert res_limit.error_code == "MAX_TOOL_CALLS_REACHED"
        assert len(res_limit.tool_calls) == 2


@pytest.mark.asyncio
async def test_agent_stops_duplicate_call_synthesizes_final_response_and_preserves_citations(
    agent_env,
) -> None:
    mcp_client, conv_manager, auth = agent_env
    async with mcp_client:
        # LLM attempts to repeat equivalent search_policies call; agent stops duplicate and uses FinalAgentResponse.
        llm = SequenceLLMClient(
            [
                AgentDecision(
                    action="tool_call",
                    tool_name="search_policies",
                    arguments={"query": "refund policy"},
                ),
                AgentDecision(
                    action="tool_call",
                    tool_name="search_policies",
                    arguments={"query": "  What is Refund Policy? "},
                ),
                FinalAgentResponse(
                    response="Approved refunds take 5 to 7 business days.",
                    cited_sources=[1],
                ),
            ]
        )
        agent = PayLiteAgent(llm_client=llm, mcp_client=mcp_client, conversation_manager=conv_manager)
        conv = conv_manager.get_or_create(None, auth)
        res = await agent.run(user_message="what is refund policy?", conversation=conv, auth=auth)

        assert res.success is True
        assert [t.tool_name for t in res.tool_calls] == ["search_policies"]
        assert "5 to 7 business days" in res.message
        assert len(res.citations) == 1
        assert res.citations[0].source == "PayLite_Refund_Policy.md"
        assert llm.schemas[-1] is FinalAgentResponse


@pytest.mark.asyncio
async def test_agent_allows_distinct_queries_and_preserves_prior_results_on_later_failure(
    agent_env,
) -> None:
    mcp_client, conv_manager, auth = agent_env
    async with mcp_client:
        # Distinct queries are NOT blocked; later failing tool preserves earlier search_policies citations.
        llm = SequenceLLMClient(
            [
                AgentDecision(
                    action="tool_call",
                    tool_name="search_policies",
                    arguments={"query": "settlement charges"},
                ),
                AgentDecision(
                    action="tool_call",
                    tool_name="search_policies",
                    arguments={"query": "refund policy"},
                ),
                AgentDecision(
                    action="tool_call",
                    tool_name="get_payment_status",
                    arguments={"payment_id": "00000000-0000-4000-8000-000000000999"},
                ),
                FinalAgentResponse(
                    response="Policy details retrieved, though payment status lookup failed (not found).",
                    cited_sources=[1],
                ),
            ]
        )
        agent = PayLiteAgent(llm_client=llm, mcp_client=mcp_client, conversation_manager=conv_manager)
        conv = conv_manager.get_or_create(None, auth)
        res = await agent.run(
            user_message="Tell me settlement charges, refund policy, and check missing payment.",
            conversation=conv,
            auth=auth,
        )

        assert res.success is False
        assert [t.tool_name for t in res.tool_calls] == [
            "search_policies",
            "search_policies",
            "get_payment_status",
        ]
        assert [t.status for t in res.tool_calls] == ["success", "success", "error"]
        assert len(res.citations) == 1
        assert "Policy details retrieved" in res.message


@pytest.mark.asyncio
async def test_agent_handles_mid_turn_tool_exception_and_empty_synthesis_failure(
    agent_env,
) -> None:
    mcp_client, conv_manager, auth = agent_env

    class FlakyMCPClient:
        def __init__(self, inner) -> None:
            self._inner = inner
            self._calls = 0

        async def list_tools(self, **kwargs):
            return await self._inner.list_tools(**kwargs)

        async def call_tool(self, name: str, arguments=None):
            self._calls += 1
            if self._calls == 2:
                raise MCPToolExecutionError("Tool timed out")
            return await self._inner.call_tool(name, arguments)

    async with mcp_client:
        flaky = FlakyMCPClient(mcp_client)
        agent = PayLiteAgent(
            llm_client=SequenceLLMClient(
                [
                    AgentDecision(
                        action="tool_call",
                        tool_name="search_policies",
                        arguments={"query": "refund policy"},
                    ),
                    AgentDecision(
                        action="tool_call",
                        tool_name="get_balance",
                        arguments={"currency": "INR"},
                    ),
                    FinalAgentResponse(
                        response="Refunds take 5 to 7 business days; balance lookup timed out.",
                        cited_sources=[1],
                    ),
                ]
            ),
            mcp_client=flaky,
            conversation_manager=conv_manager,
        )
        res = await agent.run(
            user_message="Refund policy and balance?",
            conversation=conv_manager.get_or_create(None, auth),
            auth=auth,
        )
        assert res.success is False
        assert res.error_code == "MCP_TOOL_EXECUTION_ERROR"
        assert [t.status for t in res.tool_calls] == ["success", "error"]
        assert len(res.citations) == 1
        assert "balance lookup timed out" in res.message

        # Empty final synthesis fails cleanly instead of returning Operation could not be completed.
        agent_empty = PayLiteAgent(
            llm_client=SequenceLLMClient(
                [
                    AgentDecision(
                        action="tool_call",
                        tool_name="search_policies",
                        arguments={"query": "settlement charges"},
                    ),
                    AgentDecision(
                        action="tool_call",
                        tool_name="search_policies",
                        arguments={"query": "settlement charges"},
                    ),
                    FinalAgentResponse(response="   ", cited_sources=[]),
                ]
            ),
            mcp_client=mcp_client,
            conversation_manager=conv_manager,
        )
        conv_empty = conv_manager.get_or_create(None, auth)
        res_empty = await agent_empty.run(
            user_message="what is settlement charges?",
            conversation=conv_empty,
            auth=auth,
        )
        assert res_empty.success is False
        assert res_empty.error_code == "FINAL_RESPONSE_GENERATION_FAILED"
        assert "Operation could not be completed" not in res_empty.message
        assert conv_manager.get_history(conv_empty.conversation_id, auth).messages == []


@pytest.mark.asyncio
async def test_agent_supports_non_paylite_knowledge_base_and_mixed_domain_conversations(
    tmp_path: Path,
) -> None:
    tools_dir = tmp_path / "tools"
    tools_dir.mkdir(parents=True, exist_ok=True)
    for name in ("mock_payments.json", "mock_ledger.json", "mock_invoices.json"):
        shutil.copy2(ROOT_TOOLS / name, tools_dir / name)

    class MultiDomainRetrievalStub:
        def __init__(self) -> None:
            self.queries: list[str] = []

        def query(self, question: str) -> RAGQueryResponse:
            raise AssertionError("query() should not be called inside agent_retrieval_only_scope")

        def retrieve_evidence(self, question: str) -> RAGRetrievalResult:
            self.queries.append(question)
            q_lower = question.lower()
            if "refund" in q_lower:
                return RAGRetrievalResult(
                    question=question,
                    has_evidence=True,
                    results=[
                        RetrievedEvidence(
                            text="Customers will not be charged a separate refund-request fee.",
                            source="PayLite_Refund_Policy.md",
                            chunk_id="c0b59e8ec8802434_c0010",
                            citation="CIT-001",
                            source_reference=1,
                            page_number=None,
                            page=None,
                        )
                    ],
                    citations=[
                        Citation(
                            source="PayLite_Refund_Policy.md",
                            page_number=None,
                            chunk_id="c0b59e8ec8802434_c0010",
                            source_reference=1,
                        )
                    ],
                    retrieval=RetrievalSummary(retrieved_chunks=5, reranked_chunks=1),
                    status=QueryStatus.SUCCESS,
                )
            if "precinct" in q_lower or "voter" in q_lower:
                return RAGRetrievalResult(
                    question=question,
                    has_evidence=True,
                    results=[
                        RetrievedEvidence(
                            text="Urban precincts: 300 to 1,500 registered voters; consolidated cap: 3,000.",
                            source="WVCode-§3.pdf",
                            chunk_id="14bca1544335089f_c0020",
                            citation="CIT-001",
                            source_reference=1,
                            page_number=8,
                            page=8,
                        )
                    ],
                    citations=[
                        Citation(
                            source="WVCode-§3.pdf",
                            page_number=8,
                            chunk_id="14bca1544335089f_c0020",
                            source_reference=1,
                        )
                    ],
                    retrieval=RetrievalSummary(retrieved_chunks=10, reranked_chunks=1),
                    status=QueryStatus.SUCCESS,
                )
            return RAGRetrievalResult(
                question=question,
                has_evidence=False,
                results=[],
                citations=[],
                retrieval=RetrievalSummary(retrieved_chunks=0, reranked_chunks=0),
                status=QueryStatus.INSUFFICIENT_CONTEXT,
            )

    auth = make_auth_context(MERCHANT_1_ID)
    stub = MultiDomainRetrievalStub()
    deps = MCPDependencies(
        settings=Settings(mock_data_dir=tools_dir),
        query_service=stub,
        payment_client=MockPaymentClient(tools_dir / "mock_payments.json"),
        ledger_client=MockLedgerClient(tools_dir / "mock_ledger.json"),
        auth_provider=StaticAuthContextProvider(auth),
    )
    server = create_mcp_server(deps=deps)
    mcp_client = PayLiteMCPClient(transport="in_memory", server=server)
    conv_manager = InMemoryConversationManager(history_limit=20)

    # Verify prompts and MCP tool description do not restrict search_policies to PayLite topics only.
    assert "knowledge base" in AGENT_SYSTEM_PROMPT.lower()
    assert "knowledge base" in FINAL_SYNTHESIS_SYSTEM_PROMPT.lower()

    async with mcp_client:
        tools = await mcp_client.list_tools()
        search_tool = next(t for t in tools if t.name == "search_policies")
        assert "knowledge base" in search_tool.description.lower()

        # Mixed-domain conversation: Turn 1 (PayLite) -> Turn 2 (WVCode) -> Turn 3 (unindexed)
        llm = SequenceLLMClient(
            [
                AgentDecision(
                    action="tool_call",
                    tool_name="search_policies",
                    arguments={"query": "refund fee"},
                ),
                AgentDecision(
                    action="final_response",
                    response="Customers are not charged a separate refund-request fee.",
                    cited_sources=[1],
                ),
                AgentDecision(
                    action="tool_call",
                    tool_name="search_policies",
                    arguments={"query": "urban rural election precinct voter limits"},
                ),
                AgentDecision(
                    action="final_response",
                    response="Urban precincts allow 300-1,500 registered voters (consolidated cap 3,000).",
                    cited_sources=[1],
                ),
                AgentDecision(
                    action="tool_call",
                    tool_name="search_policies",
                    arguments={"query": "boeing 747 cruising speed"},
                ),
                AgentDecision(
                    action="final_response",
                    response="The indexed knowledge base does not contain enough information to answer that question.",
                    cited_sources=[],
                ),
            ]
        )
        agent = PayLiteAgent(llm_client=llm, mcp_client=mcp_client, conversation_manager=conv_manager)
        conv = conv_manager.get_or_create(None, auth)

        r1 = await agent.run(
            user_message="Are customers charged a fee when requesting a refund?",
            conversation=conv,
            auth=auth,
        )
        assert r1.success is True
        assert [t.tool_name for t in r1.tool_calls] == ["search_policies"]
        assert r1.citations[0].source == "PayLite_Refund_Policy.md"

        r2 = await agent.run(
            user_message="What are the voter limits for election precincts?",
            conversation=conv_manager.get_history(conv.conversation_id, auth),
            auth=auth,
        )
        assert r2.success is True
        assert [t.tool_name for t in r2.tool_calls] == ["search_policies"]
        assert r2.citations[0].source == "WVCode-§3.pdf"
        assert r2.citations[0].page_number == 8
        # Verify unescaped <retrieved_evidence> block was included for the agent LLM.
        assert any(
            "<retrieved_evidence>" in m.get("content", "") and "WVCode-§3.pdf" in m.get("content", "")
            for m in llm.last_messages
        )

        r3 = await agent.run(
            user_message="What is the cruising speed of a Boeing 747?",
            conversation=conv_manager.get_history(conv.conversation_id, auth),
            auth=auth,
        )
        assert r3.success is True
        assert [t.tool_name for t in r3.tool_calls] == ["search_policies"]
        assert r3.citations == []
        assert "knowledge base" in r3.message.lower()
        assert len(stub.queries) == 3
