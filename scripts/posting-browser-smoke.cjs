const assert = require("node:assert/strict");
const path = require("node:path");
const fs = require("node:fs");
const { chromium } = require(process.env.PLAYWRIGHT_MODULE || "playwright");

async function run() {
  if (process.env.LOAD_TEST_ISOLATED !== "yes" || !process.env.DEMO_PASSWORD || !process.env.POSTING_FIXTURE_PREFIX)
    throw new Error("Isolated demo data, DEMO_PASSWORD and POSTING_FIXTURE_PREFIX required");
  const lost = process.argv[2] || "http://localhost:8087", rejected = process.argv[3] || "http://localhost:8088";
  for (const base of [lost, rejected]) if (!["localhost", "127.0.0.1"].includes(new URL(base).hostname)) throw new Error("Local test only");
  const output = process.argv[4] || "/private/tmp/mc-posting-browser";
  fs.mkdirSync(output, { recursive: true });
  const browser = await chromium.launch({ headless: true, executablePath: process.env.CHROME_EXECUTABLE || undefined });
  let context, page; const errors = [];
  async function login(base, user = "TEST_MAKER_001") {
    if (page && await page.locator("#workspace").isVisible()) {
      await page.locator("#logout").click(); await page.locator("#login-screen").waitFor({ state: "visible" });
    }
    if (context) await context.close();
    context = await browser.newContext({ viewport: { width: 1440, height: 1000 } }); page = await context.newPage();
    page.on("pageerror", (error) => errors.push(error.message)); page.on("dialog", (dialog) => dialog.accept());
    await page.goto(base); await page.locator("#username").fill(user); await page.locator("#password").fill(process.env.DEMO_PASSWORD);
    await page.locator("#login-form button").click(); await page.locator("#workspace").waitFor({ state: "visible" });
  }
  async function api(route, method = "GET", body) {
    return page.evaluate(async ({ route, method, body }) => {
      const r = await fetch(route, { method, credentials: "same-origin", headers: { "X-Session-Id": sessionStorage.getItem("mcSessionId"), "Content-Type": "application/json" }, body: body === undefined ? undefined : JSON.stringify(body) });
      return { status: r.status, body: await r.json() };
    }, { route, method, body });
  }
  async function view(auth) {
    await page.locator('[data-view="postings"]').click();
    await page.locator(`#posting-list tr[data-auth-id="${auth}"] button`).click();
    await page.locator("#posting-detail").waitFor({ state: "visible" });
    assert.equal(await page.locator("#posting-title").textContent(), `Posting for request #${auth}`);
    assert.equal(await page.locator("#posting-adapter").textContent(), "DEMO CBS");
  }
  async function action(auth, reconcile) {
    const suffix = reconcile ? "reconcile" : "retry";
    const response = page.waitForResponse((r) => r.request().method() === "POST" && r.url().endsWith(`/api/backoffice/postings/${auth}/${suffix}`));
    await page.locator(reconcile ? "#posting-reconcile" : "#posting-retry").click();
    const r = await response; assert.equal(r.status(), 200);
    const result = await r.json(), body = r.request().postDataJSON();
    await page.locator("#notice").filter({ hasText: result.message }).waitFor();
    return { result, body };
  }
  try {
    await login(rejected);
    const list = await api("/api/backoffice/postings?state=ALL&page=0"); assert.equal(list.status, 200);
    const ids = {};
    for (const kind of ["RETRY", "UNKNOWN", "BUSY", "UNSTARTED"]) {
      const row = list.body.items.find((r) => r.BUSINESS_REF === `${process.env.POSTING_FIXTURE_PREFIX}-${kind}`);
      assert.ok(row, `Missing ${kind} fixture`); ids[kind] = row.AUTH_ID;
    }
    await view(ids.RETRY);
    const first = await action(ids.RETRY, false); assert.equal(first.result.status, "FAILED");
    const stale = await api(`/api/backoffice/postings/${ids.RETRY}/retry`, "POST", { expectedAttemptId: first.body.expectedAttemptId, idempotencyKey: crypto.randomUUID() });
    assert.equal(stale.status, 409);
    await page.screenshot({ path: path.join(output, "failed-desktop.png"), fullPage: true });
    await login(lost); await view(ids.RETRY);
    const lostReply = await action(ids.RETRY, false); assert.equal(lostReply.result.status, "PENDING");
    assert.equal(await page.locator("#posting-retry").isVisible(), false);
    await login(rejected); await view(ids.RETRY);
    const confirmed = await action(ids.RETRY, true); assert.equal(confirmed.result.status, "SUCCESS");
    assert.equal(await page.locator(`#posting-list tr[data-auth-id="${ids.RETRY}"] td`).nth(2).textContent(), "Posted");
    const replay = await api(`/api/backoffice/postings/${ids.RETRY}/retry`, "POST", lostReply.body);
    assert.equal(replay.status, 200); assert.equal(replay.body.postingAttemptId, lostReply.result.postingAttemptId); assert.equal(replay.body.status, "SUCCESS");
    assert.equal(await page.locator("#posting-retry").isVisible(), false);
    assert.equal(await page.locator("#posting-reconcile").isVisible(), false);
    await page.screenshot({ path: path.join(output, "reconciled-desktop.png"), fullPage: true });
    await login(lost); await view(ids.UNKNOWN);
    const unknown = await action(ids.UNKNOWN, true); assert.equal(unknown.result.status, "PENDING");
    assert.equal(await page.locator("#posting-retry").isVisible(), false);
    const blocked = await api(`/api/backoffice/postings/${ids.UNKNOWN}/retry`, "POST", { expectedAttemptId: unknown.result.postingAttemptId, idempotencyKey: crypto.randomUUID() });
    assert.equal(blocked.status, 409);
    await page.setViewportSize({ width: 390, height: 844 });
    await page.screenshot({ path: path.join(output, "unknown-mobile.png"), fullPage: true });
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true);
    await page.setViewportSize({ width: 1440, height: 1000 });
    await view(ids.BUSY);
    assert.equal(await page.locator("#posting-reconcile").isVisible(), false);
    assert.equal(await page.locator("#posting-state").textContent(), "An operation is in progress.");
    const busy = await api(`/api/backoffice/postings/${ids.BUSY}`);
    assert.equal((await api(`/api/backoffice/postings/${ids.BUSY}/reconcile`, "POST", { expectedAttemptId: busy.body.attempts[0].POSTING_ATTEMPT_ID })).status, 409);
    await view(ids.UNSTARTED); assert.equal(await page.locator("#posting-retry").isVisible(), false);
    await login(lost, "TEST_CHECKER_001");
    assert.equal(await page.locator('[data-view="postings"]').isVisible(), false);
    assert.equal((await api("/api/backoffice/postings")).status, 403);
    assert.equal((await api(`/api/backoffice/postings/${ids.RETRY}/retry`, "POST", lostReply.body)).status, 403);
    await login(lost, "TEST_CHECKER_002");
    assert.equal(await page.locator('[data-view="postings"]').isVisible(), false);
    assert.equal((await api("/api/backoffice/postings")).status, 403);
    await page.locator("#logout").click(); await page.locator("#login-screen").waitFor({ state: "visible" });
    assert.deepEqual(errors, []);
    const summary = { passed: true, ids, failedAttempt: first.result.postingAttemptId, reconciledAttempt: confirmed.result.postingAttemptId,
      checks: ["confirmed failure retry", "stale attempt denied", "lost reply stays pending", "another application instance reconciles durable demo result", "same-key replay", "unknown outcome blocks retry", "busy operation guarded", "no initial posting action", "role-denied APIs and navigation", "desktop/mobile", "no JavaScript errors"] };
    fs.writeFileSync(path.join(output, "results.json"), JSON.stringify(summary, null, 2)); console.log(JSON.stringify(summary));
  } finally { await browser.close(); }
}
run().catch((error) => { console.error(error); process.exitCode = 1; });
