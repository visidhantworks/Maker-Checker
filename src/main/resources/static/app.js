"use strict";
import { clientNonce, createPinProof, verifyServerProof } from "./pin-proof.mjs";
import { createRuleEditor } from "./rule-editor.mjs";
import { createPostingConsole } from "./posting-console.mjs";
import { createAuditTimeline } from "./audit-timeline.mjs";

const byId = (id) => document.getElementById(id);
const state = { sessionId: sessionStorage.getItem("mcSessionId"), user: sessionStorage.getItem("mcUser"), canCheck: false, confirmation: null, chatId: null };
const titles = { queue: "Checker queue", submit: "New submission", manage: "Manage request", notifications: "Notifications", requests: "Requests and history", settings: "Account settings", rules: "Approval rules", postings: "Posting operations", audit: "Audit timeline" };
const ruleEditor = createRuleEditor({ api, notice, user: () => state.user });
const postingConsole = createPostingConsole({ api, notice, user: () => state.user, formatDate });
let requestPage = 0;
const statusNames = { P: "Pending", Q: "Returned", A: "Approved", R: "Rejected", X: "Withdrawn", E: "Expired" };
const auditTimeline = createAuditTimeline({ api, notice, formatDate, statusNames });
const confirmationEndpoints = { submit: "/api/confirmations", approve: "/api/confirmations/approvals", return: "/api/confirmations/returns", reject: "/api/confirmations/rejections", resubmit: "/api/confirmations/resubmissions" };
const attemptStorageKey = "mcConfirmationAttempt";
const scheduledReturnPassed = "SCHEDULED_EXECUTION_DATE_PASSED";
const sessionCheckInterval = 15000;
let checkingSession = false;

function saveAttempt() {
  try {
    if (state.attempt) sessionStorage.setItem(attemptStorageKey, JSON.stringify(state.attempt));
    else sessionStorage.removeItem(attemptStorageKey);
  } catch { /* The in-memory token still protects retries when storage is unavailable. */ }
  byId("check-last-result").hidden = !state.attempt?.uncertain;
  byId("check-confirmation-result").hidden = !state.attempt?.uncertain;
  byId("tpin-panel").querySelector("button[type=submit]").disabled = state.attempt?.uncertain === true;
}

function restoreAttempt() {
  try {
    const saved = JSON.parse(sessionStorage.getItem(attemptStorageKey) || "null");
    state.attempt = saved?.sessionId === state.sessionId && Object.hasOwn(confirmationEndpoints, saved.type)
      && saved.payload?.idempotencyKey ? { ...saved, uncertain: true } : null;
  } catch { state.attempt = null; }
  saveAttempt();
}

function finishConfirmation(result, type, recovered = false) {
  state.attempt = null; saveAttempt();
  byId("confirm-dialog").close();
  notice(recovered ? `Request #${result.resultAuthId}: ${result.action} already completed. No action was executed again.`
    : result.message || (result.authId ? `Request #${result.authId} submitted successfully.` : "Action completed successfully."));
  if (type === "submit") byId("submit-form").reset();
  loadNotificationCount();
}

async function api(path, options = {}) {
  if (location.protocol !== "https:" && !["localhost", "127.0.0.1", "[::1]"].includes(location.hostname)) {
    throw new Error("HTTPS is required to sign in and confirm requests.");
  }
  const headers = { Accept: "application/json" };
  const requestSession = state.sessionId;
  if (requestSession) headers["X-Session-Id"] = requestSession;
  if (options.body !== undefined) headers["Content-Type"] = "application/json";
  const response = await fetch(path, { method: options.method || "GET", credentials: "same-origin", headers, cache: options.cache,
    body: options.body === undefined ? undefined : JSON.stringify(options.body) });
  const data = await response.json().catch(() => ({}));
  if (!response.ok || data.successful === false) {
    if (response.status === 401 && requestSession && requestSession === state.sessionId && path !== "/api/auth/login") {
      clearSession();
      if (data.code === "SESSION_REPLACED") {
        byId("login-error").textContent = "You were signed out because another sign-in replaced this session.";
      }
    }
    const error = new Error(typeof data.message === "string" ? data.message : "The request could not be completed. Please try again.");
    error.code = data.code;
    error.status = response.status;
    throw error;
  }
  return data;
}

