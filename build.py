"""Rebuilds the playlists from the current iptv-org US list.

us.m3u               - every channel that has guide data, with guide IDs for epgshare01
xfinity_seattle.m3u  - only Comcast Seattle lineup channels, numbered like Xfinity
"""
import json, re, sys, urllib.request

SOURCE = "https://iptv-org.github.io/iptv/countries/us.m3u"
EPG = ",".join(
    "https://epgshare01.online/epgshare01/epg_ripper_%s.xml.gz" % n
    for n in ("US2", "PLEX1", "US_LOCALS1")
)
HEADER = '#EXTM3U x-tvg-url="%s" url-tvg="%s"' % (EPG, EPG)


def fetch():
    req = urllib.request.Request(SOURCE, headers={"User-Agent": "Mozilla/5.0"})
    with urllib.request.urlopen(req, timeout=60) as r:
        return r.read().decode("utf-8")


def blocks(text):
    """source tvg-id -> [EXTINF line, option lines..., url]"""
    out, cur = {}, None
    for ln in text.splitlines()[1:]:
        if ln.startswith("#EXTINF"):
            m = re.search(r'tvg-id="([^"]*)"', ln)
            cur = [ln]
            if m and m.group(1):
                out[m.group(1)] = cur
        elif cur is not None and ln.strip():
            cur.append(ln)
    return {k: v for k, v in out.items() if len(v) >= 2}


def main():
    text = fetch()
    src = blocks(text)
    if len(src) < 500:
        sys.exit("source list looks broken (%d channels) - keeping the old files" % len(src))

    mapping = json.load(open("mapping.json", encoding="utf-8"))
    out = [HEADER]
    kept = 0
    for tid, b in src.items():
        if tid not in mapping:
            continue
        out.append(b[0].replace('tvg-id="%s"' % tid, 'tvg-id="%s"' % mapping[tid], 1))
        out.extend(b[1:])
        kept += 1
    open("us.m3u", "w", encoding="utf-8").write("\n".join(out) + "\n")

    out = [HEADER]
    xkept = 0
    for ch in json.load(open("xfinity_seattle.json", encoding="utf-8")):
        b = src.get(ch["source_id"])
        if not b:
            continue
        ext = b[0]
        logo = re.search(r'tvg-logo="([^"]*)"', ext)
        grp = re.search(r'group-title="([^"]*)"', ext)
        extra = "".join(" " + m for m in re.findall(r'(?:http-referrer|http-user-agent)="[^"]*"', ext))
        out.append('#EXTINF:-1 tvg-chno="%d" tvg-id="%s" tvg-name="%s"%s%s group-title="%s",%s' % (
            ch["number"], ch["guide_id"], ch["name"],
            ' tvg-logo="%s"' % logo.group(1) if logo and logo.group(1) else "",
            extra, grp.group(1) if grp else "Undefined", ch["name"]))
        out.extend(b[1:])
        xkept += 1
    open("xfinity_seattle.m3u", "w", encoding="utf-8").write("\n".join(out) + "\n")
    print("us.m3u: %d channels, xfinity_seattle.m3u: %d channels" % (kept, xkept))


if __name__ == "__main__":
    main()
