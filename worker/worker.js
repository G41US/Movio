import VIDZEE_WASM from "./vidzee.wasm";
import { xchacha20poly1305 } from "@noble/ciphers/chacha.js";
// Movio helper: lets the Movio web app reach the catalogue, subtitles and the direct stream service
// from a browser (adds CORS), and keeps the API keys off the public page.
const CORS = { "Access-Control-Allow-Origin": "*", "Access-Control-Allow-Headers": "*", "Access-Control-Allow-Methods": "GET, POST, PUT, OPTIONS" };
const SF = "https://wnhrkkgsedcaidvwzwfq.supabase.co/functions/v1/sf";
const UA = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1";
const PARTY = "https://vidsrc.party";
const CLUB = "https://moviesapi.to";
const CLUB_KEY = "3a67e8866ae1d2bb9e81fe7f73315a56eb3bdf5e3e755c7554c8be6910aa6b13";

/** The match clock ("23'", "HT", "90+'") from the half it's in and when that half kicked off (the site leaves its own minute empty). */
function clock(m, now) {
  if (m.status !== "live") return "";
  if (m.phase === 3) return "HT";
  if (m.phase === 7) return "Pens";
  const [base, len] = { 2: [0, 45], 4: [45, 45], 5: [90, 30] }[m.phase] || [];
  if (base === undefined) return "";
  const at = m.halfAt > 0 && now - m.halfAt < 4 * 3600 ? m.halfAt : m.phase === 2 ? m.startsAt : 0;
  if (!at) return "";
  const min = Math.floor((now - at) / 60) + 1;
  return min > len ? `${base + len}+'` : `${base + Math.max(min, 1)}'`;
}

// goalzuzu's event list (football only), kept for five minutes: each event's strmfree embed page, if it has one.
async function footballEvents(ctx) {
  const key = new Request("https://cache.movio/goalzuzu-events");
  const hit = await caches.default.match(key);
  if (hit) return hit.json();
  const home = await fetch("https://goalzuzu.com/", { headers: { "User-Agent": UA } }).then((x) => x.text()).catch(() => "");
  const nonce = home.match(/"nonce":"([^"]+)"/)?.[1];
  const r = nonce ? await fetch("https://goalzuzu.com/wp-admin/admin-ajax.php", { method: "POST", headers: { "User-Agent": UA, Referer: "https://goalzuzu.com/", "Content-Type": "application/x-www-form-urlencoded" }, body: `action=goalstream_fetch&nonce=${nonce}` }).then((x) => x.json()).catch(() => null) : null;
  const list = Object.values(r?.data || {}).flat().filter((e) => e.sport_category === "soccer")
    .map((e) => ({ match: e.match, embed: (e.channels || []).find((c) => /strmfree\./.test(c)) })).filter((e) => e.embed);
  if (r) ctx.waitUntil(caches.default.put(key, new Response(JSON.stringify(list), { headers: { "Cache-Control": "max-age=300" } })));
  return list;
}
const BUFF = "https://mybuffstreams.plus";
const BUFF_SPORTS = { nba: "NBA", nfl: "NFL", nhl: "NHL", mlb: "MLB", ncaa: "College Basketball", "ncaa-women": "College Basketball (W)", cfb: "College Football", ncaaf: "College Football", mma: "MMA", ufc: "UFC", boxing: "Boxing", f1: "F1", formula1: "F1" };
/** Which tab each sport goes under, and its place there (the big leagues first). */
const SPORT_GROUP = {
  nba: { group: "Basketball", rank: 0 }, euroleague: { group: "Basketball", rank: 1 }, ncaa: { group: "Basketball", rank: 2 }, "ncaa-women": { group: "Basketball", rank: 3 },
  nfl: { group: "American Football", rank: 0 }, cfb: { group: "American Football", rank: 1 }, ncaaf: { group: "American Football", rank: 1 },
  nhl: { group: "Hockey", rank: 0 }, mlb: { group: "Baseball", rank: 0 },
  ufc: { group: "MMA & Boxing", rank: 0 }, mma: { group: "MMA & Boxing", rank: 1 }, boxing: { group: "MMA & Boxing", rank: 2 },
  f1: { group: "Motorsport", rank: 0 }, formula1: { group: "Motorsport", rank: 0 },
};
/** Football leagues by how many people follow them: the Champions League and the top five leagues first; youth and reserve games last. */
function footballRank(league) {
  if (/youth|u-?1\d|u-?2\d|reserve|women|primavera/i.test(league)) return 99;
  const order = [/^uefa champions league$/i, /english premier league|^premier league$/i, /la ?liga/i, /italian serie a|^serie a$/i, /german bundesliga|^bundesliga$/i, /ligue 1/i,
    /europa league/i, /conference league/i, /fa cup|carabao|efl cup|league cup/i, /copa del rey|coppa italia|dfb|coupe de france/i, /world cup|euro 20|nations league|afcon|africa cup/i,
    /english championship|efl championship/i, /saudi|mls|eredivisie|primeira|npfl|nigeria|brasileir|argentin/i, /champions league|super lig|scottish/i];
  const i = order.findIndex((r) => r.test(league));
  return i < 0 ? 50 : i;
}
const ESPN = { nba: "basketball/nba", nhl: "hockey/nhl", nfl: "football/nfl", mlb: "baseball/mlb", ncaa: "basketball/mens-college-basketball",
  "ncaa-women": "basketball/womens-college-basketball", cfb: "football/college-football", ncaaf: "football/college-football" };
/** Team crests from ESPN (kept for a day): logo(kind, "Atlanta Hawks") → its logo, or null for fighters, drivers and unknown teams. */
async function teamLogos(ctx) {
  const key = new Request("https://cache.movio/espn-teams-v1");
  let all = await caches.default.match(key).then((r) => r?.json());
  if (!all) {
    all = Object.fromEntries(await Promise.all(Object.entries(ESPN).map(async ([k, path]) => {
      const d = await fetch(`https://site.api.espn.com/apis/site/v2/sports/${path}/teams?limit=1000`).then((r) => r.json()).catch(() => null);
      return [k, (d?.sports?.[0]?.leagues?.[0]?.teams || []).map(({ team: t }) => ({ full: t.displayName, loc: t.location, name: t.name, logo: t.logos?.[0]?.href })).filter((t) => t.logo)];
    })));
    ctx.waitUntil(caches.default.put(key, new Response(JSON.stringify(all), { headers: { "Cache-Control": "max-age=86400" } })));
  }
  const norm = (x) => (x || "").toLowerCase().normalize("NFD").replace(/[\u0300-\u036f]/g, "").replace(/[^a-z0-9 ]/g, "").trim();
  return (kind, team) => {
    const teams = all[kind];
    if (!teams) return null;
    const n = norm(team);
    // Exact name first; else same nickname at the end and a shared place word ("Maryland Baltimore County Retrievers" ~ "UMBC Retrievers").
    const hit = teams.find((t) => norm(t.full) === n) || teams.find((t) => n.endsWith(" " + norm(t.name)) && norm(t.loc).split(" ").some((w) => w.length > 2 && n.includes(w)));
    return hit?.logo || null;
  };
}
const strip = (h) => h.replace(/<[^>]*>/g, " ").replace(/&#0?39;/g, "'").replace(/&amp;/g, "&").replace(/\s+/g, " ").trim();
/** buffstreams' list of today's games (every sport), kept for two minutes. */
async function buffEvents(ctx) {
  const key = new Request("https://cache.movio/buff-events");
  const hit = await caches.default.match(key);
  if (hit) return hit.json();
  const html = await fetch(`${BUFF}/home7`, { headers: { "User-Agent": UA } }).then((r) => r.text());
  const list = [...html.matchAll(/<a\s+class="competition"[^>]*href="(https:\/\/mybuffstreams\.plus\/([a-z0-9-]+)\/[^"]+)">([\s\S]*?)<\/a>/g)].map(([, href, kind, body]) => {
    const name = (c) => strip(body.match(new RegExp(`${c}"><span\\s+class="name">([\\s\\S]*?)<\\/span>`))?.[1] || "");
    const at = body.match(/datetime="([^"]+)"/)?.[1];
    const live = /live-color/.test(body);
    return { url: href, kind, sport: BUFF_SPORTS[kind] || kind.replace(/-/g, " ").replace(/\b\w/g, (c) => c.toUpperCase()), soccer: !BUFF_SPORTS[kind],
      home: name("competition-cell-side1"), away: name("competition-cell-side2"), live, status: live ? strip(body.match(/live-color[^>]*>([\s\S]*?)<\/span>/)?.[1] || "") : "",
      startsAt: at ? Math.floor(Date.parse(at.replace(" ", "T") + "Z") / 1000) : 0 };
  }).filter((e) => e.home);
  const out = [...new Map(list.map((e) => [e.url, e])).values()];
  ctx.waitUntil(caches.default.put(key, new Response(JSON.stringify(out), { headers: { "Cache-Control": "max-age=120" } })));
  return out;
}
/** A buffstreams game's streams (usually four, 720p), played through this helper since they only open for buffstreams' own player. */
async function buffStreams(env, origin, page) {
  const html = await fetch(page, { headers: { "User-Agent": UA } }).then((r) => r.text());
  const ids = [...new Set([...html.matchAll(/changeStream\((\d+)\)/g)].map((m) => m[1]))].slice(0, 6);
  const ref = "https://gooz.aapmains.net/";
  const got = await Promise.all(ids.map(async (id) => {
    const em = await fetch(`${ref}new-stream-embed/${id}`, { headers: { "User-Agent": UA, Referer: BUFF + "/" } }).then((r) => r.text()).catch(() => "");
    const src = em.match(/SOURCE\s*=\s*"([^"]+)"/)?.[1]?.replace(/\\\//g, "/");
    if (!src) return null;
    const m3u = await fetch(src, { headers: { "User-Agent": UA, Referer: ref, Origin: ref.slice(0, -1) } }).then((r) => (r.ok ? r.text() : "")).catch(() => "");
    if (!m3u.includes("#EXT")) return null;
    const h = Math.max(0, ...[...m3u.matchAll(/RESOLUTION=\d+x(\d+)/g)].map((x) => +x[1]));
    return { h, label: h ? `${h}p` : "HD", url: await hlsLink(env, origin, src, ref) };
  }));
  return got.filter(Boolean);
}
/** Both teams' names turn up somewhere in [text] (a page title or link that isn't "home vs away"). */
function bothIn(text, home, away) {
  const w = (s) => s.toLowerCase().normalize("NFD").replace(/[\u0300-\u036f]/g, "").split(/[^a-z0-9]+/).filter((x) => x.length > 2 && !["afc", "fc", "cf", "club", "the", "and", "city", "united", "real", "sporting", "vs"].includes(x));
  const T = new Set(w(text));
  return w(home).some((x) => T.has(x)) && w(away).some((x) => T.has(x));
}

/** "Coventry City vs Manchester United" is the same game as home "Manchester United", away "Coventry City" (names differ a little between sites). */
function sameMatch(title, home, away) {
  const words = (s) => new Set(s.toLowerCase().normalize("NFD").replace(/[̀-ͯ]/g, "").split(/[^a-z0-9]+/).filter((w) => w.length > 2 && !["afc", "fc", "cf", "club", "the", "and", "city", "united", "real", "sporting"].includes(w)));
  const [a, b] = title.split(/\s+vs\.?\s+/i);
  if (!b) return false;
  const hit = (x, y) => { const X = words(x), Y = words(y); return [...X].some((w) => Y.has(w)) || (X.size === 0 && x.toLowerCase() === y.toLowerCase()); };
  return (hit(a, home) && hit(b, away)) || (hit(a, away) && hit(b, home));
}