async function checkSessionStatus() {
  if (!state.sessionId || document.hidden || byId("workspace").hidden || checkingSession) return;
  checkingSession = true;
  try { await api("/api/auth/session-status", { cache: "no-store" }); }
  catch { /* api handles invalid sessions; a temporary connection failure is not a sign-out. */ }
  finally { checkingSession = false; }
}

function clearSession() {
  state.sessionId = null;
  state.user = null;
  state.canCheck = false;
  state.officeRoles = [];
  state.attempt = null; saveAttempt();
  ruleEditor.setRoles([]);
  postingConsole.setAllowed(false);
  auditTimeline.setAllowed(false);
  document.querySelector('[data-view="postings"]').hidden = true;
  document.querySelector('[data-view="audit"]').hidden = true;
  document.querySelector('[data-view="rules"]').hidden = true;
  document.querySelector('[data-view="queue"]').hidden = true;
  sessionStorage.removeItem("mcSessionId");
  sessionStorage.removeItem("mcUser");
  byId("workspace").hidden = true;
  byId("login-screen").hidden = false;
  if (byId("confirm-dialog").open) byId("confirm-dialog").close();
}

function notice(message, error = false) {
  const element = byId("notice");
  element.textContent = message;
  element.classList.toggle("error", error);
  element.hidden = false;
}

async function showWorkspace() {
  restoreAttempt();
  const capabilities = await api("/api/workspace");
  state.canCheck = capabilities.canCheck === true;
  state.canMake = capabilities.canMake === true;
  state.officeRoles = capabilities.backofficeRoles;
  const canAudit = state.officeRoles.some((role) => role === "MAKER" || role === "CHECKER");
  auditTimeline.setAllowed(canAudit);
  document.querySelector('[data-view="audit"]').hidden = !canAudit;
  document.querySelector('[data-view="rules"]').hidden = state.officeRoles.length === 0;
  ruleEditor.setRoles(state.officeRoles);
  postingConsole.setAllowed(state.officeRoles.includes("CHECKER"));
  document.querySelector('[data-view="postings"]').hidden = !state.officeRoles.includes("CHECKER");
  document.querySelector('[data-view="submit"]').hidden = !state.canMake;
  document.querySelector('[data-view="manage"]').hidden = !state.canMake && !state.canCheck;
  document.querySelectorAll('[data-open-view="submit"]').forEach((button) => { button.hidden = !state.canMake; });
  byId("unlock-section").hidden = !capabilities.backofficeRoles.includes("CHECKER");
  byId("demo-device-section").hidden = !capabilities.demoDevices;
  if (capabilities.demoDevices) await loadDemoDevices();
  [...byId("action-type").options].forEach((option) => {
    option.hidden = ["resubmit", "withdraw"].includes(option.value) ? !state.canMake : !state.canCheck;
    option.disabled = option.hidden;
  });
  byId("action-type").value = state.canCheck ? "approve" : "resubmit";
  updateActionFields();
  document.querySelector('[data-view="queue"]').hidden = !state.canCheck;
  byId("login-screen").hidden = true;
  byId("workspace").hidden = false;
  byId("user-label").textContent = state.user || "Signed in";
  showView("requests");
  loadNotificationCount();
}

function showView(view) {
  if (view === "rules" && !state.officeRoles?.length) view = "requests";
  if (view === "postings" && !state.officeRoles?.includes("CHECKER")) view = "requests";
  if (view === "audit" && document.querySelector('[data-view="audit"]').hidden) view = "requests";
  if ((view === "queue" && !state.canCheck) || (view === "submit" && !state.canMake)
      || (view === "manage" && !state.canMake && !state.canCheck)) view = "requests";
  document.querySelectorAll(".view").forEach((element) => { element.hidden = element.id !== `view-${view}`; });
  document.querySelectorAll(".nav-item").forEach((element) => {
    const selected = element.dataset.view === view;
    element.classList.toggle("active", selected);
    if (selected) element.setAttribute("aria-current", "page");
    else element.removeAttribute("aria-current");
  });
  byId("breadcrumb").textContent = titles[view];
  byId("notice").hidden = true;
  if (view === "queue") loadQueue();
  if (view === "notifications") loadNotifications();
  if (view === "requests") loadRequests();
  if (view === "rules") ruleEditor.load();
  if (view === "postings") postingConsole.load();
  if (view === "audit") auditTimeline.load();
}

