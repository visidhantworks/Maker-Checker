const byId = (id) => document.getElementById(id);

function option(select, value, text) {
  const item = document.createElement("option"); item.value = String(value); item.textContent = text; select.append(item);
}
function button(text, title, action) {
  const item = document.createElement("button"); item.type = "button"; item.className = "text-button";
  item.textContent = text; item.title = title; item.setAttribute("aria-label", title); item.addEventListener("click", action); return item;
}
function cell(row, element) {
  const td = document.createElement("td");
  if (element instanceof Node) td.append(element); else td.textContent = String(element ?? "");
  row.append(td); return td;
}

export function createRuleEditor({ api, notice, user }) {
  let roles = [], catalog = { rules: [], accounts: [], services: [] }, base = null, review = null;
  let generation = 0;
  const canMake = () => roles.includes("MAKER");
  const canCheck = () => roles.includes("CHECKER");
  const fail = (error) => notice(error.message, true);
  const guarded = (action) => async () => { try { await action(); } catch (error) { fail(error); } };

  function settings() {
    const custom = byId("rule-type").value === "C";
    byId("rule-min-field").hidden = byId("rule-type").value !== "M";
    byId("rule-order-field").hidden = !custom;
    byId("rule-min").required = byId("rule-type").value === "M";
    document.querySelectorAll("#rule-stages input").forEach((input) => {
      input.disabled = !custom || !canMake(); if (!custom) input.value = "1";
    });
  }
  function renumber() {
    [...byId("rule-stages").rows].forEach((row, index) => { row.cells[0].textContent = String(index + 1); });
  }
  function stage(data = {}) {
    if (byId("rule-stages").rows.length >= 20) throw new Error("A rule can contain at most 20 stages.");
    const row = document.createElement("tr"); cell(row, "");
    const select = document.createElement("select"); select.setAttribute("aria-label", "Required role");
    option(select, "C", "Checker (C or MC)"); option(select, "MC", "Maker-checker (MC)"); select.value = data.REQUIRED_ROLE || "C"; select.disabled = !canMake(); cell(row, select);
    const count = document.createElement("input"); count.type = "number"; count.min = "1"; count.max = "999"; count.step = "1"; count.required = true;
    count.setAttribute("aria-label", "Required approvers"); count.value = data.REQUIRED_COUNT || 1; cell(row, count);
    const order = cell(row, "");
    order.append(button("↑", "Move stage up", () => { if (row.previousElementSibling) row.previousElementSibling.before(row); renumber(); }),
      button("↓", "Move stage down", () => { if (row.nextElementSibling) row.nextElementSibling.after(row); renumber(); }));
    cell(row, button("×", "Remove stage", () => { row.remove(); renumber(); }));
    row.querySelectorAll("button").forEach((item) => { item.disabled = !canMake(); });
    byId("rule-stages").append(row); renumber(); settings();
  }
  function slab(data = {}) {
    if (byId("rule-slabs").rows.length >= 50) throw new Error("A rule can contain at most 50 slabs.");
    const row = document.createElement("tr"), account = document.createElement("select"); account.setAttribute("aria-label", "Slab account");
    catalog.accounts.forEach((item) => option(account, item.ACCOUNT_ID, `${item.ACCOUNT_REF} (#${item.ACCOUNT_ID})`));
    if (data.ACCOUNT_ID) account.value = String(data.ACCOUNT_ID); account.required = true; account.disabled = !canMake(); cell(row, account);
    for (const field of ["MIN_AMOUNT", "MAX_AMOUNT"]) {
      const input = document.createElement("input"); input.type = "number"; input.min = "0"; input.step = "0.01";
      input.setAttribute("aria-label", field === "MIN_AMOUNT" ? "Minimum amount" : "Maximum amount"); input.required = field === "MIN_AMOUNT";
      input.value = data[field] ?? (field === "MIN_AMOUNT" ? "0" : ""); input.disabled = !canMake(); cell(row, input);
    }
    const remove = button("×", "Remove slab", () => row.remove()); remove.disabled = !canMake(); cell(row, remove); byId("rule-slabs").append(row);
  }
  function populate(detail) {
    const rule = detail?.rule;
    base = rule?.RULE_ID ?? null;
    byId("rule-editor-title").textContent = base ? `Rule #${base}` : "New rule";
    byId("rule-name").value = rule?.RULE_NAME || "";
    byId("rule-service").value = String(rule?.SERVICE_ID || catalog.services[0]?.SERVICE_ID || "");
    byId("rule-type").value = rule?.RULE_TYPE || "O";
    byId("rule-min").value = rule?.MIN_APPROVERS || 1;
    byId("rule-ordered").checked = rule?.ORDERED_FLAG === "Y";
    byId("rule-auto-auth").checked = rule?.AUTO_AUTH_ALLOWED === "Y";
    byId("rule-stages").replaceChildren(); byId("rule-slabs").replaceChildren();
    (detail?.stages || [{}]).forEach(stage);
    (detail?.slabs.filter((item) => item.ACTIVE_FLAG === "Y") || [{}]).forEach(slab);
    ["rule-name", "rule-service", "rule-type", "rule-min", "rule-ordered", "rule-auto-auth", "add-rule-stage", "add-rule-slab"].forEach((id) => { byId(id).disabled = !canMake(); });
    byId("propose-rule").hidden = !canMake(); byId("rule-editor").hidden = false; settings();
  }
  async function selectRule() {
    const id = byId("rule-select").value, version = ++generation;
    byId("rule-editor").hidden = true;
    if (!id) return;
    const detail = await api(`/api/backoffice/rules/${id}`);
    if (version === generation) populate(detail);
  }
  function description(parent, detail) {
    const rule = detail.rule || detail.draft;
    const line = document.createElement("p");
    line.textContent = `${rule.RULE_NAME} | Service #${rule.SERVICE_ID} | Type ${rule.RULE_TYPE} | Minimum ${rule.MIN_APPROVERS} | ${rule.ORDERED_FLAG === "Y" ? "Ordered" : "Unordered"} | Auto-authorisation ${rule.AUTO_AUTH_ALLOWED === "Y" ? "allowed" : "not allowed"}`; parent.append(line);
    detail.stages.forEach((item) => { const p = document.createElement("p"); p.textContent = `Stage ${item.STAGE_ORDER}: ${item.REQUIRED_ROLE}, count ${item.REQUIRED_COUNT}`; parent.append(p); });
    detail.slabs.forEach((item) => { const p = document.createElement("p"); p.textContent = `Account #${item.ACCOUNT_ID}: ${item.MIN_AMOUNT} to ${item.MAX_AMOUNT ?? "unlimited"}${item.ACTIVE_FLAG === "N" ? " (inactive)" : ""}`; parent.append(p); });
  }
  async function openReview(item, legacy = false) {
    review = null; byId("rule-review").hidden = true;
    const content = byId("rule-review-content"); content.replaceChildren();
    if (legacy) {
      const line = document.createElement("p"); line.textContent = `Rule #${item.RULE_ID}, stage ${item.STAGE_ORDER}: ${item.OLD_COUNT} to ${item.NEW_COUNT}`; content.append(line);
    } else {
      const detail = await api(`/api/backoffice/rule-drafts/${item.DRAFT_ID}`);
      item = detail.draft;
      if (detail.original.rule) { const h = document.createElement("h3"); h.textContent = "Current rule version"; content.append(h); description(content, detail.original); }
      const h = document.createElement("h3"); h.textContent = "Proposed version"; content.append(h); description(content, detail);
    }
    review = { id: legacy ? item.CHANGE_ID : item.DRAFT_ID, legacy };
    byId("rule-review-title").textContent = `${legacy ? "Count change" : "Proposal"} #${review.id} | ${item.STATUS}`;
    const actionable = canCheck() && item.STATUS === "PENDING" && item.PROPOSED_BY !== user();
    byId("approve-rule").hidden = !actionable; byId("reject-rule").hidden = !actionable; byId("rule-review").hidden = false;
    byId("rule-review").scrollIntoView({ block: "nearest" });
  }
  async function proposals(version) {
    byId("rule-drafts").replaceChildren(); byId("rule-review").hidden = true; review = null;
    const drafts = await api("/api/backoffice/rule-drafts"), legacy = await api("/api/backoffice/rule-changes");
    if (version !== generation) return;
    for (const [items, isLegacy] of [[drafts, false], [legacy, true]]) {
      items.forEach((item) => {
        const row = document.createElement("tr"); cell(row, `${isLegacy ? "Count" : "Draft"} #${isLegacy ? item.CHANGE_ID : item.DRAFT_ID}`);
        cell(row, item.RULE_NAME || `Rule #${item.RULE_ID}`); cell(row, item.PROPOSED_BY); cell(row, item.STATUS);
        cell(row, button("Review", "Review proposed rule", guarded(() => openReview(item, isLegacy)))); byId("rule-drafts").append(row);
      });
    }
    if (!drafts.length && !legacy.length) { const row = document.createElement("tr"); const td = cell(row, "No proposals."); td.colSpan = 5; byId("rule-drafts").append(row); }
  }
  async function load() {
    const version = ++generation;
    try {
      byId("rule-editor").hidden = true; byId("rule-review").hidden = true;
      const result = await api("/api/backoffice/rules");
      if (version !== generation) return;
      catalog = result;
      byId("rule-select").replaceChildren(); option(byId("rule-select"), "", "Select a rule");
      catalog.rules.forEach((item) => option(byId("rule-select"), item.RULE_ID, `#${item.RULE_ID} ${item.RULE_NAME}`));
      byId("rule-service").replaceChildren(); catalog.services.forEach((item) => option(byId("rule-service"), item.SERVICE_ID, item.SERVICE_NAME));
      byId("new-rule").hidden = !canMake(); await proposals(version);
    } catch (error) { fail(error); }
  }
  byId("refresh-rules").addEventListener("click", load);
  byId("rule-select").addEventListener("change", guarded(selectRule));
  byId("new-rule").addEventListener("click", () => { ++generation; byId("rule-select").value = ""; populate(null); });
  byId("rule-type").addEventListener("change", settings);
  byId("add-rule-stage").addEventListener("click", guarded(() => stage()));
  byId("add-rule-slab").addEventListener("click", guarded(() => slab()));
  byId("rule-editor").addEventListener("submit", async (event) => {
    event.preventDefault(); if (!canMake()) return;
    const submit = byId("propose-rule"); submit.disabled = true;
    try {
      const type = byId("rule-type").value;
      const stages = [...byId("rule-stages").rows].map((row) => ({ role: row.querySelector("select").value, count: Number(row.querySelector("input").value) }));
      const slabs = [...byId("rule-slabs").rows].map((row) => { const inputs = row.querySelectorAll("input"); return { accountId: Number(row.querySelector("select").value), minAmount: inputs[0].value, maxAmount: inputs[1].value || null }; });
      if (!stages.length || !slabs.length) throw new Error("At least one stage and one slab are required.");
      if (type === "S" && stages.length !== 1) throw new Error("Specified-role approval requires exactly one stage.");
      const result = await api("/api/backoffice/rule-drafts", { method: "POST", body: { baseRuleId: base, name: byId("rule-name").value.trim(), serviceId: Number(byId("rule-service").value), type, minApprovers: type === "M" ? Number(byId("rule-min").value) : 1, orderedFlag: type === "C" && byId("rule-ordered").checked ? "Y" : "N", autoAuthAllowed: byId("rule-auto-auth").checked ? "Y" : "N", stages, slabs } });
      await load(); notice(`Proposal #${result.draftId} submitted for checker approval.`);
    } catch (error) { fail(error); } finally { submit.disabled = false; }
  });
  async function decide(approve) {
    if (!review || !canCheck() || !window.confirm(`${approve ? "Approve" : "Reject"} proposal #${review.id}?`)) return;
    byId("approve-rule").disabled = true; byId("reject-rule").disabled = true;
    try {
      await api(`/api/backoffice/${review.legacy ? "rule-changes" : "rule-drafts"}/${review.id}/decision`, { method: "POST", body: { approve } });
      await load(); notice(approve ? "Rule proposal approved." : "Rule proposal rejected.");
    } catch (error) { fail(error); } finally { byId("approve-rule").disabled = false; byId("reject-rule").disabled = false; }
  }
  byId("approve-rule").addEventListener("click", () => decide(true)); byId("reject-rule").addEventListener("click", () => decide(false));
  return { load, setRoles(value) { roles = value; ++generation; byId("rule-editor").hidden = true; byId("rule-review").hidden = true; review = null; } };
}
