set +e
for p in castel streamflix xpass vidnest rivestream hdhub vidzee screenscape als; do
  echo "== $p (with origin)"; curl -s -m 25 -H "Origin: https://flaxmovies.xyz" -H "Referer: https://flaxmovies.xyz/" -D /tmp/h "https://cutiepi.forilas852.workers.dev/$p?tmdb=1255833" | head -c 700; echo; grep -i "access-control-allow-origin\|^HTTP" /tmp/h
done
echo "== vidzee (no origin)"; curl -s -m 25 "https://cutiepi.forilas852.workers.dev/vidzee?tmdb=1255833" | head -c 300; echo
echo "== thatis3word"; curl -s -m 25 -H "Origin: https://flaxmovies.xyz" "https://api.thatis3word.dev/api/movie/1255833" | head -c 900; echo
echo "== astra"; curl -s -m 25 -H "Origin: https://flaxmovies.xyz" "https://astra0.thatis3word.dev/api/resolve?type=movie&id=1255833" | head -c 600; echo
echo "== vidora"; curl -s -m 25 -H "Origin: https://moviesapi.to" -H "Referer: https://moviesapi.to/" "https://moviesapi.to/api/vidora/v1/movie/1255833" | head -c 600; echo
