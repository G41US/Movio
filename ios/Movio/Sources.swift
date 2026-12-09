import Foundation

/// A player site that streams any title by TMDB id (same list as the Android app).
/// [web] sources only play inside their own page.
struct StreamSource: Hashable {
    let name: String
    let base: String
    var web = false
    var hidden = false

    func url(_ kind: Kind, _ id: Int, _ s: Int, _ e: Int) -> URL {
        if name == "Swift" { return URL(string: kind == .movie ? "\(base)/\(id)" : "\(base)/\(id)/\(s)/\(e)")! }
        if kind == .movie { return URL(string: "\(base)/movie/\(id)" + query(movie: true))! }
        if name == "Club" { return URL(string: "\(base)/tv/\(id)-\(s)-\(e)")! }
        return URL(string: "\(base)/tv/\(id)/\(s)/\(e)" + query(movie: false))!
    }

    private func query(movie: Bool) -> String {
        switch name {
        case "Vix": return "?autoplay=true"
        case "Prime": return "?autoPlay=true"
        case "Braflix": return movie ? "" : "?autonext=1&ds_lang=en"
        default: return ""
        }
    }
}

enum Sources {
    /// Sources Movio's helper can hand over as a clean stream (no web page, no ads), like the web app.
    static let helped: Set<String> = ["Club", "Mist", "Main", "Amber", "Nova"]

    /// The helper's stream for a source, with any subtitles it brings; nil if it doesn't have the title.
    static func viaHelper(_ name: String, _ kind: Kind, _ id: Int, _ s: Int, _ e: Int) async -> (URL, [SubTrack])? {
        let path = kind == .tv ? "tv/\(id)/\(s)/\(e)" : "movie/\(id)"
        guard let u = URL(string: "\(Store.helper)/\(name.lowercased())/\(path)") else { return nil }
        var req = URLRequest(url: u, timeoutInterval: 15)
        req.cachePolicy = .reloadIgnoringLocalCacheData
        guard let (data, _) = try? await URLSession.shared.data(for: req),
              let o = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              o["ok"] as? Bool == true, let s = o["url"] as? String, let url = URL(string: s) else { return nil }
        let subs: [SubTrack] = ((o["tracks"] as? [[String: Any]]) ?? []).compactMap { t in
            guard let f = t["file"] as? String, let fu = URL(string: f), f.hasPrefix("http") else { return nil }
            let label = (t["label"] as? String) ?? "Subtitles"
            return SubTrack(label: "\(label) · \(name)", lang: label.range(of: "eng", options: .caseInsensitive) != nil ? "en" : "und", url: fu)
        }
        return (url, subs)
    }

    static let all: [StreamSource] = [
        // The two you see: Club (proper HD copies of new films) and Main (nearly everything, in HD).
        StreamSource(name: "Club", base: "https://moviesapi.to"),
        StreamSource(name: "Main", base: "https://player.vidzee.wtf/embed"),
        // Backups, used by themselves only when both of those can't play a title.
        StreamSource(name: "Mist", base: "https://play.xpass.top/e", hidden: true),
        StreamSource(name: "Nero", base: "https://vidfast.pro", hidden: true),
        StreamSource(name: "Azute", base: "https://vidrock.to", hidden: true),
        StreamSource(name: "Flixify", base: "https://vidflix.club", hidden: true),
        // FlixMovie's VIP server: tried first for films still in cinemas (it plays in Movio's player).
        // Amber: the finder flaxmovies.xyz uses, handed over by Movio's helper as a plain stream.
        StreamSource(name: "Amber", base: "https://movio-helper.g41us-jarvis.workers.dev/amber", hidden: true),
        // Nova: nxsha's finder (MovieBox's plain HD files and more), handed over by Movio's helper.
        StreamSource(name: "Nova", base: "https://movio-helper.g41us-jarvis.workers.dev/nova", hidden: false),
        // New films in HD (the servers 4 and 6 of solarmoviesz.org), caught from their page into Movio's player.
        StreamSource(name: "Prime", base: "https://ythd.org/embed", hidden: true),
        StreamSource(name: "Swift", base: "https://cinemaos.tech/player", hidden: true),
        StreamSource(name: "VIP", base: "https://embed.vidsrc.si/embed", hidden: true),
    ]

    /// Which of the two goes first. Films from this year or last: Club (Main often has a cinema camera copy of
    /// those, Club waits for a proper HD one). Everything older: Main, which has nearly all of it in HD.
    static func first(_ kind: Kind, _ year: String?) -> String {
        guard let y = year.flatMap({ Int($0.prefix(4)) }) else { return "Main" }
        return y >= Calendar.current.component(.year, from: Date()) - 1 ? "Club" : "Main"
    }
    static func second(_ kind: Kind, _ year: String?) -> String { first(kind, year) == "Club" ? "Main" : "Club" }
    /// What plays first: new films (this year or last) start on VIP, then Club and Main; everything else as `first`.
    static func lead(_ kind: Kind, _ year: String?) -> String { names(kind, year)[0] }
    /// New films: Amber, then Prime, Swift, VIP, Club and Main. New series: Club, then Main. Everything else: Main, then Club.
    static func names(_ kind: Kind, _ year: String?) -> [String] { kind == .movie && first(kind, year) == "Club" ? ["Amber", "Prime", "Swift", "VIP", "Club", "Main", "Nova"] : [first(kind, year), second(kind, year), "Nova"] }
    /// Pages that only open for viewers coming from a particular site.
    static func referer(_ name: String) -> String {
        switch name { case "VIP": return "https://flixmovie.cc/"; case "Prime", "Swift": return "https://solarmoviesz.org/"; default: return "https://braflix.at/" }
    }

