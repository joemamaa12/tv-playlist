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


SECTIONS = ["Local TV", "News", "Sports", "Movies", "Entertainment", "Kids", "Lifestyle & Docs", "Faith"]
SECTION_OF = [  # first match wins
    ("Sports", {"Sports"}),
    ("News", {"News", "Weather", "Business"}),
    ("Kids", {"Kids", "Animation"}),
    ("Faith", {"Religious"}),
    ("Movies", {"Movies", "Classic"}),
    ("Lifestyle & Docs", {"Documentary", "Education", "Science", "Culture", "Lifestyle", "Cooking",
                          "Travel", "Shop", "Auto", "Outdoor"}),
]


def section(extinf, guide_id):
    """Folds iptv-org's many categories into a handful of sections."""
    if guide_id.endswith(".us_locals1"):
        return "Local TV"
    m = re.search(r'group-title="([^"]*)"', extinf)
    cats = set(m.group(1).split(";")) if m else set()
    for name, members in SECTION_OF:
        if cats & members:
            return name
    return "Entertainment"


def clean_name(name):
    name = re.sub(r"\s*(\((?:\d{3,4}[pi]|United States)\)|\[[^\]]*\])", "", name)
    return re.sub(r"\s+", " ", name).strip()


def restyle(extinf, guide_id, name=None):
    """Returns (section, display name, rewritten EXTINF line)."""
    head, _, old = extinf.rpartition('",')
    sec = section(extinf, guide_id)
    name = name or clean_name(old)
    head = re.sub(r'group-title="[^"]*', 'group-title="' + sec, head + '"')
    if 'group-title="' not in head:
        head += ' group-title="%s"' % sec
    return sec, name, head + "," + name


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
                    st = re.search(r"<sub-title[^>]*>(.*?)</sub-title>", text, re.S)
                    if st and st.group(1).strip():
                        out.write("<sub-title>%s</sub-title>" % html.escape(html.unescape(st.group(1)).strip(), quote=False))
                    ep = re.search(r'<episode-num system="onscreen">(.*?)</episode-num>', text, re.S)
                    if ep and ep.group(1).strip():
                        out.write('<episode-num system="onscreen">%s</episode-num>' % html.escape(html.unescape(ep.group(1)).strip(), quote=False))
                    ic = re.search(r'<icon src="([^"]+)"', text)
                    if ic:
                        art = html.unescape(ic.group(1))
                        if "tmsimg.com/" in art:  # ask for a TV-sized picture, over https
                            art = re.sub(r"^http://", "https://", art)
                            art = re.sub(r"\?w=\d+&h=\d+$", "?w=480&h=270", art)
                        out.write('<icon src="%s"/>' % html.escape(art, quote=True))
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
    rows = []
    for tid, b in src.items():
        if tid not in mapping:
            continue
        ext = b[0].replace('tvg-id="%s"' % tid, 'tvg-id="%s"' % mapping[tid], 1)
        sec, name, ext = restyle(ext, mapping[tid])
        rows.append((SECTIONS.index(sec), name.lower(), [ext] + b[1:]))
    rows.sort(key=lambda r: r[:2])
    out = [HEADER]
    for _, _, lines in rows:
        out.extend(lines)
    kept = len(rows)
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
            extra, section(ext, ch["guide_id"]), ch["name"]))
        out.extend(b[1:])
        xkept += 1
    open("xfinity_seattle.m3u", "w", encoding="utf-8").write("\n".join(out) + "\n")
    print("us.m3u: %d channels, xfinity_seattle.m3u: %d channels" % (kept, xkept))

    wanted = set(mapping.values()) | {c["guide_id"] for c in json.load(open("xfinity_seattle.json", encoding="utf-8"))}
    wanted.discard("")
    build_guide(wanted)


if __name__ == "__main__":
    main()
