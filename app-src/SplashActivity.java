package app.monketv;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Movie;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/** Plays the loading animation once, then opens the player. Any key skips it. */
public class SplashActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean done;
    private final Runnable go = new Runnable() {
        @Override public void run() { openPlayer(); }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        refreshAfterUpdate();
        long wait = 1200;
        try {
            InputStream in = getAssets().open("splash.gif");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            byte[] data = out.toByteArray();
            Movie movie = Movie.decodeByteArray(data, 0, data.length);
            if (movie != null && movie.width() > 0) {
                setContentView(new GifView(this, movie));
                int d = movie.duration();
                wait = d <= 0 ? 2500 : Math.min(Math.max(d, 1500), 6000);
            }
        } catch (Throwable ignored) {
            // no animation: go straight to the player after a short pause
        }
        handler.postDelayed(go, wait);
    }

    /** After an app update, fetch the playlist and guide again right away. */
    private void refreshAfterUpdate() {
        try {
            android.content.SharedPreferences p = getSharedPreferences("streambox", MODE_PRIVATE);
            if (p.getInt("monke_ver", 0) < 3) {
                p.edit().putLong("m3u_time", 0L).putLong("epg_time", 0L).putInt("monke_ver", 3).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    private void openPlayer() {
        if (done) return;
        done = true;
        handler.removeCallbacks(go);
        Intent i = new Intent();
        i.setClassName(this, "app.streambox.MainActivity");
        startActivity(i);
        finish();
        overridePendingTransition(0, 0);
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) return super.onKeyDown(keyCode, event);
        openPlayer();
        return true;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        openPlayer();
        return true;
    }

    @Override protected void onDestroy() {
        handler.removeCallbacks(go);
        super.onDestroy();
    }

    private static final class GifView extends View {
        private final Movie movie;
        private long start;

        GifView(Context c, Movie m) {
            super(c);
            movie = m;
            setBackgroundColor(Color.BLACK);
            setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        }

        @Override protected void onDraw(Canvas canvas) {
            long now = SystemClock.uptimeMillis();
            if (start == 0) start = now;
            int dur = movie.duration() <= 0 ? 1000 : movie.duration();
            // play once and hold the last frame
            int t = (int) Math.min(now - start, dur - 1);
            movie.setTime(t);
            float scale = Math.min(getWidth() / (float) movie.width(), getHeight() / (float) movie.height());
            float dx = (getWidth() - movie.width() * scale) / 2f;
            float dy = (getHeight() - movie.height() * scale) / 2f;
            canvas.save();
            canvas.translate(dx, dy);
            canvas.scale(scale, scale);
            movie.draw(canvas, 0, 0);
            canvas.restore();
            if (now - start < dur) postInvalidateOnAnimation();
        }
    }
}
