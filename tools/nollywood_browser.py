from playwright.sync_api import sync_playwright
import http.server, functools, threading
server=http.server.ThreadingHTTPServer(('127.0.0.1',8272),functools.partial(http.server.SimpleHTTPRequestHandler,directory='web'))
threading.Thread(target=server.serve_forever, daemon=True).start()
with sync_playwright() as p:
 b=p.chromium.launch(channel='chrome')
 for width in [390,1366]:
  page=b.new_page(viewport={'width':width,'height':810},service_workers='block')
  page.set_default_timeout(9000)
  page.on('pageerror',lambda e:print('error',str(e)[:100]))
  def handle(route):
   url=route.request.url
   if url.endswith('/iframe_api'):
    return route.fulfill(content_type='application/javascript',body="""window.YT={Player:class {
      constructor(node,opts){
       node.textContent='Player ready at '+opts.playerVars.start;
       setTimeout(()=>{opts.events.onReady();opts.events.onStateChange({data:1})},20);
      }
      getPlayerState(){return 1}
      getCurrentTime(){return 127}
      getDuration(){return 5000}
      destroy(){}
    }}; window.onYouTubeIframeAPIReady();""")
   if url.endswith('config.js'):return route.fulfill(body='window.MOVIO={helper:"https://mock.invalid"};',content_type='application/javascript')
   if url.startswith('http://127.0.0.1:8272/'):return route.continue_()
   if 'i.ytimg.com' in url: return route.fulfill(body='<svg xmlns="http://www.w3.org/2000/svg" width="480" height="360"><rect width="480" height="360" fill="#345"/></svg>',content_type='image/svg+xml')
   return route.fulfill(body='{"results":[]}',content_type='application/json')
  page.route('**/*',handle)
  page.add_init_script("localStorage.setItem('p.done','1')")
  page.goto('http://127.0.0.1:8272/#/search', wait_until='domcontentloaded')
  assert page.locator('.ngTile').count()==0
  page.locator('[data-cat=nollywood]').click()
  page.wait_for_selector('.ngTile')
  print(width,page.locator('.ngTile').count(),page.evaluate('document.documentElement.scrollWidth'))
  page.locator('.ngTile').first.click()
  page.get_by_text('Add to favourites',exact=True).click()
  page.locator('.ngDialog').get_by_text('Play',exact=True).click()
  page.get_by_text('Player ready at 0').wait_for()
  page.wait_for_timeout(100)
  page.locator('.ngDialog').get_by_text('Close',exact=True).click()
  page.locator('#ng').get_by_text('Favourites',exact=True).click()
  assert page.locator('.ngTile').count()==1
  page.locator('#ng').get_by_text('Continue watching',exact=True).click()
  page.locator('.ngTile').first.click()
  page.locator('.ngDialog').get_by_text('Resume',exact=True).click()
  page.get_by_text('Player ready at 127').wait_for()
  page.locator('.ngDialog').get_by_text('Close',exact=True).click()
  page.locator('#ng').get_by_text('Latest',exact=True).click()
  page.locator('#q').fill('Okosisi')
  page.wait_for_timeout(700)
  assert page.locator('.ngTile').count()==1
  page.locator('[data-cat=""]').click()
  assert page.locator('.ngTile').count()==0
  page.evaluate("localStorage.setItem('kids','true')")
  page.locator('[data-cat=nollywood]').click()
  page.wait_for_timeout(400)
  assert page.locator('.ngTile').count()==0
  page.close()
 b.close()