// Stream links are signed so this helper can't be used as an open proxy.
async function sign(env, text) {
  const k = await crypto.subtle.importKey("raw", new TextEncoder().encode("movio:" + (env.TMDB_KEY || "x")), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  const sig = await crypto.subtle.sign("HMAC", k, new TextEncoder().encode(text));
  return btoa(String.fromCharCode(...new Uint8Array(sig).slice(0, 12))).replace(/[+/=]/g, (c) => ({ "+": "-", "/": "_", "=": "" }[c]));
}
async function hlsLink(env, origin, u, ref, ua = "") {
  return `${origin}/hls?u=${encodeURIComponent(u)}&r=${encodeURIComponent(ref)}${ua ? `&a=${encodeURIComponent(ua)}` : ""}&k=${await sign(env, u + "|" + ref + (ua ? "|" + ua : ""))}`;
}

/** Fetches a playlist or segment the way the source's own page would, rewriting playlists so every part comes back through here. */
async function hls(req, env, url) {
  const u = url.searchParams.get("u") || "", ref = url.searchParams.get("r") || "", ua = url.searchParams.get("a") || "";
  if (!/^https?:\/\//.test(u) || (await sign(env, u + "|" + ref + (ua ? "|" + ua : ""))) !== url.searchParams.get("k")) return new Response("forbidden", { status: 403, headers: CORS });
  const h = { "User-Agent": ua || UA };
  if (ref) { h.Referer = ref; h.Origin = new URL(ref).origin; }
  const range = req.headers.get("Range");
  if (range) h.Range = range;
  const r = await fetch(u, { headers: h, redirect: "follow" });
  const ct = r.headers.get("content-type") || "";
  // Whole video files (Nova's MP4s) are streamed straight through: reading hundreds of MB into memory crashes the worker.
  if (/^video\/mp4/i.test(ct) || +(r.headers.get("content-length") || 0) > 20e6) {
    const hh = new Headers(r.headers);
    for (const [k, v] of Object.entries(CORS)) hh.set(k, v);
    hh.delete("set-cookie");
    return new Response(r.body, { status: r.status, headers: hh });
  }
  // Playlists and segments are often disguised (.js, .png…): look at the bytes, not the name.
  const buf = await r.arrayBuffer();
  const head = new TextDecoder().decode(buf.slice(0, 7));
  if (head !== "#EXTM3U") {
    let body = buf;
    const b = new Uint8Array(buf);
    // Video chunks disguised as images: the real MPEG-TS starts after a short fake header.
    if (b.length > 400 && b[0] !== 0x47 && !(b[4] === 0x66 && b[5] === 0x74 && b[6] === 0x79 && b[7] === 0x70)) {
      for (let i = 1; i < Math.min(b.length - 376, 8192); i++) {
        if (b[i] === 0x47 && b[i + 188] === 0x47 && b[i + 376] === 0x47) { body = buf.slice(i); break; }
      }
    }
    const hh = new Headers(r.headers);
    for (const [k, v] of Object.entries(CORS)) hh.set(k, v);
    hh.set("Cache-Control", "public, max-age=3600");
    hh.delete("set-cookie"); hh.delete("content-encoding"); hh.delete("content-length");
    if (body !== buf) hh.set("Content-Type", "video/mp2t");
    return new Response(body, { status: r.status, headers: hh });
  }
  const text = new TextDecoder().decode(buf);
  const base = r.url;
  const origin = url.origin;
  const lines = await Promise.all(text.split("\n").map(async (line) => {
    const l = line.trim();
    if (!l) return line;
    if (l.startsWith("#")) {
      const m = l.match(/URI="([^"]+)"/);
      if (!m) return line;
      return l.replace(m[0], `URI="${await hlsLink(env, origin, new URL(m[1], base).href, ref, ua)}"`);
    }
    return hlsLink(env, origin, new URL(l, base).href, ref, ua);
  }));
  return new Response(lines.join("\n"), { headers: { ...CORS, "Content-Type": "application/vnd.apple.mpegurl", "Cache-Control": "no-store" } });
}

function withCors(r, extra = {}) {
  const h = new Headers(r.headers);
  for (const [k, v] of Object.entries({ ...CORS, ...extra })) h.set(k, v);
  h.delete("set-cookie");
  return new Response(r.body, { status: r.status, headers: h });
}

async function cached(target, init, seconds, ctx) {
  const cache = caches.default;
  const key = new Request(target);
  const hit = await cache.match(key);
  if (hit) return withCors(hit);
  const r = await fetch(target, init);
  const res = withCors(r, { "Cache-Control": `public, max-age=${seconds}` });
  if (r.ok) ctx.waitUntil(cache.put(key, res.clone()));
  return res;
}

// Mist's player build string (part of its key); update if Mist changes its player.
const MIST_BUILD = "spv3-build-1787821613-50e5fc97c9dce367";
async function sha256hex(t) {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(t));
  return [...new Uint8Array(d)].map((x) => x.toString(16).padStart(2, "0")).join("");
}
const hexBytes = (h) => new Uint8Array(h.match(/../g).map((x) => parseInt(x, 16)));
function b64url(s) {
  s = s.replace(/-/g, "+").replace(/_/g, "/");
  while (s.length % 4) s += "=";
  return Uint8Array.from(atob(s), (c) => c.charCodeAt(0));
}
// ---- Sync ----
const CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
function newCode() {
  const b = crypto.getRandomValues(new Uint8Array(6));
  return [...b].map((x) => CODE_CHARS[x % CODE_CHARS.length]).join("");
}
const emptyState = () => ({ list: {}, cont: {}, pos: {} });
/** Per item, the newest change wins (deletions are kept as {del:true} so they spread too). */
function mergeState(a, b) {
  const out = emptyState();
  const LIMIT = { list: 500, cont: 60, pos: 800 };
  for (const sec of ["list", "cont", "pos"]) {
    const m = { ...(a?.[sec] || {}) };
    for (const [k, v] of Object.entries(b?.[sec] || {})) {
      if (!v || typeof v.at !== "number" || k.length > 80) continue;
      if (!m[k] || v.at > m[k].at) m[k] = v;
    }
    // Keep the newest; drop deletions older than 90 days.
    const cutoff = Date.now() - 90 * 864e5;
    out[sec] = Object.fromEntries(Object.entries(m).filter(([, v]) => !(v.del && v.at < cutoff))
      .sort((x, y) => y[1].at - x[1].at).slice(0, LIMIT[sec]));
  }
  // Profile: the name, newest wins (so a new device can greet you right after linking).
  const ok = (v) => v && typeof v.at === "number" && typeof v.name === "string" && v.name.length <= 24;
  const pa = ok(a?.prof) ? a.prof : null, pb = ok(b?.prof) ? b.prof : null;
  const pr = pb && (!pa || pb.at > pa.at) ? pb : pa;
  if (pr) out.prof = { at: pr.at, name: pr.name };
  return out;
}
// AVO TV (free Nigerian channels): signs in with Movio's AVO account and hands out a fresh stream link.
const AVO_M = "9be57398-2860-4b42-b762-46eff7621c59" + "12.3" + "json" + "221399940658590650";
const AVO_PF = [{ protocol: "HLS", audioFormats: ["AAC"], container: "TS", videoCodecs: ["H264"], numberOfSegmentsForLive: 3, segmentDuration: 10000, drmTypes: ["CLEAR_KEY"], subtitleFormats: ["WEBVTT"] }];
async function avoCall(ep, body) {
  const d = JSON.stringify({ locale: "en-GB", ...body }), a = "client/" + ep;
  const h = [...new Uint8Array(await crypto.subtle.digest("MD5", new TextEncoder().encode(AVO_M + a + d)))].map((b) => b.toString(16).padStart(2, "0")).join("");
  const r = await fetch(`https://player.avo.tv/Catherine/api/12.3/json/221399940658590650/${h}/${a}`, {
    method: "POST", body: d, headers: { "Content-Type": "application/json", Origin: "https://player.avo.tv", Referer: "https://player.avo.tv/start", "User-Agent": UA },
  });
  return r.json();
}
// AVO_USER / AVO_PASS may hold several free accounts (one per line); each one streams to about two viewers at once.
function avoAccounts(env) {
  const u = String(env.AVO_USER || "").split(/\s*[\n,]\s*/).filter(Boolean), p = String(env.AVO_PASS || "").split(/\n/).filter(Boolean);
  return u.map((x, i) => [x, p[i] ?? p[0]]);
}
async function avoSession(env, n, fresh) {
  const [user, pass] = avoAccounts(env)[n];
  if (!fresh) { const c = await env.MOVIO_SYNC.get("avo:s:" + user, "json"); if (c) return c; }
  const l = await avoCall("login", { username: user, password: pass, persistent: true, deviceName: "Movio" });
  if (!l.key) throw new Error("AVO sign-in failed");
  const pr = await avoCall("profiles/list", { sessionId: l.key });
  const s = { key: l.key, guid: pr.profiles?.[0]?.guid || "" };
  await env.MOVIO_SYNC.put("avo:s:" + user, JSON.stringify(s), { expirationTtl: 86400 * 7 });
  return s;
}
async function avoUrl(env, id) {
  const n = avoAccounts(env).length, start = Math.floor(Math.random() * n);
  for (let k = 0; k < n; k++) {
    const a = (start + k) % n;
    for (const fresh of [false, true]) {
      const s = await avoSession(env, a, fresh);
      const r = await avoCall("channels/linear/getUrl", { sessionId: s.key, profileGuid: s.guid, channelId: id, channelType: "TV", playbackType: "LIVE", delay: 0, secureHttp: true, playbackFormats: AVO_PF });
      if (r.url) return r.url;
      if (r.errorType === 7) break;  // this account is busy: try the next one
      if (![26, 27, 37].includes(r.errorType)) throw new Error("AVO: " + JSON.stringify(r.errorDetails || r));
    }
  }
  throw new Error("AVO: all accounts busy");
}
const json200 = (o) => new Response(JSON.stringify(o), { headers: { ...CORS, "Content-Type": "application/json", "Cache-Control": "no-store" } });

