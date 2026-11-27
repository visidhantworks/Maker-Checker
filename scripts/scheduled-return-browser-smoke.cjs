const assert = require("node:assert/strict");
const { chromium } = require(process.env.PLAYWRIGHT_MODULE || "playwright");

async function run() {
  const base = new URL(process.argv[2] || "http://localhost:8087");
  const auth = Number(process.argv[3]);
  if (process.env.LOAD_TEST_ISOLATED !== "yes" || !process.env.DEMO_PASSWORD || !Number.isSafeInteger(auth) || auth < 1 ||
      !["localhost", "127.0.0.1"].includes(base.hostname) || base.port === "8083") {
    throw new Error("Use the isolated local app and supply a disposable overdue request ID and DEMO_PASSWORD");
  }
  const browser = await chromium.launch({ headless: true, executablePath: process.env.CHROME_EXECUTABLE });
  try {
    const page = await browser.newPage({ viewport: { width: 390, height: 844 } });
    const errors = [];
    page.on("pageerror", error => errors.push(error.message));
    await page.goto(base.href);
    await page.locator("#username").fill("TEST_CHECKER_001");
    await page.locator("#password").fill(process.env.DEMO_PASSWORD);
    await page.locator("#login-form button").click();
    await page.locator("#workspace").waitFor({ state: "visible" });
    await page.locator('[data-view="manage"]').click();
    await page.locator("#auth-id").fill(String(auth));
    await page.locator("#action-type").selectOption("return");
    await page.locator("#remarks").fill("Please correct this scheduled request");
    const attempted = page.waitForResponse(response => response.url().endsWith("/api/confirmations/returns") && response.request().method() === "POST");
    await page.locator("#action-form button[type=submit]").click();
    const response = await attempted;
    assert.equal(response.status(), 409);
    assert.equal((await response.json()).code, "SCHEDULED_EXECUTION_DATE_PASSED");
    await page.locator("#notice").filter({ hasText: "scheduled execution time has passed" }).waitFor();
    assert.equal(await page.locator("#confirm-dialog").isVisible(), false);
    assert.equal(await page.locator("#check-last-result").isVisible(), false);
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true);
    if (process.argv[4]) await page.screenshot({ path: process.argv[4] });
    assert.deepEqual(errors, []);
    console.log("PASS: overdue Return shows a specific refusal, with no confirmation or retry prompt");
  } finally { await browser.close(); }
}
run().catch(error => { console.error(error); process.exitCode = 1; });