    /// Tried in order when a source can't play a title.
    static let fallback: [Int] = Array(all.indices.filter { !all[$0].web }.prefix(9))

    static func index(_ name: String?) -> Int { all.firstIndex { $0.name == name } ?? 0 }

    /// Average start time per source (failures count as slow), so the quickest are tried first.
    static func score(_ i: Int, _ seconds: Double) {
        let k = "speed:\(all[i].name)"
        let old = UserDefaults.standard.object(forKey: k) as? Double
        UserDefaults.standard.set(old.map { ($0 * 2 + seconds) / 3 } ?? seconds, forKey: k)
    }

    /// Club and Main (in the order that suits this title), then the backups.
    static func order(_ kind: Kind, _ year: String? = nil) -> [Int] {
        var fixed: [Int] = []
        for n in names(kind, year) + ["Mist", "Azute", "Nero", "Flixify"] { let i = index(n); if !fixed.contains(i) { fixed.append(i) } }
        return fixed + fastest.filter { !fixed.contains($0) }
    }

    static var fastest: [Int] {
        fallback.sorted { (UserDefaults.standard.object(forKey: "speed:\(all[$0].name)") as? Double ?? 12) < (UserDefaults.standard.object(forKey: "speed:\(all[$1].name)") as? Double ?? 12) }
    }
}

/// Injected into every frame of a source page: reports the video playlists/files the page loads,
/// so Movio can play them in its own player. Mutes the page's own video while we look.
let sniffJS = """
(function () {
  if (window.__ms) return; window.__ms = 1;
  var H = window.webkit && window.webkit.messageHandlers && window.webkit.messageHandlers.movio;
  if (!H) return;
  function post(t, u) { try { H.postMessage({ t: t, u: u, p: location.href }); } catch (e) {} }
  function abs(u) { try { return new URL(u, location.href).href; } catch (e) { return null; } }
  function report(u, ct, text) {
    u = abs(u); if (!u || u.indexOf('blob:') === 0 || u.indexOf('data:') === 0) return;
    if ((ct && /mpegurl/i.test(ct)) || (text && text.slice(0, 7) === '#EXTM3U') || /\\.m3u8(\\?|$|#)/i.test(u)) post('stream', u);
    else if (ct && /^video\\/(mp4|webm)/i.test(ct)) post('video', u);
    else if (/\\.(vtt|srt)(\\?|$)/i.test(u)) post('sub', u);
  }
  var of = window.fetch;
  if (of) window.fetch = function (input, init) {
    var u = typeof input === 'string' ? input : (input && input.url);
    return of.apply(this, arguments).then(function (r) {
      try {
        var ct = r.headers.get('content-type') || '';
        if (/mpegurl|^video\\//i.test(ct) || /\\.(m3u8|vtt|srt)/i.test(u)) report(r.url || u, ct);
        else if (/text\\/plain|^$/i.test(ct)) r.clone().text().then(function (t) { if (t.slice(0, 7) === '#EXTM3U') report(r.url || u, ct, t); }).catch(function () {});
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
  var d = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'src');
  if (d && d.set) Object.defineProperty(HTMLMediaElement.prototype, 'src', {
    get: d.get, configurable: true,
    set: function (v) {
      if (v && !/^(blob|data):/.test(v)) { if (/\\.m3u8/i.test(v)) post('stream', abs(v)); else post('video', abs(v)); }
      return d.set.call(this, v);
    },
  });
  // Movio is showing this page: let its videos play with sound, in every frame.
  window.addEventListener('message', function (e) {
    if (e.data !== 'movio-show') return;
    window.__show = 1;
    try { document.querySelectorAll('video').forEach(function (v) { v.muted = false; }); } catch (x) {}
    try { document.querySelectorAll('iframe').forEach(function (f) { f.contentWindow.postMessage('movio-show', '*'); }); } catch (x) {}
  });
  document.addEventListener('playing', function (e) { try { if (e.target.tagName === 'VIDEO' && !window.__show) e.target.muted = true; } catch (x) {} }, true);
  // Many players wait for a tap on play: tap the middle of each frame a few times.
  [2500, 5000, 8000].forEach(function (ms) {
    setTimeout(function () {
      if (window.__show) return;
      try {
        var v = document.querySelector('video'); if (v) { v.muted = true; v.play && v.play().catch(function () {}); }
        var el = document.elementFromPoint(innerWidth / 2, innerHeight / 2);
        if (el) el.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, view: window }));
      } catch (e) {}
    }, ms);
  });
})();
"""
