# Nollywood in Search

Choose **Search → Nollywood** on Android or TV. The feed loads only while this category is selected. Search by film, channel, group or available cast. Year uses the TMDB release date when available and the upload date otherwise. Other Nigerian TMDB titles remain below the YouTube grid. Select a poster and press Play. The YouTube player has its own local resume positions.

## Enable discovery

1. Enable YouTube Data API v3 in Google Cloud. Restrict a server API key to that API. In GitHub repository settings under Secrets and variables → Actions, set YOUTUBE_API_KEY. TMDB_API_KEY enables optional enrichment. Do not commit either value.
2. Merge the feature into main. The Refresh Nollywood workflow runs on relevant main changes, on manual dispatch from main and at minutes 12 and 42 each hour. GitHub may delay runs. The workflow needs contents write access for nollywood-data. Only the public films.json is published there.
3. Check the workflow logs for channel coverage and film count. The Android app checks for changed data while the category is open, using a 30-minute cache. A missing feed falls back to the starter catalogue. A release requires the usual version bump.

The starter catalogue has 100 distinct uploader names from public video samples. It has not been checked live for availability or embedding. Refresh resolves channel IDs via sample video IDs. Replace samples that stop resolving. Only public, processed, embeddable videos available in Nigeria with a duration of 40–300 minutes are considered, and title rules skip likely promotions, parts and episodes. These rules can misclassify uploads. The job checks the latest 15 uploads per channel plus previous entries and seed IDs. It keeps up to 1,000 films. A duplicate channel/title or shared TMDB ID collapses to the latest upload. Matching requires one exact normalized title near the upload year with Nigerian origin or production. Missing matches use a YouTube thumbnail. Runtime region checks and channel policies can still prevent playback.

Run tests from the repository root with `python -m unittest discover -s tools -p test_nollywood.py`. Use Search on phone and TV to check category switching, search, year, remote focus, playback, back and resume.
