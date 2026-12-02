import asyncio
from playwright.async_api import async_playwright
async def main():
    async with async_playwright() as p:
        b = await p.chromium.launch()
        for name, vp, mobile in [("desk", {"width": 1440, "height": 900}, False), ("phone", {"width": 390, "height": 844}, True)]:
            ctx = await b.new_context(viewport=vp, is_mobile=mobile, has_touch=mobile, device_scale_factor=2 if mobile else 1)
            pg = await ctx.new_page()
            await pg.goto("http://localhost:8000/mock.html", wait_until="networkidle")
            await pg.wait_for_selector("body[data-ready]", timeout=30000); await pg.wait_for_timeout(2500)
            await pg.screenshot(path=f"shots/mock-{name}.png")
            await pg.mouse.wheel(0, 700 if not mobile else 760); await pg.wait_for_timeout(1200)
            await pg.screenshot(path=f"shots/mock-{name}-rows.png")
            # Movio web as it is today
            pg2 = await ctx.new_page()
            await pg2.goto("https://g41us.github.io/Movio/")
            await pg2.evaluate("localStorage.setItem('p.done','1');localStorage.setItem('p.name','M')")
            await pg2.goto("https://g41us.github.io/Movio/#/", wait_until="networkidle"); await pg2.wait_for_timeout(4000)
            await pg2.screenshot(path=f"shots/now-{name}.png")
            await ctx.close()
        await b.close()
asyncio.run(main())
