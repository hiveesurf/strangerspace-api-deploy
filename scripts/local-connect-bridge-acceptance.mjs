#!/usr/bin/env node
/**
 * Local acceptance harness for Connect Again + Bridge Rooms against a running API.
 * Usage: node backend/scripts/local-connect-bridge-acceptance.mjs [baseUrl]
 */
import { execSync } from "node:child_process";

const BASE = process.argv[2] || "http://localhost:8080";

const results = [];

function clearGuestCreateLimit() {
  try {
    execSync(
      `docker exec infra-redis-1 sh -c 'redis-cli --scan --pattern "rate:*" | while read k; do redis-cli DEL \"$k\" >/dev/null; done'`,
      { stdio: "ignore" }
    );
  } catch {
    /* redis/docker optional for remote base URLs */
  }
}

function record(id, title, ok, detail = "") {
  results.push({ id, title, ok, detail: String(detail).slice(0, 400) });
  const mark = ok ? "PASS" : "FAIL";
  console.log(`${mark}  ${id}  ${title}${detail ? ` — ${String(detail).slice(0, 160)}` : ""}`);
}

class Guest {
  constructor(label) {
    this.label = label;
    this.cookies = new Map();
    this.csrf = "";
    this.deviceId = `dev_${label}_${Math.random().toString(36).slice(2)}${Date.now().toString(36)}`.slice(0, 32);
  }

  store(res) {
    const raw = res.headers.getSetCookie?.() || [];
    for (const line of raw) {
      const [pair] = line.split(";");
      const i = pair.indexOf("=");
      if (i > 0) this.cookies.set(pair.slice(0, i), pair.slice(i + 1));
    }
    if (this.cookies.has("XSRF-TOKEN")) this.csrf = this.cookies.get("XSRF-TOKEN");
  }

  header() {
    return [...this.cookies.entries()].map(([k, v]) => `${k}=${v}`).join("; ");
  }

  async get(path) {
    const res = await fetch(`${BASE}${path}`, { headers: { Cookie: this.header() } });
    this.store(res);
    const body = await res.text();
    return { status: res.status, body };
  }

  async post(path, body = "{}") {
    const res = await fetch(`${BASE}${path}`, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Cookie: this.header(),
        "X-XSRF-TOKEN": this.csrf || this.cookies.get("XSRF-TOKEN") || "",
        "X-Device-Id": this.deviceId,
      },
      body: body == null || body === "" ? "{}" : body,
    });
    this.store(res);
    return { status: res.status, body: await res.text() };
  }

  async del(path) {
    const res = await fetch(`${BASE}${path}`, {
      method: "DELETE",
      headers: {
        Cookie: this.header(),
        "X-XSRF-TOKEN": this.csrf || this.cookies.get("XSRF-TOKEN") || "",
      },
    });
    this.store(res);
    return { status: res.status, body: await res.text() };
  }

  static async open(label) {
    clearGuestCreateLimit();
    const g = new Guest(label);
    await g.get("/api/v1/csrf");
    let created = await g.post("/api/v1/guest-sessions", "");
    if (created.status === 429) {
      clearGuestCreateLimit();
      await new Promise((r) => setTimeout(r, 200));
      created = await g.post("/api/v1/guest-sessions", "");
    }
    if (created.status !== 201) throw new Error(`guest create ${created.status} ${created.body}`);
    const age = await g.post("/api/v1/guest-sessions/current/age", JSON.stringify({ birthDate: "1990-05-01" }));
    if (!age.body.includes('"age":"ADULT"')) throw new Error(`age ${age.status} ${age.body}`);
    const email = `${label}-${Date.now()}@example.invalid`;
    const login = await g.post(
      "/api/v1/auth/test-login",
      JSON.stringify({ email, displayName: `Tester ${label}` })
    );
    if (login.status !== 200 || !login.body.includes('"signedIn":true')) {
      throw new Error(
        `auth test-login ${login.status} ${login.body} (set AUTH_TEST_LOGIN_ENABLED=true for local acceptance)`
      );
    }
    return g;
  }
}

function extract(json, field) {
  const needle = `"${field}":"`;
  const start = json.indexOf(needle);
  if (start < 0) return "";
  const from = start + needle.length;
  const end = json.indexOf('"', from);
  return json.slice(from, end);
}

async function matchOneToOne(a, b) {
  await a.post("/api/v1/matches", JSON.stringify({ mode: "ONE_TO_ONE", language: "en", interest: "music" }));
  await b.post("/api/v1/matches", JSON.stringify({ mode: "ONE_TO_ONE", language: "en", interest: "music" }));
  for (let i = 0; i < 40; i++) {
    const cur = await a.get("/api/v1/matches/current");
    const room = extract(cur.body, "roomId");
    if (room.startsWith("r_")) return room;
    await new Promise((r) => setTimeout(r, 250));
  }
  throw new Error("match timeout");
}

