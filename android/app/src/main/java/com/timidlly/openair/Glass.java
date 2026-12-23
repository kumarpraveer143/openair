package com.timidlly.openair;

import android.animation.ValueAnimator;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;

/**
 * A see-through surface with a light edge, like a drop of clear glass. On Android 12 and later what is behind it is
 * softly blurred. Where the phone does not blur, it is less see-through, so words on it are always easy to read.
 */
final class Glass extends Drawable {
    static final int SOLID = 0, TINT = 1, BLUR = 2;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), shine = new Paint(Paint.ANTI_ALIAS_FLAG), rim = new Paint(Paint.ANTI_ALIAS_FLAG), seam = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path shape = new Path(), edge = new Path(), outer = new Path();
    private final int color, level;
    private final boolean dark, sheet;
    private final float line;
    final float radius;

    /** sheet has round corners only at the top, because it stands on the lower edge of the screen. */
    Glass(Context c, float radius, boolean sheet) {
        this.radius = radius;
        this.sheet = sheet;
        color = c.getColor(R.color.surface);
        level = level(c);
        dark = Color.luminance(color) < 0.5f;
        line = Math.max(1, c.getResources().getDisplayMetrics().density);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(line);
        seam.setStyle(Paint.Style.STROKE);
        seam.setStrokeWidth(line);
        // A light surface on a white page needs an edge of its own.
        seam.setColor(clear(Color.BLACK, dark ? 0 : 0.18f));
    }

    /** What this phone can and should show right now. */
    static int level(Context c) {
        // The person can switch the look off, and Android's own high contrast text asks for plain surfaces too.
        if (!App.the.flag("glass", true) || Settings.Secure.getInt(c.getContentResolver(), "high_text_contrast_enabled", 0) == 1) return SOLID;
        return Build.VERSION.SDK_INT >= 31 && c.getSystemService(WindowManager.class).isCrossWindowBlurEnabled() ? BLUR : TINT;
    }

    static boolean moves() { return ValueAnimator.areAnimatorsEnabled(); }

    private static int clear(int color, float alpha) { return Color.argb(Math.round(255 * alpha), Color.red(color), Color.green(color), Color.blue(color)); }

    @Override protected void onBoundsChange(Rect b) {
        // These keep the smallest text at a contrast of 4.5 or more, even over pure black or pure white.
        float a = level == SOLID ? 1 : level == TINT ? 0.9f : 0.75f;
        float low = sheet ? 0 : radius;
        float[] corners = {radius, radius, radius, radius, low, low, low, low};
        shape.reset();
        shape.addRoundRect(new RectF(b), corners, Path.Direction.CW);
        RectF in = new RectF(b);
        in.inset(line / 2, line / 2);
        outer.reset();
        outer.addRoundRect(in, corners, Path.Direction.CW);
        if (!dark) in.inset(line, line);
        edge.reset();
        edge.addRoundRect(in, corners, Path.Direction.CW);
        fill.setColor(clear(color, a));
        int light = Color.WHITE;
        // Light falls on the upper edge and comes out again at the lower one.
        shine.setShader(level == SOLID ? null : new LinearGradient(0, b.top, 0, b.bottom, new int[] {clear(light, dark ? 0.08f : 0.35f), clear(light, 0), clear(light, dark ? 0.02f : 0.12f)}, new float[] {0, 0.45f, 1}, Shader.TileMode.CLAMP));
        rim.setShader(new LinearGradient(b.left, b.top, b.right, b.bottom, level == SOLID ? new int[] {clear(light, dark ? 0.2f : 0), clear(light, dark ? 0.2f : 0), clear(light, dark ? 0.2f : 0)}
                : new int[] {clear(light, dark ? 0.55f : 0.95f), clear(light, dark ? 0.1f : 0.35f), clear(light, dark ? 0.35f : 0.8f)}, new float[] {0, 0.5f, 1}, Shader.TileMode.CLAMP));
    }

    @Override public void draw(Canvas c) {
        c.drawPath(shape, fill);
        if (shine.getShader() != null) c.drawPath(shape, shine);
        c.drawPath(outer, seam);
        c.drawPath(edge, rim);
    }

    /** Android cuts the blur to this. */
    @Override public void getOutline(Outline o) { o.setRoundRect(getBounds(), radius); o.setAlpha(0); }
    @Override public void setAlpha(int a) { fill.setAlpha(a); }
    @Override public void setColorFilter(ColorFilter f) { fill.setColorFilter(f); }
    @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }

    /**
     * Android blurs only behind a real window, not behind a plain view. So a surface that floats over other apps is put
     * in a window's frame, which is never shown as a dialog and only lends the blur. Without blur the view stays as it is.
     */
    static View framed(Context c, View v) {
        if (Build.VERSION.SDK_INT < 31 || !(v.getBackground() instanceof Glass) || ((Glass) v.getBackground()).level != BLUR) return v;
        Drawable was = v.getBackground();
        try {
            Dialog d = new Dialog(c, R.style.Glass);
            Window w = d.getWindow();
            v.setBackground(null);
            w.setBackgroundDrawable(was);
            w.setBackgroundBlurRadius(Math.min(90, Math.round(26 * c.getResources().getDisplayMetrics().density)));
            d.setContentView(v, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            View frame = w.getDecorView();
            frame.setPadding(0, 0, 0, 0);
            // A touch next to the surface is told to the frame only.
            frame.setOnTouchListener((f, e) -> e.getActionMasked() == android.view.MotionEvent.ACTION_OUTSIDE && v.dispatchTouchEvent(e));
            return frame;
        } catch (RuntimeException e) {
            App.WORK.execute(() -> App.the.store.addProblem("inside", com.timidlly.openair.core.Store.where(e)));
            if (v.getParent() instanceof ViewGroup) ((ViewGroup) v.getParent()).removeView(v);
            v.setBackground(was);
            return v;
        }
    }
}
