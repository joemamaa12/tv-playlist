package app.monketv;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.HashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Small picture loader with a memory cache. Call from the main thread. */
public final class Img {
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(20 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
    };
    private final HashSet<String> pending = new HashSet<String>();
    private final HashMap<String, Long> failed = new HashMap<String, Long>();
    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    private final Handler main = new Handler(Looper.getMainLooper());

    /** Returns the picture if it is ready; otherwise starts loading and runs onReady later. */
    public Bitmap get(final String url, final int maxW, final boolean alpha, final Runnable onReady) {
        if (url == null || url.length() < 8) return null;
        Bitmap b = cache.get(url);
        if (b != null) return b;
        Long bad = failed.get(url);
        if (bad != null && System.currentTimeMillis() - bad < 5 * 60000L) return null;
        if (pending.size() >= 16 || !pending.add(url)) return null;
        pool.execute(new Runnable() {
            @Override public void run() {
                Bitmap bm = null;
                try { bm = fetch(url, maxW, alpha); } catch (Throwable ignored) { }
                final Bitmap done = bm;
                main.post(new Runnable() {
                    @Override public void run() {
                        pending.remove(url);
                        if (done != null) cache.put(url, done);
                        else failed.put(url, System.currentTimeMillis());
                        if (onReady != null) onReady.run();
                    }
                });
            }
        });
        return null;
    }

    /** For tests: load now, on the calling thread. */
    public void preload(String url, int maxW, boolean alpha) {
        try {
            Bitmap b = fetch(url, maxW, alpha);
            if (b != null) cache.put(url, b);
        } catch (Throwable ignored) {
        }
    }

    private static Bitmap fetch(String url, int maxW, boolean alpha) throws Exception {
        byte[] data = null;
        for (int hop = 0; hop < 4 && data == null; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            try {
                c.setConnectTimeout(8000);
                c.setReadTimeout(10000);
                c.setInstanceFollowRedirects(true);
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) MonkeTV");
                int code = c.getResponseCode();
                if (code >= 300 && code < 400) {
                    String loc = c.getHeaderField("Location");
                    if (loc == null) return null;
                    url = new URL(new URL(url), loc).toString();
                    continue;
                }
                if (code != 200) return null;
                InputStream in = c.getInputStream();
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n, total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > 4 * 1024 * 1024) return null;
                    out.write(buf, 0, n);
                }
                in.close();
                data = out.toByteArray();
            } finally {
                c.disconnect();
            }
        }
        if (data == null) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, o);
        if (o.outWidth <= 0) return null;
        int sample = 1;
        while (o.outWidth / (sample * 2) >= maxW) sample *= 2;
        o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        o.inPreferredConfig = alpha ? Bitmap.Config.ARGB_8888 : Bitmap.Config.RGB_565;
        return BitmapFactory.decodeByteArray(data, 0, data.length, o);
    }
}
