"""Build the public Movio catalogue. API keys stay in the Actions runner."""
import json
import os
import re
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

SEED = Path('app/src/main/assets/nollywood-seed.json')
YOUTUBE = 'https://www.googleapis.com/youtube/v3/'
TMDB = 'https://api.themoviedb.org/3/'
SKIP = re.compile(r'\b(trailers?|teasers?|recaps?|previews?|bts|behind the scenes|clips?|skits?|shorts?|interviews?|reactions?|reviews?|gists?|episode|ep|season|series|premieres? soon|coming soon|music video|soundtrack|webisodes?|highlights?|promo|compilation|sneak peek|official song)\s*\d*\b', re.I)
MOVIE = re.compile(r'\b(movies?|films?|nollywood|kannywood|full drama|yoruba drama|hausa fim)\b', re.I)


def get(url, params):
    req = urllib.request.Request(url + '?' + urllib.parse.urlencode(params))
    for attempt in range(3):
        try:
            with urllib.request.urlopen(req, timeout=20) as response:
                return json.load(response)
        except urllib.error.HTTPError as e:
            if e.code == 404:
                return {}
            if e.code not in (429, 500, 502, 503, 504) or attempt == 2:
                raise RuntimeError(f'Provider returned HTTP {e.code} for {url}') from None
        except (OSError, ValueError):
            if attempt == 2:
                raise RuntimeError(f'Provider unavailable: {url}') from None
        time.sleep(2 ** attempt)


def yt(resource, **params):
    return get(YOUTUBE + resource, dict(params, key=os.environ['YOUTUBE_API_KEY'])).get('items', [])


def batch(resource, ids, parts):
    ids = sorted(set(ids))
    result = {}
    for i in range(0, len(ids), 50):
        for v in yt(resource, id=','.join(ids[i:i+50]), part=parts):
            result[v['id']] = v
    return result


def norm(value):
    return re.sub(r'[\W_]+', '', value.casefold())


def clean(title):
    title = re.sub(r'^\s*\((?:new|full movie)\)\s*', '', title, flags=re.I)
    title = re.split(r'\s*(?:[|~#–—]|\s+-|-\s+|//|\b(?:latest|starring|full movie|new movie|yoruba movie|full hausa|nigerian movie)\b|\((?:the movie|full|new|20\d\d))', title, maxsplit=1, flags=re.I)[0]
    title = title.strip(' .:-_(')
    return title.title() if title.isupper() else title


def eligible(v, known=False):
    s, d, status = v['snippet'], v['contentDetails'], v['status']
    if not status.get('embeddable') or status.get('privacyStatus') != 'public' or status.get('uploadStatus') != 'processed':
        return False
    if s.get('liveBroadcastContent') != 'none' or d.get('contentRating', {}).get('ytRating') == 'ytAgeRestricted':
        return False
    limits = d.get('regionRestriction', {})
    if 'NG' in limits.get('blocked', []) or 'NG' not in limits.get('allowed', ['NG']):
        return False
    duration = re.fullmatch(r'PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?', d.get('duration', ''))
    if not duration or SKIP.search(s['title']):
        return False
    h, m, sec = (int(x or 0) for x in duration.groups())
    return (1200 if part_number(s['title']) else 2400) <= h*3600+m*60+sec <= 18000 and (known or MOVIE.search(s['title']) is not None)


PART = re.compile(r'\b(?:part|pt)\.?\s*(\d{1,2})\b(?!\s*(?:&|\+|and)\s*\d)', re.I)


def part_number(title):
    m = PART.search(title)
    return int(m[1]) if m else 0


