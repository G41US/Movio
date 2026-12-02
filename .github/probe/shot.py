import asyncio
from playwright.async_api import async_playwright
async def main():
    async with async_playwright() as p:
        b = await p.chromium.launch()
        for name, vp, mobile in [("desk", {"width": 1440, "height": 900}, False), ("phone", {"width": 390, "height": 844}, True)]:
            ctx = await b.new_context(viewport=vp, is_mobile=mobile, has_touch=mobile, device_scale_factor=2 if mobile else 1)
            pg = await ctx.new_page()
            pg.on("pageerror", lambda e: print("pageerror", e))
            await pg.goto("http://localhost:8000/web/index.html")
            await pg.evaluate("localStorage.setItem('p.done','1');localStorage.setItem('p.name','Marvelous')")
            await pg.goto("http://localhost:8000/web/index.html#/", wait_until="networkidle"); await pg.wait_for_timeout(5000)
            await pg.screenshot(path=f"shots/new-{name}.png")
            await pg.evaluate("document.getElementById('view').scrollTo(0, %d)" % (760 if not mobile else 700)); await pg.wait_for_timeout(1500)
            await pg.screenshot(path=f"shots/new-{name}-rows.png")
            await pg.goto("http://localhost:8000/web/index.html#/movies", wait_until="networkidle"); await pg.wait_for_timeout(3500)
            await pg.screenshot(path=f"shots/new-{name}-movies.png")
            await ctx.close()
        await b.close()
asyncio.run(main())