function cell(row, text) {
  const element = document.createElement("td");
  element.textContent = text == null ? "—" : String(text);
  row.appendChild(element);
  return element;
}

function formatDate(value) {
  if (!value) return "—";
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? String(value) : date.toLocaleString();
}

async function loadQueue() {
  const body = byId("queue-body");
  body.replaceChildren();
  byId("queue-empty").hidden = true;
  try {
    const queue = await api("/api/checker/queue");
    byId("queue-count").textContent = String(queue.length);
    byId("queue-empty").hidden = queue.length !== 0;
    queue.forEach((item) => {
      const row = document.createElement("tr");
      cell(row, `#${item.AUTH_ID}`);
      cell(row, item.ITERATION_NO);
      cell(row, item.STAGE_ORDER);
      cell(row, formatDate(item.ASSIGNED_AT));
      cell(row, "Pending");
      const action = cell(row, "");
      const button = document.createElement("button");
      button.type = "button";
      button.className = "text-button";
      button.textContent = "Review →";
      button.addEventListener("click", () => { byId("auth-id").value = item.AUTH_ID; showView("manage"); });
      action.appendChild(button);
      body.appendChild(row);
    });
  } catch (error) { byId("queue-count").textContent = "—"; notice(error.message, true); }
}

async function loadNotificationCount() {
  try {
    const data = await api("/api/checker/notifications/unread-count");
    const badge = byId("notification-badge");
    badge.hidden = !data.unreadCount;
    badge.textContent = String(data.unreadCount || "");
  } catch { byId("notification-badge").hidden = true; }
}

async function loadNotifications() {
  const list = byId("notification-list");
  list.replaceChildren();
  try {
    const items = await api("/api/checker/notifications");
    if (!items.length) { list.textContent = "No notifications yet."; return; }
    items.forEach((item) => {
      const entry = document.createElement("div"); entry.className = "notification";
      const title = document.createElement("strong"); title.textContent = item.EVENT_TYPE || "Notification";
      const message = document.createElement("p"); message.textContent = item.MESSAGE_TEXT || "";
      const date = document.createElement("small"); date.className = "muted"; date.textContent = formatDate(item.CREATED_AT);
      entry.append(title, message, date);
      if (item.NOTIFICATION_ID && !item.READ_AT) {
        const mark = document.createElement("button"); mark.className = "text-button"; mark.type = "button"; mark.textContent = "Mark as read";
        mark.addEventListener("click", async () => { try { await api(`/api/checker/notifications/${item.NOTIFICATION_ID}/read`, { method: "PATCH" }); await loadNotifications(); loadNotificationCount(); } catch (error) { notice(error.message, true); } });
        entry.appendChild(mark);
      }
      list.appendChild(entry);
    });
  } catch (error) { notice(error.message, true); }
}

function updateActionFields() {
  const action = byId("action-type").value;
  const remarksRequired = action === "return" || action === "reject" || action === "resubmit";
  byId("remarks-field").hidden = !remarksRequired;
  byId("remarks").required = remarksRequired;
  byId("remarks").minLength = action === "resubmit" ? 1 : 10;
  byId("resubmit-amount-field").hidden = action !== "resubmit";
  byId("resubmit-amount").required = action === "resubmit";
}

function confirmationPaths(type, id) {
  const base = "/api/confirmations";
  if (type === "submit") return { otp: `${base}/${id}/otp`, one: `${base}/${id}/stage-one`, two: `${base}/${id}/stage-two` };
  if (type === "approve") return { otp: `${base}/${id}/approval-otp`, one: `${base}/${id}/approval-stage-one`, two: `${base}/${id}/approval-stage-two` };
  const segment = { return: "returns", reject: "rejections", resubmit: "resubmissions" }[type];
  return { otp: `${base}/${segment}/${id}/otp`, one: `${base}/${segment}/${id}/stage-one`, two: `${base}/${segment}/${id}/stage-two` };
}

