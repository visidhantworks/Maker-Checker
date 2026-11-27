const assert = require("node:assert/strict");
const path = require("node:path");
const fs = require("node:fs");
const { chromium } = require(process.env.PLAYWRIGHT_MODULE || "playwright");

async function run() {
  if (process.env.LOAD_TEST_ISOLATED !== "yes" || !process.env.DEMO_PASSWORD) throw new Error("Isolated demo database and DEMO_PASSWORD required");
  const base = process.argv[2] || "http://localhost:8087";
  if (!["localhost", "127.0.0.1"].includes(new URL(base).hostname)) throw new Error("Local demo only");
  const output = process.argv[3] || "/private/tmp/mc-rule-browser";
  fs.mkdirSync(output, { recursive: true });
  const browser = await chromium.launch({ headless: true, executablePath: process.env.CHROME_EXECUTABLE || undefined });
  const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } });
  const errors = []; page.on("pageerror", (error) => errors.push(error.message));
  page.on("dialog", (dialog) => dialog.accept());
  const label = `Rule smoke ${Date.now()}`;
  async function login(user) {
    if (await page.locator("#workspace").isVisible()) {
      await page.locator("#logout").click(); await page.locator("#login-screen").waitFor({ state: "visible" });
    }
    await page.goto(base);
    await page.locator("#username").fill(user); await page.locator("#password").fill(process.env.DEMO_PASSWORD);
    await page.locator("#login-form button").click(); await page.locator("#workspace").waitFor({ state: "visible" });
  }
  async function api(route, method = "GET", data) {
    return page.evaluate(async ({ route, method, data }) => {
      const response = await fetch(route, { method, credentials: "same-origin", headers: {
        "X-Session-Id": sessionStorage.getItem("mcSessionId"), "Content-Type": "application/json"
      }, body: data === undefined ? undefined : JSON.stringify(data) });
      return { status: response.status, body: await response.json() };
    }, { route, method, data });
  }
  async function rulesView() {
    const response = page.waitForResponse((r) => r.url().endsWith("/api/backoffice/rule-changes"));
    await page.locator('[data-view="rules"]').click(); await response;
  }
  async function selectRule(id) {
    await page.locator("#rule-select").selectOption(String(id)); await page.locator("#rule-editor").waitFor({ state: "visible" });
  }
  async function submit() {
    const response = page.waitForResponse((r) => r.request().method() === "POST" && r.url().endsWith("/api/backoffice/rule-drafts"));
    await page.locator("#propose-rule").click(); const result = await response; assert.equal(result.status(), 200);
    return (await result.json()).draftId;
  }
  async function review(id, legacy = false) {
    const row = page.locator("#rule-drafts tr").filter({ has: page.getByText(`${legacy ? "Count" : "Draft"} #${id}`, { exact: true }) });
    await row.getByRole("button", { name: "Review proposed rule" }).click();
    await page.locator("#rule-review").waitFor({ state: "visible" });
  }
  async function decision(approve, id, legacy = false) {
    const response = page.waitForResponse((r) => r.request().method() === "POST" && r.url().endsWith(`/api/backoffice/${legacy ? "rule-changes" : "rule-drafts"}/${id}/decision`));
    await page.locator(approve ? "#approve-rule" : "#reject-rule").click(); assert.equal((await response).status(), 200);
  }
  try {
    await login("TEST_CHECKER_002"); await rulesView();
    const catalog = (await api("/api/backoffice/rules")).body;
    const original = (catalog.rules.find((rule) => rule.AUTO_AUTH_ALLOWED === "N") || catalog.rules[0]).RULE_ID;
    await selectRule(original);
    const originalAuto = await page.locator("#rule-auto-auth").isChecked();
    await page.locator("#rule-auto-auth").setChecked(!originalAuto);
    const proposedAuto = !originalAuto;
    const autoSize = await page.locator("#rule-auto-auth").boundingBox();
    assert.ok(autoSize.width <= 24 && autoSize.height <= 24);
    await page.locator("#rule-name").fill(label);
    await page.locator("#rule-type").selectOption("C"); await page.locator("#rule-ordered").uncheck();
    while (await page.locator("#rule-stages tr").count() > 1) await page.locator("#rule-stages tr").last().getByRole("button", { name: "Remove stage", exact: true }).click();
    await page.locator("#rule-stages input").first().fill("1");
    await page.locator("#add-rule-stage").click(); await page.locator("#rule-stages input").last().fill("2");
    await page.locator("#rule-stages tr").last().getByRole("button", { name: "Move stage up" }).click();
    assert.deepEqual(await page.locator("#rule-stages input").evaluateAll((items) => items.map((i) => i.value)), ["2", "1"]);
    await page.screenshot({ path: path.join(output, "editor-desktop.png"), fullPage: true });
    const draft = await submit();
    await page.locator("#notice").filter({ hasText: `Proposal #${draft} submitted` }).waitFor();
    await review(draft); assert.equal(await page.locator("#approve-rule").isVisible(), false);
    assert.match(await page.locator("#rule-review-content").innerText(), /Auto-authorisation allowed/);
    assert.equal((await api(`/api/backoffice/rules/${original}`)).body.rule.AUTO_AUTH_ALLOWED, originalAuto ? "Y" : "N");
    assert.equal((await api("/api/backoffice/rule-drafts", "POST", {})).status, 400);
    await login("TEST_CHECKER_001");
    assert.equal(await page.locator('[data-view="rules"]').isVisible(), false);
    assert.equal((await api("/api/backoffice/rules")).status, 403);
    await login("TEST_MAKER_001"); await rulesView(); await review(draft);
    await decision(true, draft);
    const approved = (await api(`/api/backoffice/rule-drafts/${draft}`)).body.draft;
    assert.equal(approved.STATUS, "APPROVED");
    const result = approved.RESULT_RULE_ID;
    await page.locator("#rule-select option").filter({ hasText: label }).waitFor({ state: "attached" });
    await selectRule(result);
    assert.equal(await page.locator("#rule-auto-auth").isChecked(), proposedAuto);
    assert.equal(await page.locator("#rule-auto-auth").isDisabled(), true);
    assert.equal(await page.locator("#rule-ordered").isChecked(), false);
    assert.deepEqual(await page.locator("#rule-stages input").evaluateAll((items) => items.map((i) => i.value)), ["2", "1"]);
    assert.equal(await page.locator("#propose-rule").isVisible(), false);
    await page.setViewportSize({ width: 390, height: 844 });
    await page.screenshot({ path: path.join(output, "review-mobile.png"), fullPage: true });
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true);
    await page.setViewportSize({ width: 1440, height: 1000 });
    await login("TEST_CHECKER_002"); await rulesView(); await selectRule(result);
    await page.locator("#rule-name").fill(`${label} reject`); const rejectedDraft = await submit();
    const countChange = await api("/api/backoffice/rule-changes", "POST", { ruleId: result, stageOrder: 1, requiredCount: 3 });
    assert.equal(countChange.status, 200); const countId = countChange.body.changeId;
    await login("TEST_MAKER_001"); await rulesView(); await review(rejectedDraft); await decision(false, rejectedDraft);
    assert.equal((await api(`/api/backoffice/rule-drafts/${rejectedDraft}`)).body.draft.STATUS, "REJECTED");
    await review(countId, true); await decision(true, countId, true);
    const changes = (await api("/api/backoffice/rule-changes")).body;
    const finalRule = changes.find((c) => c.CHANGE_ID === countId).RESULT_RULE_ID;
    assert.equal((await api(`/api/backoffice/rules/${finalRule}`)).body.rule.ORDERED_FLAG, "N");
    assert.equal((await api(`/api/backoffice/rules/${finalRule}`)).body.rule.AUTO_AUTH_ALLOWED, proposedAuto ? "Y" : "N");
    await page.locator("#logout").click(); await page.locator("#login-screen").waitFor({ state: "visible" });
    assert.deepEqual(errors, []);
    const resultSummary = { passed: true, original, draft, replacement: result, rejectedDraft, countId, finalRule,
      checks: ["maker/checker roles", "stage reordering", "full draft approval", "full draft rejection", "auto-authorisation proposal requires independent approval", "checker cannot edit auto permission", "legacy count approval preserves auto permission and unordered mode", "invalid payload denied", "unauthorized access denied", "desktop/mobile no overflow", "no page errors"] };
    fs.writeFileSync(path.join(output, "results.json"), JSON.stringify(resultSummary, null, 2));
    console.log(JSON.stringify(resultSummary));
  } finally { await browser.close(); }
}
run().catch((error) => { console.error(error); process.exitCode = 1; });
