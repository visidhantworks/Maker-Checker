const assert = require("node:assert/strict");
const path = require("node:path");
const fs = require("node:fs");
const { chromium } = require(process.env.PLAYWRIGHT_MODULE || "playwright");

async function run() {
  if (process.env.LOAD_TEST_ISOLATED !== "yes" || !process.env.DEMO_PASSWORD || !process.env.DEMO_PIN) {
    throw new Error("Use an isolated demo database and provide DEMO_PASSWORD and DEMO_PIN");
  }
  const base = process.argv[2] || "http://localhost:8087";
  const url = new URL(base);
  if (!["localhost", "127.0.0.1"].includes(url.hostname) || url.port === "8083") throw new Error("Use only the isolated local test app");
  const output = process.argv[3] || "/private/tmp/mc-retry-browser";
  fs.mkdirSync(output, { recursive: true });
  const browser = await chromium.launch({ headless: true, executablePath: process.env.CHROME_EXECUTABLE || undefined });
  const routes = { submit: "/api/confirmations", approve: "/api/confirmations/approvals", return: "/api/confirmations/returns", reject: "/api/confirmations/rejections", resubmit: "/api/confirmations/resubmissions" };
  const segments = { return: "returns/", reject: "rejections/", resubmit: "resubmissions/" };
  try {
    const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } });
    const errors = [], results = [], requests = [], enrollments = new Map();
    const verifyEnrollment = process.env.VERIFY_PIN_REENROLL_ONCE === "yes";
    let signedInUser;
    page.on("pageerror", error => errors.push(error.message));
    page.on("request", request => {
      const requestPath = new URL(request.url()).pathname;
      requests.push({ method: request.method(), path: requestPath });
      if (request.method() === "POST" && requestPath === "/api/auth/pin-enrollment") {
        enrollments.set(signedInUser, (enrollments.get(signedInUser) ?? 0) + 1);
      }
    });
    async function login(user) {
      if (await page.locator("#workspace").isVisible()) {
        await page.locator("#logout").click(); await page.locator("#login-screen").waitFor({ state: "visible" });
      }
      await page.goto(base);
      await page.locator("#username").fill(user); await page.locator("#password").fill(process.env.DEMO_PASSWORD);
      await page.locator("#login-form button").click(); await page.locator("#workspace").waitFor({ state: "visible" });
      signedInUser = user;
    }
    function responseFor(route) {
      return page.waitForResponse(response => response.request().method() === "POST" && new URL(response.url()).pathname === route);
    }
    function assertSaltedPin(request) {
      if (!verifyEnrollment) return;
      const payload = request.postDataJSON();
      assert.ok(/^v2:[A-Za-z0-9_-]{43}:[A-Za-z0-9+/]{43}=$/.test(payload.tpin), "Stage two must send only the v2 PIN hash");
      assert.equal(Object.hasOwn(payload, "pin"), false);
    }
    async function begin(type, authId, reference, dropStart = false) {
      const route = routes[type];
      await page.locator(`[data-view="${type === "submit" ? "submit" : "manage"}"]`).click();
      if (type === "submit") {
        await page.locator("#service-id").fill(process.env.DEMO_SERVICE_ID || "1");
        await page.locator("#account-id").fill(process.env.DEMO_ACCOUNT_ID || "1");
        await page.locator("#business-ref").fill(reference); await page.locator("#amount").fill("100.00");
      } else {
        await page.locator("#auth-id").fill(String(authId)); await page.locator("#action-type").selectOption(type);
        if (["return", "reject", "resubmit"].includes(type)) await page.locator("#remarks").fill("Reviewed and corrected the demo request");
        if (type === "resubmit") await page.locator("#resubmit-amount").fill("125.00");
      }
      let started, originalKey;
      const startPattern = new RegExp(route.replaceAll("/", "\\/") + "$");
      const loseStart = async routeCall => {
        originalKey = routeCall.request().postDataJSON().idempotencyKey;
        const response = await routeCall.fetch(); assert.equal(response.status(), 201);
        started = await response.json(); await routeCall.abort("failed");
      };
      if (dropStart) await page.route(startPattern, loseStart);
      let startResponse;
      if (!dropStart) startResponse = responseFor(route);
      await page.locator(type === "submit" ? "#submit-form button" : "#action-form button[type=submit]").click();
      if (dropStart) {
        await page.locator("#check-last-result").waitFor({ state: "visible" });
        await page.unroute(startPattern, loseStart);
        startResponse = responseFor(route);
        await page.locator("#check-last-result").click();
        const recovered = await startResponse; assert.equal(recovered.status(), 200);
        const data = await recovered.json(); assert.equal(data.confirmId, started.confirmId);
        assert.equal(recovered.request().postDataJSON().idempotencyKey, originalKey);
      } else {
        const response = await startResponse; assert.equal(response.status(), 201);
        started = await response.json(); originalKey = response.request().postDataJSON().idempotencyKey;
      }
      await page.locator("#verify-button:enabled").waitFor();
      if (await page.locator("#otp-field").isVisible()) {
        const match = (await page.locator("#otp-message").textContent()).match(/Demo OTP: (\d{6})/);
        assert.ok(match); await page.locator("#otp").fill(match[1]);
      }
      await page.locator("#verify-button").click(); await page.locator("#tpin-panel").waitFor({ state: "visible" });
      return { type, id: started.confirmId, originalKey, route };
    }
    async function finishLost(operation, reload = false, mobile = false) {
      const pathTwo = operation.type === "submit" ? `/api/confirmations/${operation.id}/stage-two`
        : operation.type === "approve" ? `/api/confirmations/${operation.id}/approval-stage-two`
          : `/api/confirmations/${segments[operation.type]}${operation.id}/stage-two`;
      const pattern = new RegExp(pathTwo.replaceAll("/", "\\/") + "$");
      let original;
      const loseResponse = async routeCall => {
        assertSaltedPin(routeCall.request());
        const response = await routeCall.fetch(); assert.equal(response.status(), 200);
        original = await response.json(); await routeCall.abort("failed");
      };
      if (mobile) await page.setViewportSize({ width: 390, height: 844 });
      await page.route(pattern, loseResponse);
      await page.locator("#tpin").fill(process.env.DEMO_PIN); await page.locator("#tpin-panel button").click();
      await page.locator("#check-confirmation-result").waitFor({ state: "visible" });
      assert.equal(await page.locator("#tpin-panel button").isDisabled(), true);
      await page.unroute(pattern, loseResponse);
      assert.equal(await page.locator("#tpin").inputValue(), "");
      const stored = await page.evaluate(() => JSON.parse(sessionStorage.getItem("mcConfirmationAttempt")));
      assert.equal(stored.payload.idempotencyKey, operation.originalKey);
      for (const key of ["tpin", "pin", "otp", "serverProof", "sessionToken"]) assert.equal(Object.hasOwn(stored.payload, key), false);
      const size = await page.locator("#confirm-dialog").boundingBox();
      assert.ok(size.x >= 0 && size.width <= (mobile ? 390 : 1440));
      if (operation.type === "submit" || mobile) await page.screenshot({ path: path.join(output, mobile ? "uncertain-mobile.png" : "uncertain-desktop.png") });
      if (reload) {
        await page.reload(); await page.locator("#workspace").waitFor({ state: "visible" });
        await page.locator("#check-last-result").waitFor({ state: "visible" });
      }
      const recovering = responseFor(operation.route);
      await page.locator(reload ? "#check-last-result" : "#check-confirmation-result").click();
      const response = await recovering; assert.equal(response.status(), 200);
      const recovered = await response.json();
      assert.equal(recovered.status, "COMPLETED"); assert.equal(recovered.confirmId, operation.id);
      assert.equal(recovered.replayed, true); assert.ok(recovered.resultAuthId);
      assert.equal(response.request().postDataJSON().idempotencyKey, operation.originalKey);
      if (original.authId) assert.equal(Number(recovered.resultAuthId), original.authId);
      await page.locator("#confirm-dialog").waitFor({ state: "hidden" });
      await page.locator("#notice").filter({ hasText: "No action was executed again" }).waitFor();
      assert.equal(await page.evaluate(() => sessionStorage.getItem("mcConfirmationAttempt")), null);
      assert.equal(requests.filter(request => request.method === "POST" && request.path === pathTwo).length, 1);
      assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true);
      if (mobile) await page.screenshot({ path: path.join(output, "recovered-mobile.png") });
      results.push({ action: operation.type, confirmation: operation.id, authId: Number(recovered.resultAuthId), executionCalls: 1, recovered: true });
      return Number(recovered.resultAuthId);
    }
    async function resumeAtPin(operation) {
      const otpCalls = () => requests.filter(request => request.method === "POST" && request.path.endsWith("/otp")).length;
      const before = otpCalls();
      await page.locator("#close-dialog").click(); await page.locator("#confirm-dialog").waitFor({ state: "hidden" });
      const retrying = responseFor(operation.route);
      await page.locator("#submit-form button").click();
      const response = await retrying; assert.equal(response.status(), 200);
      const reused = await response.json(); assert.equal(reused.confirmId, operation.id); assert.equal(reused.currentStage, 1);
      await page.locator("#tpin-panel").waitFor({ state: "visible" });
      assert.equal(otpCalls(), before);
    }
    async function finishNormal(operation) {
      const pathTwo = `/api/confirmations/${operation.id}/stage-two`;
      const executed = responseFor(pathTwo);
      await page.locator("#tpin").fill(process.env.DEMO_PIN); await page.locator("#tpin-panel button").click();
      const response = await executed; assert.equal(response.status(), 200);
      assertSaltedPin(response.request());
      const result = await response.json(); assert.ok(result.authId); assert.ok(result.serverProof);
      await page.locator("#confirm-dialog").waitFor({ state: "hidden" });
      assert.equal(await page.evaluate(() => sessionStorage.getItem("mcConfirmationAttempt")), null);
      assert.equal(requests.filter(request => request.method === "POST" && request.path === pathTwo).length, 1);
      results.push({ action: operation.type, confirmation: operation.id, authId: result.authId, executionCalls: 1, normalSuccess: true });
      return result.authId;
    }
    await page.goto(base);
    await login("TEST_MAKER_001");
    const reference = `RETRY-BROWSER-${Date.now()}`;
    const first = await begin("submit", 0, reference, true);
    await resumeAtPin(first);
    let auth = await finishLost(first, true);
    await login("TEST_CHECKER_001");
    await finishLost(await begin("return", auth));
    await login("TEST_MAKER_001");
    await finishLost(await begin("resubmit", auth));
    await login("TEST_CHECKER_001");
    await finishLost(await begin("approve", auth));
    await login("TEST_MAKER_001");
    const secondReference = reference + "-REJECT";
    auth = await finishNormal(await begin("submit", 0, secondReference));
    await login("TEST_CHECKER_001");
    await finishLost(await begin("reject", auth), false, true);
    await page.locator("#logout").click(); await page.locator("#login-screen").waitFor({ state: "visible" });
    assert.deepEqual(errors, []);
    if (verifyEnrollment) {
      assert.deepEqual(Object.fromEntries(enrollments), { TEST_MAKER_001: 1, TEST_CHECKER_001: 1 });
    }
    const summary = { passed: true, referencePrefix: reference, results,
      checks: ["lost initial response reuses token and confirmation", "stage-one resume does not restart OTP", "lost Stage 2 responses recover by original token", "Submit/Return/Resubmit/Approve/Reject preserved", "normal signed submission still works", "reload retains uncertain token without PIN or OTP", "one execution call per confirmed operation", "desktop/mobile fit", "no page errors"] };
    if (verifyEnrollment) summary.checks.push("one same-PIN re-enrollment per user; all confirmations send the v2 hash");
    fs.writeFileSync(path.join(output, "results.json"), JSON.stringify(summary, null, 2));
    console.log(JSON.stringify(summary));
  } finally { await browser.close(); }
}
run().catch(error => { console.error(error); process.exitCode = 1; });
