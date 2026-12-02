import asyncio
from playwright.async_api import async_playwright
async def main():
    async with async_playwright() as p:
        b = await p.chromium.launch()
        for name, vp, mobile in [("desk", {"width": 1440, "height": 900}, False), ("phone", {"width": 390, "height": 844}, True)]:
            ctx = await b.new_context(viewport=vp, is_mobile=mobile, has_touch=mobile, device_scale_factor=2 if mobile else 1,
                user_agent="Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1" if mobile else None)
            pg = await ctx.new_page()
            await pg.goto("https://cinejoy.pk/", wait_until="networkidle", timeout=60000)
            await pg.wait_for_timeout(4000)
            await pg.screenshot(path=f"shots/{name}-top.png")
            await pg.screenshot(path=f"shots/{name}-full.png", full_page=True)
            # a title page, if there is a card link
            links = await pg.eval_on_selector_all("a[href]", "els => els.map(e => e.href).filter(h => /movie|title|watch|tv|detail/i.test(h)).slice(0, 3)")
            print(name, links)
            if links:
                await pg.goto(links[0], wait_until="networkidle", timeout=60000); await pg.wait_for_timeout(3000)
                await pg.screenshot(path=f"shots/{name}-title.png")
            await ctx.close()
        await b.close()
asyncio.run(main())