export default {
  async fetch(req, env, ctx) {
    if (req.method === "OPTIONS") return new Response(null, { headers: CORS });
    const url = new URL(req.url);
    const p = url.pathname;
    try {
      // Together: people you watch with (codes, connections, invites) and party rooms that keep players in sync.
      if (p.startsWith("/tg/") && req.method === "POST") {
        return withCors(await env.TOGETHER.get(env.TOGETHER.idFromName("main")).fetch("https://tg" + p.slice(3), { method: "POST", body: await req.text() }));
      }
      if (p === "/room/new" && req.method === "POST") {
        const A = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
        for (let k = 0; k < 6; k++) {
          const code = Array.from(crypto.getRandomValues(new Uint8Array(4)), (b) => A[b % A.length]).join("");
          const r = await env.ROOM.get(env.ROOM.idFromName(code)).fetch("https://room/create?code=" + code, { method: "POST", body: await req.clone().text() });
          if (r.status === 200) return withCors(r);
        }
        return new Response("busy", { status: 503, headers: CORS });
      }
      const rm = /^\/room\/([A-Z0-9]{4})(\/ws|\/info)$/.exec(p);
      if (rm) {
        const r = await env.ROOM.get(env.ROOM.idFromName(rm[1])).fetch(new Request("https://room" + rm[2] + url.search, req));
        return rm[2] === "/ws" ? r : withCors(r);
      }
      // Usage: each app checks in (anonymous device id, platform, version) when it opens and while playing.
      if (p === "/ping" && req.method === "POST") {
        const b = await req.json().catch(() => ({}));
        if (!/^[a-z0-9-]{8,64}$/i.test(b.d || "")) return new Response("bad", { status: 400, headers: CORS });
        const stub = env.STATS.get(env.STATS.idFromName("main"));
        ctx.waitUntil(stub.fetch("https://stats/ping", { method: "POST", body: JSON.stringify({ ...b, c: req.cf?.country || "" }) }));
        return new Response(null, { status: 204, headers: CORS });
      }
      // Playback problems: a stream that wouldn't start (source, error, host only — no personal data). Read with the admin password.
      if (p === "/diag" && req.method === "POST") {
        const b = await req.json().catch(() => ({}));
        const stub = env.STATS.get(env.STATS.idFromName("main"));
        ctx.waitUntil(stub.fetch("https://stats/diag", { method: "POST", body: JSON.stringify({ ...b, c: req.cf?.country || "" }) }));
        return new Response(null, { status: 204, headers: CORS });
      }
      if (p === "/admin/diag") {
        if (!env.ADMIN_PASS || req.headers.get("Authorization") !== "Bearer " + env.ADMIN_PASS) return new Response("no", { status: 401, headers: CORS });
        const stub = env.STATS.get(env.STATS.idFromName("main"));
        return withCors(await stub.fetch("https://stats/diag"));
      }
      // Admin page data (password only).
      if (p === "/admin/data") {
        if (!env.ADMIN_PASS || req.headers.get("Authorization") !== "Bearer " + env.ADMIN_PASS) return new Response("no", { status: 401, headers: CORS });
        const stub = env.STATS.get(env.STATS.idFromName("main"));
        const d = await (await stub.fetch("https://stats/data")).json();
        d.stats = JSON.parse((await env.MOVIO_SYNC.get("stats")) || '{"titles":{},"genres":{},"days":{}}');
        return json200(d);
      }
      if (p === "/admin/purge-test" && req.headers.get("Authorization") === "Bearer " + env.ADMIN_PASS) {
        return env.STATS.get(env.STATS.idFromName("main")).fetch("https://stats/purge");
      }
      // AVO TV channel: /avo/<channelId> → redirect to a fresh stream (no proxy needed, AVO allows any site).
      if (p === "/avo/list") {
        // What AVO offers to whoever's asking (the list can depend on the viewer's country).
        const s = await avoSession(env, 0, false);
        const r = await avoCall("channels/list", { sessionId: s.key, profileGuid: s.guid, type: "TV", playbackFormats: AVO_PF });
        const where = req.cf?.country || "?";
        return new Response(where + " · " + (r.channels || []).length + " channels\n\n" + (r.channels || []).map((c) => c.id + "  " + c.name).join("\n"), { headers: { ...CORS, "Content-Type": "text/plain; charset=utf-8" } });
      }
      if (p.startsWith("/avo/")) {
        const id = Number(p.slice(5).replace(/\.m3u8$/, ""));
        if (!id || !avoAccounts(env).length) return new Response("not found", { status: 404, headers: CORS });
        const to = await avoUrl(env, id).catch(() => null);
        if (!to) return new Response("busy", { status: 503, headers: CORS });
        return new Response(null, { status: 302, headers: { ...CORS, Location: to, "Cache-Control": "no-store" } });
      }
      // The newest Android and iPhone versions, for the required-update screen. Asked of GitHub at most once a
      // minute and shared by everyone: phones checking GitHub themselves hit its 60-an-hour limit on shared networks.
      if (p === "/version") {
        const cache = caches.default, key = new Request("https://cache.movio/version");
        const hit = url.searchParams.has("fresh") ? null : await cache.match(key);
        if (hit) return new Response(hit.body, { headers: { ...CORS, "Content-Type": "application/json", "Cache-Control": "no-store" } });
        // Version numbers from the repo itself (no API limits); a version only counts once its app file is published.
        const raw = (f) => fetch(`https://raw.githubusercontent.com/G41US/Movio/main/${f}?t=${Date.now()}`, { cf: { cacheTtl: 0 } }).then((x) => (x.ok ? x.text() : ""));
        // (a fresh look each time: an earlier "not there yet" mustn't stick)
        const live = (u) => fetch(`${u}?t=${Date.now()}`, { method: "HEAD", redirect: "manual", cf: { cacheTtl: 0 } }).then((x) => x.status >= 200 && x.status < 400).catch(() => false);
        const [props, ios] = await Promise.all([raw("version.properties"), raw("ios/VERSION")]);
        const out = {};
        const av = props.match(/versionName=([\d.]+)/)?.[1], iv = ios.trim();
        const apk = av && `https://github.com/G41US/Movio/releases/download/v${av}/Movio.apk`;
        const ipa = /^[\d.]+$/.test(iv) && `https://github.com/G41US/Movio/releases/download/ios-v${iv}/Movio.ipa`;
        const [aok, iok] = await Promise.all([apk ? live(apk) : false, ipa ? live(ipa) : false]);
        if (aok) out.android = { version: av, url: apk };
        if (iok) out.ios = { version: iv, url: ipa };
        if (url.searchParams.has("why")) return Response.json({ av, iv, apk, ipa, aok, iok, ios: ios.slice(0, 20) });
        if (!aok && !iok) return new Response("{}", { status: 502, headers: { ...CORS, "Content-Type": "application/json" } });
        const body = JSON.stringify(out);
        ctx.waitUntil(cache.put(key, new Response(body, { headers: { "Cache-Control": "max-age=60" } })));
        return new Response(body, { headers: { ...CORS, "Content-Type": "application/json", "Cache-Control": "no-store" } });
      }
      // Live football (from arena4football.com): matches with a stream, live first, then today's coming ones.
      if (p === "/football/list") {
        const A4F = "https://arena4football.com";
        const r = await fetch(`${A4F}/d/a?action=list`, { headers: { "User-Agent": UA, Referer: A4F + "/" }, cf: { cacheTtl: 30 } }).then((x) => x.json()).catch(() => null);
        const now = Date.now() / 1000;

        const list = (r?.data?.list || [])
          .filter((m) => m.hasStream && (m.status === "live" || (m.status === "scheduled" && m.startsAt - now < 18 * 3600 && m.startsAt - now > -3 * 3600)))
          .map((m) => ({ id: m.id, league: m.league, home: m.home, away: m.away, homeLogo: m.homeLogo, awayLogo: m.awayLogo, status: m.status, startsAt: m.startsAt, score: m.score, minute: m.minute || clock(m, now), rank: footballRank(m.league) }))
          .sort((a, b) => (a.status === "live" ? 0 : 1) - (b.status === "live" ? 0 : 1) || a.rank - b.rank || a.startsAt - b.startsAt)
          .slice(0, 80);
        return new Response(JSON.stringify({ ok: true, list }), { headers: { ...CORS, "Content-Type": "application/json", "Cache-Control": "max-age=30" } });
      }
      // A football match's stream, as a plain HLS link through here (the site only hands it to its own pages).
      if (p.startsWith("/football/stream/")) {
        const A4F = "https://arena4football.com", id = encodeURIComponent(p.split("/")[3] || "");
        const ref = `${A4F}/match/${id}`;
        const t = await fetch(`${A4F}/d/a?action=ticket&matchId=${id}`, { headers: { "User-Agent": UA, Referer: ref, Origin: A4F, "Sec-Fetch-Site": "same-origin" } })
          .then((x) => x.json()).catch(() => null);
        const u = t?.data?.proxyUrl;
        if (!u) return json200({ ok: false });
        return json200({ ok: true, url: await hlsLink(env, url.origin, new URL(u, A4F).toString(), ref) });
      }
      // A match's streams: arena4football's, plus the strmfree page for it (from goalzuzu's list) if there is one.
      if (p.startsWith("/football/streams/")) {
        const A4F = "https://arena4football.com", id = encodeURIComponent(p.split("/")[3] || "");
        const home = url.searchParams.get("home") || "", away = url.searchParams.get("away") || "";
        const arena = (async () => {
          const ref = `${A4F}/match/${id}`;
          const t = await fetch(`${A4F}/d/a?action=ticket&matchId=${id}`, { headers: { "User-Agent": UA, Referer: ref, Origin: A4F, "Sec-Fetch-Site": "same-origin" } }).then((x) => x.json()).catch(() => null);
          return t?.data?.proxyUrl ? [{ label: "720p", url: await hlsLink(env, url.origin, new URL(t.data.proxyUrl, A4F).toString(), ref) }] : [];
        })();
        // strmfree turns away this helper, so the app opens its page itself (see the Android player).
        const sf = (await footballEvents(ctx).catch(() => [])).find((e) => sameMatch(e.match, home, away))?.embed || null;
        const has = (t) => sameMatch(t, home, away) || bothIn(t, home, away);
        const [bf, ar] = await Promise.all([
          buffEvents(ctx).then((l) => l.find((e) => has(`${e.home} vs ${e.away}`))).then((e) => (e ? buffStreams(env, url.origin, e.url) : [])).catch(() => []),
          arena.catch(() => []),
        ]);
        const sb = await sbStreams(has, url.searchParams.has("web") && ((u) => hlsLink(env, url.origin, u, "https://sportsbite.org/"))).catch(() => []);
        // sportsbite's (1080p, English first), then buffstreams' (usually four, 720p), then arena4football's 720p.
        return json200({ ok: true, sf, streams: [...sb, ...bf, ...ar].map(({ label, url }) => ({ label, url })) });
      }
      // Other live sports (NBA, NFL, NHL, MMA, boxing, F1, college…) from buffstreams: today's games, then a game's streams.
      if (p === "/sports/list") {
        const logo = await teamLogos(ctx);
        const list = (await buffEvents(ctx)).filter((e) => !e.soccer).map(({ soccer, kind, ...e }) => ({ ...e, ...(SPORT_GROUP[kind] || { group: e.sport, rank: 9 }), homeLogo: logo(kind, e.home), awayLogo: logo(kind, e.away) }))
          .sort((a, b) => (b.live ? 1 : 0) - (a.live ? 1 : 0) || a.rank - b.rank || a.startsAt - b.startsAt);
        return json200({ ok: true, list });
      }
      if (p === "/sports/streams") {
        const u = url.searchParams.get("u") || "";
        if (!u.startsWith(BUFF + "/")) return json200({ ok: false, streams: [] });
        const e = (await buffEvents(ctx).catch(() => [])).find((x) => x.url === u);
        const [sb, bf] = await Promise.all([e ? sbStreams((t) => sameMatch(t, e.home, e.away) || bothIn(t, e.home, e.away), url.searchParams.has("web") && ((x) => hlsLink(env, url.origin, x, "https://sportsbite.org/"))).catch(() => []) : [], buffStreams(env, url.origin, u)]);
        return json200({ ok: true, streams: [...sb, ...bf].map(({ label, url }) => ({ label, url })) });
      }
      // Anime: a TMDB title/episode → its AniList id and episode (what the anime players go by). {anime:false} if it isn't anime.
      if (p.startsWith("/animemap/")) {
        const [, , kind, tmdb, s0, e0] = p.split("/");
        const J = (o) => new Response(JSON.stringify(o), { headers: { ...CORS, "Content-Type": "application/json", "Cache-Control": "max-age=3600" } });
        const tv = kind === "tv", S = +s0 || 1, E = +e0 || 1;
        const arm = await fetch(`https://arm.haglund.dev/api/v2/themoviedb?id=${encodeURIComponent(tmdb)}`, { signal: AbortSignal.timeout(6000) })
          .then((r) => (r.ok ? r.json() : [])).catch(() => []);
        const list = (Array.isArray(arm) ? arm : []).filter((x) => x.anilist && (tv ? x.media !== "MOVIE" : x.media === "MOVIE"));
        if (!list.length) return J({ anime: false });
        if (!tv) return J({ anime: true, anilist: list[0].anilist, ep: 1 });
        const season = list.find((x) => x["themoviedb-season"] === S);
        if (season) return J({ anime: true, anilist: season.anilist, ep: E });
        // One AniList entry for the whole show (long runners): count on from the earlier TMDB seasons.
        const whole = list.find((x) => x["themoviedb-season"] == null) || list[0];
        let ep = E;
        if (S > 1) {
          const t = await fetch(`https://api.themoviedb.org/3/tv/${encodeURIComponent(tmdb)}?api_key=${env.TMDB_KEY}`).then((r) => r.json()).catch(() => null);
          for (const se of t?.seasons || []) if (se.season_number > 0 && se.season_number < S) ep += se.episode_count || 0;
        }
        return J({ anime: true, anilist: whole.anilist, ep });
      }
      // Catalogue (TMDB)
      if (p.startsWith("/tmdb/")) {
        const t = new URL("https://api.themoviedb.org/3/" + p.slice(6));
        url.searchParams.forEach((v, k) => t.searchParams.set(k, v));
        t.searchParams.set("api_key", env.TMDB_KEY || "");
        if (!t.searchParams.has("language")) t.searchParams.set("language", "en-US");
        return cached(t.toString(), {}, 6 * 3600, ctx);
      }
      // Subtitle search (Wyzie)
      if (p === "/wyzie") {
        if (!env.WYZIE_KEY) return new Response("[]", { headers: { ...CORS, "Content-Type": "application/json" } });
        const t = new URL("https://sub.wyzie.io/search");
        url.searchParams.forEach((v, k) => t.searchParams.set(k, v));
        t.searchParams.set("key", env.WYZIE_KEY);
        t.searchParams.set("v", "2");  // new cache key: answers cached while the key was missing were empty
        return cached(t.toString(), {}, 6 * 3600, ctx);
      }
      // Intro / credits times (TheIntroDB)
      // Two community databases matched up (TheIntroDB + IntroDB): agree → average; disagree → the better-confirmed one.
      if (p === "/intro") {
        const q = url.searchParams, id = q.get("tmdb_id"), s = q.get("season"), e = q.get("episode"), tv = !!s;
        const ck = new Request("https://cache.movio/intro2?" + q.toString());
        const hit = await caches.default.match(ck);
        if (hit) return withCors(hit);
        const get = (u) => fetch(u, { headers: { "User-Agent": UA } }).then((r) => (r.ok ? r.json() : null)).catch(() => null);
        const [a, ext] = await Promise.all([get("https://api.theintrodb.org/v4/media" + url.search),
          get(`https://api.themoviedb.org/3/${tv ? "tv" : "movie"}/${id}/external_ids?api_key=${env.TMDB_KEY}`)]);
        const imdb = ext?.imdb_id;
        const b = imdb ? await get(`https://api.introdb.app/segments?imdb_id=${imdb}` + (tv ? `&season=${s}&episode=${e}` : "")) : null;
        const out = {};
        const near = (x, y) => Math.abs(x.start_ms - y.start_ms) < 4000 && Math.abs((x.end_ms ?? 1e12) - (y.end_ms ?? 1e12)) < 4000;
        for (const [type, bk] of [["recap", "recap"], ["intro", "intro"], ["credits", "outro"], ["preview", null]]) {
          const xa = (a?.[type] || []).map((x) => ({ start_ms: x.start_ms || 0, end_ms: x.end_ms ?? null }));
          const y = bk && b?.[bk] ? b[bk] : null;
          const sure = y ? (y.confidence ?? 0.5) * Math.min(1, 0.5 + 0.25 * (y.submission_count || 1)) : 0;
          const yb = y ? { start_ms: y.start_ms || 0, end_ms: y.end_ms ?? null } : null;
          // "src" and "sure" let the apps finish the match themselves when TheIntroDB is too busy to answer the helper.
          let v = xa.map((x) => ({ ...x, src: "tidb" }));
          if (yb && !xa.length) v = sure >= 0.4 ? [{ ...yb, src: "introdb", sure }] : [];
          else if (yb && near(xa[0], yb)) v = [{ start_ms: Math.round((xa[0].start_ms + yb.start_ms) / 2), end_ms: xa[0].end_ms == null || yb.end_ms == null ? xa[0].end_ms ?? yb.end_ms : Math.round((xa[0].end_ms + yb.end_ms) / 2), src: "both" }, ...xa.slice(1)];
          else if (yb && sure >= 0.75) v = [{ ...yb, src: "introdb", sure }];
          if (v.length) out[type] = v;
        }
        const res = new Response(JSON.stringify(out), { headers: { "Content-Type": "application/json", "Cache-Control": "public, max-age=86400" } });
        ctx.waitUntil(caches.default.put(ck, res.clone()));
        return withCors(res);
      }
      // Direct stream service: only its JSON API (the video itself plays straight from it)
      if (p.startsWith("/party/api/")) {
        const r = await fetch(PARTY + p.slice(6) + url.search, {
          headers: { Referer: PARTY + "/", Origin: PARTY, Accept: "application/json", "User-Agent": UA },
        });
        return withCors(r, { "Cache-Control": "no-store" });
      }
      // Club: its player's API gives the stream; we hand back a link that plays through here.
      if (p.startsWith("/club/")) {
        const parts = p.slice(6).split("/");
        const kind = parts[0] === "tv" ? "tv" : "movie";
        const id = parts[1];
        const page = kind === "tv" ? `${CLUB}/tv/${id}-${parts[2]}-${parts[3]}` : `${CLUB}/movie/${id}`;
        const api = kind === "tv" ? `${CLUB}/api/vidora/v1/tv/${id}/${parts[2]}/${parts[3]}` : `${CLUB}/api/vidora/v1/movie/${id}`;
        const r = await fetch(api, { headers: { "x-player-key": CLUB_KEY, Referer: page, "User-Agent": UA, Accept: "application/json" } });
        const txt = await r.text();
        if (url.searchParams.has("why")) return json200({ ok: false, why: [r.status + " " + txt.slice(0, 300)] });
        const o = (() => { try { return JSON.parse(txt); } catch { return null; } })();
        const src = o && o.sources && o.sources[0];
        if (!src || !src.url) return new Response(JSON.stringify({ ok: false }), { headers: { ...CORS, "Content-Type": "application/json" } });
        const tracks = (src.tracks || []).filter((t) => t.file).map((t) => ({ label: t.label || "", file: new URL(t.file, CLUB).href }));
        return new Response(JSON.stringify({ ok: true, url: await hlsLink(env, url.origin, src.url, CLUB + "/"), tracks }), {
          headers: { ...CORS, "Content-Type": "application/json", "Cache-Control": "no-store" } });
      }
      if (p === "/hls") return hls(req, env, url);
      // A video chunk from TikTok's CDN (where strmfree keeps its football), unwrapped: for browsers that won't fetch it themselves (iPhone).
      if (p === "/seg") {
        const u = url.searchParams.get("u") || "";
        if (!/^https:\/\/[a-z0-9.-]+\.(tiktok\.com|tiktokcdn\.com|tiktokcdn-us\.com|ibytedtos\.com|byteoversea\.com)\//.test(u)) return new Response("no", { status: 403, headers: CORS });
        const r = await fetch(u, { headers: { "User-Agent": UA } });
        let buf = await r.arrayBuffer();
        const b = new Uint8Array(buf);
        if (b[0] !== 0x47) for (let i = 1; i < Math.min(b.length - 376, 8192); i++) if (b[i] === 0x47 && b[i + 188] === 0x47 && b[i + 376] === 0x47) { buf = buf.slice(i); break; }
        return new Response(buf, { status: r.status, headers: { ...CORS, "Content-Type": "video/mp2t", "Cache-Control": "public, max-age=3600" } });
      }
      // Sync between devices: a short link code names a shared record.
      if (p === "/sync/new" && req.method === "POST") {
        for (let i = 0; i < 5; i++) {
          const code = newCode();
          if (!(await env.MOVIO_SYNC.get("s:" + code))) {
            await env.MOVIO_SYNC.put("s:" + code, JSON.stringify(emptyState()));
            return json200({ ok: true, code });
          }
        }
        return json200({ ok: false });
      }
      // Live TV: a channel's stream through here (for browsers, which need CORS, and for plain-http streams).
      if (p === "/live") {
        const u = url.searchParams.get("u") || "";
        if (!/^https?:\/\/[^\s]+$/.test(u) || !/m3u8|\/hls|playlist|manifest|live|stream/i.test(u)) return json200({ ok: false });
        return json200({ ok: true, url: await hlsLink(env, url.origin, u, url.searchParams.get("r") || "", url.searchParams.get("a") || "") });
      }
      // What people like and watch (counts only, nothing about who).
      if (p === "/stat" && req.method === "POST") {
        let e; try { e = await req.json(); } catch { return json200({ ok: false }); }
        const ev = { like: "likes", unlike: "likes", play: "plays" }[e?.ev];
        const kind = e?.kind === "tv" ? "tv" : "movie", id = +e?.id;
        if (!ev || !id) return json200({ ok: false });
        const st = JSON.parse((await env.MOVIO_SYNC.get("stats")) || '{"titles":{},"genres":{},"days":{}}');
        const d = e.ev === "unlike" ? -1 : 1;
        const k = `${kind}:${id}`;
        const t = (st.titles[k] ||= { name: String(e.name || "").slice(0, 80), kind, poster: e.poster || null, likes: 0, plays: 0 });
        t[ev] = Math.max(0, t[ev] + d);
        for (const g of (Array.isArray(e.genres) ? e.genres : []).slice(0, 6)) { const x = (st.genres[String(g).slice(0, 30)] ||= { likes: 0, plays: 0 }); x[ev] = Math.max(0, x[ev] + d); }
        const day = new Date().toISOString().slice(0, 10);
        const y = (st.days[day] ||= { likes: 0, plays: 0 }); y[ev] = Math.max(0, y[ev] + d);
        // Keep it small: the 400 busiest titles and the last 60 days.
        const top = Object.entries(st.titles).sort((a, b) => b[1].plays + b[1].likes * 3 - (a[1].plays + a[1].likes * 3)).slice(0, 400);
        st.titles = Object.fromEntries(top);
        st.days = Object.fromEntries(Object.entries(st.days).sort().slice(-60));
        await env.MOVIO_SYNC.put("stats", JSON.stringify(st));
        return json200({ ok: true });
      }
      if (p === "/stats") return json200(JSON.parse((await env.MOVIO_SYNC.get("stats")) || '{"titles":{},"genres":{},"days":{}}'));
      if (p.startsWith("/sync/")) {
        const code = p.slice(6).toUpperCase();
        if (!/^[A-Z2-9]{6}$/.test(code)) return withCors(new Response(JSON.stringify({ ok: false, error: "bad code" }), { status: 400, headers: { "Content-Type": "application/json" } }));
        const raw = await env.MOVIO_SYNC.get("s:" + code);
        if (!raw) return withCors(new Response(JSON.stringify({ ok: false, error: "unknown code" }), { status: 404, headers: { "Content-Type": "application/json" } }));
        let state = JSON.parse(raw);
        if (req.method === "PUT" || req.method === "POST") {
          const body = await req.text();
          if (body.length > 900_000) return withCors(new Response("too big", { status: 413 }));
          let incoming;
          try { incoming = JSON.parse(body); } catch { return withCors(new Response("bad json", { status: 400 })); }
          state = mergeState(state, incoming);
          const next = JSON.stringify(state);
          if (next !== raw) await env.MOVIO_SYNC.put("s:" + code, next);  // only write when something changed
        }
        return json200({ ok: true, state });
      }
      // Mist: decrypts its server list, returns the first HLS server that answers.
      if (p.startsWith("/mist/")) {
        const [kind, id, se, ep] = p.slice(6).split("/");
        const MIST = "https://play.xpass.top";
        const page = kind === "tv" ? `${MIST}/e/tv/${id}/${se}/${ep}` : `${MIST}/e/movie/${id}`;
        const H = (ref) => ({ headers: { "User-Agent": UA, Referer: ref } });
        const html = await fetch(page, H("https://braflix.at/")).then((r) => r.text()).catch(() => "");
        const du = (html.match(/dataUrl="([^"]+)"/) || [])[1];
        if (!du) return json200({ ok: false });
        const d = new URL(du, MIST);
        const enc = (await fetch(d.href, H(page)).then((r) => r.text()).catch(() => "")).trim();
        let list = [];
        try {
          const keyHex = await sha256hex(`spv3-data-response|${MIST_BUILD}|${d.pathname}|${d.searchParams.get("token")}`);
          const key = await crypto.subtle.importKey("raw", hexBytes(keyHex), { name: "AES-GCM" }, false, ["decrypt"]);
          const b = b64url(enc);
          list = JSON.parse(new TextDecoder().decode(await crypto.subtle.decrypt({ name: "AES-GCM", iv: b.slice(0, 12) }, key, b.slice(12))));
        } catch { return json200({ ok: false }); }
        for (const item of list.slice(0, 10)) {
          if (!item.url || item.url.startsWith("/video/")) continue;
          try {
            const pl = await fetch(new URL(item.url, MIST).href, H(page)).then((r) => r.json());
            const arr = Array.isArray(pl) ? pl : pl.playlist;
            const file = arr && arr[0] && ((arr[0].sources || [])[0] || {}).file;
            if (!file || !/^https:/.test(file) || /cf-master|\.mp4($|\?)/.test(file)) continue;
            const t = await fetch(file, H(MIST + "/"));
            const master = t.ok ? await t.text() : "";
            if (!master.startsWith("#EXTM3U")) continue;
            if (!(await whole(file, H(MIST + "/"), master))) continue;
            return json200({ ok: true, url: await hlsLink(env, url.origin, file, MIST + "/"), tracks: [] });
          } catch {}
        }
        return json200({ ok: false });
      }
      // Amber: the open finder flaxmovies.xyz uses (it asks several sources at once and checks which links work);
      // the best working link, played through its own pass-through. "#mp4" marks a plain video file (not a stream).
      if (p.startsWith("/amber/")) {
        const [kind, id, se, ep] = p.slice(7).split("/");
        const q = kind === "tv" ? `tmdb=${id}&season=${se}&episode=${ep}` : `tmdb=${id}`;
        const H = { "User-Agent": UA, Origin: "https://flaxmovies.xyz", Referer: "https://flaxmovies.xyz/" };
        const lists = await Promise.all(["xpass", "vidnest", "rivestream", "hdhub", "castel", "streamflix", "screenscape", "als"].map((pr) =>
          fetch(`https://cutiepi.forilas852.workers.dev/${pr}?${q}`, { headers: H, signal: AbortSignal.timeout(15000) }).then((r) => (r.ok ? r.json() : null)).catch(() => null)));
        const all = lists.flatMap((d) => (d && d.success ? Object.values(d.sources || {}) : []))
          .filter((x) => x && /^https:/.test(x.url || "") && x.status !== "offline" && !(x.httpStatus >= 400));
        // English (or the film's own language) first, then the sharpest picture, then the finder's own rating.
        const lang = (x) => (/english|original/i.test(x.language || "") || !x.language ? 1 : 0);
        all.sort((a, b) => lang(b) - lang(a) || (parseInt(b.quality) || 0) - (parseInt(a.quality) || 0) || (b.rating || 0) - (a.rating || 0));
        // Its own pass-through only serves its own sites, so each link is fetched from where it really lives (with the
        // referrer it expects) and played through this helper, like Club and Main; the first that answers wins.
        const why = [];
        for (const x of all.slice(0, 6)) {
          const u = x.original_url || x.url, ref = x.referer || "";
          const h = { "User-Agent": UA };
          if (ref) { h.Referer = ref; h.Origin = new URL(ref).origin; }
          if (x.type === "mp4") h.Range = "bytes=0-1";
          const r = await fetch(u, { headers: h, signal: AbortSignal.timeout(8000) }).catch(() => null);
          const body = r && r.ok && x.type !== "mp4" ? await r.text() : "";
          const head = r && r.ok ? (x.type === "mp4" ? "mp4" : body.slice(0, 7)) : "";
          // Asked for H.264 only (a browser that can't show H.265): skip H.265 copies.
          if (url.searchParams.has("h264") && (/hev1|hvc1/i.test(body) || /h265|hevc/i.test(u))) { why.push(`${x.provider} ${x.quality}: H.265, skipped`); continue; }
          why.push(`${x.provider} ${x.quality} ${x.type}: ${r ? r.status : "no answer"} ${head}`);
          if (head === "#EXTM3U") return json200({ ok: true, url: await hlsLink(env, url.origin, u, ref), quality: x.quality || "", tracks: [], ...(url.searchParams.has("why") ? { why } : {}) });
          if (head === "mp4") return json200({ ok: true, url: await hlsLink(env, url.origin, u, ref) + "#mp4", quality: x.quality || "", tracks: [], ...(url.searchParams.has("why") ? { why } : {}) });
        }
        return json200({ ok: false, ...(url.searchParams.has("why") ? { why, found: all.length } : {}) });
      }
      // Rift: vidrift's player page carries its stream link (whole fMP4 copies, English audio first, no referrer needed).
      if (p.startsWith("/rift/")) {
        const [kind, id, se, ep] = p.slice(6).split("/");
        const page = `https://embed.vidrift.net/embed/${kind === "tv" ? `tv/${id}/${se}/${ep}` : `movie/${id}`}`;
        const html = await fetch(page, { headers: { "User-Agent": UA, Referer: "https://7movies.ws/" }, signal: AbortSignal.timeout(10000) }).then((r) => r.text()).catch(() => "");
        const m = html.match(/https:\/\/[a-z0-9.-]+\/p\/[0-9a-f]{8,}\/[a-z0-9_]+\.m3u8[^"'\s<\\]*/i)
          || html.match(/https:\/\/[a-z0-9.-]+\/p\/[0-9a-f]{8,}/i);
        let src = m ? m[0] : "";
        if (src && !/\.m3u8/.test(src)) src += "/index.m3u8?cdn=s2";
        const ok = src && await fetch(src, { headers: { "User-Agent": UA }, signal: AbortSignal.timeout(8000) }).then(async (r) => r.ok && (await r.text()).startsWith("#EXTM3U")).catch(() => false);
        if (!ok) return json200({ ok: false, ...(url.searchParams.has("why") ? { why: [`page ${html.length} bytes`, `link ${src || "none"}`] } : {}) });
        return json200({ ok: true, url: await hlsLink(env, url.origin, src, "https://embed.vidrift.net/"), src, tracks: [] });
      }
      // Goo: goojara's own copies (it has titles the others lack, e.g. The Boondocks): the Wootly video id for the app.
      if (p.startsWith("/goo/")) {
        const [kind, id, se, ep] = p.slice(5).split("/");
        const why = [];
        const u = await goo(env, kind, id, +se, +ep, why).catch((e) => (why.push(String(e)), null));
        // Wootly's file link only works for whoever asked for it, so the app resolves this id itself.
        if (u) return json200({ ok: true, wootly: u, tracks: [], ...(url.searchParams.has("why") ? { why } : {}) });
        return json200({ ok: false, ...(url.searchParams.has("why") ? { why } : {}) });
      }
      // Nova: nxsha's finder (about fifteen hosts, incl. MovieBox's plain MP4 files); the best working link, played through here.
      if (p.startsWith("/nova/")) {
        const [kind, id, se, ep] = p.slice(6).split("/");
        const why = [];
        const imdb = await fetch(`https://api.themoviedb.org/3/${kind === "tv" ? "tv" : "movie"}/${id}/external_ids?api_key=${env.TMDB_KEY}`).then((r) => r.json()).then((d) => d?.imdb_id || "").catch(() => "");
        const base = { tmdbId: id, imdb_id: imdb, type: kind === "tv" ? "tv" : "movie", season: kind === "tv" ? se : null, episode: kind === "tv" ? ep : null };
        const all = (await Promise.all(NOVA.map((pr) => novaGet("/api/sources", { ex_lang: false, provider: pr, ...base }).then((d) => { why.push(`${pr}: ${d?.sources?.length ?? JSON.stringify(d).slice(0, 80)}`); return (d?.sources || []).map((x) => ({ ...x, pr })); }).catch((e) => { why.push(`${pr}: ${e}`); return []; }))))
          .flat().filter((x) => /^https:/.test(x.url || "") && !/hguider/i.test(x.quality || "") && x.type !== "embed" && !/hindi|tamil|telugu|kannada|malayalam|bengali|vietsub|dub/i.test(x.quality || "") && !/\[(?!english|original)[a-z]{4,}\]/i.test(x.quality || "") && !(/\bsub\b/i.test(x.quality || "") && !/english/i.test(x.quality || "")));
        const q = (x) => parseInt(String(x.quality || "").match(/(\d{3,4})p/i)?.[1] || 0);
        // Sharpest first (1080p tops: 4K files are huge), the finder's own order breaking ties.
        all.sort((a, b) => Math.min(q(b), 1080) - Math.min(q(a), 1080) || NOVA.indexOf(a.pr) - NOVA.indexOf(b.pr));
        // Checked all at once (each host answers in its own time); the best one that answers wins.
        const h264 = url.searchParams.has("h264");
        const tries = await Promise.all(all.filter((x) => !(h264 && (x.pr === "mahalala" || /h265|hevc/i.test(x.url))))  /* MovieBox files are all H.265 */.slice(0, 10).map(async (x) => {
          const mp4 = x.type === "mp4" || /\.mp4(\?|$)/.test(x.url);
          const ref = x.headers?.Referer || x.headers?.referer || "https://nxsha.space/";  // its hosts only answer the site's own player
          // These hosts turn away Cloudflare (this helper): they go through the Supabase relay, which sends nxsha's headers.
          const relay = /(^|\.)(alessiorizzo0127\.workers\.dev|itsnitrox\.tech)$/.test(new URL(x.url).hostname) ? `${SF}?n=${encodeURIComponent(x.url)}` : "";
          if (relay) x.relay = relay;
          const r = await fetch(relay || x.url, { headers: { "User-Agent": UA, ...(ref && !relay ? { Referer: ref, Origin: new URL(ref).origin } : {}), ...(mp4 ? { Range: "bytes=0-1" } : {}) }, signal: AbortSignal.timeout(12000) }).catch(() => null);
          const head = r && r.ok ? (mp4 ? "mp4" : (await r.text()).slice(0, 7)) : "";
          why.push(`${x.pr} ${x.quality} ${x.type}: ${r ? r.status : "no answer"} ${head}`);
          return { x, ref, head };
        }));
        const win = tries.find((t) => t.head === "#EXTM3U" || t.head === "mp4");
        if (win) {
          const { x, ref, head } = win;
          if (x.relay) return json200({ ok: true, url: x.relay + (head === "mp4" ? "#mp4" : ""), quality: x.quality || "", tracks: [], ...(url.searchParams.has("why") ? { why } : {}) });
          return json200({ ok: true, url: (await hlsLink(env, url.origin, x.url, ref)) + (head === "mp4" ? "#mp4" : ""), ...(head === "mp4" ? { direct: x.pr === "mahalala" ? x.url : await hlsLink(env, url.origin, x.url, ref) } : {}),  // only MovieBox files open without the site's referer
            quality: x.quality || "", tracks: [], ...(url.searchParams.has("why") ? { why } : {}) });
        }
        return json200({ ok: false, ...(url.searchParams.has("why") ? { why, found: all.length } : {}) });
      }
      // Main (Vidzee): its own player's servers first (films and series), then its older API (films).
      if (p.startsWith("/main/")) {
        const [kind, id, se, ep] = p.slice(6).split("/");
        const own = await vidzee(kind, id, se, ep);
        // Its servers now turn away Cloudflare (this helper): browsers play it through the Supabase relay, the apps fetch it themselves.
        if (own) return json200({ ok: true, url: /planetaryodyssey\.xyz/.test(own) ? `https://wnhrkkgsedcaidvwzwfq.supabase.co/functions/v1/sf?v=${encodeURIComponent(own)}` : await hlsLink(env, url.origin, own, "https://player.vidzee.wtf/"), src: own, ref: "https://player.vidzee.wtf/", tracks: [] });
        const q = kind === "tv" ? `type=tv&tmdb=${id}&s=${se}&e=${ep}` : `type=movie&tmdb=${id}`;
        const d = await fetch(`https://vidzy-0aej.onrender.com/api/stream?${q}`, { headers: { "User-Agent": UA } }).then((r) => r.json()).catch(() => null);
        const src = d && d.available !== false && (d.m3u8 || ((d.sources || []).find((x) => x && x.url) || {}).url);
        if (!src || !(await whole(src, { headers: { "User-Agent": UA, Referer: "https://player.vidzee.wtf/" } }))) return json200({ ok: false });
        return json200({ ok: true, url: await hlsLink(env, url.origin, src, "https://player.vidzee.wtf/"), tracks: [] });
      }
      // Peach: its player's stream API (backup API for films), played through here.
      if (p.startsWith("/peach/")) {
        const [kind, id, se, ep] = p.slice(7).split("/");
        const json = (u) => fetch(u, { headers: { "User-Agent": UA, Accept: "application/json" } }).then((r) => (r.ok ? r.json() : null)).catch(() => null);
        const q = kind === "tv" ? `tmdb=${id}&s=${se}&e=${ep}` : `tmdb=${id}&type=movie`;
        let d = await json(`https://vidbolt.onrender.com/api/stream?${q}`);
        let src = d && d.available !== false && ((d.sources || []).find((x) => x && x.url) || {}).url;
        let ref = "https://embed.filmu.in/";
        if (!src) {
          d = await json(`https://vidzy-0aej.onrender.com/api/stream?type=${kind === "tv" ? "tv" : "movie"}&${q.replace("&type=movie", "")}`);
          src = d && d.available !== false && (d.m3u8 || ((d.sources || []).find((x) => x && x.url) || {}).url);
          ref = "https://player.vidzee.wtf/";
        }
        if (!src) return json200({ ok: false });
        return json200({ ok: true, url: await hlsLink(env, url.origin, src, ref), tracks: [] });
      }
      // A subtitle file, as text (max 3 MB)
      if (p === "/sub") {
        const u = url.searchParams.get("u") || "";
        if (!/^https:\/\//.test(u)) return new Response("bad url", { status: 400, headers: CORS });
        const r = await fetch(u, { headers: { "User-Agent": UA, Referer: new URL(u).origin + "/" } });
        if (!r.ok) return new Response("", { status: r.status, headers: CORS });
        const buf = await r.arrayBuffer();
        if (buf.byteLength > 3 << 20) return new Response("too big", { status: 413, headers: CORS });
        return new Response(buf, { headers: { ...CORS, "Content-Type": "text/plain; charset=utf-8", "Cache-Control": "public, max-age=86400" } });
      }
    } catch (e) {
      return new Response("helper error", { status: 502, headers: CORS });
    }
    return new Response("Movio helper is running", { headers: { ...CORS, "Content-Type": "text/plain" } });
  },
};

// ---------- nxsha (Nova): its API takes and gives "v7." messages, XChaCha20-Poly1305 sealed ----------
// (key from the tiny WebAssembly in its player script, with "nxsha-route-token:v7" as the associated data)
// purstream (bot wall), icemango (blocks Cloudflare) and nitro's "hguider" copies never answer the helper, so they are left out.
const NOVA = ["mahalala", "castle", "nitro", "vixolity", "watchout", "awsind", "streamflix"];  // streamflix last: .mkv files that Safari can't play
const NOVA_KEY = Uint8Array.from("de3babd9b742b41c5853aadb57add8e47b0d22e03b57e6f1634db2b77a402cef".match(/../g), (h) => parseInt(h, 16));
const NOVA_AD = new TextEncoder().encode("nxsha-route-token:v7");
const b64u = (b) => btoa(String.fromCharCode(...b)).replace(/\+/g, "-").replace(/\//g, "_").replace(/=/g, "");
async function novaGet(path, o) {
  const n = crypto.getRandomValues(new Uint8Array(24));
  const body = new TextEncoder().encode(JSON.stringify({ ...o, _req_ts: Date.now(), _req_salt: Math.random().toString(36).slice(2, 12) }));
  const ct = xchacha20poly1305(NOVA_KEY, n, NOVA_AD).encrypt(body);
  const q = "v7." + b64u(new Uint8Array([...n, ...ct]));
  const r = await fetch(`https://nxsha.space${path}?q=${encodeURIComponent(q)}`, { headers: { "User-Agent": UA, Referer: "https://nxsha.space/" }, signal: AbortSignal.timeout(15000) }).then((x) => x.json());
  if (!r?._hash) return r;
  let s = r._hash.split(".")[1].replace(/-/g, "+").replace(/_/g, "/");
  while (s.length % 4) s += "=";
  const raw = Uint8Array.from(atob(s), (c) => c.charCodeAt(0));
  return JSON.parse(new TextDecoder().decode(xchacha20poly1305(NOVA_KEY, raw.slice(0, 24), NOVA_AD).decrypt(raw.slice(24))));
}

// ---------- Vidzee's player: each server answers with a link sealed by a small WebAssembly decoder ----------
let vzx;
function vidzeeDecrypt(b64) {
  if (!vzx) vzx = new WebAssembly.Instance(VIDZEE_WASM, { env: { abort: () => { throw new Error("vidzee abort"); } } }).exports;
  const e = vzx;
  const host = "player.vidzee.wtf";
  const sp = e.__new(host.length * 2, 2);
  const u16 = new Uint16Array(e.memory.buffer, sp, host.length);
  for (let i = 0; i < host.length; i++) u16[i] = host.charCodeAt(i);
  e.__pin(sp);
  const bytes = Uint8Array.from(atob(b64), (c) => c.charCodeAt(0));
  const ab = e.__pin(e.__new(bytes.length, 1));
  new Uint8Array(e.memory.buffer, ab, bytes.length).set(bytes);
  const view = e.__new(12, 3);
  let dv = new DataView(e.memory.buffer);
  dv.setUint32(view, ab, true); dv.setUint32(view + 4, ab, true); dv.setUint32(view + 8, bytes.length, true);
  e.__pin(view);
  try {
    const r = e.decrypt(view, sp);
    dv = new DataView(e.memory.buffer);
    return new TextDecoder().decode(new Uint8Array(e.memory.buffer, dv.getUint32(r + 4, true), dv.getUint32(r + 8, true)));
  } finally { e.__unpin(view); e.__unpin(ab); e.__unpin(sp); e.__collect?.(); }
}
async function vidzee(kind, id, se, ep) {
  const path = kind === "tv" ? `tv/${id}/${se}/${ep}` : `movie/${id}`;
  const H = { "User-Agent": UA, Referer: "https://player.vidzee.wtf/", Origin: "https://player.vidzee.wtf" };
  const one = async (srv) => {
    const o = await fetch(`https://core.vidzee.wtf/streams/${path}?s=${encodeURIComponent(srv)}&e=1`, { headers: H }).then((r) => r.json());
    if (!o?.c) throw 0;
    const d = JSON.parse(vidzeeDecrypt(o.c));
    const u = d?.url;
    if (!u || !/^https:/.test(u)) throw 0;
    const t = await fetch(u, { headers: H });
    const m = t.ok ? await t.text() : "";
    if (!m.startsWith("#EXTM3U")) throw 0;
    // planetaryodyssey turns this helper away (the relay and the apps fetch it), so only other hosts get their pieces checked.
    if (!/planetaryodyssey\.xyz/.test(u) && !(await whole(u, { headers: H }, m))) throw 0;
    return u;
  };
  // English only: "peak" and "dcloud" (language "Auto") hand over Polish voice-over copies (heard on The Mentalist).
  return one("v6:English").catch(() => one("tik")).catch(() => null);
}


/**
 * Movio's usage book (a SQLite-backed Durable Object, free on Workers): who opened Movio and when,
 * on what device and version, and what's playing right now. No names or emails, only random device ids.
 */
export class Stats {
  constructor(state) {
    this.sql = state.storage.sql;
    this.sql.exec(`CREATE TABLE IF NOT EXISTS devices (id TEXT PRIMARY KEY, platform TEXT, version TEXT, country TEXT, first INTEGER, last INTEGER);
      CREATE TABLE IF NOT EXISTS days (day TEXT, id TEXT, PRIMARY KEY (day, id));
      CREATE TABLE IF NOT EXISTS watching (id TEXT PRIMARY KEY, title TEXT, kind TEXT, at INTEGER, platform TEXT);
      CREATE TABLE IF NOT EXISTS diag (at INTEGER, info TEXT);`);
  }
  async fetch(req) {
    const u = new URL(req.url), now = Date.now(), day = new Date(now + 3600e3).toISOString().slice(0, 10);  // Lagos day
    if (u.pathname === "/ping") {
      const b = await req.json();
      const pf = String(b.p || "").slice(0, 16), v = String(b.v || "").slice(0, 16), c = String(b.c || "").slice(0, 2);
      this.sql.exec(`INSERT INTO devices VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT(id) DO UPDATE SET platform = excluded.platform, version = excluded.version, country = excluded.country, last = excluded.last`, b.d, pf, v, c, now, now);
      this.sql.exec(`INSERT OR IGNORE INTO days VALUES (?, ?)`, day, b.d);
      if (b.w) this.sql.exec(`INSERT INTO watching VALUES (?, ?, ?, ?, ?) ON CONFLICT(id) DO UPDATE SET title = excluded.title, kind = excluded.kind, at = excluded.at, platform = excluded.platform`,
        b.d, String(b.w).slice(0, 120), String(b.k || "").slice(0, 8), now, pf);
      else if (b.stop) this.sql.exec(`DELETE FROM watching WHERE id = ?`, b.d);
      return new Response(null, { status: 204 });
    }
    if (u.pathname === "/diag") {
      if (req.method === "POST") {
        const b = await req.json().catch(() => ({}));
        const keep = {};
        for (const k of ["p", "v", "src", "title", "host", "err", "code", "http", "stage", "c", "ms"]) if (b[k] != null) keep[k] = String(b[k]).slice(0, 700);
        this.sql.exec(`INSERT INTO diag VALUES (?, ?)`, now, JSON.stringify(keep));
        this.sql.exec(`DELETE FROM diag WHERE at < ?`, now - 14 * 86400e3);
        return new Response(null, { status: 204 });
      }
      return Response.json([...this.sql.exec(`SELECT at, info FROM diag ORDER BY at DESC LIMIT 200`)].map((r) => ({ at: r.at, ...JSON.parse(r.info) })));
    }
    if (u.pathname === "/purge") {
      for (const t of ["devices", "days", "watching"]) this.sql.exec(`DELETE FROM ${t} WHERE id LIKE 'test-%'`);
      return new Response("ok");
    }
    const rows = (q, ...a) => [...this.sql.exec(q, ...a)];
    const one = (q, ...a) => rows(q, ...a)[0]?.n ?? 0;
    const since = (n) => new Date(now + 3600e3 - n * 86400e3).toISOString().slice(0, 10);
    const daily = rows(`SELECT day, COUNT(*) AS n FROM days WHERE day > ? GROUP BY day ORDER BY day`, since(30));
    return Response.json({
      now, total: one(`SELECT COUNT(*) AS n FROM devices`),
      today: one(`SELECT COUNT(*) AS n FROM days WHERE day = ?`, day),
      week: one(`SELECT COUNT(DISTINCT id) AS n FROM days WHERE day > ?`, since(7)),
      month: one(`SELECT COUNT(DISTINCT id) AS n FROM days WHERE day > ?`, since(30)),
      newToday: one(`SELECT COUNT(*) AS n FROM devices WHERE first > ?`, Date.parse(day + "T00:00:00+01:00")),
      watching: rows(`SELECT title, kind, platform, at FROM watching WHERE at > ? ORDER BY at DESC`, now - 7 * 60e3),
      platforms: rows(`SELECT platform AS k, COUNT(*) AS n FROM devices WHERE last > ? GROUP BY platform ORDER BY n DESC`, now - 30 * 86400e3),
      versions: rows(`SELECT platform || ' ' || version AS k, COUNT(*) AS n FROM devices WHERE last > ? GROUP BY platform, version ORDER BY n DESC LIMIT 12`, now - 30 * 86400e3),
      countries: rows(`SELECT country AS k, COUNT(*) AS n FROM devices WHERE last > ? GROUP BY country ORDER BY n DESC LIMIT 12`, now - 30 * 86400e3),
      daily,
    });
  }
}


/**
 * Together's address book: each person (one per linked set of devices) gets a public id and a 5-letter code.
 * Connections are two-way; invites wait 10 minutes for the other person to open Movio.
 */
export class Together {
  constructor(state) {
    this.sql = state.storage.sql;
    this.sql.exec(`CREATE TABLE IF NOT EXISTS people (key TEXT PRIMARY KEY, pid TEXT UNIQUE, name TEXT, code TEXT UNIQUE, last INTEGER);
      CREATE TABLE IF NOT EXISTS links (a TEXT, b TEXT, kind TEXT, at INTEGER, PRIMARY KEY (a, b));
      CREATE TABLE IF NOT EXISTS invites (id INTEGER PRIMARY KEY AUTOINCREMENT, to_pid TEXT, from_pid TEXT, room TEXT, title TEXT, at INTEGER);`);
  }
  async key(who) { return [...new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode("movio:" + who)))].map((b) => b.toString(16).padStart(2, "0")).join("").slice(0, 32); }
  rnd(n, A = "ABCDEFGHJKMNPQRSTUVWXYZ23456789") { return Array.from(crypto.getRandomValues(new Uint8Array(n)), (b) => A[b % A.length]).join(""); }
  one(q, ...a) { return [...this.sql.exec(q, ...a)][0]; }
  async fetch(req) {
    const op = new URL(req.url).pathname.slice(1), b = await req.json().catch(() => ({})), now = Date.now();
    if (!b.who || String(b.who).length < 6) return Response.json({ error: "who" }, { status: 400 });
    const key = await this.key(String(b.who));
    let me = this.one(`SELECT * FROM people WHERE key = ?`, key);
    // Devices linked later: carry the old identity (connections and all) over to the new one.
    if (!me && b.prev) {
      const old = this.one(`SELECT * FROM people WHERE key = ?`, await this.key(String(b.prev)));
      if (old) { this.sql.exec(`UPDATE people SET key = ? WHERE pid = ?`, key, old.pid); me = { ...old, key }; }
    }
    if (!me) {
      let code; do { code = this.rnd(5); } while (this.one(`SELECT 1 AS x FROM people WHERE code = ?`, code));
      me = { key, pid: this.rnd(12, "abcdefghijkmnpqrstuvwxyz23456789"), name: "", code, last: now };
      this.sql.exec(`INSERT INTO people VALUES (?, ?, ?, ?, ?)`, me.key, me.pid, me.name, me.code, now);
    }
    const name = String(b.name || me.name || "").slice(0, 24);
    this.sql.exec(`UPDATE people SET last = ?, name = ? WHERE pid = ?`, now, name, me.pid);
    const mirror = { partner: "partner", friend: "friend", family: "family" };
    if (op === "connect") {
      const other = this.one(`SELECT * FROM people WHERE code = ?`, String(b.code || "").toUpperCase().replace(/[^A-Z0-9]/g, ""));
      if (!other) return Response.json({ error: "That code wasn't found. Check it and try again." }, { status: 404 });
      if (other.pid === me.pid) return Response.json({ error: "That's your own code." }, { status: 400 });
      const kind = mirror[b.kind] || "friend";
      this.sql.exec(`INSERT OR REPLACE INTO links VALUES (?, ?, ?, ?)`, me.pid, other.pid, kind, now);
      this.sql.exec(`INSERT OR IGNORE INTO links VALUES (?, ?, ?, ?)`, other.pid, me.pid, kind, now);
    }
    if (op === "remove") this.sql.exec(`DELETE FROM links WHERE (a = ? AND b = ?) OR (a = ? AND b = ?)`, me.pid, b.pid, b.pid, me.pid);
    if (op === "kind" && mirror[b.kind]) this.sql.exec(`UPDATE links SET kind = ? WHERE a = ? AND b = ?`, b.kind, me.pid, b.pid);
    if (op === "invite") {
      for (const to of (Array.isArray(b.to) ? b.to : []).slice(0, 8))
        if (this.one(`SELECT 1 AS x FROM links WHERE a = ? AND b = ?`, me.pid, to)) this.sql.exec(`INSERT INTO invites (to_pid, from_pid, room, title, at) VALUES (?, ?, ?, ?, ?)`, to, me.pid, String(b.room || "").slice(0, 8), JSON.stringify(b.title || {}).slice(0, 2000), now);
    }
    if (op === "dismiss") this.sql.exec(`DELETE FROM invites WHERE id = ? AND to_pid = ?`, b.id, me.pid);
    this.sql.exec(`DELETE FROM invites WHERE at < ?`, now - 15 * 60e3);
    const people = [...this.sql.exec(`SELECT p.pid, p.name, p.last, l.kind, l.at FROM links l JOIN people p ON p.pid = l.b WHERE l.a = ? ORDER BY l.at`, me.pid)]
      .map((x) => ({ pid: x.pid, name: x.name || "Friend", kind: x.kind, online: now - x.last < 150e3 }));
    const invites = [...this.sql.exec(`SELECT i.id, i.room, i.title, i.at, p.name FROM invites i JOIN people p ON p.pid = i.from_pid WHERE i.to_pid = ? AND i.at > ? ORDER BY i.at DESC`, me.pid, now - 10 * 60e3)]
      .map((x) => ({ id: x.id, room: x.room, from: x.name || "Friend", title: JSON.parse(x.title || "{}"), at: x.at }));
    return Response.json({ pid: me.pid, code: me.code, name, people, invites });
  }
}

/**
 * A watch party: everyone's player follows one shared state (playing, position, episode). If someone is loading,
 * the others wait. Also carries reactions and chat. Rooms forget themselves 12 hours after the last visit.
 */
export class Room {
  constructor(state) {
    this.state = state; this.storage = state.storage;
    // Phones answer "ping" every few seconds without waking the room; quiet sockets are ghosts.
    try { state.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong")); } catch {}
  }
  seen(ws) {
    const m = ws.deserializeAttachment() || {};
    let t = 0; try { t = this.state.getWebSocketAutoResponseTimestamp(ws)?.getTime() || 0; } catch {}
    return Math.max(m.at || 0, t);
  }
  live() {
    const now = Date.now(), byId = new Map();
    for (const ws of this.state.getWebSockets()) {
      const m = ws.deserializeAttachment() || {};
      if (!m.id || (ws.readyState !== undefined && ws.readyState > 1)) continue;
      if (now - this.seen(ws) > 50000) { try { ws.close(4000, "quiet"); } catch {} continue; }   // gone without saying goodbye
      const prev = byId.get(m.id);
      if (!prev || this.seen(ws) >= this.seen(prev)) byId.set(m.id, ws);
    }
    return [...byId.values()];
  }
  members() {
    return this.live().map((ws) => ws.deserializeAttachment()).map((m) => ({ id: m.id, name: m.name, waiting: !!m.waiting }));
  }
  send(msg, except) { const s = JSON.stringify({ ...msg, now: Date.now() }); for (const ws of this.state.getWebSockets()) if (ws !== except) try { ws.send(s); } catch {} }
  async fetch(req) {
    const u = new URL(req.url);
    if (u.pathname === "/create") {
      if (await this.storage.get("title")) return new Response("taken", { status: 409 });
      const b = await req.json().catch(() => ({}));
      await this.storage.put({ title: b.title || {}, code: u.searchParams.get("code"), host: String(b.name || "").slice(0, 24), st: { playing: false, pos: 0, at: Date.now(), s: b.title?.s || 1, e: b.title?.e || 1, src: "" } });
      await this.storage.setAlarm(Date.now() + 24 * 3600e3);
      return Response.json({ room: u.searchParams.get("code") });
    }
    const title = await this.storage.get("title");
    if (!title) return new Response("not found", { status: 404 });
    if (u.pathname === "/info") return Response.json({ title, host: await this.storage.get("host"), st: await this.storage.get("st"), members: this.members() });
    if (req.headers.get("Upgrade") !== "websocket") return new Response("ws only", { status: 426 });
    // The same person coming back (new network, app reopened) keeps their place: their old connection is closed.
    const id = String(u.searchParams.get("id") || "").replace(/[^\w-]/g, "").slice(0, 40) || crypto.randomUUID().slice(0, 8);
    let back = false;
    for (const ws of this.state.getWebSockets()) if ((ws.deserializeAttachment() || {}).id === id) { back = true; try { ws.close(4001, "replaced"); } catch {} }
    const [client, server] = Object.values(new WebSocketPair());
    this.state.acceptWebSocket(server);
    const name = String(u.searchParams.get("name") || "Friend").slice(0, 24);
    server.serializeAttachment({ id, name, waiting: false, at: Date.now() });
    server.send(JSON.stringify({ t: "hello", you: id, title, st: await this.storage.get("st"), members: this.members(), now: Date.now() }));
    this.send({ t: "members", members: this.members(), joined: back ? undefined : name }, server);
    await this.storage.setAlarm(Date.now() + 24 * 3600e3);
    return new Response(null, { status: 101, webSocket: client });
  }
  async webSocketMessage(ws, raw) {
    if (raw === "ping") { try { ws.send("pong"); } catch {} return; }
    let m; try { m = JSON.parse(raw); } catch { return; }
    const me = { ...(ws.deserializeAttachment() || {}), at: Date.now() };
    ws.serializeAttachment(me);
    if (m.t === "state") {
      const old = (await this.storage.get("st")) || {};
      let st = { playing: !!m.playing, pos: Math.max(0, +m.pos || 0), at: Date.now(), s: +m.s || 1, e: +m.e || 1, src: String(m.src ?? old.src ?? "").slice(0, 30), held: false };
      // Play pressed while someone is still loading: start the moment they're ready.
      if (st.playing && this.members().some((x) => x.waiting) && m.why !== "next") st = { ...st, playing: false, held: true };
      // A jump while the party waits for someone keeps it waiting (only Pause stops it for real).
      if (old.held && m.why === "seek") st = { ...st, playing: false, held: true };
      await this.storage.put("st", st);
      this.send({ t: "state", st, by: me.name, byId: me.id, why: m.why || "" });  // to everyone, sender too: all follow the newest state
    } else if (m.t === "wait") {
      ws.serializeAttachment({ ...me, waiting: !!m.on });
      this.send({ t: "members", members: this.members() });
      await this.holdCheck(m.on ? +m.pos : NaN, me);
    } else if (m.t === "react") this.send({ t: "react", e: String(m.e || "❤️").slice(0, 8), by: me.name });
    else if (m.t === "chat") this.send({ t: "chat", m: String(m.m || "").slice(0, 300), by: me.name, id: me.id });
    else if (m.t === "check") await this.holdCheck(NaN);
    else if (m.t === "bye") { try { ws.close(1000, "bye"); } catch {} ; await this.webSocketClose(ws, true); }
  }
  /** Someone is loading: the party's clock stops (so nobody is pushed ahead later); everyone ready: it carries on together. */
  async holdCheck(pos, who = {}) {
    const st = await this.storage.get("st");
    if (!st) return;
    const now = Date.now(), waiting = this.members().some((x) => x.waiting);
    let next = null;
    if (waiting && st.playing) {
      let at = st.pos + (now - st.at) / 1000;
      if (pos >= 0 && pos < at && at - pos < 30) at = pos;   // stop where the slow one is, not ahead of them
      next = { ...st, pos: at, at: now, playing: false, held: true };
    } else if (!waiting && st.held) next = { ...st, at: now + 700, playing: true, held: false };   // a short head start for every screen
    if (!next) return;
    await this.storage.put("st", next);
    this.send({ t: "state", st: next, by: who.name || "", byId: who.id || "", why: next.held ? "wait" : "resume" });
  }
  async webSocketClose(ws, bye) {
    const me = ws.deserializeAttachment() || {};
    try { ws.close(); } catch {}
    const still = this.members().filter((x) => x.id !== me.id || !bye);
    // Only say they left when they chose to; a dropped connection comes back by itself.
    this.send({ t: "members", members: still.filter((x) => this.live().some((w) => w !== ws && (w.deserializeAttachment() || {}).id === x.id)), left: bye ? me.name : undefined });
    await this.holdCheck(NaN);
  }
  async webSocketError(ws) { await this.webSocketClose(ws); }
  async alarm() { if (!this.state.getWebSockets().length) await this.storage.deleteAll(); else await this.storage.setAlarm(Date.now() + 24 * 3600e3); }
}

/** goojara: search by title, pick the show or film by year, then the episode, then its Wootly video id. */
const GOO = "https://ww1.goojara.to", GUA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36";
async function goo(env, kind, id, se, ep, why) {
  const t = await fetch(`https://api.themoviedb.org/3/${kind === "tv" ? "tv" : "movie"}/${id}?api_key=${env.TMDB_KEY}`).then((r) => r.json());
  const name = t.name || t.title || "", year = (t.first_air_date || t.release_date || "").slice(0, 4);
  if (!name) throw new Error("no title");
  const jar = {};
  const keep = (r) => { for (const c of r.headers.getSetCookie?.() || []) { const [kv] = c.split(";"); const i = kv.indexOf("="); jar[kv.slice(0, i)] = kv.slice(i + 1); } return r; };
  const ck = () => Object.entries(jar).map(([k, v]) => `${k}=${v}`).join("; ");
  const get = (path, ref = GOO + "/") => fetch(GOO + path, { headers: { "User-Agent": GUA, Referer: ref, Cookie: ck() } }).then(keep).then((r) => r.text());
  const post = (body, ref = GOO + "/") => fetch(GOO + "/xmre.php", { method: "POST", headers: { "User-Agent": GUA, Referer: ref, Origin: GOO, Cookie: ck(), "Content-Type": "application/x-www-form-urlencoded", "X-Requested-With": "XMLHttpRequest" }, body }).then(keep).then((r) => r.text());
  const page = async (path, ref) => { const h = await get(path, ref); const m = h.match(/_3chk\('([^']+)','([^']+)'\)/); if (m) jar[m[1]] = m[2]; return h; };
  let home = await page("/"), z = home.match(/id="res"[^>]*data-ins="([^"]+)"/)?.[1];
  // A first visit can come without the search token; the second (with the site's cookies) has it.
  for (let i = 0; i < 2 && !z; i++) { home = await page("/watch-series"); z = home.match(/id="res"[^>]*data-ins="([^"]+)"/)?.[1]; }
  const x = home.match(/x=([0-9a-f]+)&q=/)?.[1];
  if (!z || !x) throw new Error("no search tokens");
  const hits = [...(await post(`z=${z}&x=${x}&q=${encodeURIComponent(name.slice(0, 50))}`)).matchAll(/href="\/(\w+)"><div class="(it|im)"><strong>([^<]*)<\/strong>\s*\((\d{4})\)/g)]
    .map((m) => ({ path: "/" + m[1], tv: m[2] === "it", name: m[3].replace(/&amp;/g, "&"), year: m[4] }))
    .filter((h) => h.tv === (kind === "tv"));
  const norm = (v) => v.toLowerCase().replace(/[^a-z0-9]/g, "");
  const hit = hits.find((h) => norm(h.name) === norm(name) && Math.abs(+h.year - +year) <= 1) || hits.find((h) => Math.abs(+h.year - +year) <= 1 && norm(h.name).includes(norm(name)));
  why.push(`search ${name} ${year}: ${hits.length} hits, ${hit ? hit.path : "none"}`);
  if (!hit) return null;
  let path = hit.path, ref = GOO + "/";
  if (kind === "tv") {
    const show = await page(path);
    const tid = show.match(/id="seon" data-id="(\d+)"/)?.[1];
    const list = await post(`s=${se}&t=${tid}`, GOO + path);
    const m = [...list.matchAll(/<span class="sea">\s*0*(\d+)<\/span><span>Season (\d+)<\/span><\/div><div class="snfo"><h1><a href="(\/\w+)"/g)].find((m) => +m[1] === ep && +m[2] === se);
    why.push(`episode S${se}E${ep}: ${m ? m[3] : "not listed"}`);
    if (!m) return null;
    ref = GOO + path; path = m[3];
  }
  const epPage = await page(path, ref);
  const hosts = [...epPage.matchAll(/href="(https:\/\/[^"]*go\.php\?url=[^"]+)">\s*([A-Za-z]+)/g)].map((m) => ({ go: m[1], name: m[2].toLowerCase() }));
  why.push(`hosts: ${hosts.map((h) => h.name).join(",")}`);
  for (const h of hosts.filter((h) => h.name === "wootly")) {
    const v = (await fetch(h.go, { headers: { "User-Agent": GUA, Referer: GOO + path, Cookie: ck() }, redirect: "manual" })).headers.get("location")?.match(/wootly\.ch\/\?v=(\w+)/)?.[1];
    if (v) return v;
  }
  return null;
}
/**
 * Copies kept on TikTok's servers lose pieces (they come back refused, or as a 1x1 picture): the player then skips
 * and jumps, or stalls. Load a handful of pieces spread over the film and only trust a copy with at most one missing.
 */
async function whole(file, h, master = null) {
  try {
    const lines = (txt) => txt.split("\n").map((l) => l.trim()).filter((l) => l && !l.startsWith("#"));
    let pl = master ?? await fetch(file, h).then((r) => r.text()), base = file;
    if (/#EXT-X-STREAM-INF/.test(pl)) { base = new URL(lines(pl)[0], file).href; pl = await fetch(base, h).then((r) => r.text()); }
    const segs = lines(pl);
    if (!segs.length) return false;
    const picks = [...new Set([0.05, 0.2, 0.35, 0.5, 0.65, 0.8, 0.95].map((f) => Math.floor(f * (segs.length - 1))))];
    const bad = (await Promise.all(picks.map(async (k) => {
      const r = await fetch(new URL(segs[k], base).href, { ...h, headers: { ...h.headers, Range: "bytes=0-4095" }, signal: AbortSignal.timeout(10000) }).catch(() => null);
      return !r || !r.ok || (await r.arrayBuffer()).byteLength < 1000;
    }))).filter(Boolean).length;
    return bad <= 1;
  } catch { return false; }
}

/**
 * sportsbite: its match list names each stream's player page, and that page carries the playlist (base64, no referrer
 * needed, plain 1080p pieces). Only streams marked online; English first, others labelled with their language.
 */
async function sbStreams(has, wrap) {  // wrap: browsers get it through this helper (sportsbite sends no CORS headers)
  const SB = "https://sportsbite.org", h = { "User-Agent": UA, Referer: SB + "/" };
  const d = await fetch(`${SB}/api/forestgump/matches`, { headers: h, signal: AbortSignal.timeout(8000) }).then((r) => r.json());
  const ev = (d.days || []).flatMap((x) => x.events || []).find((e) => has(e.title || "") || (e.teams?.home?.name && has(`${e.teams.home.name} vs ${e.teams.away?.name}`)));
  if (!ev) return [];
  const list = (ev.streams || []).filter((x) => x.status === "online" && /^https:\/\/sportsbite\.org\//.test(x.manifest_url || "")).slice(0, 6);
  const out = await Promise.all(list.map(async (x) => {
    const page = await fetch(x.manifest_url, { headers: h, signal: AbortSignal.timeout(8000) }).then((r) => r.text()).catch(() => "");
    const b = page.match(/var source = window\.atob\("([^"]+)"\)/)?.[1];
    if (!b) return null;
    const u = new URL(atob(b), SB).href;
    const ok = await fetch(u, { headers: h, signal: AbortSignal.timeout(8000) }).then(async (r) => r.ok && (await r.text()).startsWith("#EXTM3U")).catch(() => false);
    if (!ok) return null;
    const q = { FHD: "1080p", UHD: "4K", HD: "720p", SD: "480p" }[x.quality] || x.quality || "HD";
    const en = !x.language || /english/i.test(x.language);
    return { label: en ? q : `${q} · ${x.language}`, url: wrap ? await wrap(u) : u, en };
  }));
  return out.filter(Boolean).sort((a, b) => (b.en ? 1 : 0) - (a.en ? 1 : 0));
}