async function beginConfirmation(type, payload) {
  if (!Object.hasOwn(confirmationEndpoints, type)) throw new Error("Invalid confirmation action.");
  const fields = { ...payload }; delete fields.idempotencyKey;
  const signature = JSON.stringify({ type, fields });
  if (state.attempt?.uncertain && state.attempt.signature !== signature) {
    throw new Error("Check the last confirmation result before starting another request.");
  }
  if (!state.attempt || state.attempt.signature !== signature) {
    state.attempt = { sessionId: state.sessionId, type, payload, signature, uncertain: false };
  }
  payload = state.attempt.payload; saveAttempt();
  let started;
  try {
    started = await api(confirmationEndpoints[type], { method: "POST", body: payload });
  } catch (error) {
    if (state.attempt) {
      if (error.code === "CONFIRMATION_EXPIRED" || error.code === scheduledReturnPassed || (!state.attempt.uncertain && error.status >= 400
        && error.status < 500 && error.code !== "RETRY_REQUIRED")) state.attempt = null;
      else state.attempt.uncertain = true;
      saveAttempt();
    }
    throw error;
  }
  if (started.status === "COMPLETED") {
    finishConfirmation(started, type, true); return;
  }
  state.attempt.uncertain = false; saveAttempt();
  const id = Number(started.confirmId);
  if (!Number.isSafeInteger(id) || id <= 0) throw new Error("Unable to start confirmation.");
  state.confirmation = { type, id, payload, paths: confirmationPaths(type, id) };
  byId("confirm-title").textContent = `Confirm ${type === "submit" ? "submission" : type}`;
  byId("confirm-description").textContent = `Confirmation #${id}`;
  byId("confirm-error").textContent = "";
  byId("otp").value = ""; byId("tpin").value = "";
  byId("otp-panel").hidden = false; byId("tpin-panel").hidden = true;
  byId("otp-field").hidden = true; byId("verify-button").disabled = true;
  byId("step-one").classList.add("current"); byId("step-two").classList.remove("current");
  byId("otp-message").textContent = "Checking verification requirements...";
  if (!byId("confirm-dialog").open) byId("confirm-dialog").showModal();
  if (started.currentStage === 1) {
    byId("otp-panel").hidden = true; byId("tpin-panel").hidden = false; byId("tpin").required = true;
    byId("step-one").classList.remove("current"); byId("step-two").classList.add("current"); byId("tpin").focus();
    return;
  }
  try {
    const result = await api(state.confirmation.paths.otp, { method: "POST" });
    const otpNeeded = result.code === "OTP_ISSUED";
    byId("otp-field").hidden = !otpNeeded;
    byId("otp-message").textContent = otpNeeded
      ? (result.demoOtp ? `Demo OTP: ${result.demoOtp}` : "Enter the one-time password sent to you.")
      : "No one-time password is required for this action.";
    byId("verify-button").disabled = false;
  } catch (error) { byId("otp-message").textContent = "Verification could not be started."; byId("confirm-error").textContent = error.message; }
}

byId("login-form").addEventListener("submit", async (event) => {
  event.preventDefault(); byId("login-error").textContent = "";
  const button = event.submitter; button.disabled = true;
  try {
    const data = await api("/api/auth/login", { method: "POST", body: { username: byId("username").value.trim(), password: byId("password").value, channel: "WEB" } });
    state.sessionId = String(data.sessionId); state.user = data.userId;
    sessionStorage.setItem("mcSessionId", state.sessionId); sessionStorage.setItem("mcUser", state.user);
    byId("password").value = "";
    await api("/api/auth/me");
    await showWorkspace();
  } catch (error) { byId("login-error").textContent = error.message; }
  finally { button.disabled = false; }
});

