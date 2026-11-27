const byId = (id) => document.getElementById(id);
const names = { NOT_STARTED: "Awaiting initial posting", FAILED: "Confirmed failure", PENDING: "Pending / outcome unknown", SUCCESS: "Posted" };
function cell(row, text) { const td = document.createElement("td"); td.textContent = String(text ?? ""); row.append(td); return td; }

export function createPostingConsole({ api, notice, user, formatDate }) {
  let allowed = false, page = 0, selected = null, generation = 0;
  async function load() {
    if (!allowed) return;
    const version = ++generation;
    selected = null; byId("posting-detail").hidden = true;
    byId("posting-list").replaceChildren(); byId("posting-prev").disabled = true; byId("posting-next").disabled = true;
    try {
      const result = await api(`/api/backoffice/postings?state=${encodeURIComponent(byId("posting-filter").value)}&page=${page}`);
      if (version !== generation) return;
      byId("posting-adapter").textContent = result.demo ? "DEMO CBS" : "CBS";
      byId("posting-empty").hidden = result.items.length > 0;
      byId("posting-page").textContent = `Page ${page + 1}`;
      byId("posting-prev").disabled = page === 0; byId("posting-next").disabled = result.items.length < 25;
      result.items.forEach((item) => {
        const row = document.createElement("tr"); row.dataset.authId = item.AUTH_ID;
        [item.AUTH_ID, item.BUSINESS_REF, names[item.POSTING_STATUS], item.CBS_REFERENCE || item.ERROR_CODE || ""].forEach((value) => cell(row, value));
        const view = document.createElement("button"); view.type = "button"; view.className = "text-button"; view.textContent = "View";
        view.addEventListener("click", () => detail(item.AUTH_ID)); cell(row, "").append(view); byId("posting-list").append(row);
      });
    } catch (error) { if (version === generation) notice(error.message, true); }
  }
  async function detail(auth) {
    if (!allowed) return;
    const version = ++generation;
    byId("posting-detail").hidden = true; selected = null;
    try {
      const result = await api(`/api/backoffice/postings/${auth}`);
      if (version !== generation) return;
      selected = result;
      const request = result.request;
      const listRow = byId("posting-list").querySelector(`tr[data-auth-id="${auth}"]`);
      if (listRow) {
        const filter = byId("posting-filter").value;
        if (filter !== "ALL" && filter !== request.POSTING_STATUS) listRow.remove();
        else {
          listRow.cells[2].textContent = names[request.POSTING_STATUS];
          listRow.cells[3].textContent = result.attempts[0]?.CBS_REFERENCE || result.attempts[0]?.ERROR_CODE || "";
        }
        byId("posting-empty").hidden = byId("posting-list").rows.length > 0;
      }
      byId("posting-title").textContent = `Posting for request #${auth}`;
      byId("posting-summary").textContent = `${request.BUSINESS_REF} | ${request.ACCOUNT_REF} | ${names[request.POSTING_STATUS]}`;
      byId("posting-state").textContent = result.busy ? "An operation is in progress." : request.POSTING_STATUS === "PENDING" ? "CBS outcome unconfirmed; retries blocked." : names[request.POSTING_STATUS];
      byId("posting-retry").hidden = !result.canRetry; byId("posting-reconcile").hidden = !result.canReconcile;
      byId("posting-attempts").replaceChildren();
      result.attempts.forEach((attempt) => {
        const row = document.createElement("tr");
        [attempt.ATTEMPT_NO, names[attempt.POSTING_STATUS], attempt.CBS_REFERENCE || attempt.ERROR_CODE || "", formatDate(attempt.STARTED_AT), formatDate(attempt.COMPLETED_AT)].forEach((value) => cell(row, value));
        byId("posting-attempts").append(row);
      });
      if (!result.attempts.length) { const row = document.createElement("tr"); cell(row, "No posting attempts.").colSpan = 5; byId("posting-attempts").append(row); }
      byId("posting-detail").hidden = false;
      byId("posting-detail").scrollIntoView({ block: "nearest" });
    } catch (error) { if (version === generation) notice(error.message, true); }
  }
  async function act(reconcile) {
    if (!allowed || !selected || (reconcile ? !selected.canReconcile : !selected.canRetry)) return;
    const auth = selected.request.AUTH_ID, expected = selected.attempts[0].POSTING_ATTEMPT_ID;
    if (!window.confirm(`${reconcile ? "Reconcile CBS outcome for" : "Retry confirmed failed posting for"} request #${auth}?`)) return;
    const storageKey = `mcPostingRetry:${user()}:${auth}:${expected}`;
    const body = { expectedAttemptId: expected };
    if (!reconcile) {
      let key = sessionStorage.getItem(storageKey);
      if (!key) { key = crypto.randomUUID(); sessionStorage.setItem(storageKey, key); }
      body.idempotencyKey = key;
    }
    const version = generation;
    byId("posting-retry").disabled = true; byId("posting-reconcile").disabled = true;
    try {
      const response = await api(`/api/backoffice/postings/${auth}/${reconcile ? "reconcile" : "retry"}`, { method: "POST", body });
      if (!reconcile) sessionStorage.removeItem(storageKey);
      if (version !== generation) return;
      await detail(auth); notice(response.message, response.status === "FAILED");
    } catch (error) {
      // Keep the retry key on connection/response failures so resubmission cannot create another attempt.
      if (version === generation) { await detail(auth); notice(error.message, true); }
    } finally { byId("posting-retry").disabled = false; byId("posting-reconcile").disabled = false; }
  }
  byId("refresh-postings").addEventListener("click", load);
  byId("posting-filter").addEventListener("change", () => { page = 0; load(); });
  byId("posting-prev").addEventListener("click", () => { page = Math.max(0, page - 1); load(); });
  byId("posting-next").addEventListener("click", () => { page++; load(); });
  byId("posting-refresh-detail").addEventListener("click", () => { if (selected) detail(selected.request.AUTH_ID); });
  byId("posting-retry").addEventListener("click", () => act(false));
  byId("posting-reconcile").addEventListener("click", () => act(true));
  return { load, setAllowed(value) { allowed = value; selected = null; page = 0; ++generation; byId("posting-detail").hidden = true; } };
}
