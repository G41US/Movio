set +e
for t in movie/1255833 tv/1399/1/1; do
U=$(curl -s -m 40 https://movio-helper.g41us-jarvis.workers.dev/amber/$t | python3 -c "import json,sys;print(json.load(sys.stdin).get('url',''))")
echo "== $t"; echo "${U:0:120}"
curl -s -m 30 -D /tmp/h -H "Origin: https://g41us.github.io" "$U" > /tmp/b; grep -i "access-control-allow-origin\|content-type\|^HTTP" /tmp/h; head -c 600 /tmp/b; echo
V=$(grep -v '^#' /tmp/b | head -1); [ -n "$V" ] && { case "$V" in http*) ;; *) V=$(python3 -c "import sys,urllib.parse;print(urllib.parse.urljoin(sys.argv[1],sys.argv[2]))" "$U" "$V");; esac; echo "-- variant ${V:0:120}"; curl -s -m 30 -D /tmp/h2 "$V" | head -c 500; echo; grep -i "^HTTP\|access-control" /tmp/h2; }
done
