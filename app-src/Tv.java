package app.monketv;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.Xml;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;

import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.InputStream;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Runs the grid guide and the info strip on top of the player. */
final class Tv implements GuideView.Host, StripView.Host {
    private static final int ID_ROOT = 0x7f07009c, ID_PANEL = 0x7f070094, ID_BANNER = 0x7f07002a,
        ID_SEARCH = 0x7f07009d, ID_STATUS = 0x7f0700a1;

    private final Activity a;
    private final Bridge bridge;
    private final View panel;
    private final GuideView guide;
    private final StripView strip;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private final HashSet<Integer> held = new HashSet<Integer>();
    private boolean panelAllowed, okDown, longDone, loading;
    private long loadedStamp = -1, loadedLen = -1;
    private List<Ch> lastChannels;
    // touch
    private float downX, downY;
    private boolean swallowTouch;

    static Tv create(Activity a) {
        try {
            return new Tv(a);
        } catch (Throwable t) {
            return null;
        }
    }

    private Tv(Activity a) throws Exception {
        this.a = a;
        bridge = new Bridge(a);
        panel = a.findViewById(ID_PANEL);
        ViewGroup root = (ViewGroup) a.findViewById(ID_ROOT);
        if (panel == null || root == null) throw new IllegalStateException();
        Img img = new Img();
        guide = new GuideView(a, this, img);
        strip = new StripView(a, this, guide, img);
        guide.setVisibility(View.GONE);
        strip.setVisibility(View.GONE);
        try {
            InputStream in = a.getAssets().open("logo.png");
            Bitmap b = BitmapFactory.decodeStream(in);
            in.close();
            guide.setLogo(b);
        } catch (Throwable ignored) {
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        root.addView(strip, lp);
        root.addView(guide, new FrameLayout.LayoutParams(lp));
        View banner = a.findViewById(ID_BANNER);
        if (banner != null) banner.setAlpha(0f);   // the strip replaces the old now-playing bar
        View status = a.findViewById(ID_STATUS);
        if (status != null) status.bringToFront();  // keep loading and error messages on top

        // whenever the player wants its old channel list, show the guide instead
        root.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override public void onGlobalLayout() {
                boolean shown = panel.getVisibility() == View.VISIBLE;
                if (shown && !panelAllowed) {
                    panel.setVisibility(View.GONE);
                    openGuide();
                } else if (!shown && panelAllowed) {
                    panelAllowed = false;
                }
            }
        });
        main.postDelayed(ticker, 800);
    }

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            try {
                refresh();
            } catch (Throwable ignored) {
            }
            boolean busy = guide.getVisibility() == View.VISIBLE
                && (bridge.channels().isEmpty() || loadedStamp < 0);
            main.postDelayed(this, busy ? 1500 : 15000);
        }
    };

    /** Picks up a changed channel list or a newly downloaded guide. */
    private void refresh() {
        List<Ch> ch = bridge.channels();
        if (ch != lastChannels) {
            lastChannels = ch;
            guide.setChannels(ch);
        }
        final File f = bridge.epgFile();
        if (f == null || !f.exists() || loading) return;
        final long stamp = f.lastModified(), len = f.length();
        if (stamp == loadedStamp && len == loadedLen) return;
        loading = true;
        loader.execute(new Runnable() {
            @Override public void run() {
                GuideData d = null;
                try {
                    InputStream in = GuideData.open(f);
                    try {
                        XmlPullParser xp = Xml.newPullParser();
                        xp.setInput(in, "UTF-8");
                        long now = System.currentTimeMillis();
                        d = GuideData.parse(xp, now - 2 * 3600000L, now + 26 * 3600000L);
                    } finally {
                        in.close();
                    }
                } catch (Throwable ignored) {
                }
                final GuideData done = d;
                main.post(new Runnable() {
                    @Override public void run() {
                        loading = false;
                        loadedStamp = stamp;
                        loadedLen = len;
                        if (done != null && done.channels() > 0) {
                            guide.setData(done);
                            strip.setData(done);
                        }
                    }
                });
            }
        });
    }

    private boolean guideOpen() { return guide.getVisibility() == View.VISIBLE; }

    private boolean stripOpen() { return strip.getVisibility() == View.VISIBLE; }

    @Override public void openGuide() {
        hideStrip();
        try {
            refresh();
        } catch (Throwable ignored) {
        }
        guide.setVisibility(View.VISIBLE);
        guide.open();
        main.removeCallbacks(ticker);
        main.postDelayed(ticker, 1000);
    }

    @Override public void close() {
        guide.setVisibility(View.GONE);
        guide.closed();
    }

    @Override public void hideStrip() {
        strip.setVisibility(View.GONE);
        strip.hidden();
    }

    private boolean showStrip(Ch on, long stay) {
        if (on == null) return false;
        List<Ch> list = guide.rows();
        if (GuideView.indexOf(list, on) < 0) list = bridge.channels();
        if (!strip.show(list, on, stay)) return false;
        strip.setVisibility(View.VISIBLE);
        return true;
    }

    @Override public void tune(Ch c) {
        close();
        if (bridge.play(c)) showStrip(c, 5000);
    }

    @Override public void openSearch() {
        close();
        panelAllowed = true;
        bridge.showPanel();
        main.postDelayed(new Runnable() {
            @Override public void run() {
                View s = a.findViewById(ID_SEARCH);
                if (s != null && panel.getVisibility() == View.VISIBLE) s.requestFocus();
            }
        }, 250);
    }

    @Override public void openSettings() { bridge.openSettings(); }

    @Override public boolean isFav(Ch c) { return bridge.isFav(c); }

    @Override public void toggleFav(Ch c) { bridge.toggleFav(c); }

    @Override public Ch current() { return bridge.current(); }

    private static boolean isOk(int code) {
        return code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
            || code == KeyEvent.KEYCODE_NUMPAD_ENTER;
    }

    private static boolean isNav(int code) {
        return code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
            || code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT;
    }

    /** Returns TRUE if the key was used here, null to let the player have it. */
    Boolean key(KeyEvent e) {
        final int code = e.getKeyCode();
        final boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (!down) {
            if (!held.remove(code)) return null;
            if (isOk(code) && guideOpen() && okDown && !longDone) guide.select();
            if (isOk(code)) okDown = false;
            return Boolean.TRUE;
        }
        final boolean first = e.getRepeatCount() == 0;
        if (guideOpen()) {
            if (isOk(code)) {
                if (first) { okDown = true; longDone = false; }
                else if (okDown && !longDone && e.getRepeatCount() >= 8) { longDone = true; guide.longPress(); }
            } else if (isNav(code) || code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_MENU
                    || code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || code == KeyEvent.KEYCODE_MEDIA_REWIND) {
                if (code == KeyEvent.KEYCODE_BACK && !first) { /* ignore auto-repeat */ }
                else guide.key(code);
            } else {
                return null;
            }
            held.add(code);
            return Boolean.TRUE;
        }
        if (stripOpen()) {
            if (isOk(code)) {
                if (first) strip.ok();
            } else if (isNav(code) || code == KeyEvent.KEYCODE_BACK) {
                strip.key(code);
            } else {
                return null;
            }
            held.add(code);
            return Boolean.TRUE;
        }
        if (panel.isShown()) return null;
        if (code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_CHANNEL_DOWN
                || code == KeyEvent.KEYCODE_PAGE_UP || code == KeyEvent.KEYCODE_PAGE_DOWN) {
            // the player changes channel itself; show what landed
            main.postDelayed(new Runnable() {
                @Override public void run() {
                    if (!guideOpen()) showStrip(bridge.current(), 5000);
                }
            }, 400);
            return null;
        }
        if (isOk(code) || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (first) openGuide();
            held.add(code);
            return Boolean.TRUE;
        }
        if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (first && !showStrip(bridge.current(), 9000)) openGuide();
            held.add(code);
            return Boolean.TRUE;
        }
        return null;
    }

    /**
     * Touch while just watching: a swipe up shows the info strip.
     * Returns 0 to pass the event on, 1 to cancel what was passed so far, 2 to swallow.
     */
    int touch(MotionEvent e) {
        if (guideOpen() || stripOpen() || panel.isShown()) {
            swallowTouch = false;
            return 0;
        }
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX();
                downY = e.getY();
                swallowTouch = false;
                return 0;
            case MotionEvent.ACTION_MOVE:
                if (swallowTouch) return 2;
                float dy = e.getY() - downY, dx = e.getX() - downX;
                float need = 70 * a.getResources().getDisplayMetrics().density;
                if (dy < -need && Math.abs(dy) > Math.abs(dx) * 1.3f) {
                    swallowTouch = true;
                    if (!showStrip(bridge.current(), 9000)) openGuide();
                    return 1;
                }
                return 0;
            default:
                if (swallowTouch) {
                    swallowTouch = e.getActionMasked() != MotionEvent.ACTION_UP
                        && e.getActionMasked() != MotionEvent.ACTION_CANCEL;
                    return 2;
                }
                return 0;
        }
    }
}
