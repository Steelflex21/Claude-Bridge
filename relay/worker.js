// Dashboard relay for Claude Bridge. Paste into a free Cloudflare Worker.
// Needs: a KV namespace bound as RELAY, and two secrets, WRITE_KEY and READ_KEY (copy both from the app).
//   POST /push        Authorization: Bearer WRITE_KEY   <- Claude Bridge
//   GET  /?key=READ_KEY                                 <- the Dashboard B widget
const EMPTY = {
  agenda: "Waiting for your phone", tasks: "", messages: "", now_playing: "",
  title: "", artist: "", playing: false, agenda_list: [], tasks_list: [], messages_list: [], updated: 0,
};

const json = (body, status = 200) =>
  new Response(typeof body === "string" ? body : JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store", "Access-Control-Allow-Origin": "*" },
  });

async function same(a, b) {
  if (!a || !b) return false;
  const h = async (s) => new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s)));
  const [x, y] = await Promise.all([h(a), h(b)]);
  return x.reduce((d, v, i) => d | (v ^ y[i]), 0) === 0;
}

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    if (!env.RELAY || !env.WRITE_KEY || !env.READ_KEY) return json({ error: "Set up RELAY, WRITE_KEY and READ_KEY first" }, 500);

    if (req.method === "POST" && url.pathname === "/push") {
      const given = (req.headers.get("Authorization") || "").replace(/^Bearer /, "");
      if (!(await same(given, env.WRITE_KEY))) return json({ error: "wrong write key" }, 401);
      const text = await req.text();
      if (text.length > 50000) return json({ error: "too large" }, 413);
      let data;
      try { data = JSON.parse(text); } catch { return json({ error: "not JSON" }, 400); }
      await env.RELAY.put("state", JSON.stringify({ ...EMPTY, ...data }));
      return json({ ok: true });
    }

    if (req.method === "GET") {
      if (!(await same(url.searchParams.get("key"), env.READ_KEY))) return json({ error: "wrong read key" }, 401);
      return json((await env.RELAY.get("state")) || EMPTY);
    }
    return json({ error: "not found" }, 404);
  },
};
