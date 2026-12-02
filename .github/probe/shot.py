import asyncio, json
from playwright.async_api import async_playwright
async def main():
    async with async_playwright() as p:
        b = await p.chromium.launch(args=["--autoplay-policy=no-user-gesture-required"])
        ctx = await b.new_context(viewport={"width": 1280, "height": 720})
        reqs = []
        ctx.on("request", lambda r: reqs.append((r.method, r.url, r.resource_type)) if not r.url.split("?")[0].endswith((".js", ".css", ".png", ".jpg", ".svg", ".woff2", ".webp", ".ico", ".woff", ".gif")) else None)
        async def resp(r):
            if "m3u8" in r.url or "mpegurl" in (r.headers.get("content-type") or "") or "/api/" in r.url:
                try: body = (await r.text())[:300]
                except Exception: body = ""
                print("RESP", r.status, r.url[:250], "| acao:", r.headers.get("access-control-allow-origin"), "| body:", body.replace("\n", " ")[:300])
        ctx.on("response", lambda r: asyncio.ensure_future(resp(r)))
        pg = await ctx.new_page()
        await pg.goto("https://cinemaos.tech/player/1255833", wait_until="domcontentloaded", timeout=60000)
        for i in range(6):
            await pg.wait_for_timeout(4000)
            try: await pg.mouse.click(640, 360)
            except Exception: pass
        await pg.wait_for_timeout(8000)
        print("VIDEO", await pg.evaluate("JSON.stringify([...document.querySelectorAll('video')].map(v => [v.currentSrc, v.readyState, v.videoWidth]))"))
        for m, u, t in reqs:
            if "cinemaos" in u or t in ("xhr", "fetch", "media"): print("REQ", m, t, u[:250])
        await b.close()
asyncio.run(main())
