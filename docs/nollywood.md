# Nollywood in Movio

Select Search → Nollywood on Android, Android TV or the web. Kids mode excludes this unrated YouTube feed. The app shows seed entries until a remote feed is available. The featured pick uses the most viewed of 24 recent uploads. Popular this week sorts uploads from the last seven days by public cumulative YouTube views. Dates without a TMDB match are upload dates. Credits, genres and summaries inferred from uploader text can be incomplete. Studios lists uploader names.

Continue watching, History and Favourites are local to this section and device. Android uses a WebView with YouTube's iframe API and D-pad play/pause and 10-second seeking. Web uses the same YouTube API with its own controls. It may show ads, require interaction or decline playback. The web app requires an HTTPS origin or localhost. The native iOS client is separate.

## Operations

Enable YouTube Data API v3 and set repository Actions secrets YOUTUBE_API_KEY and optionally TMDB_API_KEY. The test workflow performs read-only checks on the feature branch. Refresh Nollywood runs only on main and needs write access to the nollywood-data branch. It publishes films.json, separate from app releases. Never place API keys in the feed. Retain the standard release procedure for version.properties.

First pass checks up to 150 latest uploads per resolved channel. At 03:12 UTC the schedule checks up to 250, and the other half-hour slots check the latest 10. The oldest 1,250 cached entries are rechecked each pass. Actual Actions timing may vary. MOVIO_PAGES controls the number of 50-entry pages in deep checks. The upper bound is 20,000 rows, not a guaranteed count. Refresh checks 100 uncached TMDB titles per pass. Monitor quota use and HTTP errors on both APIs.

Selection checks public processed status, embedding, regional exclusions for NG, age restrictions, live status, title exclusions and runtime (40–300 minutes, or 20–300 for numbered parts). These checks do not prove ownership, completion or successful playback. Add or remove channel samples in the seed, and mirror the JSON into web/nollywood-seed.json. Review channel permissions before publishing. A different eligible upload can replace an unavailable one on rediscovery. Matching uses title/channel, exact cast sets or TMDB IDs. Parts are grouped by title and channel. Server validation is independent of playback-time restrictions.

Use tools/nollywood-artwork.json for approved producer images. Key each entry by YouTube video ID with poster (HTTPS image URL) and source (permission reference). Do not include private credentials or private agreements. No third-party poster inventory is bundled. When there is no reliable match, cards use the YouTube thumbnail.

Run python -m unittest discover -s tools -p test_nollywood.py and python tools/nollywood_browser.py (requires Chrome and Playwright). The browser test mocks the helper, YouTube player and external requests. Test actual movies on Android, TV and Safari before release.
