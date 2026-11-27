const assert = require("node:assert/strict");
const { chromium } = require(process.env.PLAYWRIGHT_MODULE || "playwright");

async function run() {
  const base = new URL(process.argv[2] || "http://localhost:8087");
  const service = Number(process.argv[3]);
  if (process.env.LOAD_TEST_ISOLATED !== "yes" || !process.env.DEMO_PASSWORD || !process.env.DEMO_PIN ||
      !Number.isSafeInteger(service) || service < 1 || !["localhost", "127.0.0.1"].includes(base.hostname) || base.port === "8083") {
    throw new Error("Use the isolated local app and supply the disposable service ID, DEMO_PASSWORD and DEMO_PIN");
  }
  const browser = await chromium.launch({ headless: true, executablePath: process.env.CHROME_EXECUTABLE });
  try {
    const page = await browser.newPage({ viewport: { width: 390, height: 844 } });
    const errors = [];
    page.on("pageerror", error => errors.push(error.message));
    await page.goto(base.href);
    async function login(user) {
      if (await page.locator("#workspace").isVisible()) {
        await page.locator("#logout").click(); await page.locator("#login-screen").waitFor({ state: "visible" });
      }
      await page.locator("#username").fill(user);
      await page.locator("#password").fill(process.env.DEMO_PASSWORD);
      await page.locator("#login-form button").click();
      await page.locator("#workspace").waitFor({ state: "visible" });
    }
    async function confirm() {
      await page.locator("#verify-button:enabled").waitFor();
      if (await page.locator("#otp-field").isVisible()) {
        const otp = (await page.locator("#otp-message").textContent()).match(/Demo OTP: (\d{6})/);
        assert.ok(otp); await page.locator("#otp").fill(otp[1]);
      }
      await page.locator("#verify-button").click();
      await page.locator("#tpin").fill(process.env.DEMO_PIN);
      const executed = page.waitForResponse(response => response.url().endsWith("/stage-two"));
      await page.locator("#tpin-panel button").click();
      const response = await executed;
      assert.equal(response.status(), 200);
      await page.locator("#confirm-dialog").waitFor({ state: "hidden" });
      return response.json();
    }
    async function manage(auth, action, remarks) {
      await page.locator('[data-view="manage"]').click();
      await page.locator("#auth-id").fill(String(auth));
      await page.locator("#action-type").selectOption(action);
      await page.locator("#remarks").fill(remarks);
    }
    await login("TEST_MAKER_001");
    await page.locator('[data-view="submit"]').click();
    const reference = `MAINTENANCE-UI-${Date.now()}`;
    await page.locator("#service-id").fill(String(service));
    await page.locator("#account-id").fill("1");
    await page.locator("#business-ref").fill(reference);
    await page.locator("#amount").fill("0");
    await page.locator("#submit-form button").click();
    const submitted = await confirm();
    assert.equal(submitted.status, "P");
    await login("TEST_CHECKER_001");
    await manage(submitted.authId, "return", "Please review the non-financial request");
    await page.locator("#action-form button[type=submit]").click();
    assert.equal((await confirm()).code, "RETURN_COMPLETED");
    await login("TEST_MAKER_001");
    await manage(submitted.authId, "resubmit", "Reviewed the original request");
    await page.locator("#resubmit-amount").fill("25");
    await page.locator("#action-form button[type=submit]").click();
    await page.locator("#notice").filter({ hasText: "does not allow the amount to change" }).waitFor();
    assert.equal(await page.locator("#confirm-dialog").isVisible(), false);
    await page.locator("#resubmit-amount").fill("0");
    await page.locator("#action-form button[type=submit]").click();
    assert.equal((await confirm()).code, "RESUBMIT_COMPLETED");
    await page.locator('[data-view="requests"]').click();
    const row = page.locator("#request-body tr").filter({ hasText: reference });
    await row.getByRole("button").click();
    await page.locator("#request-summary").filter({ hasText: "Pending | Iteration 2" }).waitFor();
    assert.equal(await row.count(), 1);
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true);
    if (process.argv[4]) {
      await page.locator("#request-detail").scrollIntoViewIfNeeded();
      await page.screenshot({ path: process.argv[4] });
    }
    assert.deepEqual(errors, []);
    console.log("PASS: zero-amount browser submission and unchanged resubmission; forbidden edit denied; one original reference retained");
  } finally { await browser.close(); }
}
run().catch(error => { console.error(error); process.exitCode = 1; });
