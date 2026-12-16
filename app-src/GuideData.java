package app.monketv;

import org.xmlpull.v1.XmlPullParser;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** The guide, keyed by channel guide ID, each list sorted by start time. */
public final class GuideData {
    public static final Prog[] NONE = new Prog[0];
    private final HashMap<String, Prog[]> map = new HashMap<String, Prog[]>();

    public int channels() { return map.size(); }

    public Prog[] list(String id) {
        Prog[] a = id == null ? null : map.get(id);
        return a == null ? NONE : a;
    }

    /** Index of the first entry that ends after t (a.length if none). */
    public static int firstEndingAfter(Prog[] a, long t) {
        int lo = 0, hi = a.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (a[mid].stop > t) hi = mid; else lo = mid + 1;
        }
        return lo;
    }

    /** The entry on air at t, or null. */
    public static Prog at(Prog[] a, long t) {
        int i = firstEndingAfter(a, t);
        return i < a.length && a[i].start <= t ? a[i] : null;
    }

    public static InputStream open(File f) throws Exception {
        BufferedInputStream in = new BufferedInputStream(new FileInputStream(f), 65536);
        in.mark(4);
        int a = in.read(), b = in.read();
        in.reset();
        return a == 0x1f && b == 0x8b ? new GZIPInputStream(in, 65536) : in;
    }

    /** Reads XMLTV, keeping entries that overlap [from, to). */
    public static GuideData parse(XmlPullParser xp, long from, long to) throws Exception {
        HashMap<String, ArrayList<Prog>> lists = new HashMap<String, ArrayList<Prog>>();
        HashMap<String, String> pool = new HashMap<String, String>();
        Prog p = null;
        String ch = null;
        int ev;
        while ((ev = xp.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                String n = xp.getName();
                if ("programme".equals(n)) {
                    p = new Prog();
                    ch = xp.getAttributeValue(null, "channel");
                    p.start = time(xp.getAttributeValue(null, "start"));
                    p.stop = time(xp.getAttributeValue(null, "stop"));
                } else if (p != null) {
                    if ("title".equals(n)) p.title = intern(pool, xp.nextText());
                    else if ("desc".equals(n)) p.desc = xp.nextText().trim();
                    else if ("sub-title".equals(n)) p.sub = xp.nextText().trim();
                    else if ("episode-num".equals(n)) {
                        String sys = xp.getAttributeValue(null, "system");
                        String v = xp.nextText().trim();
                        if ("onscreen".equals(sys)) p.ep = intern(pool, v);
                    } else if ("icon".equals(n)) {
                        String src = xp.getAttributeValue(null, "src");
                        if (src != null && p.icon.length() == 0) p.icon = intern(pool, src);
                    }
                }
            } else if (ev == XmlPullParser.END_TAG && "programme".equals(xp.getName())) {
                if (p != null && ch != null && p.stop > p.start && p.stop > from && p.start < to) {
                    ArrayList<Prog> l = lists.get(ch);
                    if (l == null) { l = new ArrayList<Prog>(); lists.put(ch, l); }
                    l.add(p);
                }
                p = null;
            }
        }
        GuideData d = new GuideData();
        Comparator<Prog> byStart = new Comparator<Prog>() {
            @Override public int compare(Prog x, Prog y) {
                return x.start < y.start ? -1 : x.start > y.start ? 1 : 0;
            }
        };
        for (Map.Entry<String, ArrayList<Prog>> e : lists.entrySet()) {
            ArrayList<Prog> l = e.getValue();
            Collections.sort(l, byStart);
            // drop overlaps so each moment has one entry
            ArrayList<Prog> clean = new ArrayList<Prog>(l.size());
            long end = Long.MIN_VALUE;
            for (Prog q : l) {
                if (q.start < end) {
                    if (q.stop <= end) continue;
                    q.start = end;
                }
                clean.add(q);
                end = q.stop;
            }
            d.map.put(e.getKey(), clean.toArray(new Prog[0]));
        }
        return d;
    }

    private static String intern(HashMap<String, String> pool, String s) {
        s = s == null ? "" : s.trim();
        String o = pool.get(s);
        if (o != null) return o;
        pool.put(s, s);
        return s;
    }

    /** "20261216030000 +0000" to epoch milliseconds; 0 if unreadable. */
    public static long time(String s) {
        if (s == null || s.length() < 14) return 0;
        try {
            int y = num(s, 0, 4), mo = num(s, 4, 6), d = num(s, 6, 8);
            int h = num(s, 8, 10), mi = num(s, 10, 12), se = num(s, 12, 14);
            long days = daysFromCivil(y, mo, d);
            long t = ((days * 24 + h) * 60 + mi) * 60 + se;
            int i = 14;
            while (i < s.length() && s.charAt(i) == ' ') i++;
            if (i + 5 <= s.length() && (s.charAt(i) == '+' || s.charAt(i) == '-')) {
                int off = num(s, i + 1, i + 3) * 3600 + num(s, i + 3, i + 5) * 60;
                t += s.charAt(i) == '+' ? -off : off;
            }
            return t * 1000L;
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static int num(String s, int a, int b) {
        int v = 0;
        for (int i = a; i < b; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') throw new NumberFormatException();
            v = v * 10 + (c - '0');
        }
        return v;
    }

    private static long daysFromCivil(int y, int m, int d) {
        y -= m <= 2 ? 1 : 0;
        long era = (y >= 0 ? y : y - 399) / 400;
        long yoe = y - era * 400;
        long doy = (153 * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1;
        long doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
        return era * 146097 + doe - 719468;
    }
}