def describe(snippet, title):
    raw = snippet['title']
    desc = snippet.get('description', '')
    lines = [s.strip() for s in desc.splitlines() if len(s.strip()) > 45 and
             not re.search(r'https?:|#|subscribe|copyright|follow us|watch now|download|@|all rights|please like', s, re.I)]
    synopsis = ' '.join(lines)[:420].rsplit(' ', 1)[0] if lines else ''
    people = []
    for chunk in re.split(r'[,|~–—]|\s+-\s*|\bstarring\b|\bfeaturing\b', raw, flags=re.I)[1:]:
        name = re.split(r'\b(?:latest|new|full|nigerian|nollywood|20\d\d)\b', chunk, flags=re.I)[0].strip()
        if (2 <= len(name.split()) <= 3 and re.fullmatch(r"[\w' .-]+",name) and not re.search(
                r'\d|movie|drama|film|yoruba|hausa|igbo|comedy|romance|cinema|production|part |love story',name,re.I)):
            people.append(name.title())
    tags = [label for label, pattern in [('Romance', r'love|romance|romantic|marriage|wedding'),
            ('Comedy', r'comedy|funny|hilarious'), ('Epic',r'epic|traditional|kingdom|palace|prince|royal'),
            ('Drama', r'drama'),('Thriller',r'thriller|mystery|suspense')]
            if re.search(pattern, raw + ' ' + synopsis, re.I)]
    return dict(cast=', '.join(dict.fromkeys(people[:6])), overview=synopsis, tags=tags)


def metadata(row):
    key = os.getenv('TMDB_API_KEY')
    if not key:
        return {}
    time.sleep(.12)
    results = get(TMDB + 'search/movie', dict(query=row['title'], api_key=key, include_adult='false')).get('results', [])
    matches = []
    for result in results:
        if norm(row['title']) not in (norm(result.get('title','')), norm(result.get('original_title',''))):
            continue
        year = result.get('release_date','')[:4]
        if not year.isdigit() or not -1 <= int(row['date'][:4])-int(year) <= 15:
            continue
        matches.append(result)
    if not matches or len(matches) > 4 or (len(matches)>1 and not row.get('cast')):
        return {}
    candidates = []
    for match in matches:
        m = get(TMDB + 'movie/' + str(match['id']), dict(api_key=key, append_to_response='credits'))
        if 'NG' not in m.get('origin_country', []) and not any(c.get('iso_3166_1') == 'NG' for c in m.get('production_countries', [])):
            continue
        names = {norm(x['name']) for x in m.get('credits',{}).get('cast',[])}
        overlap = names.intersection(norm(x) for x in row.get('cast','').split(', ') if x)
        gap = int(row['date'][:4])-int(match['release_date'][:4])
        if overlap or (len(matches)==1 and 0 <= gap <= 1 and not (names and row.get('cast'))):
            candidates.append((len(overlap),m))
    candidates.sort(key=lambda x:x[0], reverse=True)
    if not candidates or (len(candidates)>1 and candidates[0][0]==candidates[1][0]):
        return {}
    m = candidates[0][1]
    return dict(tmdbId=m['id'], poster=m.get('poster_path') or '', overview=m.get('overview') or '',
                release=m.get('release_date') or '', rating=round(m['vote_average'],1) if m.get('vote_count') else '',
                cast=', '.join(c['name'] for c in m.get('credits', {}).get('cast', [])[:6]))


