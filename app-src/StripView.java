package app.monketv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import java.util.Collections;
import java.util.List;

/** Info strip over the video: what is on, with artwork, and a way to peek at other channels. */
public final class StripView extends View {
    public interface Host {
        void tune(Ch c);
        void openGuide();
        void hideStrip();
        Ch current();
    }

    private final Host host;
    private final GuideView painter;   // shares the detail drawing
    private final Img img;
    private GuideData data = new GuideData();
    private List<Ch> list = Collections.emptyList();
    private int idx;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rf = new RectF();
    private final Rect src = new Rect();
    private float stripTop, downY;
    private final Runnable redraw = new Runnable() {
        @Override public void run() { invalidate(); }
    };
    private final Runnable autoHide = new Runnable() {
        @Override public void run() { host.hideStrip(); }
    };

    public StripView(Context c, Host host, GuideView painter, Img img) {
        super(c);
        this.host = host;
        this.painter = painter;
        this.img = img;
    }

    public void setData(GuideData d) {
        data = d == null ? new GuideData() : d;
        invalidate();
    }

    /** Shows the strip on the given channel; false if there is nothing to show. */
    public boolean show(List<Ch> channels, Ch on, long stayMs) {
        list = channels == null ? Collections.<Ch>emptyList() : channels;
        int i = GuideView.indexOf(list, on);
        if (i < 0) return false;
        idx = i;
        stay(stayMs);
        invalidate();
        return true;
    }

    private void stay(long ms) {
        removeCallbacks(autoHide);
        postDelayed(autoHide, ms);
    }

    public void hidden() { removeCallbacks(autoHide); }

    private Ch shown() { return idx >= 0 && idx < list.size() ? list.get(idx) : null; }

    public boolean key(int code) {
        if (list.isEmpty()) return false;
        if (code == KeyEvent.KEYCODE_DPAD_UP) idx = (idx + 1) % list.size();
        else if (code == KeyEvent.KEYCODE_DPAD_DOWN) idx = (idx - 1 + list.size()) % list.size();
        else if (code == KeyEvent.KEYCODE_DPAD_RIGHT) { host.openGuide(); return true; }
        else if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_DPAD_LEFT) { host.hideStrip(); return true; }
        else return false;
        stay(9000);
        invalidate();
        return true;
    }

    public void ok() {
        Ch c = shown(), cur = host.current();
        if (c == null) return;
        if (cur != null && cur.url.equals(c.url)) host.openGuide();
        else host.tune(c);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downY = e.getY();
                return true;
            case MotionEvent.ACTION_UP: {
                float dy = e.getY() - downY;
                if (dy > 60 * getHeight() / 1080f) host.hideStrip();
                else if (Math.abs(dy) < 30 * getHeight() / 1080f) {
                    if (e.getY() >= stripTop) ok(); else host.hideStrip();
                }
                return true;
            }
            default:
                return true;
        }
    }

    @Override protected void onDraw(Canvas c) {
        try {
            paint(c);
        } catch (Throwable ignored) {
        }
    }

    private void paint(Canvas c) {
        final int W = getWidth(), H = getHeight();
        Ch ch = shown();
        if (W <= 0 || H <= 0 || ch == null) return;
        final float s = Math.min(W / 1920f, H / 1080f), pad = 48 * s;
        final long now = System.currentTimeMillis();
        stripTop = H - 420 * s;
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF);
        p.setShader(new LinearGradient(0, stripTop, 0, H, new int[] {0x00000000, 0xEB000000, 0xFA000000},
            new float[] {0f, 0.32f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, stripTop, W, H, p);
        p.setShader(null);

        Prog[] a = data.list(ch.id);
        int i = GuideData.firstEndingAfter(a, now);
        Prog pr = i < a.length && a[i].start <= now ? a[i] : null;
        Prog next = pr != null ? (i + 1 < a.length ? a[i + 1] : null) : (i < a.length ? a[i] : null);

        float nextW = next == null ? 0 : 440 * s;
        float top = H - 300 * s;
        Ch cur = host.current();
        boolean other = cur == null || !cur.url.equals(ch.url);
        painter.detail(c, pad, top, W - pad - nextW - (nextW > 0 ? 40 * s : 0), H - 22 * s, ch, pr,
            pr == null ? 0 : pr.start, pr == null ? 0 : pr.stop, now, s, null);

        if (next != null) {
            float x = W - pad - nextW;
            p.setColor(0x33FFFFFF);
            c.drawRect(x - 22 * s, top + 14 * s, x - 20 * s, top + 220 * s, p);
            line(c, "UP NEXT", x, top + 44 * s, nextW, 22 * s, 0x99FFFFFF, true);
            line(c, next.title, x, top + 92 * s, nextW, 32 * s, 0xFFFFFFFF, true);
            line(c, painter.clock(next.start) + " – " + painter.clock(next.stop), x, top + 132 * s, nextW,
                25 * s, GuideView.GOLD, false);
            if (next.ep.length() > 0 || next.sub.length() > 0) {
                line(c, (next.ep + "  " + next.sub).trim(), x, top + 168 * s, nextW, 24 * s, 0xB0FFFFFF, false);
            }
        }
        String hint = (other ? "OK  Watch this channel" : "OK  Guide") + "      ▲▼  Other channels      ▶  Guide";
        tp.setTextSize(21 * s);
        tp.setTypeface(Typeface.DEFAULT);
        float hw = tp.measureText(hint);
        line(c, hint, W - pad - hw, H - 24 * s, hw + 4 * s, 21 * s, 0x99FFFFFF, false);
        if (other) {
            String tag = "PREVIEW";
            tp.setTextSize(20 * s);
            tp.setTypeface(Typeface.DEFAULT_BOLD);
            float tw = tp.measureText(tag) + 28 * s;
            p.setColor(GuideView.GOLD);
            rf.set(pad, top - 40 * s, pad + tw, top - 6 * s);
            c.drawRoundRect(rf, 8 * s, 8 * s, p);
            line(c, tag, pad + 14 * s, top - 15 * s, tw, 20 * s, 0xFF000000, true);
        }
    }

    private void line(Canvas c, String t, float x, float y, float maxW, float size, int color, boolean bold) {
        if (t == null || maxW <= 0) return;
        tp.setTextSize(size);
        tp.setColor(color);
        tp.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        c.drawText(GuideView.fit(tp, t, maxW), x, y, tp);
    }
}
