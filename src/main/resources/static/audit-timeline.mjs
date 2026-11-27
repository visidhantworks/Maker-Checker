const endpoint = "/api/backoffice/audit/requests";
const actionNames = { S: "Submitted", A: "Approved", Q: "Returned", T: "Resubmitted", R: "Rejected", W: "Withdrawn", E: "Expired" };
const chatNames = { CHAT: "Chat message", RETURN: "Return note", RESUBMIT: "Resubmission note", SYSTEM: "System note" };
const metadata = { REQ_FROM: "Channel", CLIENT_IP: "Client IP", USER_AGENT: "User agent", SESSION_ID_HASH: "Session hash" };

const byId = (id) => document.getElementById(id);

function element(tag, text, className = "") {
  const node = document.createElement(tag);
  node.textContent = text ?? "-";
  if (className) node.className = className;
  return node;
}

function eventRow(event, formatDate) {
  const row = document.createElement("li");
  const names = event.EVENT_SOURCE === "ACTION" ? actionNames : chatNames;
  const heading = document.createElement("div");
  heading.className = "audit-event-heading";
  heading.append(element("strong", names[event.EVENT_CODE] || event.EVENT_CODE),
    element("span", `Iteration ${event.ITERATION_NO} / ${event.ACTOR_ID || "System"}`, "muted audit-event-meta"),
    element("time", formatDate(event.CREATED_AT), "muted audit-event-meta"));
  row.append(heading);
  if (event.EVENT_TEXT) row.append(element("p", event.EVENT_TEXT, "audit-event-text"));
  const fields = Object.entries(metadata).filter(([key]) => event[key]);
  if (fields.length) {
    const details = document.createElement("details");
    const list = document.createElement("dl");
    for (const [key, label] of fields) list.append(element("dt", label), element("dd", event[key]));
    details.append(element("summary", "Audit metadata"), list);
    row.append(details);
  }
  return row;
}

export function createAuditTimeline({ api, notice, formatDate, statusNames }) {
  let allowed = false, generation = 0, requestPage = 0, eventPage = 0, selected = null;

  function pager(prefix, page, more) {
    byId(`${prefix}-prev`).disabled = page <= 0;
    byId(`${prefix}-next`).disabled = !more;
    byId(`${prefix}-page`).textContent = page < 0 ? "" : `Page ${page + 1}`;
  }

  function requestRow(request) {
    const row = document.createElement("tr");
    row.append(element("td", `#${request.AUTH_ID}`), element("td", request.BUSINESS_REF),
      element("td", statusNames[request.AUTH_STATUS] || request.AUTH_STATUS), element("td", request.CR_BY));
    const action = document.createElement("td");
    const button = element("button", "View", "text-button");
    button.type = "button";
    button.setAttribute("aria-label", `View timeline for request ${request.AUTH_ID}`);
    button.addEventListener("click", () => loadTimeline(request.AUTH_ID, 0, true));
    action.append(button);
    row.append(action);
    return row;
  }

  function showRequests() {
    generation++;
    selected = null;
    byId("audit-detail").hidden = true;
    byId("audit-events").replaceChildren();
    byId("audit-requests").hidden = false;
  }

  function showError(error, ticket) {
    if (ticket !== generation) return;
    if (error.status === 403) {
      showRequests();
      byId("audit-request-list").replaceChildren();
      pager("audit-requests", -1, false);
    }
    notice(error.message, true);
  }

  async function loadRequests(page = 0) {
    if (!allowed) return;
    showRequests();
    const ticket = generation;
    const params = new URLSearchParams({ page: String(page) });
    const filter = byId("audit-request-id").value;
    if (filter) params.set("authId", filter);
    byId("audit-request-list").replaceChildren();
    byId("audit-request-empty").hidden = true;
    pager("audit-requests", -1, false);
    try {
      const data = await api(`${endpoint}?${params}`, { cache: "no-store" });
      if (ticket !== generation) return;
      requestPage = page;
      byId("audit-request-list").replaceChildren(...data.requests.map(requestRow));
      byId("audit-request-empty").hidden = data.requests.length > 0;
      pager("audit-requests", page, data.hasMore);
    } catch (error) { showError(error, ticket); }
  }

  async function loadTimeline(id, page, focus = false) {
    if (!allowed || id === null) return;
    const ticket = ++generation;
    try {
      const data = await api(`${endpoint}/${encodeURIComponent(id)}?page=${page}`, { cache: "no-store" });
      if (ticket !== generation) return;
      selected = id;
      eventPage = page;
      const request = data.request;
      byId("audit-title").textContent = `Request #${request.AUTH_ID}`;
      byId("audit-summary").textContent = `${request.BUSINESS_REF} / ${statusNames[request.AUTH_STATUS] || request.AUTH_STATUS} / ${request.CR_BY}`;
      byId("audit-events").replaceChildren(...data.events.map((event) => eventRow(event, formatDate)));
      byId("audit-event-empty").hidden = data.events.length > 0;
      pager("audit-events", page, data.hasMore);
      byId("audit-requests").hidden = true;
      byId("audit-detail").hidden = false;
      if (focus) byId("audit-title").focus();
    } catch (error) { showError(error, ticket); }
  }

  byId("audit-search").addEventListener("submit", (event) => { event.preventDefault(); loadRequests(); });
  byId("audit-clear-search").addEventListener("click", () => { byId("audit-search").reset(); loadRequests(); });
  byId("audit-back").addEventListener("click", () => { showRequests(); byId("audit-request-id").focus(); });
  byId("audit-requests-prev").addEventListener("click", () => loadRequests(requestPage - 1));
  byId("audit-requests-next").addEventListener("click", () => loadRequests(requestPage + 1));
  byId("audit-events-prev").addEventListener("click", () => loadTimeline(selected, eventPage - 1));
  byId("audit-events-next").addEventListener("click", () => loadTimeline(selected, eventPage + 1));

  return { load: loadRequests, setAllowed(value) {
    allowed = value;
    if (value) return;
    showRequests();
    byId("audit-search").reset();
    byId("audit-request-list").replaceChildren();
    byId("audit-title").textContent = "";
    byId("audit-summary").textContent = "";
  } };
}
