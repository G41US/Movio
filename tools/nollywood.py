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
SKIP = re.compile(r'\b(trailers?|teasers?|recaps?|previews?|bts|behind the scenes|clips?|skits?|shorts?|interviews?|reactions?|reviews?|gists?|episode|ep|season|series|premieres? soon|coming soon|music video|soundtrack|part|pt)\s*\d*\b', re.I)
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
        for v in yt(resource, id=','.join(ids[i:i+50]), part=parts, maxResults=50):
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
    return 2400 <= h*3600+m*60+sec <= 18000 and (known or MOVIE.search(s['title']) is not None)


def metadata(row):
    key = os.getenv('TMDB_API_KEY')
    if not key:
        return {}
    time.sleep(.12)
    results = get(TMDB + 'search/movie', dict(query=row['title'], api_key=key, include_adult='false')).get('results', [])
    matches = [m for m in results if norm(row['title']) in (norm(m.get('title','')), norm(m.get('original_title','')))
               and m.get('release_date','')[:4].isdigit()
               and 0 <= int(row['date'][:4])-int(m['release_date'][:4]) <= 1]
    if len(matches) != 1:
        return {}
    m = get(TMDB + 'movie/' + str(matches[0]['id']), dict(api_key=key, append_to_response='credits'))
    if 'NG' not in m.get('origin_country', []) and not any(c.get('iso_3166_1') == 'NG' for c in m.get('production_countries', [])):
        return {}
    return dict(tmdbId=m['id'], poster=m.get('poster_path') or '', overview=m.get('overview') or '',
                release=m.get('release_date') or '', rating=round(m['vote_average'],1) if m.get('vote_count') else '',
                cast=', '.join(c['name'] for c in m.get('credits', {}).get('cast', [])[:6]))


def build(seeds, previous):
    known = {x['id']: x for x in seeds}
    parts = 'snippet,contentDetails,status'
    videos = batch('videos', known, parts)
    groups = {v['snippet']['channelId']: known[i]['group'] for i,v in videos.items()}
    channels = batch('channels', groups, 'contentDetails')
    if len(channels) < 75:
        raise RuntimeError('Insufficient channel coverage. Keeping the previous feed.')
    ids = set()
    for channel in channels.values():
        playlist = channel['contentDetails']['relatedPlaylists']['uploads']
        for item in yt('playlistItems', playlistId=playlist, part='contentDetails', maxResults=15):
            ids.add(item['contentDetails']['videoId'])
    old = {v['id']: v for v in previous}
    ids.update(list(old)[:1000])
    videos.update(batch('videos', ids - set(videos), parts))
    rows = []
    for video_id, video in videos.items():
        s = video['snippet']
        if s['channelId'] not in channels or not eligible(video, video_id in known):
            continue
        title = known[video_id]['title'] if video_id in known else clean(s['title'])
        if not 2 <= len(norm(title)) <= 85:
            continue
        rows.append(dict(id=video_id, title=title, channel=s['channelTitle'], channelId=s['channelId'],
                         group=groups[s['channelId']], date=s['publishedAt'][:10]))
    seen = set()
    output = []
    for row in sorted(rows, key=lambda v: (v['date'], v['id']), reverse=True):
        key = (row['channelId'], norm(row['title']))
        if key in seen:
            continue
        seen.add(key)
        cached = old.get(row['id'], {})
        now = int(time.time())
        if cached.get('title') == row['title'] and now - cached.get('checked', 0) < 7 * 86400:
            row.update({k:cached[k] for k in ('tmdbId','poster','overview','release','rating','cast','checked') if k in cached})
        elif os.getenv('TMDB_API_KEY'):
            try:
                row.update(metadata(row))
                row['checked'] = now
            except RuntimeError:
                # A TMDB outage must not hide an otherwise playable upload.
                row.update({k:cached[k] for k in ('tmdbId','poster','overview','release','rating','cast') if k in cached and cached.get('title') == row['title']})
        if row.get('tmdbId'):
            if row['tmdbId'] in seen:
                continue
            seen.add(row['tmdbId'])
        output.append(row)
        if len(output) == 1000:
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
