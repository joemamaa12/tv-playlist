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


SECTIONS = ["News", "Sports", "Movies", "Entertainment", "Kids", "Lifestyle & Docs", "Faith", "Local TV"]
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


# Streams that come straight from a platform carry that platform's channel ID in
# their link, so they can use the platform's own schedule: an exact match.
PLATFORMS = {
    "plu": "https://i.mjh.nz/PlutoTV/us.xml.gz",
    "rok": "https://i.mjh.nz/Roku/all.xml.gz",
    "stvp": "https://i.mjh.nz/SamsungTVPlus/us.xml.gz",
}
PLATFORM_LINK = re.compile(r"https?://jmp2\.uk/(plu|rok|stvp)-([A-Za-z0-9]+)\.m3u8")

# Local stations' online streams often swap out shows they have no online rights to.
# Only their own news is trusted; everything else is labelled.
TRUSTED_LOCAL_HOSTS = ("pbs.org", "univisionnow.com")
LOCAL_OK = re.compile(r"\b(news|noticias|noticiero|weather|daybreak|sunrise|local)\b", re.I)
NETWORK_NEWS = re.compile(
    r"^(abc|nbc|cbs|fox) |world news|nightly news|evening news|news daily|news roundup|news sunday"
    r"|good morning america|america this morning|early today|meet the press|face the nation", re.I)
UNVERIFIED = "Unverified"


def platform_guides(wanted):
    """{'plu-<id>': [(start, stop, title, desc, sub, ep, icon), ...]} for the wanted platform channels."""
    import xml.etree.ElementTree as ET
    out = {}
    for pfx, url in PLATFORMS.items():
        ids = wanted.get(pfx)
        if not ids:
            continue
        try:
            src = open_source(url, text=False)
        except Exception as ex:
            print("platform guide failed:", url, ex)
            continue
        try:
            with src:
                for _, el in ET.iterparse(src):
                    if el.tag != "programme":
                        if el.tag == "channel":
                            el.clear()
                        continue
                    cid = el.get("channel")
                    if cid in ids:
                        ep = ""
                        for e in el.findall("episode-num"):
                            if e.get("system") == "onscreen":
                                ep = (e.text or "").strip()
                        ic = el.find("icon")
                        out.setdefault("%s-%s" % (pfx, cid), []).append((
                            el.get("start") or "", el.get("stop") or "",
                            (el.findtext("title") or "").strip(), (el.findtext("desc") or "").strip(),
                            (el.findtext("sub-title") or "").strip(), ep,
                            ic.get("src") if ic is not None else ""))
                    el.clear()
        except Exception as ex:
            print("platform guide unreadable:", url, ex)
    return out


def xmltv_time(v):
    m = re.match(r"(\d{14})\s*([+-]\d{4})?", v or "")
    if not m:
        return None
    t = datetime.strptime(m.group(1), "%Y%m%d%H%M%S").replace(tzinfo=timezone.utc)
    if m.group(2):
        sign = 1 if m.group(2)[0] == "+" else -1
        t -= sign * timedelta(hours=int(m.group(2)[1:3]), minutes=int(m.group(2)[3:5]))
    return t


def open_source(url, text=True):
    mode = dict(mode="rt", encoding="utf-8", errors="replace") if text else dict(mode="rb")
    d = os.environ.get("EPG_LOCAL_DIR")
    if d:  # for testing against saved copies
        for name in (url.rsplit("/", 1)[1], "_".join(url.rsplit("/", 2)[1:])):
            if os.path.exists(os.path.join(d, name)):
                return gzip.open(os.path.join(d, name), **mode)
    req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
    return gzip.open(urllib.request.urlopen(req, timeout=300), **mode)


def write_programme(out, cid, start, stop, title, desc="", sub="", ep="", icon=""):
    out.write('<programme start="%s" stop="%s" channel="%s"><title>%s</title>' % (
        start, stop, html.escape(cid, quote=True), html.escape(title or "No title", quote=False)))
    if desc:
        if len(desc) > 300:
            desc = desc[:297].rstrip() + "..."
        out.write("<desc>%s</desc>" % html.escape(desc, quote=False))
    if sub:
        out.write("<sub-title>%s</sub-title>" % html.escape(sub, quote=False))
    if ep:
        out.write('<episode-num system="onscreen">%s</episode-num>' % html.escape(ep, quote=False))
    if icon:
        if "tmsimg.com/" in icon:  # ask for a TV-sized picture, over https
            icon = re.sub(r"^http://", "https://", icon)
            icon = re.sub(r"\?w=\d+&h=\d+$", "?w=480&h=270", icon)
        out.write('<icon src="%s"/>' % html.escape(icon, quote=True))
    out.write("</programme>\n")


