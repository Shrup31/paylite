"""Run against an isolated local stack. Creates synthetic merchants and a payment."""
import os
import secrets
from playwright.sync_api import sync_playwright, expect

base = "http://127.0.0.1:5173"
admin = os.environ["PAYLITE_BOOTSTRAP_EMAIL"]
password = os.environ["PAYLITE_BOOTSTRAP_PASSWORD"]
suffix = secrets.token_hex(5)
email = f"owner{suffix}@example.com"
secret = secrets.token_hex(16)

with sync_playwright() as playwright:
    browser = playwright.chromium.launch(executable_path=os.getenv("CHROMIUM_PATH"))
    page = browser.new_page()
    page.set_default_timeout(10000)
    errors = []
    page.on("pageerror", lambda exc: errors.append(str(exc)))
    page.on("dialog", lambda dialog: dialog.accept())

    def post(path, body, token=None):
        headers = {"Authorization": "Bearer " + token} if token else {}
        response = page.request.post(base + "/gateway/" + path, data=body, headers=headers)
        assert response.ok, (response.status, response.text()[:400])
        return response.json()

    merchant = post("merchant/api/v1/merchants/register", {
        "merchantName": "Demo Store", "merchantEmail": f"shop{suffix}@example.com",
        "adminName": "Demo Owner", "adminEmail": email, "password": secret,
    })["merchantId"]
    admin_token = post("merchant/api/v1/auth/login", {"email": admin, "password": password})["accessToken"]
    post(f"merchant/api/v1/platform/merchants/{merchant}/approve", None, admin_token)
    post("ledger/api/v1/ledger/accounts", {"merchantId": merchant, "currency": "INR"}, admin_token)
    print("Merchant approved and account created")
    page.goto(base + "/login")
    page.get_by_label("Email", exact=True).fill(email)
    page.get_by_label("Password", exact=True).fill(secret)
    page.get_by_role("button", name="Sign in").click()
    page.get_by_role("link", name="+ Create invoice").click()
    for label, value in [("Customer name", "Test Customer"), ("Customer email", "test@example.com"),
                         ("Item name", "Service"), ("Unit price", "1000")]:
        page.get_by_label(label).fill(value)
    page.get_by_role("button", name="Create draft").click()
    with page.expect_download() as download:
        page.get_by_role("button", name="Download PDF").click()
    assert download.value.suggested_filename.startswith("INV-")
    assert download.value.path().read_bytes().startswith(b"%PDF")
    page.get_by_role("button", name="Send & create link").click()
    checkout = page.get_by_label("Payment link").input_value()
    assert checkout.startswith(base + "/pay/")
    print("Invoice sent")
    customer = browser.new_page()
    customer.on("dialog", lambda dialog: dialog.accept())
    customer.goto(checkout)
    with customer.expect_response("**/payments") as payment:
        customer.get_by_role("button", name="Pay ₹").click()
    assert payment.value.ok, payment.value.text()[:400]
    expect(customer.get_by_text("Payment captured successfully.", exact=False)).to_be_visible()
    page.get_by_role("link", name="Invoices").first.click()
    expect(page.get_by_role("table").get_by_text("PAID", exact=True)).to_be_visible()
    page.get_by_role("link", name="Wallet & ledger").click()
    page.get_by_role("link", name="Balance & statement").click()
    expect(page.locator(".big-amount")).to_have_text("₹1,156.40")
    expect(page.get_by_role("table").get_by_text("₹1,156.40")).to_be_visible()
    print("Invoice paid and ledger credit verified")
    page.get_by_role("link", name="AI assistant").click()
    page.get_by_label("Message", exact=True).fill("What is the refund policy?")
    if os.getenv("CHECK_OFFLINE_CHAT"):
        with page.expect_response("**/api/v1/chat") as reply:
            page.get_by_role("button", name="Send", exact=True).click()
        assert reply.value.status == 503, reply.value.text()[:300]
        expect(page.get_by_text("AI language model service", exact=False)).to_be_visible()
    page.get_by_role("button", name="Search policies").click()
    expect(page.locator("details").first).to_be_visible(timeout=60000)
    assert "refund" in page.locator("details").all_inner_texts()[0].lower()
    assert not errors, errors
    print("Policy search passed")
    browser.close()
