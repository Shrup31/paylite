import { useState } from "react";
import { Link, Navigate, useNavigate } from "react-router-dom";
import { request, id, type Merchant } from "./api";
import {
  useAuth,
  Field,
  Form,
  val,
  Panel,
  Heading,
  Load,
  useLoad,
  Table,
  Pager,
  Badge,
  Facts,
} from "./common";
function password(f: FormData) {
  const p = val(f, "password");
  if ([...p].length < 15 || new TextEncoder().encode(p).length > 72)
    throw new Error(
      "Password must have at least 15 characters and at most 72 UTF-8 bytes.",
    );
  return p;
}
export function Login() {
  const { user, enter } = useAuth();
  const nav = useNavigate();
  if (user) return <Navigate to="/dashboard" replace />;
  return (
    <div className="auth-shell">
      <div className="auth-hero">
        <div className="brand">
          Pay<span>Lite</span>
        </div>
        <h1>
          Payments made
          <br />
          manageable.
        </h1>
        <p>Invoices, payments and your ledger in one workspace.</p>
        <span className="demo-label">SIMULATED PAYMENTS ONLY</span>
      </div>
      <div className="auth-content">
        <Panel title="Sign in">
          <p className="muted">Use your registered PayLite account.</p>
          <Form
            label="Sign in"
            onSubmit={async (f) => {
              await enter({
                email: val(f, "email"),
                password: val(f, "password"),
              });
              nav("/dashboard");
            }}
          >
            <Field name="email" label="Email" type="email" />
            <Field name="password" label="Password" type="password" />
          </Form>
          <p className="muted">
            New merchant? <Link to="/register">Register your business</Link>
          </p>
        </Panel>
      </div>
    </div>
  );
}
export function Register() {
  const [result, setResult] = useState<
    Merchant["MerchantRegistrationResponse"] | null
  >(null);
  return (
    <div className="center-page">
      <Link className="brand" to="/login">
        Pay<span>Lite</span>
      </Link>
      <Panel title="Register your business">
        {result ? (
          <>
            <Badge value={result.status} />
            <p>
              Registration received. Share this merchant ID with your platform
              administrator for approval.
            </p>
            <Facts
              values={[
                ["Merchant", result.merchantName],
                ["Merchant ID", result.merchantId],
              ]}
            />
            <button
              onClick={() => navigator.clipboard.writeText(result.merchantId)}
            >
              Copy merchant ID
            </button>
            <Link to="/login">Back to login</Link>
          </>
        ) : (
          <Form
            label="Register"
            onSubmit={async (f) =>
              setResult(
                await request<Merchant["MerchantRegistrationResponse"]>(
                  "merchant",
                  "/api/v1/merchants/register",
                  {
                    method: "POST",
                    public: true,
                    body: {
                      merchantName: val(f, "merchantName"),
                      merchantEmail: val(f, "merchantEmail"),
                      adminName: val(f, "adminName"),
                      adminEmail: val(f, "adminEmail"),
                      password: password(f),
                    } satisfies Merchant["MerchantRegistrationRequest"],
                  },
                ),
              )
            }
          >
            <Field name="merchantName" label="Business name" />
            <Field name="merchantEmail" label="Business email" type="email" />
            <Field name="adminName" label="Administrator name" />
            <Field
              name="adminEmail"
              label="Administrator login email"
              type="email"
            />
            <Field
              name="password"
              label="Password (15+ characters)"
              type="password"
            />
          </Form>
        )}
        <Link to="/login">Already registered? Sign in</Link>
      </Panel>
    </div>
  );
}
export function MerchantAdmin() {
  const { can } = useAuth();
  const [result, setResult] = useState<
    Merchant["MerchantLifecycleResponse"] | null
  >(null);
  const actions = [
    ...(can("MERCHANT_APPROVE") ? ["approve", "reject"] : []),
    ...(can("MERCHANT_SUSPEND") ? ["suspend", "reactivate"] : []),
  ];
  return (
    <>
      <Heading
        title="Merchant administration"
        description="Review a merchant using the registration ID."
      />
      <Panel title="Change merchant status">
        <Form
          label="Apply status change"
          confirm="Apply this merchant lifecycle action?"
          onSubmit={async (f) =>
            setResult(
              await request<Merchant["MerchantLifecycleResponse"]>(
                "merchant",
                "/api/v1/platform/merchants/" +
                  id(val(f, "merchantId")) +
                  "/" +
                  val(f, "action"),
                { method: "POST" },
              ),
            )
          }
        >
          <Field name="merchantId" label="Merchant UUID" />
          <Field name="action" label="Action" options={actions} />
        </Form>
        {result && (
          <Facts
            values={[
              ["Merchant ID", result.merchantId],
              ["Status", <Badge value={result.status} />],
              ["Updated", result.updatedAt],
            ]}
          />
        )}
        <p className="muted">
          This backend version has no merchant listing endpoint. Use the ID
          returned by registration.
        </p>
      </Panel>
    </>
  );
}
export function Team() {
  const [page, setPage] = useState(0),
    [edit, setEdit] = useState<Merchant["UserView"] | null>(null);
  const state = useLoad(
    () =>
      request<Merchant["UserPage"]>("merchant", "/api/v1/users", {
        query: { page, size: 10 },
      }),
    [page],
  );
  return (
    <>
      <Heading
        title="Team"
        description="Manage people and their merchant roles."
      />
      <div className="two-col">
        <Panel title="Add team member">
          <Form
            label="Create user"
            after={state.reload}
            onSubmit={(f) =>
              request("merchant", "/api/v1/users", {
                method: "POST",
                body: {
                  fullName: val(f, "fullName"),
                  email: val(f, "email"),
                  password: password(f),
                  role: val(f, "role") as Merchant["UserRoleInput"],
                } satisfies Merchant["CreateUserRequest"],
              })
            }
          >
            <Field name="fullName" label="Full name" />
            <Field name="email" label="Email" type="email" />
            <Field
              name="password"
              label="Password (15+ characters)"
              type="password"
            />
            <Field
              name="role"
              label="Role"
              options={["MERCHANT_STAFF", "MERCHANT_ADMIN"]}
            />
          </Form>
        </Panel>
        {edit && (
          <Panel title="Edit member">
            <Form
              key={edit.userId}
              label="Update user"
              after={() => {
                setEdit(null);
                state.reload();
              }}
              onSubmit={(f) =>
                request("merchant", "/api/v1/users/" + id(edit.userId), {
                  method: "PATCH",
                  body: {
                    fullName: val(f, "fullName"),
                    email: val(f, "email"),
                    role: val(f, "role") as Merchant["UserRoleInput"],
                  } satisfies Merchant["UpdateUserRequest"],
                })
              }
            >
              <Field name="fullName" label="Full name" value={edit.fullName} />
              <Field
                name="email"
                label="Email"
                type="email"
                value={edit.email}
              />
              <Field
                name="role"
                label="Role"
                options={["MERCHANT_STAFF", "MERCHANT_ADMIN"]}
                value={edit.role}
              />
            </Form>
            <button onClick={() => setEdit(null)}>Close</button>
          </Panel>
        )}
      </div>
      <Panel title="Members">
        <Load state={state}>
          {(d) => (
            <>
              <Table
                headers={["Name", "Email", "Role", "Status", "Actions"]}
                rows={d.content.map((u) => [
                  u.fullName,
                  u.email,
                  u.role,
                  <Badge value={u.enabled ? "Enabled" : "Disabled"} />,
                  <div className="actions">
                    <button onClick={() => setEdit(u)}>Edit</button>
                    {u.enabled && (
                      <Form
                        label="Disable"
                        confirm={"Disable " + u.fullName + "?"}
                        after={state.reload}
                        onSubmit={() =>
                          request(
                            "merchant",
                            "/api/v1/users/" + id(u.userId) + "/disable",
                            { method: "POST" },
                          )
                        }
                      />
                    )}
                  </div>,
                ])}
              />
              <Pager page={page} total={d.totalPages} onChange={setPage} />
            </>
          )}
        </Load>
      </Panel>
    </>
  );
}