byId("logout").addEventListener("click", async () => {
  try { await api("/api/auth/logout", { method: "POST" }); } catch { /* The local session must still be cleared. */ }
  clearSession();
});
document.querySelectorAll("[data-view]").forEach((button) => button.addEventListener("click", () => showView(button.dataset.view)));
document.querySelectorAll("[data-open-view]").forEach((button) => button.addEventListener("click", () => showView(button.dataset.openView)));
byId("refresh-queue").addEventListener("click", loadQueue);
byId("refresh-notifications").addEventListener("click", loadNotifications);
byId("action-type").addEventListener("change", updateActionFields);
byId("close-dialog").addEventListener("click", () => byId("confirm-dialog").close());
byId("confirm-dialog").addEventListener("close", () => { byId("tpin").value = ""; byId("otp").value = ""; state.confirmation = null; });

byId("submit-form").addEventListener("submit", async (event) => {
  event.preventDefault(); const button = event.submitter; button.disabled = true;
  try { await beginConfirmation("submit", { serviceId: Number(byId("service-id").value), accountId: Number(byId("account-id").value), businessRef: byId("business-ref").value.trim(), amount: Number(byId("amount").value), idempotencyKey: crypto.randomUUID() }); }
  catch (error) { notice(error.message, true); } finally { button.disabled = false; }
});

byId("action-form").addEventListener("submit", async (event) => {
  event.preventDefault(); const button = event.submitter; button.disabled = true;
  const action = byId("action-type").value; const authId = Number(byId("auth-id").value); const key = crypto.randomUUID();
  try {
    if (action === "withdraw") {
      if (!window.confirm(`Withdraw request #${authId}?`)) return;
      const result = await api(`/api/authorizations/${authId}/withdraw?idempotencyKey=${encodeURIComponent(key)}`, { method: "POST" });
      notice(result.message || "Request withdrawn."); return;
    }
    const payload = { authId, idempotencyKey: key };
    if (action === "return" || action === "reject" || action === "resubmit") payload.remarks = byId("remarks").value.trim();
    if (action === "resubmit") { payload.amount = Number(byId("resubmit-amount").value); payload.businessRef = null; }
    await beginConfirmation(action, payload);
  } catch (error) { notice(error.message, true); } finally { button.disabled = false; }
});

byId("verify-button").addEventListener("click", async () => {
  const confirmation = state.confirmation; if (!confirmation) return;
  const button = byId("verify-button"); button.disabled = true; byId("confirm-error").textContent = "";
  try {
    await api(confirmation.paths.one, { method: "POST", body: { confirmId: confirmation.id, otp: byId("otp").value.trim() || null } });
    byId("otp-panel").hidden = true; byId("tpin-panel").hidden = false; byId("tpin").required = true;
    byId("step-one").classList.remove("current"); byId("step-two").classList.add("current"); byId("tpin").focus();
  } catch (error) { byId("confirm-error").textContent = error.message; } finally { button.disabled = false; }
});

byId("confirm-form").addEventListener("submit", async (event) => {
  event.preventDefault(); const confirmation = state.confirmation; if (!confirmation || byId("tpin-panel").hidden) return;
  if (state.attempt?.uncertain) { byId("confirm-error").textContent = "Check the confirmation result before trying again."; return; }
  const button = event.submitter; button.disabled = true; byId("confirm-error").textContent = "";
  let executionSent = false;
  try {
    const nonce = clientNonce();
    const challengePath = `/api/confirmations/${confirmation.id}/pin-challenge`;
    let challenge;
    try {
      challenge = await api(challengePath, { method: "POST", body: { clientNonce: nonce } });
    } catch (error) {
      if (error.code !== "PIN_ENROLLMENT_REQUIRED") throw error;
      await api("/api/auth/pin-enrollment", { method: "POST", body: { pin: byId("tpin").value } });
      challenge = await api(challengePath, { method: "POST", body: { clientNonce: nonce } });
    }
    const proof = await createPinProof(byId("tpin").value, challenge, nonce);
    const body = confirmation.type === "submit" ? { confirmId: confirmation.id, tpin: proof.payload, submission: confirmation.payload } : { tpin: proof.payload };
    executionSent = true;
    const result = await api(confirmation.paths.two, { method: "POST", body });
    if (!verifyServerProof(proof.serverProof, result.serverProof)) throw new Error("Server confirmation could not be verified. Check the request status before retrying.");
    finishConfirmation(result, confirmation.type);
  } catch (error) {
    if (error.code === scheduledReturnPassed) { state.attempt = null; saveAttempt(); }
    else if (executionSent && state.attempt && (!error.status || error.status >= 500 || error.status === 409)) {
      state.attempt.uncertain = true; saveAttempt();
    }
    byId("confirm-error").textContent = state.attempt?.uncertain
      ? "The action's result could not be confirmed. Check its result before trying again." : error.message;
  }
  finally { byId("tpin").value = ""; button.disabled = state.attempt?.uncertain === true; }
});

