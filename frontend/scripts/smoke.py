"""Optional UI smoke test; start Vite first. Uses mock HTTP responses only."""
import base64, json, os, time
from playwright.sync_api import sync_playwright, expect
base=os.environ.get("PAYLITE_UI_URL","http://127.0.0.1:5173")
merchant="30fc7260-8ad7-4a47-b903-6711f1cbe101"
payment="45000000-0000-4000-8000-000000000001"
invoice="45000000-0000-4000-8000-000000000002"
account="45000000-0000-4000-8000-000000000003"
now="2026-12-16T00:00:00Z"
perms="USER_MANAGE PAYMENT_CREATE PAYMENT_READ PAYMENT_CANCEL REFUND_CREATE LEDGER_READ INVOICE_CREATE INVOICE_READ INVOICE_UPDATE INVOICE_SEND INVOICE_CANCEL ASSISTANT_USE".split()
def enc(o):return base64.urlsafe_b64encode(json.dumps(o).encode()).decode().rstrip("=")
def token(role="MERCHANT_ADMIN"):
    grants=perms if role=="MERCHANT_ADMIN" else ["PAYMENT_CREATE","PAYMENT_READ","INVOICE_CREATE","INVOICE_READ","ASSISTANT_USE"]
    return enc({"alg":"RS256"})+"."+enc({"merchantId":merchant,"userId":merchant,"role":role,"permissions":grants,"exp":int(time.time())+300})+".mock"
