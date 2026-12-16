package app.monketv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Full-screen programme grid: channels down the side, time across, details at the bottom. */
public final class GuideView extends View {
    public interface Host {
        void tune(Ch c);
        void close();
        void openSearch();
        void openSettings();
        boolean isFav(Ch c);
        void toggleFav(Ch c);
        Ch current();
    }

    static final long MIN = 60000L, HALF = 30 * MIN, WIN = 120 * MIN, DAY = 24 * 60 * MIN;
    static final String ALL = "All channels", FAV = "★ Favorites";
    static final String SEARCH = "Search channels", SETTINGS = "Settings";
    static final int GOLD = 0xFFFFB300, BG = 0xF50A0C12;

    private final Host host;
    private final Img img;
    private GuideData data = new GuideData();
    private Bitmap logo;
    private List<Ch> all = Collections.emptyList();
    private final ArrayList<Ch> rows = new ArrayList<Ch>();
    private String section = ALL;
    private int focusRow, topRow, visRows = 6;
    private long focusTime, winStart;
    private boolean drawer;
    private int drawerIdx;
    private final ArrayList<String> items = new ArrayList<String>();

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rf = new RectF();
    private final Rect src = new Rect();
    private final Path path = new Path();
    private final long[] sp = new long[2];
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("h:mm a", Locale.US);
    private final SimpleDateFormat dayFmt = new SimpleDateFormat("EEE", Locale.US);
    private final Date date = new Date();
    private float s = 1f;
    // geometry from the last draw, used for touch
    private float gridLeft, gridRight, gridTop, rowH, pxPerMs, detailTop, headBottom, drawerW, itemH, itemsTop;
    private float downX, downY;
    private boolean dragging;
    private int dragTopRow;
    private long dragWin;