async function checkLastConfirmation() {
  const attempt = state.attempt; if (!attempt) return;
  byId("check-last-result").disabled = true; byId("check-confirmation-result").disabled = true;
  try { await beginConfirmation(attempt.type, attempt.payload); }
  catch (error) { notice(error.message, true); byId("confirm-error").textContent = error.message; }
  finally { byId("check-last-result").disabled = false; byId("check-confirmation-result").disabled = false; }
}
byId("check-last-result").addEventListener("click", checkLastConfirmation);
byId("check-confirmation-result").addEventListener("click", checkLastConfirmation);

async function loadChat() {
  if (!state.chatId) return;
  try {
    const messages = await api(`/api/authorizations/${state.chatId}/chat`);
    const container = byId("chat-messages"); container.replaceChildren();
    if (!messages.length) { container.textContent = "No messages yet."; return; }
    messages.forEach((item) => {
      const entry = document.createElement("div"); entry.className = "chat-message";
      const sender = document.createElement("strong"); sender.textContent = item.senderId || "Participant";
      const message = document.createElement("p"); message.textContent = item.messageText || "";
      entry.append(sender, message); container.appendChild(entry);
    });
  } catch (error) { notice(error.message, true); }
}
byId("open-chat").addEventListener("click", () => {
  if (!byId("auth-id").reportValidity()) return;
  state.chatId = Number(byId("auth-id").value); byId("chat-title").textContent = `Request #${state.chatId}`;
  byId("chat-section").hidden = false; loadChat();
});
byId("refresh-chat").addEventListener("click", loadChat);
byId("chat-form").addEventListener("submit", async (event) => {
  event.preventDefault(); if (!state.chatId) return; const button = event.submitter; button.disabled = true;
  try { await api(`/api/authorizations/${state.chatId}/chat`, { method: "POST", body: { messageText: byId("chat-text").value } }); byId("chat-text").value = ""; await loadChat(); }
  catch (error) { notice(error.message, true); } finally { button.disabled = false; }
});

async function loadRequests() {
  const body = byId("request-body");
  body.replaceChildren(); byId("request-detail").hidden = true;
  byId("requests-prev").disabled = true; byId("requests-next").disabled = true;
  try {
    const rows = await api(`/api/workspace/requests?status=${encodeURIComponent(byId("request-filter").value)}&page=${requestPage}`);
    byId("request-empty").hidden = rows.length > 0;
    byId("requests-page").textContent = `Page ${requestPage + 1}`;
    byId("requests-prev").disabled = requestPage === 0;
    byId("requests-next").disabled = rows.length < 25;
    for (const item of rows) {
      const row = document.createElement("tr");
      [item.AUTH_ID, item.BUSINESS_REF, item.AMOUNT, statusNames[item.AUTH_STATUS], item.CR_BY].forEach((value) => cell(row, value));
      const button = document.createElement("button"); button.type = "button"; button.className = "text-button"; button.textContent = "View";
      button.addEventListener("click", () => loadRequestDetail(item.AUTH_ID)); cell(row, "").append(button); body.append(row);
    }
  } catch (error) { notice(error.message, true); }
}

