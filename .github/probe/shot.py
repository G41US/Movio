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
            for sel in ["button:has-text('Got it')", "text=Got it!", "[aria-label='Close']", "button[aria-label*='lose']"]:
                try: await pg.locator(sel).first.click(timeout=2500, force=True); print(name, "closed via", sel); break
                except Exception as e: print(name, "no", sel)
            await pg.keyboard.press("Escape"); await pg.wait_for_timeout(1500)
            n = await pg.evaluate('''() => { let n = 0; for (const el of document.querySelectorAll('[role=dialog], [data-state=open], [class*=modal], [class*=Modal], [class*=overlay], [class*=Overlay]')) {
                const cs = getComputedStyle(el); if (cs.position === 'fixed') { el.remove(); n++; } }
                for (const el of document.querySelectorAll('*')) { const cs = getComputedStyle(el); if (cs.filter.includes('blur') || cs.backdropFilter.includes('blur') && cs.position === 'fixed' && el.offsetWidth > 300) el.style.filter = 'none'; }
                document.body.style.overflow = 'auto'; document.documentElement.style.overflow = 'auto'; return n; }''')
            print(name, "removed", n); await pg.wait_for_timeout(800)
            await pg.screenshot(path=f"shots/{name}-top.png")
            await pg.screenshot(path=f"shots/{name}-full.png", full_page=True)
            # a title page, if there is a card link
            links = await pg.eval_on_selector_all("a[href]", "els => els.map(e => e.href).filter(h => /movie|title|watch|tv|detail/i.test(h)).slice(0, 3)")
            print(name, links)
            if links:
                await pg.mouse.wheel(0, 900); await pg.wait_for_timeout(1500); await pg.screenshot(path=f"shots/{name}-rows.png")
                cards = await pg.eval_on_selector_all("a[href*='/movie/'], a[href*='/tv/'], a[href*='/watch']", "els => els.map(e => e.href).slice(0, 2)")
                print(name, "cards", cards)
                await pg.goto(cards[0] if cards else links[0], wait_until="networkidle", timeout=60000); await pg.wait_for_timeout(3000)
                await pg.screenshot(path=f"shots/{name}-title.png")
            await ctx.close()
        await b.close()
asyncio.run(main())
