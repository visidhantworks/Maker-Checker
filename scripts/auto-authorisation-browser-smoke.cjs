const assert = require("node:assert/strict");
const path = require("node:path");
const fs = require("node:fs");
const { chromium } = require(process.env.PLAYWRIGHT_MODULE || "playwright");

async function run() {
  if (process.env.LOAD_TEST_ISOLATED !== "yes" || !process.env.DEMO_PASSWORD || !process.env.DEMO_PIN) {
    throw new Error("An isolated demo database, DEMO_PASSWORD and DEMO_PIN are required");
  }
  const base = process.argv[2] || "http://localhost:8087";
  const url = new URL(base);
  if (!["localhost", "127.0.0.1"].includes(url.hostname) || url.port === "8083") throw new Error("Use the isolated local test app, not the main app");
  const output = process.argv[3] || "/private/tmp/mc-auto-browser";
  fs.mkdirSync(output, { recursive: true });
  const browser = await chromium.launch({ headless: true, executablePath: process.env.CHROME_EXECUTABLE || undefined });
  try {
    const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } });
    const errors = [];
    page.on("pageerror", (error) => errors.push(error.message));
    await page.goto(base);
    await page.locator("#username").fill("TEST_MAKER_001");
    await page.locator("#password").fill(process.env.DEMO_PASSWORD);
    await page.locator("#login-form button").click();
    await page.locator("#workspace").waitFor({ state: "visible" });
    await page.locator('[data-view="submit"]').click();
    const reference = `AUTO-BROWSER-${Date.now()}`;
    await page.locator("#service-id").fill(process.env.DEMO_SERVICE_ID || "1");
    await page.locator("#account-id").fill(process.env.DEMO_ACCOUNT_ID || "1");
    await page.locator("#business-ref").fill(reference);
    await page.locator("#amount").fill(process.env.DEMO_AMOUNT || "100.00");
    const otpIssued = page.waitForResponse((response) => /\/api\/confirmations\/\d+\/otp$/.test(response.url()));
    await page.locator("#submit-form button").click();
    const issued = await (await otpIssued).json();
    assert.equal(issued.code, "OTP_ISSUED");
    assert.match(issued.demoOtp, /^\d{6}$/);
    await page.locator("#otp-field").waitFor({ state: "visible" });
    assert.equal(await page.locator("#tpin-panel").isVisible(), false);
    await page.locator("#verify-button").click();
    await page.locator("#confirm-error").filter({ hasText: "OTP is required" }).waitFor();
    assert.equal(await page.locator("#tpin-panel").isVisible(), false);
    await page.locator("#otp").fill(issued.demoOtp);
    await page.locator("#verify-button").click();
    await page.locator("#tpin-panel").waitFor({ state: "visible" });
    const notCreated = await page.evaluate(async (reference) => {
      const result = await fetch("/api/workspace/requests", { headers: { "X-Session-Id": sessionStorage.getItem("mcSessionId") } });
      return (await result.json()).every((row) => row.BUSINESS_REF !== reference);
    }, reference);
    assert.equal(notCreated, true);
    await page.locator("#tpin").fill(process.env.DEMO_PIN);
    const executed = page.waitForResponse((response) => /\/api\/confirmations\/\d+\/stage-two$/.test(response.url()));
    await page.locator("#tpin-panel button").click();
    const response = await executed;
    assert.equal(response.status(), 200);
    const submitted = await response.json();
    assert.equal(submitted.status, "A");
    assert.ok(submitted.serverProof);
    await page.locator("#confirm-dialog").waitFor({ state: "hidden" });
    await page.locator("#notice").filter({ hasText: "automatically authorised" }).waitFor();
    await page.locator('[data-view="requests"]').click();
    const row = page.locator("#request-body tr").filter({ hasText: reference });
    await row.waitFor();
    await row.getByRole("button").click();
    await page.locator("#decision-history").filter({ hasText: "SYSTEM | A" }).waitFor();
    await page.locator("#request-detail").scrollIntoViewIfNeeded();
    await page.screenshot({ path: path.join(output, "automatic-approval-desktop.png") });
    await page.setViewportSize({ width: 390, height: 844 });
    await page.locator("#decision-history").scrollIntoViewIfNeeded();
    await page.screenshot({ path: path.join(output, "automatic-approval-mobile.png") });
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true);
    await page.locator("#logout").click();
    await page.locator("#login-screen").waitFor({ state: "visible" });
    assert.deepEqual(errors, []);
    const summary = { passed: true, authId: submitted.authId, checks: ["required demo OTP shown", "missing OTP blocked", "no request before TPIN", "browser salted PIN proof accepted", "automatic approval visible", "SYSTEM approval history", "desktop/mobile without overflow", "no page errors"] };
    fs.writeFileSync(path.join(output, "results.json"), JSON.stringify(summary, null, 2));
    console.log(JSON.stringify(summary));
  } finally { await browser.close(); }
}
run().catch((error) => { console.error(error); process.exitCode = 1; });