    private final Runnable redraw = new Runnable() {
        @Override public void run() { invalidate(); }
    };
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            invalidate();
            postDelayed(this, 30000);
        }
    };

    public GuideView(Context c, Host host, Img img) {
        super(c);
        this.host = host;
        this.img = img;
        setClickable(true);
    }

    public void setLogo(Bitmap b) { logo = b; }

    public void setData(GuideData d) {
        data = d == null ? new GuideData() : d;
        invalidate();
    }

    public void setChannels(List<Ch> list) {
        all = list == null ? Collections.<Ch>emptyList() : list;
        rebuildRows();
        invalidate();
    }

    public List<Ch> rows() { return rows; }

    /** Call when the guide is shown: starts at "now" on the channel being watched. */
    public void open() {
        long now = System.currentTimeMillis();
        winStart = floor30(now);
        focusTime = now;
        drawer = false;
        rebuildRows();
        Ch cur = host.current();
        int i = indexOf(rows, cur);
        if (i < 0 && cur != null && !ALL.equals(section)) {
            section = ALL;
            rebuildRows();
            i = indexOf(rows, cur);
        }
        focusRow = Math.max(0, i);
        topRow = Math.max(0, focusRow - 2);
        clampRows();
        removeCallbacks(tick);
        postDelayed(tick, 30000);
        invalidate();
    }

    public void closed() { removeCallbacks(tick); }

    static int indexOf(List<Ch> list, Ch c) {
        if (c == null) return -1;
        for (int i = 0; i < list.size(); i++) if (list.get(i).url.equals(c.url)) return i;
        return -1;
    }

    private void rebuildRows() {
        rows.clear();
        if (FAV.equals(section)) {
            for (Ch c : all) if (host.isFav(c)) rows.add(c);
        } else if (!ALL.equals(section)) {
            for (Ch c : all) if (section.equals(c.group)) rows.add(c);
        }
        if (rows.isEmpty()) {
            if (!ALL.equals(section)) section = ALL;
            rows.addAll(all);
        }
        clampRows();
    }

    private void clampRows() {
        int n = rows.size();
        focusRow = Math.max(0, Math.min(focusRow, n - 1));
        if (focusRow < topRow) topRow = focusRow;
        if (focusRow >= topRow + visRows) topRow = focusRow - visRows + 1;
        topRow = Math.max(0, Math.min(topRow, Math.max(0, n - visRows)));
    }

    private List<String> sections() {
        ArrayList<String> out = new ArrayList<String>();
        out.add(ALL);
        for (Ch c : all) {
            if (host.isFav(c)) { out.add(FAV); break; }
        }
        for (Ch c : all) {
            if (c.group.length() > 0 && !out.contains(c.group)) out.add(c.group);
        }
        return out;
    }

    static long floor30(long t) { return t - (t % HALF); }

    /** The entry (or an empty half-hour slot) covering time t on a channel; fills sp with its start and stop. */
    private Prog span(Ch c, long t) {
        Prog[] a = data.list(c.id);
        int j = GuideData.firstEndingAfter(a, t);
        if (j < a.length && a[j].start <= t) {
            sp[0] = a[j].start;
            sp[1] = a[j].stop;
            return a[j];
        }
        long gs = floor30(t), ge = gs + HALF;
        if (j < a.length) ge = Math.min(ge, a[j].start);
        if (j > 0) gs = Math.max(gs, a[j - 1].stop);
        sp[0] = gs;
        sp[1] = ge;
        return null;
    }

    // ---------------------------------------------------------------- input

    /** Remote keys (key-down). Returns true when used. */
    public boolean key(int code) {
        if (drawer) {
            if (code == KeyEvent.KEYCODE_DPAD_UP) drawerIdx = Math.max(0, drawerIdx - 1);
            else if (code == KeyEvent.KEYCODE_DPAD_DOWN) drawerIdx = Math.min(items.size() - 1, drawerIdx + 1);
            else if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_DPAD_RIGHT
                    || code == KeyEvent.KEYCODE_MENU) drawer = false;
            invalidate();
            return true;
        }
        long now = System.currentTimeMillis();
        long min = floor30(now);
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (focusRow > 0) focusRow--;
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (focusRow < rows.size() - 1) focusRow++;
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (!rows.isEmpty()) {
                    span(rows.get(focusRow), focusTime);
                    if (sp[1] < min + DAY) focusTime = sp[1];
                    if (focusTime >= winStart + WIN) winStart = Math.max(min, floor30(focusTime) - HALF);
                }
                break;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (rows.isEmpty()) { openDrawer(); break; }
                span(rows.get(focusRow), focusTime);
                if (sp[0] <= Math.max(now, min)) {
                    openDrawer();
                } else {
                    focusTime = Math.max(now, sp[0] - MIN);
                    if (focusTime < winStart) winStart = Math.max(min, floor30(focusTime) - HALF);
                }
                break;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                focusTime = Math.min(focusTime + 3 * 60 * MIN, min + DAY - MIN);
                winStart = Math.max(min, floor30(focusTime) - HALF);
                break;
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                focusTime = Math.max(now, focusTime - 3 * 60 * MIN);
                winStart = Math.max(min, floor30(focusTime) - HALF);
                break;
            case KeyEvent.KEYCODE_MENU:
                openDrawer();
                break;
            case KeyEvent.KEYCODE_BACK:
                host.close();
                return true;
            default:
                return false;
        }
        clampRows();
        invalidate();
        return true;
    }

    /** OK button. */
    public void select() {
        if (drawer) {
            if (drawerIdx < 0 || drawerIdx >= items.size()) return;
            String it = items.get(drawerIdx);
            drawer = false;
            if (SEARCH.equals(it)) { host.openSearch(); return; }
            if (SETTINGS.equals(it)) { host.openSettings(); return; }
            section = it;
            focusRow = 0;
            topRow = 0;
            rebuildRows();
            invalidate();
            return;
        }
        if (!rows.isEmpty()) host.tune(rows.get(focusRow));
    }

    /** Holding OK: favorite the highlighted channel. */
    public void longPress() {
        if (drawer || rows.isEmpty()) return;
        host.toggleFav(rows.get(focusRow));
        if (FAV.equals(section)) rebuildRows();
        invalidate();
    }

    private void openDrawer() {
        items.clear();
        items.addAll(sections());
        items.add(SEARCH);
        items.add(SETTINGS);
        drawerIdx = Math.max(0, items.indexOf(section));
        drawer = true;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = x;
                downY = y;
                dragging = false;
                dragTopRow = topRow;
                dragWin = winStart;
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = x - downX, dy = y - downY;
                if (!dragging && Math.hypot(dx, dy) > 24 * s) dragging = true;
                if (dragging && !drawer && rowH > 0 && pxPerMs > 0 && downY > gridTop - 60 * s && downY < detailTop) {
                    long now = System.currentTimeMillis(), min = floor30(now);
                    if (Math.abs(dy) >= Math.abs(dx)) {
                        topRow = dragTopRow - Math.round(dy / rowH);
                        topRow = Math.max(0, Math.min(topRow, Math.max(0, rows.size() - visRows)));
                        focusRow = Math.max(topRow, Math.min(focusRow, topRow + visRows - 1));
                    } else {
                        long w = floor30(dragWin - (long) (dx / pxPerMs) + HALF / 2);
                        winStart = Math.max(min, Math.min(w, min + DAY - WIN));
                        if (focusTime < winStart) focusTime = Math.max(now, winStart);
                        if (focusTime >= winStart + WIN) focusTime = winStart + WIN - MIN;
                    }
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                if (!dragging) tap(x, y);
                return true;
            default:
                return true;
        }
    }

    private void tap(float x, float y) {
        if (drawer) {
            if (x > drawerW) { drawer = false; invalidate(); return; }
            int i = (int) Math.floor((y - itemsTop) / itemH);
            if (i >= 0 && i < items.size()) { drawerIdx = i; select(); }
            return;
        }
        if (y < headBottom) { openDrawer(); invalidate(); return; }
        if (y >= detailTop) { select(); return; }
        if (y >= gridTop && rowH > 0) {
            int r = topRow + (int) ((y - gridTop) / rowH);
            if (r < 0 || r >= rows.size()) return;
            long t = x < gridLeft ? focusTime : winStart + (long) ((x - gridLeft) / pxPerMs);
            t = Math.max(t, System.currentTimeMillis());
            boolean same = r == focusRow;
            if (same && x >= gridLeft) {
                span(rows.get(r), focusTime);
                same = t >= sp[0] && t < sp[1];
            }
            if (same) { select(); return; }
            focusRow = r;
            focusTime = t;
            invalidate();
        }
    }

    // ---------------------------------------------------------------- drawing

    private void text(Canvas c, String t, float x, float y, float maxW, float size, int color, boolean bold) {
        if (t == null || maxW <= 0) return;
        tp.setTextSize(size);
        tp.setColor(color);
        tp.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        String e = fit(tp, t, maxW);
        c.drawText(e, x, y, tp);
    }

    /** Shortens text with an ellipsis so it fits the width. */
    static String fit(TextPaint tp, String t, float maxW) {
        if (tp.measureText(t) <= maxW) return t;
        float dots = tp.measureText("\u2026");
        if (maxW <= dots) return "";
        int n = tp.breakText(t, true, maxW - dots, null);
        while (n > 0 && t.charAt(n - 1) == ' ') n--;
        return n <= 0 ? "" : t.substring(0, n) + "\u2026";
    }

    private void box(Canvas c, float l, float t, float r, float b, float rad, int fill) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(fill);
        rf.set(l, t, r, b);
        c.drawRoundRect(rf, rad, rad, p);
    }

    private void ring(Canvas c, float l, float t, float r, float b, float rad, float w, int color) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(w);
        p.setColor(color);
        rf.set(l + w / 2, t + w / 2, r - w / 2, b - w / 2);
        c.drawRoundRect(rf, rad, rad, p);
        p.setStyle(Paint.Style.FILL);
    }

    /** Draws a picture inside the box; crop=true fills it, false fits it. */
    static void picture(Canvas c, Paint p, Rect src, RectF dst, Bitmap b, boolean crop) {
        float bw = b.getWidth(), bh = b.getHeight(), dw = dst.width(), dh = dst.height();
        if (bw <= 0 || bh <= 0 || dw <= 0 || dh <= 0) return;
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF);
        if (crop) {
            float k = Math.max(dw / bw, dh / bh);
            float sw = dw / k, sh = dh / k;
            src.set((int) ((bw - sw) / 2), (int) ((bh - sh) / 2), (int) ((bw + sw) / 2), (int) ((bh + sh) / 2));
            c.drawBitmap(b, src, dst, p);
        } else {
            float k = Math.min(dw / bw, dh / bh);
            float w = bw * k, h = bh * k;
            float l = dst.left + (dw - w) / 2, t = dst.top + (dh - h) / 2;
            src.set(0, 0, (int) bw, (int) bh);
            c.drawBitmap(b, src, new RectF(l, t, l + w, t + h), p);
        }
    }

    private final java.util.Calendar calA = java.util.Calendar.getInstance(), calB = java.util.Calendar.getInstance();

    private boolean sameDay(long a, long b) {
        calA.setTimeInMillis(a);
        calB.setTimeInMillis(b);
        return calA.get(java.util.Calendar.DAY_OF_YEAR) == calB.get(java.util.Calendar.DAY_OF_YEAR);
    }

    String clock(long t) {
        date.setTime(t);
        return timeFmt.format(date);
    }

    @Override protected void onDraw(Canvas c) {
        try {
            paint(c);
        } catch (Throwable ignored) {
            // never take the player down because of a drawing problem
        }
    }

    private void paint(Canvas c) {
        final int W = getWidth(), H = getHeight();
        if (W <= 0 || H <= 0) return;
        s = Math.min(W / 1920f, H / 1080f);
        final float pad = 48 * s;
        final long now = System.currentTimeMillis(), min = floor30(now);
        if (winStart < min) winStart = min;
        if (focusTime < now) focusTime = now;
        if (focusTime < winStart) focusTime = winStart;
        c.drawColor(BG);
        p.setColor(0xFFFFFFFF);

        // header
        float x = pad;
        headBottom = 104 * s;
        if (logo != null) {
            float lh = 64 * s, lw = lh * logo.getWidth() / Math.max(1, logo.getHeight());
            rf.set(x, 22 * s, x + lw, 22 * s + lh);
            picture(c, p, src, rf, logo, false);
            x += lw + 28 * s;
        }
        text(c, "Guide", x, 68 * s, 300 * s, 38 * s, 0xFFFFFFFF, true);
        tp.setTextSize(38 * s);
        tp.setTypeface(Typeface.DEFAULT_BOLD);
        x += tp.measureText("Guide") + 18 * s;
        text(c, "/  " + section, x, 68 * s, W * 0.4f, 34 * s, GOLD, false);
        String ck = clock(now);
        tp.setTextSize(32 * s);
        tp.setTypeface(Typeface.DEFAULT);
        text(c, ck, W - pad - tp.measureText(ck), 68 * s, 400 * s, 32 * s, 0xD0FFFFFF, false);

        // geometry
        final float chW = 400 * s, gap = 6 * s, ruler = 52 * s, detailH = 292 * s;
        rowH = 96 * s;
        gridLeft = pad + chW + gap;
        gridRight = W - pad;
        gridTop = headBottom + ruler;
        detailTop = H - detailH - 12 * s;
        visRows = Math.max(1, (int) ((detailTop - 10 * s - gridTop) / rowH));
        pxPerMs = (gridRight - gridLeft) / (float) WIN;
        clampRows();
        final long winEnd = winStart + WIN;

        // time ruler
        for (long t = winStart; t < winEnd; t += HALF) {
            float tx = gridLeft + (t - winStart) * pxPerMs;
            String label = clock(t);
            if (t == winStart && !sameDay(t, now)) {
                date.setTime(t);
                label = dayFmt.format(date) + " " + label;
            }
            text(c, label, tx + 8 * s, headBottom + 36 * s, 300 * s, 25 * s, 0xB0FFFFFF, false);
            box(c, tx, headBottom + 8 * s, tx + 2 * s, headBottom + ruler - 6 * s, 0, 0x33FFFFFF);
        }

        if (rows.isEmpty()) {
            text(c, "Loading channels…", gridLeft, gridTop + 80 * s, W, 34 * s, 0xB0FFFFFF, false);
        }

        // rows
        Prog focused = null;
        Ch focusedCh = null;
        long fStart = 0, fStop = 0;
        final float rad = 10 * s;
        for (int i = 0; i < visRows && topRow + i < rows.size(); i++) {
            final int r = topRow + i;
            final Ch ch = rows.get(r);
            final float top = gridTop + i * rowH, bot = top + rowH - gap;
            final boolean rowFocus = r == focusRow && !drawer;
            // channel cell
            box(c, pad, top, pad + chW, bot, rad, rowFocus ? 0x33FFB300 : 0x14FFFFFF);
            Bitmap lg = img.get(ch.logo, (int) (240 * s), true, redraw);
            float nameX = pad + 16 * s;
            if (lg != null) {
                box(c, pad + 8 * s, top + 8 * s, pad + 116 * s, bot - 8 * s, 8 * s, 0x1AFFFFFF);
                rf.set(pad + 16 * s, top + 14 * s, pad + 108 * s, bot - 14 * s);
                picture(c, p, src, rf, lg, false);
                nameX = pad + 126 * s;
            }
            float nameW = pad + chW - nameX - 12 * s;
            boolean fav = host.isFav(ch);
            if (fav) nameW -= 30 * s;
            text(c, ch.name, nameX, top + (bot - top) / 2 + 9 * s, nameW, 26 * s, 0xFFFFFFFF, rowFocus);
            if (fav) text(c, "★", pad + chW - 38 * s, top + (bot - top) / 2 + 10 * s, 40 * s, 26 * s, GOLD, false);

            // programme cells
            c.save();
            c.clipRect(gridLeft, top, gridRight, bot);
            long t = winStart;
            int guard = 0;
            while (t < winEnd && guard++ < 64) {
                Prog pr = span(ch, t);
                long a = sp[0], b = sp[1];
                if (b <= t) { t += HALF; continue; }
                float l = gridLeft + (Math.max(a, winStart) - winStart) * pxPerMs;
                float rr = gridLeft + (Math.min(b, winEnd) - winStart) * pxPerMs - gap;
                boolean isFocus = rowFocus && focusTime >= a && focusTime < b;
                boolean live = a <= now && now < b;
                if (rr - l > 2 * s) {
                    int fill = isFocus ? 0x40FFB300 : pr == null ? 0x0AFFFFFF : live ? 0x26FFFFFF : 0x14FFFFFF;
                    box(c, l, top, rr, bot, rad, fill);
                    if (isFocus) ring(c, l, top, rr, bot, rad, 3 * s, GOLD);
                    String title = pr == null ? "No information" : pr.title;
                    if (pr != null && a < winStart) title = "‹ " + title;
                    text(c, title, l + 16 * s, top + (bot - top) / 2 + 10 * s, rr - l - 28 * s, 28 * s,
                        pr == null ? 0x66FFFFFF : 0xFFFFFFFF, isFocus);
                }
                if (isFocus) {
                    focused = pr;
                    fStart = a;
                    fStop = b;
                }
                t = b;
            }
            c.restore();
            if (rowFocus) focusedCh = ch;
        }

        // "now" marker
        if (now >= winStart && now < winEnd && !rows.isEmpty()) {
            float nx = gridLeft + (now - winStart) * pxPerMs;
            float bottom = gridTop + Math.min(visRows, rows.size() - topRow) * rowH - gap;
            box(c, nx - 1.5f * s, gridTop - 6 * s, nx + 1.5f * s, bottom, 0, GOLD);
            path.reset();
            path.moveTo(nx - 9 * s, gridTop - 18 * s);
            path.lineTo(nx + 9 * s, gridTop - 18 * s);
            path.lineTo(nx, gridTop - 5 * s);
            path.close();
            p.setColor(GOLD);
            c.drawPath(path, p);
        }

        // detail strip
        if (focusedCh == null && !rows.isEmpty() && focusRow < rows.size()) {
            focusedCh = rows.get(focusRow);
            focused = span(focusedCh, focusTime);
            fStart = sp[0];
            fStop = sp[1];
        }
        if (focusedCh != null) {
            detail(c, pad, detailTop, W - pad, H - 20 * s, focusedCh, focused, fStart, fStop, now, s,
                "OK  Watch      ◀  Sections      Hold OK  ★ Favorite");
        }

        if (drawer) drawer(c, W, H);
    }

    /** Artwork, title, time, episode and description for one entry. Shared with the mini strip. */
    void detail(Canvas c, float l, float t, float r, float b, Ch ch, Prog pr, long start, long stop, long now,
                float s, String hint) {
        float artH = Math.min(b - t - 28 * s, 232 * s), artW = artH * 16 / 9;
        float artT = t + 8 * s;
        box(c, l, artT, l + artW, artT + artH, 12 * s, 0x1FFFFFFF);
        Bitmap art = pr == null ? null : img.get(pr.icon, (int) (480 * s), false, redraw);
        c.save();
        path.reset();
        rf.set(l, artT, l + artW, artT + artH);
        path.addRoundRect(rf, 12 * s, 12 * s, Path.Direction.CW);
        c.clipPath(path);
        if (art != null) {
            p.setColor(0xFFFFFFFF);
            picture(c, p, src, rf, art, true);
        } else {
            Bitmap lg = img.get(ch.logo, (int) (240 * s), true, redraw);
            if (lg != null) {
                rf.set(l + artW * 0.25f, artT + artH * 0.22f, l + artW * 0.75f, artT + artH * 0.78f);
                p.setColor(0xFFFFFFFF);
                picture(c, p, src, rf, lg, false);
            }
        }
        c.restore();

        float x = l + artW + 36 * s, w = r - x;
        String title = pr == null ? ch.name : pr.title;
        text(c, title, x, artT + 44 * s, w, 44 * s, 0xFFFFFFFF, true);
        StringBuilder meta = new StringBuilder();
        if (pr != null) meta.append(clock(start)).append(" – ").append(clock(stop)).append("   ·   ");
        meta.append(ch.name);
        if (pr != null && pr.ep.length() > 0) meta.append("   ·   ").append(pr.ep);
        if (pr != null && pr.sub.length() > 0) meta.append("   ·   ").append(pr.sub);
        text(c, meta.toString(), x, artT + 88 * s, w, 27 * s, GOLD, false);
        float y = artT + 104 * s;
        if (pr != null && start <= now && now < stop) {
            float bw = Math.min(w, 420 * s);
            box(c, x, y, x + bw, y + 6 * s, 3 * s, 0x33FFFFFF);
            box(c, x, y, x + bw * (now - start) / (float) Math.max(1, stop - start), y + 6 * s, 3 * s, GOLD);
            y += 18 * s;
        } else {
            y += 4 * s;
        }
        String desc = pr == null ? "No guide information for this time." : pr.desc.length() > 0 ? pr.desc : "";
        if (desc.length() > 0 && w > 80 * s) {
            tp.setTextSize(27 * s);
            tp.setColor(0xD9FFFFFF);
            tp.setTypeface(Typeface.DEFAULT);
            int maxLines = Math.max(1, (int) ((b - 34 * s - y) / (27 * s * 1.25f)));
            maxLines = Math.min(maxLines, 3);
            StaticLayout sl = new StaticLayout(desc, tp, (int) w, Layout.Alignment.ALIGN_NORMAL, 1.2f, 0f, false);
            if (sl.getLineCount() > maxLines) {
                int end = Math.max(1, sl.getLineEnd(maxLines - 1) - 2);
                desc = desc.substring(0, Math.min(end, desc.length())).trim() + "…";
                sl = new StaticLayout(desc, tp, (int) w, Layout.Alignment.ALIGN_NORMAL, 1.2f, 0f, false);
            }
            c.save();
            c.translate(x, y);
            int lines = Math.min(sl.getLineCount(), maxLines);
            c.clipRect(0, 0, w, sl.getLineBottom(lines - 1));
            sl.draw(c);
            c.restore();
        }
        if (hint != null) {
            tp.setTextSize(21 * s);
            tp.setTypeface(Typeface.DEFAULT);
            float hw = tp.measureText(hint);
            text(c, hint, r - hw, b - 2 * s, hw + 4 * s, 21 * s, 0x80FFFFFF, false);
        }
    }

    private void drawer(Canvas c, int W, int H) {
        c.drawColor(0x99000000);
        drawerW = 460 * s;
        itemH = 74 * s;
        itemsTop = 120 * s;
        box(c, 0, 0, drawerW, H, 0, 0xFF141822);
        text(c, "SECTIONS", 48 * s, 84 * s, drawerW, 24 * s, 0x99FFFFFF, true);
        for (int i = 0; i < items.size(); i++) {
            String it = items.get(i);
            float top = itemsTop + i * itemH;
            boolean f = i == drawerIdx;
            boolean extra = SEARCH.equals(it) || SETTINGS.equals(it);
            if (extra && SEARCH.equals(it)) box(c, 40 * s, top - 3 * s, drawerW - 40 * s, top - 1 * s, 0, 0x22FFFFFF);
            if (f) {
                box(c, 28 * s, top + 4 * s, drawerW - 28 * s, top + itemH - 4 * s, 12 * s, 0x40FFB300);
                ring(c, 28 * s, top + 4 * s, drawerW - 28 * s, top + itemH - 4 * s, 12 * s, 3 * s, GOLD);
            }
            boolean cur = it.equals(section);
            String label = SEARCH.equals(it) ? "🔍  " + it : SETTINGS.equals(it) ? "⚙  " + it : it;
            text(c, label, 52 * s, top + itemH / 2 + 11 * s, drawerW - 130 * s, 30 * s,
                cur ? GOLD : extra ? 0xCCFFFFFF : 0xFFFFFFFF, f || cur);
            if (cur) box(c, drawerW - 70 * s, top + itemH / 2 - 6 * s, drawerW - 58 * s, top + itemH / 2 + 6 * s, 6 * s, GOLD);
        }
    }
}
