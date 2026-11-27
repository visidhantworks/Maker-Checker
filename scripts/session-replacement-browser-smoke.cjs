const assert = require("node:assert/strict");
const { chromium } = require(process.env.PLAYWRIGHT_MODULE || "playwright");

async function run() {
  const base = new URL(process.argv[2] || "http://localhost:8087");
  if (process.env.LOAD_TEST_ISOLATED !== "yes" || !process.env.DEMO_PASSWORD ||
      !["localhost", "127.0.0.1"].includes(base.hostname) || base.port === "8083") {
    throw new Error("Use the isolated local app and supply DEMO_PASSWORD");
  }
  const browser = await chromium.launch({ headless: true, executablePath: process.env.CHROME_EXECUTABLE });
  const pageErrors = [];
  const user = "TEST_MAKER_001";
  const notice = "You were signed out because another sign-in replaced this session.";
  async function signIn(page) {
    page.on("pageerror", error => pageErrors.push(error.message));
    await page.goto(base.href);
    await page.locator("#username").fill(user);
    await page.locator("#password").fill(process.env.DEMO_PASSWORD);
    await page.locator("#login-form button").click();
    await page.locator("#workspace").waitFor({ state: "visible" });
  }
  async function assertReplaced(page) {
    await page.locator("#login-error").filter({ hasText: notice }).waitFor({ timeout: 25000 });
    assert.equal(await page.locator("#workspace").isVisible(), false);
    assert.equal(await page.evaluate(() => sessionStorage.getItem("mcSessionId")), null);
    assert.equal(await page.evaluate(() => sessionStorage.getItem("mcConfirmationAttempt")), null);
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true);
  }
  try {
    const context = await browser.newContext({ viewport: { width: 390, height: 844 } });
    const otherContext = await browser.newContext();
    const oldPage = await context.newPage();
    const newerPage = await otherContext.newPage();
    await signIn(oldPage);
    await oldPage.bringToFront();
    const passiveCheck = oldPage.waitForResponse(response => response.url().endsWith("/api/auth/session-status") && response.status() === 401, { timeout: 25000 });
    // Replace the session from the other browser context without interacting with the old page.
    const response = await newerPage.request.post(new URL("/api/auth/login", base).href, {
      data: { username: user, password: process.env.DEMO_PASSWORD, channel: "WEB" }
    });
    assert.equal(response.status(), 200);
    assert.equal((await (await passiveCheck).json()).code, "SESSION_REPLACED");
    await assertReplaced(oldPage);
    if (process.argv[3]) await oldPage.screenshot({ path: process.argv[3] });

    await signIn(oldPage);
    const sameBrowserTab = await context.newPage();
    await signIn(sameBrowserTab);
    await oldPage.bringToFront();
    await assertReplaced(oldPage);
    assert.equal(await sameBrowserTab.locator("#workspace").isVisible(), true);
    await sameBrowserTab.locator("#logout").click();
    await sameBrowserTab.locator("#login-screen").waitFor({ state: "visible" });
    assert.equal(await sameBrowserTab.locator("#login-error").textContent(), "");
    assert.deepEqual(pageErrors, []);
    console.log("PASS: passive replacement notice, shared-cookie tabs, mobile layout, ordinary logout and no page errors");
  } finally { await browser.close(); }
}

run().catch(error => { console.error(error); process.exitCode = 1; });
