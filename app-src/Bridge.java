package app.monketv;

import android.app.Activity;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

/** Talks to the player the guide sits on top of. */
final class Bridge {
    private final Activity a;
    private final Field fAll, fCurrent;
    private final Method mPlay, mShowPanel, mSettings, mToggleFav, mFavs, mEpgFile;
    private final Method gName, gLogo, gTvg, gGroup, gUrl;
    private Object lastRaw;
    private int lastSize = -1;
    private List<Ch> last = Collections.emptyList();

    Bridge(Activity a) throws Exception {
        this.a = a;
        Class<?> main = Class.forName("app.streambox.MainActivity", true, a.getClassLoader());
        Class<?> ch = Class.forName("app.streambox.Channel", true, a.getClassLoader());
        fAll = main.getDeclaredField("all");
        fAll.setAccessible(true);
        fCurrent = main.getDeclaredField("current");
        fCurrent.setAccessible(true);
        mPlay = main.getDeclaredMethod("access$play", main, ch);
        mShowPanel = main.getDeclaredMethod("access$showPanel", main);
        mSettings = main.getDeclaredMethod("access$openSettings", main);
        mToggleFav = main.getDeclaredMethod("access$toggleFavorite", main, ch);
        mFavs = main.getDeclaredMethod("access$getFavorites$p", main);
        mEpgFile = main.getDeclaredMethod("access$getEpgFile", main);
        gName = ch.getMethod("getName");
        gLogo = ch.getMethod("getLogo");
        gTvg = ch.getMethod("getTvgId");
        gGroup = ch.getMethod("getGroup");
        gUrl = ch.getMethod("getUrl");
    }

    private static String str(Object o) { return o == null ? "" : o.toString(); }

    private Ch wrap(Object raw) throws Exception {
        Ch c = new Ch();
        c.raw = raw;
        c.name = str(gName.invoke(raw));
        c.logo = str(gLogo.invoke(raw));
        c.id = str(gTvg.invoke(raw));
        c.group = str(gGroup.invoke(raw));
        c.url = str(gUrl.invoke(raw));
        return c;
    }

    /** The player's channel list; the same list object is returned until it changes. */
    List<Ch> channels() {
        try {
            Object raw = fAll.get(a);
            if (!(raw instanceof List)) return last;
            List<?> l = (List<?>) raw;
            if (raw == lastRaw && l.size() == lastSize) return last;
            ArrayList<Ch> out = new ArrayList<Ch>(l.size());
            for (Object o : l) if (o != null) out.add(wrap(o));
            lastRaw = raw;
            lastSize = l.size();
            last = out;
        } catch (Throwable ignored) {
        }
        return last;
    }

    Ch current() {
        try {
            Object raw = fCurrent.get(a);
            if (raw == null) return null;
            String url = str(gUrl.invoke(raw));
            for (Ch c : channels()) if (c.url.equals(url)) return c;
            return wrap(raw);
        } catch (Throwable t) {
            return null;
        }
    }

    boolean play(Ch c) {
        try { mPlay.invoke(null, a, c.raw); return true; } catch (Throwable t) { return false; }
    }

    void showPanel() {
        try { mShowPanel.invoke(null, a); } catch (Throwable ignored) { }
    }

    void openSettings() {
        try { mSettings.invoke(null, a); } catch (Throwable ignored) { }
    }

    boolean isFav(Ch c) {
        try {
            Object f = mFavs.invoke(null, a);
            return f instanceof HashSet && ((HashSet<?>) f).contains(c.url);
        } catch (Throwable t) {
            return false;
        }
    }

    void toggleFav(Ch c) {
        try { mToggleFav.invoke(null, a, c.raw); } catch (Throwable ignored) { }
    }

    File epgFile() {
        try { return (File) mEpgFile.invoke(null, a); } catch (Throwable t) { return null; }
    }
}
