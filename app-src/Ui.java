package app.monketv;

import android.app.Activity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/** Keeps the sections list tucked away until it is asked for. */
public final class Ui {
    private static final int ID_CHANNELS = 0x7f070034;
    private static final int ID_GROUPS = 0x7f070076;
    private static final int ID_PANEL = 0x7f070094;
    private static final int ID_SEARCH = 0x7f07009d;

    private Ui() {}

    public static void attach(final Activity a) {
        try {
            final View channels = a.findViewById(ID_CHANNELS);
            final View groups = a.findViewById(ID_GROUPS);
            final View panel = a.findViewById(ID_PANEL);
            final View search = a.findViewById(ID_SEARCH);
            if (channels == null || groups == null || panel == null || search == null) return;
            final View side = (View) groups.getParent();
            final View button = ((ViewGroup) search.getParent()).getChildAt(1);

            final Runnable open = new Runnable() {
                @Override public void run() {
                    side.setVisibility(View.VISIBLE);
                    side.post(new Runnable() {
                        @Override public void run() {
                            if (!groups.requestFocus()) side.requestFocus();
                        }
                    });
                }
            };
            final Runnable close = new Runnable() {
                @Override public void run() {
                    if (side.getVisibility() != View.VISIBLE) return;
                    View f = a.getCurrentFocus();
                    if (f != null && inside(f, side)) channels.requestFocus();
                    side.setVisibility(View.GONE);
                }
            };
            button.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (side.getVisibility() == View.VISIBLE) close.run(); else open.run();
                }
            });
            // remote: as soon as focus leaves the sections list, hide it again
            panel.getViewTreeObserver().addOnGlobalFocusChangeListener(
                new ViewTreeObserver.OnGlobalFocusChangeListener() {
                    @Override public void onGlobalFocusChanged(View old, View now) {
                        if (now != null && now != button && side.getVisibility() == View.VISIBLE
                                && !inside(now, side)) {
                            side.setVisibility(View.GONE);
                        }
                    }
                });

            final Tv tv = Tv.create(a);
            final Window w = a.getWindow();
            final Window.Callback orig = w.getCallback();
            final boolean[] eatBackUp = {false};
            InvocationHandler h = new InvocationHandler() {
                @Override public Object invoke(Object proxy, Method m, Object[] args) throws Throwable {
                    String name = m.getName();
                    try {
                        if (tv != null && "dispatchKeyEvent".equals(name)) {
                            Boolean used = tv.key((KeyEvent) args[0]);
                            if (used != null) return used;
                        } else if (tv != null && "dispatchTouchEvent".equals(name)) {
                            MotionEvent e = (MotionEvent) args[0];
                            int r = tv.touch(e);
                            if (r == 2) return true;
                            if (r == 1) {
                                MotionEvent cancel = MotionEvent.obtain(e);
                                cancel.setAction(MotionEvent.ACTION_CANCEL);
                                try { m.invoke(orig, cancel); } finally { cancel.recycle(); }
                                return true;
                            }
                        }
                        if ("dispatchKeyEvent".equals(name) && panel.isShown()) {
                            KeyEvent e = (KeyEvent) args[0];
                            int code = e.getKeyCode();
                            boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
                            View f = a.getCurrentFocus();
                            boolean sideOpen = side.getVisibility() == View.VISIBLE;
                            if (!sideOpen && down && code == KeyEvent.KEYCODE_DPAD_LEFT && f != null
                                    && (f == button || inside(f, channels))) {
                                open.run();
                                return true;
                            }
                            if (sideOpen && code == KeyEvent.KEYCODE_BACK) {
                                if (down) { close.run(); eatBackUp[0] = true; }
                                return true;
                            }
                            if (code == KeyEvent.KEYCODE_BACK && !down && eatBackUp[0]) {
                                eatBackUp[0] = false;
                                return true;
                            }
                            boolean ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                                    || code == KeyEvent.KEYCODE_NUMPAD_ENTER;
                            if (sideOpen && ok && !down && f != null && inside(f, groups)) {
                                Object r = m.invoke(orig, args);
                                // a section was picked: jump back to the channel list
                                side.postDelayed(close, 120);
                                return r;
                            }
                        } else if ("dispatchTouchEvent".equals(name)) {
                            MotionEvent e = (MotionEvent) args[0];
                            if (e.getActionMasked() == MotionEvent.ACTION_UP
                                    && side.getVisibility() == View.VISIBLE && !hit(button, e)) {
                                Object r = m.invoke(orig, args);
                                side.postDelayed(close, 180);
                                return r;
                            }
                        }
                        return m.invoke(orig, args);
                    } catch (InvocationTargetException ex) {
                        throw ex.getCause() != null ? ex.getCause() : ex;
                    }
                }
            };
            w.setCallback((Window.Callback) Proxy.newProxyInstance(
                Window.Callback.class.getClassLoader(), new Class<?>[] {Window.Callback.class}, h));
        } catch (Throwable ignored) {
            // the player still works with the sections list simply left as it is
        }
    }

    private static boolean inside(View v, View parent) {
        for (Object p = v; p instanceof View; p = ((View) p).getParent()) {
            if (p == parent) return true;
        }
        return false;
    }

    private static boolean hit(View v, MotionEvent e) {
        int[] xy = new int[2];
        v.getLocationOnScreen(xy);
        float x = e.getRawX(), y = e.getRawY();
        return x >= xy[0] && x <= xy[0] + v.getWidth() && y >= xy[1] && y <= xy[1] + v.getHeight();
    }
}