async function main() {
  console.log(`\nLocal Connect/Bridge acceptance against ${BASE}\n`);

  // Health
  try {
    const h = await fetch(`${BASE}/actuator/health/liveness`);
    record("T0", "API liveness", h.status === 200, `status=${h.status}`);
  } catch (e) {
    record("T0", "API liveness", false, e.message);
    printSummary();
    process.exit(1);
  }

  // TC1 mutual connect
  try {
    const a = await Guest.open("A1");
    const b = await Guest.open("B1");
    const room = await matchOneToOne(a, b);
    const w = await a.post(`/api/v1/rooms/${room}/connect-again`, "");
    const idle = await b.get(`/api/v1/rooms/${room}/connect-again`);
    const m = await b.post(`/api/v1/rooms/${room}/connect-again`, "");
    const list = await a.get("/api/v1/connections");
    const cid = extract(m.body, "connectionId");
    const ok =
      w.status === 200 &&
      w.body.includes('"state":"WAITING"') &&
      idle.body.includes('"state":"IDLE"') &&
      m.body.includes('"state":"MUTUAL"') &&
      cid.startsWith("c_") &&
      list.body.includes(cid) &&
      a.cookies.has("ss_bond") &&
      b.cookies.has("ss_bond");
    record("TC1", "Both accept Connect Again → one private connection", ok, `room=${room} conn=${cid} mutual=${m.body}`);
  } catch (e) {
    record("TC1", "Both accept Connect Again → one private connection", false, e.message);
  }

  // TC2 only one accepts — no connection revealed / listed for accepter wait
  try {
    const a = await Guest.open("A2");
    const b = await Guest.open("B2");
    const room = await matchOneToOne(a, b);
    await a.post(`/api/v1/rooms/${room}/connect-again`, "");
    const statusB = await b.get(`/api/v1/rooms/${room}/connect-again`);
    const listB = await b.get("/api/v1/connections");
    const ok = statusB.body.includes('"state":"IDLE"') && !listB.body.includes('"id":"c_');
    // B may already have empty array []
    const emptyish = listB.body.trim() === "[]" || !listB.body.includes('"peerLabel"');
    record("TC2", "Only one accepts → no connection created/revealed", ok && emptyish, `B=${statusB.body} list=${listB.body}`);
  } catch (e) {
    record("TC2", "Only one accepts → no connection created/revealed", false, e.message);
  }

  // TC3 withdraw cancels
  try {
    const a = await Guest.open("A3");
    const b = await Guest.open("B3");
    const room = await matchOneToOne(a, b);
    await a.post(`/api/v1/rooms/${room}/connect-again`, "");
    const withdrawn = await a.del(`/api/v1/rooms/${room}/connect-again`);
    const after = await a.get(`/api/v1/rooms/${room}/connect-again`);
    const ok =
      (withdrawn.body.includes("WITHDRAWN") || withdrawn.body.includes("IDLE") || withdrawn.status === 200) &&
      (after.body.includes("WITHDRAWN") || after.body.includes("IDLE") || after.body.includes("EXPIRED"));
    record("TC3", "Withdraw before mutual → no connection", ok, `del=${withdrawn.body} get=${after.body}`);
  } catch (e) {
    record("TC3", "Withdraw before mutual → no connection", false, e.message);
  }

  // TC4 reconnect invite accept
  let sharedConnection = null;
  let guestA = null;
  let guestB = null;
  try {
    guestA = await Guest.open("A4");
    guestB = await Guest.open("B4");
    const room = await matchOneToOne(guestA, guestB);
    await guestA.post(`/api/v1/rooms/${room}/connect-again`, "");
    const mutual = await guestB.post(`/api/v1/rooms/${room}/connect-again`, "");
    sharedConnection = extract(mutual.body, "connectionId");
    const invite = await guestA.post(`/api/v1/connections/${sharedConnection}/invites`, "");
    const inviteId = extract(invite.body, "id");
    const incoming = await guestB.get("/api/v1/connections/invites/incoming");
    const accepted = await guestB.post(`/api/v1/connections/invites/${inviteId}/accept`, "");
    const roomId = extract(accepted.body, "roomId");
    const ok =
      invite.status === 200 &&
      inviteId.startsWith("i_") &&
      incoming.body.includes(inviteId) &&
      accepted.status === 200 &&
      roomId.startsWith("r_");
    record("TC4", "Reconnect invite accepted → paired room", ok, `invite=${inviteId} room=${roomId} accept=${accepted.body}`);
  } catch (e) {
    record("TC4", "Reconnect invite accepted → paired room", false, e.message);
  }

  // TC5 reconnect decline
  try {
    const a = await Guest.open("A5");
    const b = await Guest.open("B5");
    const room = await matchOneToOne(a, b);
    await a.post(`/api/v1/rooms/${room}/connect-again`, "");
    const mutual = await b.post(`/api/v1/rooms/${room}/connect-again`, "");
    const cid = extract(mutual.body, "connectionId");
    const invite = await a.post(`/api/v1/connections/${cid}/invites`, "");
    const inviteId = extract(invite.body, "id");
    const declined = await b.post(`/api/v1/connections/invites/${inviteId}/decline`, "");
    const incoming = await b.get("/api/v1/connections/invites/incoming");
    const ok = declined.status === 200 && !incoming.body.includes(inviteId);
    record("TC5", "Reconnect invite declined cleans pending", ok, `decline=${declined.body}`);
  } catch (e) {
    record("TC5", "Reconnect invite declined cleans pending", false, e.message);
  }

  // TC6 remove connection
  try {
    const a = await Guest.open("A6");
    const b = await Guest.open("B6");
    const room = await matchOneToOne(a, b);
    await a.post(`/api/v1/rooms/${room}/connect-again`, "");
    const mutual = await b.post(`/api/v1/rooms/${room}/connect-again`, "");
    const cid = extract(mutual.body, "connectionId");
    const removed = await a.del(`/api/v1/connections/${cid}`);
    const list = await a.get("/api/v1/connections");
    const invite = await a.post(`/api/v1/connections/${cid}/invites`, "");
    const ok = removed.status === 200 && !list.body.includes(cid) && invite.status >= 400;
    record("TC6", "Connection removed → further invites blocked", ok, `remove=${removed.status} invite=${invite.status} ${invite.body}`);
  } catch (e) {
    record("TC6", "Connection removed → further invites blocked", false, e.message);
  }

  // TC7 block connection
  try {
    const a = await Guest.open("A7");
    const b = await Guest.open("B7");
    const room = await matchOneToOne(a, b);
    await a.post(`/api/v1/rooms/${room}/connect-again`, "");
    const mutual = await b.post(`/api/v1/rooms/${room}/connect-again`, "");
    const cid = extract(mutual.body, "connectionId");
    const blocked = await a.post(`/api/v1/connections/${cid}/block`, "");
    const invite = await b.post(`/api/v1/connections/${cid}/invites`, "");
    const ok = blocked.status === 200 && invite.status >= 400;
    record("TC7", "Blocked connection cannot reconnect", ok, `block=${blocked.status} invite=${invite.status} ${invite.body}`);
  } catch (e) {
    record("TC7", "Blocked connection cannot reconnect", false, e.message);
  }

  // TC8 Bridge request + accept + friend join
  try {
    const a = await Guest.open("A8");
    const b = await Guest.open("B8");
    const friend = await Guest.open("F8");
    const room = await matchOneToOne(a, b);
    await a.post(`/api/v1/rooms/${room}/connect-again`, "");
    const mutual = await b.post(`/api/v1/rooms/${room}/connect-again`, "");
    const cid = extract(mutual.body, "connectionId");
    const req = await a.post(`/api/v1/connections/${cid}/bridge`, "");
    const bridgeId = extract(req.body, "id");
    const pending = await a.get(`/api/v1/bridges/${bridgeId}`);
    const accepted = await b.post(`/api/v1/bridges/${bridgeId}/accept`, "");
    const callRoom = extract(accepted.body, "roomId");
    const friendInvite = await a.post(`/api/v1/bridges/${bridgeId}/friend-invites`, "");
    const token = extract(friendInvite.body, "token");
    const joined = await friend.post("/api/v1/bridges/join", JSON.stringify({ token }));
    const joinRoom = extract(joined.body, "roomId");
    const ok =
      req.status === 200 &&
      bridgeId.startsWith("br_") &&
      pending.body.includes("PENDING_ACCEPT") &&
      pending.body.includes('"youRequested":true') &&
      accepted.status === 200 &&
      callRoom.startsWith("r_") &&
      token.length >= 20 &&
      joined.status === 200 &&
      joinRoom.startsWith("r_");
    record("TC8", "Bridge accept + one friend joins", ok, `bridge=${bridgeId} call=${callRoom} join=${joined.body}`);

    // TC9 reused token fails
    const reuse = await Guest.open("F8b");
    const again = await reuse.post("/api/v1/bridges/join", JSON.stringify({ token }));
    record("TC9", "Reused friend invite token rejected", again.status >= 400, `status=${again.status} ${again.body}`);

    // TC10 bogus token
    const bogus = await Guest.open("F10");
    const bad = await bogus.post("/api/v1/bridges/join", JSON.stringify({ token: "x".repeat(40) }));
    record("TC10", "Invalid friend invite token rejected", bad.status >= 400, `status=${bad.status} ${bad.body}`);
  } catch (e) {
    record("TC8", "Bridge accept + one friend joins", false, e.message);
    record("TC9", "Reused friend invite token rejected", false, "skipped after TC8 failure");
    record("TC10", "Invalid friend invite token rejected", false, "skipped after TC8 failure");
  }

  // TC11 Bridge decline
  try {
    const a = await Guest.open("A11");
    const b = await Guest.open("B11");
    const room = await matchOneToOne(a, b);
    await a.post(`/api/v1/rooms/${room}/connect-again`, "");
    const mutual = await b.post(`/api/v1/rooms/${room}/connect-again`, "");
    const cid = extract(mutual.body, "connectionId");
    const req = await a.post(`/api/v1/connections/${cid}/bridge`, "");
    const bridgeId = extract(req.body, "id");
    const declined = await b.post(`/api/v1/bridges/${bridgeId}/decline`, "");
    const get = await a.get(`/api/v1/bridges/${bridgeId}`);
    const ok = declined.status === 200 && (get.body.includes("DECLINED") || get.status >= 400 || get.body.includes("CLOSED"));
    record("TC11", "Bridge invite declined", ok, `decline=${declined.body} get=${get.status} ${get.body}`);
  } catch (e) {
    record("TC11", "Bridge invite declined", false, e.message);
  }

  // TC12 duplicate outstanding reconnect invite rejected
  try {
    const a = await Guest.open("A12");
    const b = await Guest.open("B12");
    const room = await matchOneToOne(a, b);
    await a.post(`/api/v1/rooms/${room}/connect-again`, "");
    const mutual = await b.post(`/api/v1/rooms/${room}/connect-again`, "");
    const cid = extract(mutual.body, "connectionId");
    const first = await a.post(`/api/v1/connections/${cid}/invites`, "");
    const second = await a.post(`/api/v1/connections/${cid}/invites`, "");
    const ok = first.status === 200 && second.status >= 400;
    record("TC12", "No duplicate outstanding reconnect invites", ok, `first=${first.status} second=${second.status} ${second.body}`);
  } catch (e) {
    record("TC12", "No duplicate outstanding reconnect invites", false, e.message);
  }

  // TC13 leave room then connect-again still works (post-call UX)
  try {
    const a = await Guest.open("A13");
    const b = await Guest.open("B13");
    const room = await matchOneToOne(a, b);
    await a.post(`/api/v1/rooms/${room}/leave`, "");
    const afterLeave = await a.post(`/api/v1/rooms/${room}/connect-again`, "");
    const bAccept = await b.post(`/api/v1/rooms/${room}/connect-again`, "");
    const ok =
      afterLeave.status === 200 &&
      afterLeave.body.includes("WAITING") &&
      bAccept.status === 200 &&
      bAccept.body.includes("MUTUAL");
    record("TC13", "Connect-again after leave still mutual (post-call UX)", ok, `a=${afterLeave.body} b=${bAccept.body}`);
  } catch (e) {
    record("TC13", "Connect-again after leave still mutual (post-call UX)", false, e.message);
  }

  // Frontend surface checks
  try {
    const home = await fetch("http://localhost:3000/");
    const html = await home.text();
    record("UI1", "Homepage loads Connect Again / Bridge copy", home.status === 200 && /Connect Again|Bridge Rooms|Good conversations/i.test(html), `status=${home.status}`);
  } catch (e) {
    record("UI1", "Homepage loads Connect Again / Bridge copy", false, e.message);
  }
  try {
    const page = await fetch("http://localhost:3000/connections");
    const html = await page.text();
    record("UI2", "/connections route responds", page.status === 200 && /Connections|connection/i.test(html), `status=${page.status}`);
  } catch (e) {
    record("UI2", "/connections route responds", false, e.message);
  }

  printSummary();
  const failed = results.filter((r) => !r.ok).length;
  process.exit(failed ? 1 : 0);
}

function printSummary() {
  const passed = results.filter((r) => r.ok).length;
  const failed = results.filter((r) => !r.ok).length;
  console.log(`\n======== SUMMARY ========`);
  console.log(`Passed: ${passed}`);
  console.log(`Failed: ${failed}`);
  console.log(`Total:  ${results.length}`);
  if (failed) {
    console.log(`\nFailures:`);
    for (const r of results.filter((x) => !x.ok)) {
      console.log(`- ${r.id} ${r.title}: ${r.detail}`);
    }
  }
  console.log("");
}

main().catch((e) => {
  console.error(e);
  process.exit(1);
});
