// Runs in every frame of a source's page: reports video playlists and files the player loads,
// whatever their address looks like, so Movio can play them in its own player.
(function () {
  if (window.__ms) return; window.__ms = 1;
  var B = window.MovioPlayer;
  if (!B) return;
  function abs(u) { try { return new URL(u, location.href).href; } catch (e) { return null; } }
  function report(u, ct, text) {
    u = abs(u); if (!u || u.indexOf('blob:') === 0 || u.indexOf('data:') === 0) return;
    try {
      if ((ct && /mpegurl/i.test(ct)) || (text && text.slice(0, 7) === '#EXTM3U') || /\.m3u8(\?|$|#)/i.test(u)) B.stream(u, location.href);
      else if (ct && /^video\/(mp4|webm)/i.test(ct)) B.video(u, location.href);
    } catch (e) {}
  }
  var of = window.fetch;
  if (of) window.fetch = function (input, init) {
    var u = typeof input === 'string' ? input : (input && input.url);
    return of.apply(this, arguments).then(function (r) {
      try {
        var ct = r.headers.get('content-type') || '';
        if (/mpegurl|^video\//i.test(ct) || /\.m3u8/i.test(u)) report(r.url || u, ct);
        else if (/text\/plain|^$/i.test(ct)) r.clone().text().then(function (t) { if (t.slice(0, 7) === '#EXTM3U') report(r.url || u, ct, t); }).catch(function () {});
      } catch (e) {}
      return r;
    });
  };
  var open = XMLHttpRequest.prototype.open, send = XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.open = function (m, u) { this.__mu = u; return open.apply(this, arguments); };
  XMLHttpRequest.prototype.send = function () {
    var x = this;
    x.addEventListener('load', function () {
      try {
        var ct = x.getResponseHeader('content-type') || '';
        var t = (x.responseType === '' || x.responseType === 'text') ? (x.responseText || '').slice(0, 16) : '';
        report(x.responseURL || x.__mu, ct, t);
      } catch (e) {}
    });
    return send.apply(this, arguments);
  };
  // Tell Movio when the page's own video starts, so it can show the page if the stream wasn't caught.
  document.addEventListener('playing', function (e) {
    try { if (e.target && e.target.tagName === 'VIDEO' && e.target.duration > 150) B.playing(); } catch (x) {}
  }, true);
  var d = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'src');
  if (d && d.set) Object.defineProperty(HTMLMediaElement.prototype, 'src', {
    get: d.get, configurable: true,
    set: function (v) {
      if (v && !/^(blob|data):/.test(v)) { if (/\.m3u8/i.test(v)) report(v, 'application/x-mpegurl'); else try { B.video(abs(v), location.href); } catch (e) {} }
      return d.set.call(this, v);
    },
  });
})();

/* Movio's own player has the stream: silence this page's media in every frame (and frames inside it).
 * "movio-unmute" undoes it when the page itself is shown. */
(function () {
  var muted = false, timer = 0;
  function hush() { try { document.querySelectorAll('video,audio').forEach(function (m) { m.muted = true; try { m.pause(); } catch (e) {} }); } catch (e) {} }
  function pass(msg) { try { for (var i = 0; i < window.frames.length; i++) window.frames[i].postMessage(msg, '*'); } catch (e) {} }
  window.addEventListener('message', function (e) {
    if (e.data === 'movio-mute') { if (!muted) { muted = true; hush(); clearInterval(timer); timer = setInterval(function () { if (muted) hush(); }, 700); } pass('movio-mute'); }
    else if (e.data === 'movio-unmute') { muted = false; clearInterval(timer); try { document.querySelectorAll('video,audio').forEach(function (m) { m.muted = false; }); } catch (x) {} pass('movio-unmute'); }
  });
})();

/* Server 4, Server 6, VIP: the film plays here, on the page, under Movio's own controls. "movio-stage" blows the
 * film up to fill the screen (and the frames holding it, up to the top page) and reports its state to Movio twice a
 * second; "movio-cmd:…" plays, pauses, seeks or changes speed. */
(function () {
  if (window.__mpage) return; window.__mpage = 1;
  var B = window.MovioPlayer, staged = false, tick = 0;
  var FULL = ';position:fixed!important;inset:0!important;left:0!important;top:0!important;width:100vw!important;height:100vh!important;' +
    'max-width:none!important;max-height:none!important;margin:0!important;z-index:2147483647!important;transform:none!important;' +
    'visibility:visible!important;opacity:1!important;border:0!important;background:#000!important';
  function pass(m) { try { for (var i = 0; i < window.frames.length; i++) window.frames[i].postMessage(m, '*'); } catch (e) {} }
  function film() {
    var best = null;
    try { document.querySelectorAll('video').forEach(function (v) { if (!best || (v.duration || 0) > (best.duration || 0)) best = v; }); } catch (e) {}
    return best && best.duration > 150 ? best : null;
  }
  function black() {
    var st = document.getElementById('movio-stage');
    if (!st) { st = document.createElement('style'); st.id = 'movio-stage'; (document.head || document.documentElement).appendChild(st); }
    st.textContent = 'html,body{background:#000!important;overflow:hidden!important}';
  }
  function stage(v) {
    black();
    if (v.controls) v.controls = false;
    if (v.style.cssText.indexOf('2147483647') < 0) v.style.cssText += FULL + ';object-fit:contain!important';
    if (v.muted) v.muted = false;
    if (v.volume < 1) v.volume = 1;
    try { if (window.parent !== window) window.parent.postMessage('movio-frame-up', '*'); } catch (e) {}
  }
  function report() {
    var v = film(); if (!v) return;
    stage(v);
    try { B.pageState(v.currentTime, v.duration, v.paused, !v.paused && v.readyState < 3); } catch (e) {}
  }
  window.addEventListener('message', function (e) {
    var d = e.data; if (typeof d !== 'string') return;
    if (d === 'movio-frame-up') {
      // A frame inside this page holds the film: it covers this page too.
      try { document.querySelectorAll('iframe').forEach(function (f) { if (f.contentWindow === e.source && f.style.cssText.indexOf('2147483647') < 0) f.style.cssText += FULL; }); } catch (x) {}
      black();
      try { if (window.parent !== window) window.parent.postMessage('movio-frame-up', '*'); } catch (x) {}
    } else if (d === 'movio-stage') {
      staged = true;
      if (B && !tick) tick = setInterval(report, 500);
      report(); pass(d);
    } else if (d.indexOf('movio-cmd:') === 0) {
      var v = film(), c = d.slice(10);
      if (v) {
        if (c === 'play') { var r = v.play(); if (r && r.catch) r.catch(function () {}); }
        else if (c === 'pause') v.pause();
        else if (c.indexOf('seek:') === 0) v.currentTime = parseFloat(c.slice(5));
        else if (c.indexOf('rate:') === 0) v.playbackRate = parseFloat(c.slice(5));
        report();
      }
      pass(d);
    }
  });
})();
