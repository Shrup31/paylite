import { useState, useRef } from "react";
import { request, id, newKey, type Assistant } from "./api";
import { Heading, Panel, ErrorNote, money, date } from "./common";
type Message = {
  role: string;
  content: string;
  citations?: Assistant["ChatCitation"][];
  tools?: Assistant["ToolCallSummary"][];
};
export function Chat() {
  const [conversation, setConversation] = useState(""),
    [messages, setMessages] = useState<Message[]>([]),
    [input, setInput] = useState(""),
    [pending, setPending] = useState<Assistant["PendingRefundSummary"] | null>(
      null,
    ),
    [busy, setBusy] = useState(false),
    [error, setError] = useState<unknown>(null),
    [historyId, setHistoryId] = useState(""),
    [historyPending, setHistoryPending] = useState(false);
  const retry = useRef<{ text: string; key: string } | null>(null),
    lock = useRef(false);
  const [excerpts, setExcerpts] = useState<
    Assistant["PolicySearchResponse"]["results"] | null
  >(null);
  async function searchPolicies() {
    if (lock.current || !input.trim() || pending || historyPending) return;
    lock.current = true;
    setBusy(true);
    setError(null);
    setExcerpts(null);
    try {
      const result = await request<Assistant["PolicySearchResponse"]>(
        "assistant",
        "/api/v1/rag/search",
        { method: "POST", body: { question: input.trim() } },
      );
      setExcerpts(result.results);
    } catch (e) {
      setError(e);
    } finally {
      lock.current = false;
      setBusy(false);
    }
  }
  async function send(text: string) {
    if (!text.trim() || lock.current) return;
    lock.current = true;
    setBusy(true);
    setError(null);
    setExcerpts(null);
    const key = retry.current?.text === text ? retry.current.key : newKey();
    retry.current = { text, key };
    try {
      const r = await request<Assistant["ChatResponse"]>(
        "assistant",
        "/api/v1/chat",
        {
          method: "POST",
          key,
          body: {
            message: text,
            conversation_id: conversation || undefined,
          } satisfies Assistant["ChatRequest"],
        },
      );
      setConversation(r.conversation_id);
      setMessages((old) => [
        ...old,
        { role: "user", content: text },
        {
          role: "assistant",
          content: r.message,
          citations: r.citations,
          tools: r.tool_calls,
        },
      ]);
      setPending(r.pending_refund || null);
      setHistoryPending(false);
      setInput("");
      retry.current = null;
    } catch (e) {
      setError(e);
    } finally {
      lock.current = false;
      setBusy(false);
    }
  }
  async function history() {
    if (lock.current || !historyId.trim()) return;
    lock.current = true;
    setBusy(true);
    setError(null);
    try {
      const r = await request<Assistant["ChatHistoryResponse"]>(
        "assistant",
        "/api/v1/chat/history/" + id(historyId.trim()),
      );
      setConversation(r.conversation_id);
      setExcerpts(null);
      setInput("");
      setMessages(
        r.messages.map((m) => ({ role: m.role, content: m.content })),
      );
      setPending(null);
      setHistoryPending(r.has_pending_refund);
      retry.current = null;
      if (r.has_pending_refund)
        setError(
          new Error(
            "A refund is pending on the server. Cancel it or start a new conversation; history does not include the amount for safe confirmation.",
          ),
        );
    } catch (e) {
      setError(e);
    } finally {
      lock.current = false;
      setBusy(false);
    }
  }
  return (
    <>
      <Heading
        title="AI assistant"
        description="Ask about PayLite policies, payments and balances."
        action={
          <button
            disabled={busy || !!pending}
            onClick={() => {
              setConversation("");
              setMessages([]);
              setExcerpts(null);
              setInput("");
              setPending(null);
              setHistoryPending(false);
              setError(null);
              retry.current = null;
            }}
          >
            New conversation
          </button>
        }
      />
      <Panel title="Merchant assistant">
        <div className="warning">
          Payment and balance tools use simulated data. Use only test details.
          Search policies to read source excerpts without the language model.
        </div>
        <div className="chat-log" aria-live="polite">
          {messages.length === 0 ? (
            <div className="chat-empty">
              <h2>How can I help?</h2>
              <p>Ask about a payment, payout policy or account balance.</p>
              <div className="actions">
                {[
                  "When do I get my money?",
                  "What is my wallet balance?",
                  "Explain the refund policy",
                ].map((t) => (
                  <button disabled={busy} key={t} onClick={() => send(t)}>
                    {t}
                  </button>
                ))}
              </div>
            </div>
          ) : (
            messages.map((m, i) => (
              <div
                className={"message " + (m.role === "user" ? "mine" : "theirs")}
                key={i}
              >
                <small>{m.role === "user" ? "You" : m.role}</small>
                <p>{m.content}</p>
                {!!m.citations?.length && (
                  <div className="citations">
                    <strong>Sources</strong>
                    {m.citations.map((c, j) => (
                      <p key={j}>
                        {c.source}
                        {c.page_number ? " · Page " + c.page_number : ""} ·{" "}
                        {c.chunk_id}
                      </p>
                    ))}
                  </div>
                )}
                {!!m.tools?.length && (
                  <div className="citations">
                    {m.tools.map((t, j) => (
                      <p key={j}>
                        {t.tool_name} · {t.status}
                      </p>
                    ))}
                  </div>
                )}
              </div>
            ))
          )}
        </div>
        {pending && (
          <div className="warning">
            <h3>Refund confirmation required</h3>
            <p>
              {money(pending.amount, pending.currency)} · {pending.refund_type}
            </p>
            <p>Payment {pending.payment_id}</p>
            <p>Expires {date(pending.expires_at)}</p>
            <div className="actions">
              <button
                className="primary"
                disabled={busy || Date.parse(pending.expires_at) <= Date.now()}
                onClick={() => {
                  if (window.confirm("Confirm this exact simulated refund?"))
                    void send("Confirm");
                }}
              >
                Confirm refund
              </button>
              <button disabled={busy} onClick={() => send("Cancel")}>
                Cancel refund
              </button>
            </div>
          </div>
        )}
        {historyPending && (
          <div className="warning">
            Refund details unavailable in restored history.{" "}
            <button disabled={busy} onClick={() => send("Cancel")}>
              Cancel pending refund
            </button>
          </div>
        )}
        <ErrorNote error={error} />
        <form
          className="chat-compose"
          onSubmit={(e) => {
            e.preventDefault();
            if (!pending && !historyPending) void send(input);
          }}
        >
          <input
            aria-label="Message"
            value={input}
            onChange={(e) => setInput(e.target.value)}
            placeholder="Ask PayLite…"
            disabled={busy || !!pending || historyPending}
            maxLength={2000}
          />
          <button
            className="primary"
            disabled={busy || !input.trim() || !!pending || historyPending}
          >
            {busy ? "Working…" : "Send"}
          </button>
        </form>
        <button
          type="button"
          onClick={searchPolicies}
          disabled={busy || !input.trim() || !!pending || historyPending}
        >
          Search policies
        </button>
        {excerpts && (
          <section aria-live="polite">
            <h3>Policy excerpts</h3>
            {excerpts.length === 0 && <p>No matching policy excerpts found.</p>}
            {excerpts.map((item) => (
              <details key={item.chunk_id} open={item === excerpts[0]}>
                <summary>
                  {item.source}
                  {item.page_number ? " · Page " + item.page_number : ""} ·{" "}
                  {item.chunk_id}
                </summary>
                <p style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}>
                  {item.text}
                </p>
              </details>
            ))}
          </section>
        )}
        {conversation && (
          <p className="muted mono">Conversation ID: {conversation}</p>
        )}
      </Panel>
      <Panel title="Open previous conversation">
        <div className="actions">
          <input
            aria-label="Conversation UUID"
            value={historyId}
            onChange={(e) => setHistoryId(e.target.value)}
            placeholder="Conversation UUID"
          />
          <button disabled={busy || !!pending} onClick={history}>
            Load history
          </button>
        </div>
      </Panel>
    </>
  );
}
