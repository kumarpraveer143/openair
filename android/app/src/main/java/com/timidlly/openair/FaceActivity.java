package com.timidlly.openair;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

import com.timidlly.openair.core.Face;

/**
 * OpenAir's face over the whole screen, for the other person in a video call to see when the person shares the
 * screen there. No app may put itself in the place of the camera in another app, so this is the way that is open.
 */
public final class FaceActivity extends Activity {
    static volatile FaceActivity shown;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (!Calls.busy()) { finish(); return; }
        shown = this;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(new FaceView(this));
        WindowInsetsController c = getWindow().getInsetsController();
        if (c != null) {
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            c.hide(WindowInsets.Type.systemBars());
        }
    }

    @Override protected void onDestroy() {
        if (shown == this) shown = null;
        super.onDestroy();
    }

    static void close() { App.MAIN.post(() -> { FaceActivity a = shown; if (a != null) a.finish(); }); }

    private static final class FaceView extends View implements Face.Pen {
        private final Face face = new Face();
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG), words = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final String below, small = "AI assistant";
        private Canvas on;

        FaceView(Context c) {
            super(c);
            setBackgroundColor(c.getColor(R.color.bg));
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeCap(Paint.Cap.ROUND);
            line.setStrokeJoin(Paint.Join.ROUND);
            words.setTextAlign(Paint.Align.CENTER);
            words.setColor(c.getColor(R.color.ink));
            String owner = App.the.store.setting("my_name", "").trim();
            below = owner.isEmpty() ? "OpenAir" : "OpenAir for " + com.timidlly.openair.core.Text.clip(owner, 24);
            setContentDescription(below + ", " + small);
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), one = Math.min(w, h) / 100;
            Voice v = App.the.voice;
            face.at(SystemClock.uptimeMillis() / 1000.0, Calls.mood, v.talking(), v.level());
            on = c;
            c.save();
            // Low enough for the card of the call, which only this phone's owner should need.
            c.translate(0, h * 0.14f);
            face.draw(this, w, h * 0.62);
            c.restore();
            words.setFakeBoldText(true);
            words.setTextSize(one * 7);
            c.drawText(below, w / 2, h * 0.86f, words);
            words.setFakeBoldText(false);
            words.setTextSize(one * 5);
            c.drawText(small, w / 2, h * 0.86f + one * 8, words);
            postInvalidateOnAnimation();
        }

        private void trace(double[] p) {
            path.rewind();
            path.moveTo((float) p[0], (float) p[1]);
            for (int i = 2; i + 5 < p.length; i += 6) path.cubicTo((float) p[i], (float) p[i + 1], (float) p[i + 2], (float) p[i + 3], (float) p[i + 4], (float) p[i + 5]);
        }

        @Override public void push(double x, double y, double degrees, double scale) {
            on.save();
            on.translate((float) x, (float) y);
            on.rotate((float) degrees);
            on.scale((float) scale, (float) scale);
        }
        @Override public void pop() { on.restore(); }
        @Override public void fill(int color, double... curve) { trace(curve); path.close(); fill.setColor(color); on.drawPath(path, fill); }
        @Override public void line(int color, double width, double... curve) { trace(curve); line.setColor(color); line.setStrokeWidth((float) width); on.drawPath(path, line); }
        @Override public void oval(int color, double x, double y, double rx, double ry) { fill.setColor(color); on.drawOval((float) (x - rx), (float) (y - ry), (float) (x + rx), (float) (y + ry), fill); }
    }
}
