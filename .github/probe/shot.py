import asyncio, json
from playwright.async_api import async_playwright
async def main():
    async with async_playwright() as p:
        b = await p.chromium.launch(args=["--autoplay-policy=no-user-gesture-required"])
        ctx = await b.new_context(viewport={"width": 1280, "height": 800})
        pg = await ctx.new_page()
        seen = []
        def req(r):
            u = r.url
            if "cineshine.org/_next" not in u and "image.tmdb" not in u and not u.split("?")[0].endswith((".js", ".css", ".png", ".jpg", ".svg", ".woff2", ".webp", ".ico")):
                seen.append(u)
        async def resp(r):
            u = r.url
            if "m3u8" in u or "mpegurl" in (r.headers.get("content-type") or ""):
                print("STREAM", r.status, u[:300], "| acao:", r.headers.get("access-control-allow-origin"), "| ref:", (await r.request.all_headers()).get("referer"))
        ctx.on("request", req); ctx.on("response", lambda r: asyncio.ensure_future(resp(r)))
        await pg.goto("https://cineshine.org/", wait_until="networkidle", timeout=60000); await pg.wait_for_timeout(4000)
        hrefs = await pg.eval_on_selector_all("a[href]", "els => [...new Set(els.map(e => e.href))]")
        print("HOME", json.dumps(hrefs[:40]))
        film = next((h for h in hrefs if "1255833" in h), None) or next((h for h in hrefs if "/movie" in h and h.rstrip("/").split("/")[-1][:1].isdigit()), None)
        print("FILM", film)
        for u in [film]:
            try:
                r = await pg.goto(u, wait_until="domcontentloaded", timeout=45000); await pg.wait_for_timeout(6000)
                print("PAGE", u, r.status if r else None, "->", pg.url)
                h2 = await pg.eval_on_selector_all("a[href]", "els => [...new Set(els.map(e => e.href))]")
                w = next((h for h in h2 if "watch" in h or "play" in h), None); print("WATCHLINK", w, json.dumps(h2[:30]))
                if w: await pg.goto(w, wait_until="domcontentloaded", timeout=45000); await pg.wait_for_timeout(8000); print("NOW", pg.url)
                else:
                    for t in ["Watch", "Play", "Watch now", "Watch Now"]:
                        l = pg.get_by_text(t, exact=True)
                        if await l.count(): await l.first.click(timeout=4000); await pg.wait_for_timeout(8000); print("CLICKED", t, pg.url); break
            except Exception as e: print("PAGE", u, "ERR", e)
        await pg.screenshot(path="shots/cs-watch.png")
        print("TEXT", (await pg.evaluate("document.body.innerText"))[:400].replace("\n", " | "))
        print("LINKS", json.dumps(await pg.eval_on_selector_all("a[href]", "els => [...new Set(els.map(e => e.href))].filter(h => /1255833|watch|movie/.test(h)).slice(0, 20)")))
        print("BUTTONS", json.dumps(await pg.eval_on_selector_all("button", "els => els.map(e => e.innerText.trim()).filter(Boolean).slice(0, 40)")))
        await pg.get_by_text("Switch", exact=True).first.click(timeout=4000); await pg.wait_for_timeout(1500)
        print("AFTER SWITCH", json.dumps(await pg.eval_on_selector_all("button", "els => els.map(e => e.innerText.trim()).filter(Boolean).slice(0, 40)")))
        print("DEFAULT frames:", json.dumps([f.url[:200] for f in pg.frames][:8]), "requests:", json.dumps([x[:200] for x in seen][-20:]))
        for name in ["Jade", "Amber"]:
            seen.clear()
            try:
                btns = pg.get_by_text(name, exact=True)
                if await btns.count() == 0:
                    for opener in ["Crimson", "Cobalt", "Jade", "Amber", "Switch"]:
                        o = pg.get_by_text(opener, exact=True)
                        if await o.count(): await o.first.click(timeout=3000); await pg.wait_for_timeout(1000); break
                await pg.get_by_text(name, exact=True).first.click(timeout=5000)
                await pg.wait_for_timeout(15000)
                print("SERVER", name, "iframes:", json.dumps([f.url[:200] for f in pg.frames][:8]))
                print("SERVER", name, "requests:", json.dumps([s[:260] for s in seen][:40]))
                print("SERVER", name, "video:", await pg.evaluate("JSON.stringify([...document.querySelectorAll('video')].map(v => [v.currentSrc || v.src, v.readyState, v.videoWidth, v.videoHeight, v.duration]))"))
                await pg.screenshot(path=f"shots/cs-{name}.png")
            except Exception as e: print("SERVER", name, "ERR", str(e)[:200])
        await b.close()
asyncio.run(main())
