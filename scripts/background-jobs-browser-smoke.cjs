const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { chromium } = require(process.env.PLAYWRIGHT_MODULE || "playwright");

async function run() {
  if (process.env.LOAD_TEST_ISOLATED !== "yes" || !process.env.DEMO_PASSWORD) {
    throw new Error("Use a disposable jobs-test database and provide the demo password");
  }
  const base = process.argv[2] || "http://localhost:8087";
  if (!["localhost", "127.0.0.1"].includes(new URL(base).hostname)) {
    throw new Error("Local disposable test application required");
  }
  const output = process.argv[3] || "/private/tmp/mc-jobs-browser";
  fs.mkdirSync(output, { recursive: true });
  const browser = await chromium.launch({
    headless: true,
    executablePath: process.env.CHROME_EXECUTABLE || undefined,
  });
  try {
    const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } });
    const errors = [];
    page.on("pageerror", (error) => errors.push(error.message));
    await page.goto(base);
    assert.equal((await page.request.get(`${base}/api/workspace/demo-devices/receipts`)).status(), 401);
    await page.locator("#username").fill("TEST_MAKER_001");
    await page.locator("#password").fill(process.env.DEMO_PASSWORD);
    await page.locator("#login-form button").click();
    await page.locator("#workspace").waitFor({ state: "visible" });
    await page.locator('[data-view="settings"]').click();
    const receiptResponse = page.waitForResponse((response) => response.url().endsWith("/demo-devices/receipts"));
    await page.locator("#refresh-receipts").click();
    const response = await receiptResponse;
    assert.equal(response.ok(), true);
    const receipts = await response.json();
    assert.ok(receipts.some((row) => row.EVENT_TYPE === "FINAL_APPROVAL" && row.ADAPTER === "DEMO_ONLY"));
    assert.ok(receipts.every((row) => row.ADAPTER === "DEMO_ONLY"));
    await page.waitForFunction(() => document.querySelector("#demo-receipts").textContent.includes("Demo only"));
    await page.screenshot({ path: path.join(output, "demo-receipts-desktop.png"), fullPage: true });
    await page.locator('[data-view="notifications"]').click();
    await page.waitForFunction(() => document.querySelector("#notification-list").textContent.includes("expired"));
    await page.waitForFunction(() => document.querySelector("#notification-list").textContent.includes("two days"));
    await page.screenshot({ path: path.join(output, "expiry-notifications.png"), fullPage: true });
    await page.locator('[data-view="postings"]').click();
    await page.locator("#posting-filter").selectOption("SUCCESS");
    await page.waitForFunction(() => document.querySelector("#posting-list").textContent.includes("DEMO-CBS-"));
    await page.setViewportSize({ width: 390, height: 844 });
    await page.locator('[data-view="settings"]').click();
    await page.waitForFunction(() => document.querySelector("#demo-receipts").textContent.includes("Demo only"));
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true);
    await page.screenshot({ path: path.join(output, "demo-receipts-mobile.png"), fullPage: true });
    await page.locator("#logout").click();
    await page.locator("#login-screen").waitFor({ state: "visible" });
    assert.deepEqual(errors, []);
    console.log(JSON.stringify({
      passed: true,
      checks: ["receipt API requires login", "final approval demo receipt visible", "expiry and warning notices visible", "automatic demo CBS reference visible", "mobile fits viewport", "logout", "no page errors"],
    }, null, 2));
  } finally {
    await browser.close();
  }
}

run().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
