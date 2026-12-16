"""Rebuilds the playlists from the current iptv-org US list.

us.m3u               - every channel that has guide data, with guide IDs for epgshare01
xfinity_seattle.m3u  - only Comcast Seattle lineup channels, numbered like Xfinity
"""
import gzip, html, json, os, re, sys, time, urllib.request
from datetime import datetime, timedelta, timezone

SOURCE = "https://iptv-org.github.io/iptv/countries/us.m3u"
# One small guide holding only these channels, rebuilt daily on the "guide" branch.
EPG = "https://raw.githubusercontent.com/joemamaa12/tv-playlist/guide/guide.xml.gz"
EPG_SOURCES = [
    "https://epgshare01.online/epgshare01/epg_ripper_%s.xml.gz" % n
    for n in ("US2", "PLEX1", "US_LOCALS1")
]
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


def xmltv_time(v):
    m = re.match(r"(\d{14})\s*([+-]\d{4})?", v or "")
    if not m:
        return None
    t = datetime.strptime(m.group(1), "%Y%m%d%H%M%S").replace(tzinfo=timezone.utc)
    if m.group(2):
        sign = 1 if m.group(2)[0] == "+" else -1
        t -= sign * timedelta(hours=int(m.group(2)[1:3]), minutes=int(m.group(2)[3:5]))
    return t


def open_source(url):
    local = os.path.join(os.environ.get("EPG_LOCAL_DIR", ""), url.rsplit("/", 1)[1])
    if os.environ.get("EPG_LOCAL_DIR") and os.path.exists(local):
        return gzip.open(local, "rt", encoding="utf-8", errors="replace")
    req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
    return gzip.open(urllib.request.urlopen(req, timeout=300), "rt", encoding="utf-8", errors="replace")


def build_guide(wanted):
    """Writes guide.xml.gz with the next few days of listings for the wanted guide IDs."""
    now = datetime.now(timezone.utc)
    lo, hi = now - timedelta(hours=4), now + timedelta(hours=72)
    chan = re.compile(r'channel="([^"]*)"')
    seen, count = set(), 0
    tmp = "guide.xml.gz.tmp"
    with gzip.open(tmp, "wt", encoding="utf-8", compresslevel=9) as out:
        out.write('<?xml version="1.0" encoding="UTF-8"?>\n<tv generator-info-name="tv-playlist">\n')
        for cid in sorted(wanted):
            e = html.escape(cid, quote=True)
            out.write('<channel id="%s"><display-name>%s</display-name></channel>\n' % (e, e))
        for url in EPG_SOURCES:
            try:
                src = open_source(url)
            except Exception as ex:  # one source being down must not kill the others
                print("guide source failed:", url, ex)
                continue
            with src:
                block = None
                for ln in src:
                    if block is None:
                        if "<programme " not in ln:
                            continue
                        m = chan.search(ln)
                        if not m or html.unescape(m.group(1)) not in wanted:
                            continue
                        block = [ln]
                    else:
                        block.append(ln)
                    if "</programme>" not in ln:
                        continue
                    text, block = "".join(block), None
                    head = text[: text.index(">") + 1]
                    a = re.search(r'start="([^"]*)"', head)
                    b = re.search(r'stop="([^"]*)"', head)
                    start, stop = xmltv_time(a and a.group(1)), xmltv_time(b and b.group(1))
                    if not start or not stop or stop < lo or start > hi:
                        continue
                    cid = html.unescape(chan.search(head).group(1))
                    key = (cid, a.group(1))
                    if key in seen:
                        continue
                    seen.add(key)
                    t = re.search(r"<title[^>]*>(.*?)</title>", text, re.S)
                    d = re.search(r"<desc[^>]*>(.*?)</desc>", text, re.S)
                    title = html.escape(html.unescape(t.group(1)).strip(), quote=False) if t else "No title"
                    out.write('<programme start="%s" stop="%s" channel="%s"><title>%s</title>' % (
                        a.group(1), b.group(1), html.escape(cid, quote=True), title))
                    if d:
                        desc = html.unescape(d.group(1)).strip()
                        if len(desc) > 300:
                            desc = desc[:297].rstrip() + "..."
                        out.write("<desc>%s</desc>" % html.escape(desc, quote=False))
                    out.write("</programme>\n")
                    count += 1
        out.write("</tv>\n")
    channels = len({c for c, _ in seen})
    if channels < 100:
        os.remove(tmp)
        print("guide looks broken (%d channels) - keeping the old one" % channels)
        return
    os.replace(tmp, "guide.xml.gz")
    print("guide.xml.gz: %d programmes for %d channels" % (count, channels))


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

    wanted = set(mapping.values()) | {c["guide_id"] for c in json.load(open("xfinity_seattle.json", encoding="utf-8"))}
    wanted.discard("")
    build_guide(wanted)


if __name__ == "__main__":
    main()