function demoDeviceId() {
  const key = `mcDemoDevice:${state.user}`;
  let id = localStorage.getItem(key);
  if (!id) { id = crypto.randomUUID(); localStorage.setItem(key, id); }
  return id;
}
async function loadDemoDevices() {
  try {
    const devices = await api("/api/workspace/demo-devices");
    byId("demo-device-enabled").checked = devices.some((row) => row.DEVICE_ID === demoDeviceId() && row.ACTIVE_FLAG === "Y");
    const receipts = await api("/api/workspace/demo-devices/receipts");
    historyLines("demo-receipts", receipts, (row) => `${formatDate(row.DELIVERED_AT)} | Demo only | #${row.AUTH_ID} | ${row.MESSAGE_TEXT}`);
  } catch (error) { notice(error.message, true); }
}
byId("refresh-receipts").addEventListener("click", loadDemoDevices);
byId("demo-device-enabled").addEventListener("change", async (event) => {
  const input = event.target; input.disabled = true;
  try { await api(`/api/workspace/demo-devices/${demoDeviceId()}`, { method: "PUT", body: { active: input.checked } }); }
  catch (error) { input.checked = !input.checked; notice(error.message, true); }
  finally { input.disabled = false; }
});

function historyLines(id, rows, describe) {
  const container = byId(id); container.replaceChildren();
  if (!rows.length) { container.textContent = "No records."; return; }
  rows.forEach((item) => { const line = document.createElement("p"); line.textContent = describe(item); container.append(line); });
}

async function loadRequestDetail(id) {
  byId("request-detail").hidden = true;
  try {
    const detail = await api(`/api/workspace/requests/${id}`);
    const item = detail.request;
    byId("request-title").textContent = `Request #${id}`;
    byId("request-summary").textContent = `${item.ACCOUNT_REF} | ${item.AMOUNT} | ${statusNames[item.AUTH_STATUS]} | Iteration ${item.ITER_SL}`;
    historyLines("posting-history", detail.posting, (row) => `Attempt ${row.ATTEMPT_NO}: ${row.POSTING_STATUS} ${row.CBS_REFERENCE || row.ERROR_CODE || ""}`);
    historyLines("decision-history", detail.history, (row) => `${formatDate(row.CREATED_AT)} | Iteration ${row.ITERATION_NO} | ${row.ACTOR_ID} | ${row.ACTION_CODE} | ${row.REMARKS || ""}`);
    historyLines("conversation-history", detail.conversation, (row) => `${formatDate(row.CREATED_AT)} | Iteration ${row.ITERATION_NO} | ${row.SENDER_ID}: ${row.MESSAGE_TEXT}`);
    byId("request-detail").hidden = false;
  } catch (error) { notice(error.message, true); }
}

byId("refresh-requests").addEventListener("click", loadRequests);
byId("request-filter").addEventListener("change", () => { requestPage = 0; loadRequests(); });
byId("requests-prev").addEventListener("click", () => { requestPage = Math.max(0, requestPage - 1); loadRequests(); });
byId("requests-next").addEventListener("click", () => { requestPage++; loadRequests(); });
byId("password-change-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  if (byId("new-password").value !== byId("repeat-password").value) { notice("The new passwords do not match.", true); return; }
  const button = event.submitter; button.disabled = true;
  try {
    await api("/api/auth/password", { method: "POST", body: { currentPassword: byId("current-password").value, newPassword: byId("new-password").value } });
    clearSession(); byId("login-error").textContent = "Password changed. Sign in again.";
  } catch (error) { notice(error.message, true); }
  finally { event.target.reset(); button.disabled = false; }
});
byId("unlock-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  const user = byId("unlock-user").value.trim();
  if (!window.confirm(`Unlock ${user} and end their existing sessions?`)) return;
  const button = event.submitter; button.disabled = true;
  try { await api(`/api/backoffice/users/${encodeURIComponent(user)}/unlock`, { method: "POST" }); notice("Account unlocked. The user must sign in again."); }
  catch (error) { notice(error.message, true); } finally { button.disabled = false; }
});

updateActionFields();
if (state.sessionId) api("/api/auth/me").then(showWorkspace).catch(() => clearSession());
document.addEventListener("visibilitychange", checkSessionStatus);
window.setInterval(checkSessionStatus, sessionCheckInterval);