def build_guide(wanted, platform, web_locals):
    """Writes guide.xml.gz with the next few days of listings for the wanted guide IDs."""
    now = datetime.now(timezone.utc)
    lo, hi = now - timedelta(hours=4), now + timedelta(hours=72)
    chan = re.compile(r'channel="([^"]*)"')
    seen, count, flagged = set(), 0, 0
    tmp = "guide.xml.gz.tmp"

    def first(tag, text):
        m = re.search(r"<%s[^>]*>(.*?)</%s>" % (tag, tag), text, re.S)
        return html.unescape(m.group(1)).strip() if m else ""

    with gzip.open(tmp, "wt", encoding="utf-8", compresslevel=9) as out:
        out.write('<?xml version="1.0" encoding="UTF-8"?>\n<tv generator-info-name="tv-playlist">\n')
        for cid in sorted(set(wanted) | set(platform)):
            e = html.escape(cid, quote=True)
            out.write('<channel id="%s"><display-name>%s</display-name></channel>\n' % (e, e))
        for cid, progs in platform.items():
            for start, stop, title, desc, sub, ep, icon in progs:
                a, b = xmltv_time(start), xmltv_time(stop)
                if not a or not b or b < lo or a > hi or (cid, start) in seen:
                    continue
                seen.add((cid, start))
                write_programme(out, cid, start, stop, title, desc, sub, ep, icon)
                count += 1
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
                    title = first("title", text)
                    if cid in web_locals and (not LOCAL_OK.search(title) or NETWORK_NEWS.search(title)):
                        write_programme(out, cid, a.group(1), b.group(1), UNVERIFIED,
                                        "On TV: %s. This station's online stream may show something else." % (title or "unknown"))
                        flagged += 1
                    else:
                        ep = re.search(r'<episode-num system="onscreen">(.*?)</episode-num>', text, re.S)
                        ic = re.search(r'<icon src="([^"]+)"', text)
                        write_programme(out, cid, a.group(1), b.group(1), title, first("desc", text),
                                        first("sub-title", text), html.unescape(ep.group(1)).strip() if ep else "",
                                        html.unescape(ic.group(1)) if ic else "")
                    count += 1
        out.write("</tv>\n")
    channels = len({c for c, _ in seen})
    if channels < 100:
        os.remove(tmp)
        print("guide looks broken (%d channels) - keeping the old one" % channels)
        return
    os.replace(tmp, "guide.xml.gz")
    print("guide.xml.gz: %d programmes for %d channels (%d local listings marked %s)" % (
        count, channels, flagged, UNVERIFIED))


def main():
    text = fetch()
    src = blocks(text)
    if len(src) < 500:
        sys.exit("source list looks broken (%d channels) - keeping the old files" % len(src))

    mapping = json.load(open("mapping.json", encoding="utf-8"))
    # streams that name their platform channel get that platform's own schedule
    on_platform, wanted_platform = {}, {}
    for tid, b in src.items():
        m = PLATFORM_LINK.search(b[-1])
        if m:
            on_platform[tid] = m.groups()
            wanted_platform.setdefault(m.group(1), set()).add(m.group(2))
    platform = platform_guides(wanted_platform)

    rows, web_locals, used_platform = [], set(), set()
    for tid, b in src.items():
        gid = "%s-%s" % on_platform[tid] if tid in on_platform else None
        if gid in platform:
            used_platform.add(gid)
        elif tid in mapping:
            gid = mapping[tid]
        else:
            continue
        if gid.endswith(".us_locals1") and not any(h in b[-1] for h in TRUSTED_LOCAL_HOSTS):
            web_locals.add(gid)
        ext = b[0].replace('tvg-id="%s"' % tid, 'tvg-id="%s"' % gid, 1)
        sec, name, ext = restyle(ext, gid)
        rows.append((SECTIONS.index(sec), name.lower(), [ext] + b[1:]))
    platform = {k: v for k, v in platform.items() if k in used_platform}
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
    print("exact platform schedules: %d channels; local web streams: %d" % (len(platform), len(web_locals)))
    build_guide(wanted, platform, web_locals)


if __name__ == "__main__":
    main()
