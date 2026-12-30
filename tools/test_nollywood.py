import json
import unittest
from unittest.mock import patch
import nollywood as n


def video(title='Freedom - Latest Nigerian Movie', **status):
    return dict(snippet=dict(title=title, channelId='c0', channelTitle='Studio',
                             liveBroadcastContent='none', publishedAt='2026-01-02T00:00:00Z'),
                contentDetails=dict(duration='PT1H20M'),
                status=dict(dict(embeddable=True, privacyStatus='public', uploadStatus='processed'), **status))


class Catalogue(unittest.TestCase):
    def test_seed(self):
        films = json.loads(n.SEED.read_text())
        self.assertEqual(len({n.norm(x['channel']) for x in films}), 100)
        self.assertEqual(len(films), len({x['id'] for x in films}))
        for x in films:
            self.assertRegex(x['id'], '^[a-zA-Z0-9_-]{11}$')
            self.assertTrue(x['title'])
        source = n.SEED.parents[1].joinpath('java/com/g41us/movio/Screens.kt').read_text()
        self.assertNotIn('NigerianMovies', source.split('fun SearchScreen')[0])
        self.assertIn('val nigeria = cat == "nollywood" && !Tmdb.kids', source)
        self.assertIn('if (nigeria) browseFilms(library.filter', source)

    def test_playability(self):
        self.assertTrue(n.eligible(video()))
        self.assertFalse(n.eligible(video(embeddable=False)))
        self.assertFalse(n.eligible(video(privacyStatus='private')))
        for t in ('Full Movie Trailer','Official Trailer Part 2','BTS Nigerian Movies','Episode 3 Full Movie','Celebrity news'):
            self.assertFalse(n.eligible(video(t)))
        for field in (dict(duration='PT39M'),dict(regionRestriction={'blocked':['NG']}),dict(duration='PT8H')):
            v = video()
            v['contentDetails'].update(field)
            self.assertFalse(n.eligible(v))
        self.assertEqual(n.clean('HOUSE OF LOVE - Latest Nigerian Movie'), 'House Of Love')

    @patch.dict(n.os.environ, {'TMDB_API_KEY':'test'})
    @patch.object(n,'get')
    def test_match(self, get):
        movie = dict(title='Freedom', id=8, release_date='2026-01-01')
        row = dict(title='Freedom', date='2026-01-02')
        get.return_value = dict(results=[movie, movie])
        self.assertFalse(n.metadata(row))
        get.side_effect = [dict(results=[movie]),dict(movie,origin_country=['US']),
                           dict(results=[movie]),dict(movie,origin_country=['NG'])]
        self.assertFalse(n.metadata(row))
        self.assertEqual(n.metadata(row)['tmdbId'], 8)

    @patch.dict(n.os.environ, {'TMDB_API_KEY':'','YOUTUBE_API_KEY':'mock'})
    @patch.object(n,'get')
    @patch.object(n,'batch')
    def test_discovery(self, batch, yt):
        batch.side_effect = [
            {'v':video()},
            {'c'+str(i):dict(contentDetails=dict(relatedPlaylists=dict(uploads=str(i)))) for i in range(100)},
            {'dup':video(), 'new':video('Another Story - Full Movie'), 'blocked':video(embeddable=False)}]
        yt.return_value = dict(items=[dict(contentDetails=dict(videoId=i)) for i in ('dup','new','blocked')])
        result = n.build([dict(id='v',title='Freedom',group='General')],[])
        self.assertEqual(yt.call_count,100)
        self.assertEqual([x['title'] for x in result],['Freedom','Another Story'])

    def test_parts(self):
        self.assertEqual(n.part_number("Film Pt. 2"),2)
        self.assertTrue(n.eligible(video('My World Part 2 Full Movie')))
        self.assertFalse(n.eligible(video('My World Part 2 Trailer')))

    def test_extract(self):
        d=n.describe({'title':'HOME - BIMBO ADEMOYE, RAY EMODI | Romantic Nigerian Movie'},'Home')
        self.assertEqual(d['cast'],'Bimbo Ademoye, Ray Emodi')
        self.assertIn('Romance',d['tags'])

    @patch.dict(n.os.environ, {'TMDB_API_KEY':'test'})
    @patch.object(n,'get')
    def test_older_upload_requires_matching_cast(self,get):
        movie = dict(title='Hope', id=123, release_date='2019-02-01')
        row = dict(title='Hope', date='2026-03-02', cast='Bimbo Ademoye')
        details = dict(movie, origin_country=['NG'], credits={'cast':[{'name':'Bimbo Ademoye'}]})
        get.side_effect = [dict(results=[movie]), details, dict(results=[movie]), details]
        self.assertEqual(n.metadata(row)['tmdbId'],123)
        self.assertEqual(n.metadata(dict(row, cast='Another Person')), {})
