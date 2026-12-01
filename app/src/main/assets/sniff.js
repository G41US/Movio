// Runs in every frame of a source's page: reports video playlists and files the player loads,
// whatever their address looks like, so Movio can play them in its own player.
(function () {
  if (window.__ms) return; window.__ms = 1;
  var B = window.MovioPlayer;
  if (!B) return;
  function abs(u) { try { return new URL(u, location.href).href; } catch (e) { return null; } }
  function report(u, ct, text) {
    u = abs(u); if (!u || u.indexOf('blob:') === 0 || u.indexOf('data:') === 0) return;
    // Keep playlists the page already loaded: their links may work only once.
    if (text && text.slice(0, 7) === '#EXTM3U') (window.__mseen = window.__mseen || {})[u] = text;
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
        if (/mpegurl/i.test(ct) || /\.m3u8/i.test(u)) r.clone().text().then(function (t) { report(r.url || u, ct, t); }).catch(function () { report(r.url || u, ct); });
        else if (/^video\//i.test(ct)) report(r.url || u, ct);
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
        var t = (x.responseType === '' || x.responseType === 'text') ? (x.responseText || '') : '';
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

/* Movio's player asks the page to load a stream file for it: the page's own frame fetches it (its cookies,
 * its connection, its address), since some video servers refuse anything but the page itself. */
(function () {
  if (window.__mf) return; window.__mf = 1;
  var B = window.MovioPlayer, of = window.fetch;
  function pass(m) { try { for (var i = 0; i < window.frames.length; i++) window.frames[i].postMessage(m, '*'); } catch (e) {} }
  function send(id, code, bytes) {
    var s = '';
    for (var i = 0; i < bytes.length; i += 32768) s += String.fromCharCode.apply(null, bytes.subarray(i, i + 32768));
    B.got(id, code, btoa(s));
  }
  window.addEventListener('message', function (e) {
    var d = e.data;
    if (!d || d.t !== 'movio-fetch') return;
    pass(d);
    if (!B || location.origin !== d.origin) return;
    var seen = window.__mseen && window.__mseen[d.url];
    if (seen) { send(d.id, 200, new TextEncoder().encode(seen)); return; }
    // With the page's cookies, as its own player sends them (the server refuses requests without).
    of.call(window, d.url, { credentials: 'include' }).then(function (r) {
      return r.arrayBuffer().then(function (b) { send(d.id, r.status, new Uint8Array(b)); });
    }).catch(function (err) {
      // Say why: blocked for this page (CORS) or not reachable at all.
      of.call(window, d.url, { mode: 'no-cors' }).then(function () { B.got(d.id, 0, 'blocked for ' + location.origin + ': ' + err); })
        .catch(function () { B.got(d.id, 0, 'unreachable: ' + err); });
    });
  });
})();