def build(seeds, previous):
    known = {x['id']: x for x in seeds}
    parts = 'snippet,contentDetails,status,statistics'
    videos = batch('videos', known, parts)
    groups = {v['snippet']['channelId']: known[i]['group'] for i,v in videos.items()}
    channels = batch('channels', groups, 'contentDetails')
    if len(channels) < 75:
        raise RuntimeError('Insufficient channel coverage. Keeping the previous feed.')
    ids = set()
    old = {v['id']: v for v in previous}
    overrides = Path('tools/nollywood-artwork.json')
    artwork = json.loads(overrides.read_text()) if overrides.exists() else {}
    now = int(time.time())
    depth = int(os.getenv('MOVIO_PAGES', '3' if not old else '1'))
    deep = depth > 1
    for channel in channels.values():
        playlist = channel['contentDetails']['relatedPlaylists']['uploads']
        token = ''
        for _ in range(depth):
            data = get(YOUTUBE+'playlistItems', dict(playlistId=playlist,part='contentDetails',
                       maxResults=50 if deep else 10, key=os.environ['YOUTUBE_API_KEY'],
                       **({'pageToken':token} if token else {})))
            ids.update(item['contentDetails']['videoId'] for item in data.get('items',[]))
            token = data.get('nextPageToken')
            if not token:
                break
    # Recheck the oldest portion on each pass, within the project quota.
    ids.update(sorted(old, key=lambda i:old[i].get('verified',0))[:1250])
    videos.update(batch('videos', ids - set(videos), parts))
    rows = [v.copy() for i,v in old.items() if i not in ids and i not in known and
            v.get('channelId') in channels and now-v.get('verified',0)<28*86400]
    for video_id, video in videos.items():
        s = video['snippet']
        if s['channelId'] not in channels or not eligible(video, video_id in known):
            continue
        title = known[video_id]['title'] if video_id in known else clean(s['title'])
        part = part_number(s['title'])
        if part:
            title = PART.sub('', title).strip(' -()')
        if not 2 <= len(norm(title)) <= 85:
            continue
        rows.append(dict(id=video_id, title=title, channel=s['channelTitle'], channelId=s['channelId'],
                         group=groups[s['channelId']], date=s['publishedAt'][:10], part=part, verified=now,
                         views=int(video.get('statistics',{}).get('viewCount',0)), **describe(s,title)))
    seen = set()
    output = []
    fingerprints = set()
    budget = int(os.getenv('MOVIO_MATCH_LIMIT','100'))
    for row in sorted(rows, key=lambda v: (v['date'], v['id']), reverse=True):
        key = (row['channelId'], norm(row['title']),row.get('part',0))
        if key in seen:
            continue
        seen.add(key)
        cached = old.get(row['id'], {})
        now = int(time.time())
        if cached.get('title') == row['title'] and (now - cached.get('checked', 0) < 7 * 86400 or budget == 0):
            row.update({k:cached[k] for k in ('tmdbId','poster','overview','release','rating','cast','checked') if k in cached and (cached.get('tmdbId') or k == 'checked')})
        elif os.getenv('TMDB_API_KEY') and budget > 0:
            budget -= 1
            try:
                row.update({k:v for k,v in metadata(row).items() if v != ''})
                row['checked'] = now
            except RuntimeError:
                # A TMDB outage must not hide an otherwise playable upload.
                row.update({k:cached[k] for k in ('tmdbId','poster','overview','release','rating','cast') if k in cached and cached.get('title') == row['title']})
        if row.get('poster','').startswith('https://'):
            row.pop('poster', None)
        approved = artwork.get(row['id'])
        if approved and approved.get('source') and approved.get('poster','').startswith('https://'):
            row['poster'] = approved['poster']
        if row.get('tmdbId'):
            identity = (row['tmdbId'],row.get('part',0))
            if identity in seen:
                continue
            seen.add(identity)
        people = sorted(norm(x) for x in row.get('cast','').split(', ') if x)
        if len(people)>=2:
            fingerprint = (norm(row['title']),tuple(people),row.get('part',0))
            if fingerprint in fingerprints:
                continue
            fingerprints.add(fingerprint)
        output.append(row)
        if len(output) == 20000:
            break
    if not output or len(output) < len(previous) // 2:
        raise RuntimeError('Unusually small feed. Keeping the previous catalogue.')
    print(f'{len(channels)} channels resolved, {len(output)} films eligible')
    return output


if __name__ == '__main__':
    dest = Path('feed/films.json')
    previous = json.loads(dest.read_text()) if dest.exists() else []
    data = build(json.loads(SEED.read_text()), previous)
    dest.write_text(json.dumps(data, ensure_ascii=False, indent=2) + '\n')