def page_of(items):return {"content":items,"page":0,"size":10,"totalElements":len(items),"totalPages":1,"first":True,"last":True}
def pay(status="CREATED"):return {"paymentId":payment,"merchantReference":"TEST-1","amount":1000,"currency":"INR","method":"CARD","status":status,"createdAt":now,"updatedAt":now,"merchantId":merchant,"fee":20}
item={"itemName":"Service","quantity":1,"unitPrice":1000,"lineTotal":1000}
def inv(status="DRAFT"):return {"id":invoice,"customerName":"Example Customer","customerEmail":"customer@example.test","currency":"INR","dueDate":"2027-01-01","status":status,"subtotal":1000,"taxRate":0,"taxAmount":0,"total":1000,"totalInr":1000,"exchangeRateWarning":False,"paymentFailureCode":None,"paymentId":None,"createdAt":now,"items":[item]}
def acct():return {"id":account,"merchantId":merchant,"accountName":"Merchant INR","accountType":"MERCHANT_PAYABLE","normalBalance":"CREDIT","currency":"INR","status":"ACTIVE","createdAt":now}
with sync_playwright() as p:
    browser=p.chromium.launch(executable_path=os.environ.get("CHROMIUM_PATH"),args=["--no-sandbox"])
    page=browser.new_page(viewport={"width":1440,"height":900})
    errors=[]; page.on("pageerror",lambda e:errors.append(str(e)))
    current={"payment":"CREATED","invoice":"DRAFT","role":"MERCHANT_ADMIN"}
    def handle(route):
        req=route.request; path=req.url.split("/gateway/",1)[1].split("?")[0]; m=req.method
        body=req.post_data_json if req.post_data else None
        if "/auth/browser/" in path:
            assert req.headers.get("x-paylite-browser")=="1"
            if path.endswith("/login"): current["loggedIn"]=True
            if not current.get("loggedIn"): return route.fulfill(status=401, json={"code":"INVALID_REFRESH_TOKEN"})
            if path.endswith("/logout"):
                current["loggedIn"]=False
                return route.fulfill(status=204)
            if path.endswith("/activity"): return route.fulfill(status=204)
            out={"accessToken":token(current["role"]),"sessionRef":"test","idleRemainingMs":900000,
                 "absoluteRemainingMs":36000000,"idleTimeoutMs":900000,"tokenType":"Bearer","expiresIn":300}
        elif "public/payment-links/" in path:
            assert not req.headers.get("authorization")
            if m=="POST":
                assert body["method"]=="CARD" and isinstance(body["expiryYear"],str) and "cardNumber" in body
                current["invoice"]="PAID";out={"status":"CAPTURED","code":None,"paymentId":payment}
            else:out=inv("SENT")
        else:
            assert req.headers.get("authorization","").startswith("Bearer ")
            if path=="payments/api/payments":
                if m=="POST":
                    assert req.headers.get("idempotency-key") and body["amount"]==1000
                    out=pay()
                else:out=page_of([pay(current["payment"])])
            elif path.endswith("/confirm"):
                assert body["card"]["number"]=="4111111111111111" and req.headers.get("idempotency-key")
                current["payment"]="CAPTURED";out=pay("CAPTURED")
            elif path=="payments/api/payments/"+payment:out=pay(current["payment"])
            elif path=="invoices/api/invoices":
                if m=="POST":
                    assert body["items"][0]["itemName"]=="Service";out=inv()
                else:out=page_of([inv(current["invoice"])])
            elif path.endswith("/send"):
                current["invoice"]="SENT";out={"invoice":inv("SENT"),"paymentUrl":"http://localhost:8086/api/public/payment-links/TEST-TOKEN","linkCreatedAt":now}
            elif path=="invoices/api/invoices/"+invoice:out=inv(current["invoice"])
            elif path.endswith("/accounts"):out=page_of([acct()])
            elif path.endswith("/balance"):out={"accountId":account,"currency":"INR","normalBalance":"CREDIT","balance":980,"asOf":now}
            elif path.endswith("/statement"):out=page_of([{"entryId":account,"transactionId":payment,"transactionType":"CAPTURE","referenceId":"TEST-1","entryType":"CREDIT","amount":980,"currency":"INR","createdAt":now}])
            elif path.endswith("/accounts/"+account):out=acct()
            elif path.endswith("/chat"):out={"success":True,"conversation_id":account,"message":"Refund policy citation","tool_calls":[],"citations":[{"source":"Refund policy","chunk_id":"test","source_reference":1}]}
            else: return route.fulfill(status=404,json={"code":"UNMOCKED","detail":path})
        route.fulfill(status=200,json=out)
    page.route("**/gateway/**",handle)
    page.on("dialog",lambda d:d.accept())
    page.goto(base+"/ledger");expect(page.get_by_role("heading",name="Sign in")).to_be_visible()
    page.get_by_label("Email",exact=True).fill("admin@example.test");page.get_by_label("Password",exact=True).fill("mock-password");page.get_by_role("button",name="Sign in").click()
    expect(page.get_by_role("heading",name="Overview")).to_be_visible();expect(page.get_by_text("₹980.00")).to_be_visible()
    page.reload()
    expect(page.get_by_role("heading",name="Overview")).to_be_visible()
    if os.environ.get("SCREENSHOT"):page.screenshot(path=os.environ["SCREENSHOT"])
    page.get_by_role("link",name="Payments",exact=False).first.click()
    expect(page.get_by_role("heading",name="Payment history")).to_be_visible()
    expect(page.get_by_text("+ New payment",exact=True)).to_have_count(0)
    page.get_by_role("link",name="View →").click()
    expect(page.get_by_role("heading",name="Payment details")).to_be_visible();page.get_by_role("button",name="Confirm payment").click();expect(page.get_by_text("CAPTURED",exact=True)).to_be_visible()
    page.get_by_role("link",name="Invoices",exact=False).first.click();page.get_by_role("link",name="+ New invoice").click()
    page.get_by_label("Customer name").fill("Example Customer");page.get_by_label("Customer email").fill("customer@example.test");page.get_by_label("Item name").fill("Service");page.get_by_label("Unit price").fill("1000");page.get_by_role("button",name="Create draft").click()
    page.get_by_role("button",name="Send & create link").click();expect(page.get_by_label("Payment link")).to_have_value(base+"/pay/TEST-TOKEN")
    page.get_by_role("link",name="Wallet & ledger").click();page.get_by_role("link",name="Balance & statement").click();expect(page.get_by_text("₹980.00").first).to_be_visible()
    page.get_by_role("link",name="AI assistant").click();page.get_by_label("Message",exact=True).fill("Refund policy?");page.get_by_role("button",name="Send",exact=True).click();expect(page.get_by_text("Refund policy citation")).to_be_visible();expect(page.get_by_text("Refund policy · test")).to_be_visible()
    page.get_by_role("button",name="Sign out").click();expect(page.get_by_role("heading",name="Sign in")).to_be_visible()
    page.goto(base+"/pay/TEST-TOKEN");expect(page.get_by_role("heading",name="Secure test checkout")).to_be_visible();page.get_by_role("button",name="Pay ₹1,000.00").click();expect(page.get_by_text("Payment captured successfully.",exact=False)).to_be_visible()
    current["role"]="MERCHANT_STAFF";page.goto(base+"/login");page.get_by_label("Email",exact=True).fill("staff@example.test");page.get_by_label("Password",exact=True).fill("mock-password");page.get_by_role("button",name="Sign in").click();expect(page.get_by_role("heading",name="Overview")).to_be_visible()
    expect(page.get_by_role("link",name="Wallet & ledger")).to_have_count(0)
    assert not errors,errors
    browser.close()
    print("PASS: mock login, dashboard, payment history/confirm, invoice create/send, ledger statement, assistant citation, logout, public checkout, staff navigation.")
