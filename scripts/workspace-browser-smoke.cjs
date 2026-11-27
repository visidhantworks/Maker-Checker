const assert = require("node:assert/strict");
const path = require("node:path");
const fs = require("node:fs");
const { chromium } = require(process.env.PLAYWRIGHT_MODULE || "playwright");

async function run() {
  if (process.env.LOAD_TEST_ISOLATED !== "yes" || !process.env.DEMO_PASSWORD) {
    throw new Error("Use an isolated demo database and provide LOAD_TEST_ISOLATED=yes and DEMO_PASSWORD");
  }
  const base = process.argv[2] || "http://localhost:8087";
  const url = new URL(base);
  if (!["localhost", "127.0.0.1"].includes(url.hostname)) throw new Error("Local demo only");
  const output = process.argv[3] || "/private/tmp/mc-workspace-browser";
  fs.mkdirSync(output, { recursive: true });
  const browser = await chromium.launch({ headless: true, executablePath: process.env.CHROME_EXECUTABLE || undefined });
  try {
    const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } });
    const errors = [];
    page.on("pageerror", (error) => errors.push(error.message));
    await page.goto(base);
    assert.equal((await page.request.get(`${base}/api/workspace/requests`)).status(), 401);
    await page.locator("#username").fill("TEST_MAKER_001");
    await page.locator("#password").fill(process.env.DEMO_PASSWORD);
    await page.locator("#login-form button").click();
    await page.locator("#workspace").waitFor({ state: "visible" });
    await page.locator("#request-body tr").first().waitFor();
    assert.equal(await page.locator('[data-view="queue"]').isVisible(), false);
    await page.locator("#request-body button").first().click();
    await page.locator("#request-detail").waitFor({ state: "visible" });
    await page.screenshot({ path: path.join(output, "desktop.png"), fullPage: true });
    await page.locator('[data-view="settings"]').click();
    assert.equal(await page.locator("#password-change-form").isVisible(), true);
    assert.equal(await page.locator("#unlock-section").isVisible(), true);
    assert.equal(await page.locator("#demo-device-section").isVisible(), true);
    const deviceResponse = page.waitForResponse((response) => response.request().method() === "PUT" && response.url().includes("/demo-devices/"));
    await page.locator("#demo-device-enabled").check();
    assert.equal((await deviceResponse).ok(), true);
    await page.reload();
    await page.locator("#workspace").waitFor({ state: "visible" });
    await page.locator('[data-view="settings"]').click();
    assert.equal(await page.locator("#demo-device-enabled").isChecked(), true);
    const disableResponse = page.waitForResponse((response) => response.request().method() === "PUT" && response.url().includes("/demo-devices/"));
    await page.locator("#demo-device-enabled").uncheck();
    assert.equal((await disableResponse).ok(), true);
    await page.setViewportSize({ width: 390, height: 844 });
    await page.screenshot({ path: path.join(output, "mobile.png"), fullPage: true });
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true);
    await page.locator("#logout").click();
    await page.locator("#login-screen").waitFor({ state: "visible" });
    await page.locator("#username").fill("TEST_CHECKER_001");
    await page.locator("#password").fill(process.env.DEMO_PASSWORD);
    await page.locator("#login-form button").click();
    await page.locator("#workspace").waitFor({ state: "visible" });
    assert.equal(await page.locator('[data-view="queue"]').isVisible(), true);
    assert.equal(await page.locator('[data-view="submit"]').isVisible(), false);
    await page.locator('[data-view="settings"]').click();
    assert.equal(await page.locator("#unlock-section").isVisible(), false);
    await page.locator("#logout").click();
    await page.locator("#login-screen").waitFor({ state: "visible" });
    assert.deepEqual(errors, []);
    console.log("PASS: unauthenticated denial, maker history/detail, hidden checker queue, settings, demo device registration/disable, session restore, desktop/mobile, checker role visibility, logout, no page errors");
  } finally { await browser.close(); }
}
run().catch((error) => { console.error(error); process.exitCode = 1; });
