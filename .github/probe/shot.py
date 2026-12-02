import asyncio
from playwright.async_api import async_playwright
async def main():
    async with async_playwright() as p:
        b = await p.chromium.launch()
        ctx = await b.new_context(viewport={"width": 1440, "height": 810}, device_scale_factor=1.3333)
        pg = await ctx.new_page()
        await pg.goto("http://localhost:8000/tv.html", wait_until="networkidle")
        await pg.wait_for_selector("body[data-ready]", timeout=30000); await pg.wait_for_timeout(2500)
        await pg.evaluate("document.body.style.zoom = 1"); await pg.wait_for_timeout(500)
        await pg.screenshot(path="shots/tv-home.png")
        await pg.mouse.wheel(0, 640); await pg.wait_for_timeout(1200)
        await pg.screenshot(path="shots/tv-rows.png")
        await b.close()
asyncio.run(main())
