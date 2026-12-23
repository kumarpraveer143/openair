package com.timidlly.openair;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.timidlly.openair.core.Instant;
import com.timidlly.openair.core.SafetyGate;
import com.timidlly.openair.core.Text;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Everything OpenAir draws over other apps: the floating button with its own mark, the bar with Take control
 * and Stop, the plan, a mark for every touch, and the card with the answer. All of it is only touched from the
 * main thread, and each window has exactly one field here, so there is never a second one of anything.
 */
@SuppressLint({"ViewConstructor", "SetTextI18n"})
final class Leaf {
    private static Context context;
    private static WindowManager wm;
    private static float dp = 1;

    private static LeafView leaf;
    private static WindowManager.LayoutParams leafAt;
    private static int homeX = -1, homeY = -1;

    private static LinearLayout bar, plan;
    private static WindowManager.LayoutParams barAt, planAt;
    private static TextView caption, stepNow;
    private static Button control;
    private static int barHeight, planHeight;

    private static Marks marks;
    private static View lock;
    private static WindowManager.LayoutParams lockAt;
    private static View card, question;
    private static TextView heard;

    // What the bar and the plan say.
    private static volatile boolean working;
    private static String agent = "", now = "";
    private static boolean thinking, held, veiled;
    private static List<String> steps = Collections.emptyList();
    private static int done;

    // What the card says.
    private static String cardHead = "", cardText = "";
    private static boolean listening, listeningAlone, cardBrief, small;
    private static int silent;
    /** The person is in a spoken conversation: OpenAir answers aloud and listens again until they end it. */
    private static boolean talking;
    /** Words heard with little certainty. They wait for a yes. */
    private static String unsure = "", spoken = "";
    private static final Runnable HIDE_CARD = Leaf::dropCard;

    private Leaf() {}

    static boolean isWorking() { return working; }

    private static void ui(Runnable r) {
        App.MAIN.post(() -> {
            if (wm == null) return;
            try { r.run(); } catch (WindowManager.BadTokenException | IllegalArgumentException e) { /* the service just went away */ }
        });
    }

    /** Runs on the main thread and waits a moment for it. */
    private static void uiWait(Runnable r) {
        if (wm == null) return;
        CountDownLatch ready = new CountDownLatch(1);
        ui(() -> { try { r.run(); } finally { ready.countDown(); } });
        try { ready.await(300, TimeUnit.MILLISECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private static int px(float v) { return Math.round(v * dp); }
    private static int color(int id) { return context.getColor(id); }

    // ---- windows ----

    private static WindowManager.LayoutParams params(int w, int h, boolean touch) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | (touch ? 0 : WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE), PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.START;
        // Without these two, Android moves the window away from a notch or a bar, and a mark is not where the touch is.
        p.setFitInsetsTypes(0);
        p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        p.setTitle("OpenAir");
        return p;
    }

    /** A glass surface sits in a frame of its own, and that frame is what Android knows as the window. */
    private static final java.util.Map<View, View> FRAMES = new java.util.IdentityHashMap<>();

    private static View frame(View v) { View f = FRAMES.get(v); return f == null ? v : f; }

    private static void put(View v, WindowManager.LayoutParams p) {
        View f = Glass.framed(context, v);
        wm.addView(f, p);
        if (f != v) FRAMES.put(v, f);
    }

    /** Lets a new surface flow in. The bar with Stop only fades, so its buttons are never on the move. */
    private static void appear(View v, boolean still) {
        if (!Glass.moves()) return;
        View f = frame(v);
        f.setAlpha(0);
        if (!still) { v.setScaleX(0.94f); v.setScaleY(0.94f); v.animate().scaleX(1).scaleY(1).setDuration(320).setInterpolator(new android.view.animation.OvershootInterpolator(1.4f)); }
        f.animate().alpha(1).setDuration(still ? 120 : 160);
    }

    private static void move(View v, WindowManager.LayoutParams p) {
        if (v != null) try { wm.updateViewLayout(frame(v), p); } catch (IllegalArgumentException e) { /* it is not there any more */ }
    }

    /** Takes a window away even when it was added a moment ago and has not been drawn yet. */
    private static void drop(View v) {
        if (v == null) return;
        View f = frame(v);
        FRAMES.remove(v);
        if (wm != null) try { wm.removeViewImmediate(f); } catch (IllegalArgumentException e) { /* it was not there */ }
    }

    private static Point size() {
        Rect b = wm.getMaximumWindowMetrics().getBounds();
        return new Point(b.width(), b.height());
    }

    /** What the status bar, the navigation bar and a notch take up. */
    private static Insets edges() {
        Insets i = Insets.NONE;
        try {
            i = wm.getMaximumWindowMetrics().getWindowInsets().getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        } catch (RuntimeException e) { /* some phones do not tell a service */ }
        return Insets.of(i.left, Math.max(i.top, px(28)), i.right, Math.max(i.bottom, px(20)));
    }

    // ---- coming and going ----

    static void attach(Hands h) {
        App.MAIN.post(() -> {
            clearAll();
            context = h;
            wm = h.getSystemService(WindowManager.class);
            dp = h.getResources().getDisplayMetrics().density;
            veiled = false;
            watchBlur(h);
            try { addLock(); addButton(); } catch (WindowManager.BadTokenException e) { /* the service just went away */ }
        });
    }

    private static java.util.function.Consumer<Boolean> blurWatch;

    /** Android stops all blur to save the battery, for example. The surfaces then have to become less see-through at once. */
    private static void watchBlur(Hands h) {
        if (android.os.Build.VERSION.SDK_INT < 31 || blurWatch != null) return;
        boolean[] first = {true};
        blurWatch = on -> { if (first[0]) first[0] = false; else turned(); };
        try { wm.addCrossWindowBlurEnabledListener(h.getMainExecutor(), blurWatch); } catch (RuntimeException e) { blurWatch = null; }
    }

    private static void forgetBlur() {
        if (android.os.Build.VERSION.SDK_INT >= 31 && blurWatch != null && wm != null) wm.removeCrossWindowBlurEnabledListener(blurWatch);
        blurWatch = null;
    }

    static void detach() { App.MAIN.post(() -> { clearAll(); forgetBlur(); wm = null; }); }

    private static void clearAll() {
        working = held = false;
        if (listening) App.the.voice.stopListening();
        listening = false;
        for (View v : new View[] {lock, leaf, bar, plan, marks, card, question, callCard}) drop(v);
        lock = null;
        locked = asking = opened = false;
        callCard = null;
        callButtons = "";
        leaf = null;
        bar = plan = null;
        marks = null;
        card = question = null;
        steps = Collections.emptyList();
        talking = typing = false;
        questionHear = null;
        questionLine = null;
    }

    static void visible(boolean on) { ui(() -> { if (on) addButton(); else { drop(leaf); leaf = null; } }); }

    private static void addButton() {
        if (leaf != null || App.the.flag("leaf_off", false)) return;
        leaf = new LeafView(context);
        leafAt = params(px(60), px(60), true);
        Point s = size();
        if (homeX < 0) {
            homeX = s.x - px(62);
            homeY = s.y * 55 / 100;
            String[] was = App.the.store.setting("leaf_at", "").split(",");
            if (was.length == 2) try {
                homeX = was[0].equals("left") ? px(2) : homeX;
                homeY = s.y * Integer.parseInt(was[1]) / 1000;
            } catch (NumberFormatException e) { /* the usual place */ }
        }
        homeY = Math.max(edges().top, Math.min(homeY, s.y - px(120)));
        leafAt.x = homeX;
        leafAt.y = homeY;
        leaf.setOnTouchListener(new Drag());
        leaf.busy(working && !held);
        put(leaf, leafAt);
    }

    /** The phone was turned, or light and dark changed. */
    static void turned() {
        ui(() -> {
            dp = context.getResources().getDisplayMetrics().density;
            Point s = size();
            homeX = homeX > px(40) ? s.x - px(62) : px(2);
            drop(leaf);
            leaf = null;
            addButton();
            drop(bar);
            drop(plan);
            bar = plan = null;
            if (working) stage();
            if (card != null) drawCard(0);
        });
    }

    static void changed() { ui(() -> { if (leaf != null) leaf.invalidate(); }); }

    /** Nothing private stays on the lock screen. */
    static void screen(boolean on) {
        ui(() -> {
            veiled = !on || context.getSystemService(KeyguardManager.class).isKeyguardLocked();
            if (!on && !working) endTalk();
            if (card != null) frame(card).setVisibility(veiled ? View.GONE : View.VISIBLE);
            if (working) stage(); else locking();
        });
    }

    // ---- the lock on the person's touches ----

    private static volatile boolean locked;
    /** The model needs the person, so they can use the phone until they have answered. */
    private static boolean asking;
    /** OpenAir's own finger is on its way through the lock. */
    private static boolean opened;
    private static int[] spots = {};
    private static volatile int hit;
    /** Another agent does not say when it is finished, so its lock ends when it is quiet. */
    private static boolean quietAgent;
    /** This phone does not let OpenAir read the screen under the lock, so there is none. */
    private static volatile boolean noLock;
    private static long nudged;

    /**
     * While OpenAir works, touches on the screen do nothing until the person touches Take control. This window lies under
     * the button, the bar and the questions, because it is there first, and it takes no room when nothing is locked.
     * Android keeps its own swipes for back and home, and no app can take those away.
     */
    @SuppressLint("ClickableViewAccessibility")
    private static void addLock() {
        lock = new View(context);
        lock.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        lockAt = params(1, 1, false);
        lock.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() != MotionEvent.ACTION_DOWN) return true;
            if (opened && spots.length > 1 && Math.abs(e.getRawX() - spots[0]) < 3 && Math.abs(e.getRawY() - spots[1]) < 3) { hit++; return true; }
            if (!locked) return true;
            // The phone rings: whoever touches it then wants to answer.
            if (context.getSystemService(AudioManager.class).getMode() != AudioManager.MODE_NORMAL) { App.the.runner.hold(true); return true; }
            nudged = SystemClock.uptimeMillis();
            stage();
            App.MAIN.postDelayed(() -> { if (wm != null && working) stage(); }, 2100);
            return true;
        });
        put(lock, lockAt);
    }

    /** Brings the lock in line with what is going on. */
    private static void locking() {
        if (lock == null) return;
        locked = working && !held && !veiled && !asking && !quietAgent && !noLock && callCard == null && !Calls.busy() && App.the.flag("touch_lock", true);
        boolean holes = locked && holes(opened ? spots : null), on = locked && (!opened || holes);
        int side = locked ? WindowManager.LayoutParams.MATCH_PARENT : 1, f = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        int flags = on ? lockAt.flags & ~f : lockAt.flags | f;
        if (lockAt.width == side && lockAt.flags == flags) return;
        lockAt.width = lockAt.height = side;
        lockAt.flags = flags;
        move(lock, lockAt);
    }

    /** How long this phone takes before touches really go through. It grows when a touch still landed on the lock. */
    private static volatile int gap = 60;
    private static volatile boolean noHoles;

    /**
     * From Android 13 the lock opens only where OpenAir's fingers go down, so a touch of the person's at the same moment
     * still stops at it. Before that, all of it has to let go for a moment. False when this phone has only the old way.
     */
    private static boolean holes(int[] at) {
        if (android.os.Build.VERSION.SDK_INT < 33 || lock.getRootSurfaceControl() == null) return false;
        if (noHoles) { lock.getRootSurfaceControl().setTouchableRegion(null); return false; }
        android.graphics.Region r = null;
        if (at != null) {
            Point s = size();
            r = new android.graphics.Region(0, 0, s.x, s.y);
            for (int i = 0; i + 1 < at.length; i += 2) r.op(at[i] - px(6), at[i + 1] - px(6), at[i] + px(6), at[i + 1] + px(6), android.graphics.Region.Op.DIFFERENCE);
        }
        lock.getRootSurfaceControl().setTouchableRegion(r);
        // The new shape goes to Android with the next layout.
        lock.requestLayout();
        lock.invalidate();
        return true;
    }

    /** Lets OpenAir's own touch through. at holds where each finger goes down: x, y, x, y. */
    static void open(int[] at) {
        hit = 0;
        if (!locked) return;
        boolean[] was = {false};
        uiWait(() -> { App.MAIN.removeCallbacks(SHUT); was[0] = opened && java.util.Arrays.equals(spots, at) || opened && (noHoles || android.os.Build.VERSION.SDK_INT < 33); spots = at; opened = true; locking(); });
        if (!was[0]) SystemClock.sleep(gap);
    }

    /** How often the last touch went down on the lock instead of the app. */
    static int hitLock() {
        int was = hit;
        hit = 0;
        if (was > 0) {
            // Missed again after a longer wait: then this phone does not take the small openings, and all of the lock has to let go.
            if (gap > 60) noHoles = true;
            gap = Math.min(400, gap * 2);
        }
        return was;
    }

    private static final Runnable SHUT = () -> { if (!opened) return; opened = false; if (wm != null) locking(); };

    /** At once, so that no touch of the person's slips through behind OpenAir's own. */
    static void shut() { App.MAIN.removeCallbacks(SHUT); App.MAIN.post(SHUT); }

    /** The screen cannot be read. Takes the lock away to see whether that is why. False when there was none. */
    static boolean lifted() {
        if (!locked) return false;
        uiWait(() -> { noLock = true; locking(); });
        SystemClock.sleep(200);
        return true;
    }

    static void blind(boolean yes) {
        if (yes) App.WORK.execute(() -> App.the.store.addProblem("lock", "the screen could not be read under the lock"));
        else ui(() -> { noLock = false; locking(); });
    }

    private static final Runnable QUIET_AGENT = () -> { quietAgent = true; if (wm != null) locking(); };

    /** The person turned the microphone off. It stays off, after a task too, until they ask for it again. */
    private static boolean stayOff;
    /** The card was closed while the microphone stays on. It comes back with the next words or a touch on the button. */
    private static boolean hidden;

    /** The person wants to speak. */
    static void wanted() { stayOff = false; }

    /** The only touch that ends the listening. */
    private static void micOff() {
        stayOff = true;
        endTalk();
        dropCard();
    }

    /**
     * A touch makes it listen. While it works a touch takes control, and while it speaks it cuts it short and listens.
     * Nothing done to the button turns the microphone off: that is what Mic off on the card is for. A long touch opens the sheet to type in. A drag moves the button. With
     * listening only switched off in Settings, touch and long touch change places.
     */
    private static final class Drag implements View.OnTouchListener {
        private float downX, downY;
        private int fromX, fromY;
        private boolean moved, spoke;
        private final Runnable hold = () -> { if (!working) { spoke = true; if (handsFree()) type(); else hear(false); } };

        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    downY = e.getRawY();
                    fromX = leafAt.x;
                    fromY = leafAt.y;
                    moved = spoke = false;
                    leaf.press(true);
                    App.MAIN.postDelayed(hold, ViewConfiguration.getLongPressTimeout());
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!moved && Math.hypot(e.getRawX() - downX, e.getRawY() - downY) < ViewConfiguration.get(context).getScaledTouchSlop()) return true;
                    moved = true;
                    App.MAIN.removeCallbacks(hold);
                    leafAt.x = fromX + Math.round(e.getRawX() - downX);
                    leafAt.y = fromY + Math.round(e.getRawY() - downY);
                    move(leaf, leafAt);
                    return true;
                case MotionEvent.ACTION_UP:
                    App.MAIN.removeCallbacks(hold);
                    if (leaf != null) leaf.press(false);
                    if (moved) {
                        Point s = size();
                        boolean left = leafAt.x + px(30) < s.x / 2;
                        homeX = left ? px(2) : s.x - px(62);
                        homeY = Math.max(edges().top, Math.min(leafAt.y, s.y - px(120)));
                        flow(leaf, leafAt, homeX, homeY);
                        String at = (left ? "left," : "right,") + homeY * 1000 / Math.max(1, s.y);
                        App.WORK.execute(() -> App.the.store.set("leaf_at", at));
                    } else if (!spoke) {
                        v.performClick();
                        if (question != null && questionHear != null) {
                            stayOff = false;
                            if (!listening) questionHear.run();
                        }
                        else if (working) App.the.runner.hold(!held);
                        else if (Calls.touched()) { /* the card of the call is there now */ }
                        else if (listening) { hidden = small = false; quietSince = SystemClock.uptimeMillis(); drawCard(0); }
                        else if (App.the.voice.talking() && talking) { App.the.voice.quiet(); hidden = false; hear(true); }
                        else if (handsFree()) hear(false);
                        else type();
                    }
                    return true;
                default:
                    App.MAIN.removeCallbacks(hold);
                    if (leaf != null) leaf.press(false);
                    return true;
            }
        }
    }

    /** Swings the button to the edge of the screen like a drop, or puts it there when the phone shows no motion. */
    private static void flow(View v, WindowManager.LayoutParams p, int x, int y) {
        if (!Glass.moves()) { p.x = x; p.y = y; move(v, p); return; }
        int fromX = p.x, fromY = p.y;
        android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(0, 1).setDuration(360);
        a.setInterpolator(new android.view.animation.OvershootInterpolator(1.1f));
        a.addUpdateListener(t -> {
            // Picked up again, or gone: then it is where the finger or the new button is.
            if (v != leaf || v.isPressed()) { a.cancel(); return; }
            float f = (float) t.getAnimatedValue();
            p.x = Math.round(fromX + (x - fromX) * f);
            p.y = Math.round(fromY + (y - fromY) * f);
            move(v, p);
        });
        a.start();
    }

    /** Listening only: a touch listens, every answer listens again, and no card has Talk or Type on it. */
    static boolean handsFree() { return App.the.flag("hands_free", true); }

    /** Opens the sheet to type in. */
    private static void type() {
        String words = unsure;
        endTalk();
        dropCard();
        AskActivity.open(context, false, words);
    }

    /** One short line when there is no card to put it on. */
    static void note(String s) { ui(() -> android.widget.Toast.makeText(context, s, android.widget.Toast.LENGTH_LONG).show()); }

    /** The words of a spoken command, or empty for a typed one. */
    static void said(String s) { ui(() -> { spoken = s; talking = !stayOff && (handsFree() || !s.isEmpty()) && App.the.flag("keep_listening", true); }); }

    // ---- while it works ----

    /** step null keeps the last step and shows that it is thinking. */
    static void working(String who, String step) {
        working = true;
        ui(() -> {
            if (!working) return; // Stop came first
            agent = Text.blank(who) ? "" : who;
            thinking = step == null;
            if (step != null) now = step;
            stage();
        });
    }

    /** An agent that works by itself does not say when it is finished, so after three quiet minutes it counts as done. */
    private static final Runnable AGENT_QUIET = () -> App.WORK.execute(() -> App.the.access.tidy());

    static void agent(String who, String step, boolean on) {
        App.MAIN.removeCallbacks(AGENT_QUIET);
        App.MAIN.removeCallbacks(QUIET_AGENT);
        if (!on) { idle(); return; }
        App.MAIN.post(() -> quietAgent = false);
        working(who, step);
        App.MAIN.postDelayed(QUIET_AGENT, 20000);
        App.MAIN.postDelayed(AGENT_QUIET, 185000);
    }

    static void plan(List<String> list, int finished) {
        ui(() -> {
            if (!working) return;
            steps = new ArrayList<>(list);
            done = finished;
            stage();
        });
    }

    /** The person took the phone, or handed it back. */
    static void held(boolean yes) {
        ui(() -> {
            if (!working) return;
            held = yes;
            if (!yes) now = "Looking at the screen again";
            if (yes && marks != null) marks.wipe();
            stage();
        });
    }

    static void idle() {
        working = false;
        ui(() -> {
            drop(bar);
            drop(plan);
            bar = plan = null;
            held = false;
            steps = Collections.emptyList();
            now = "";
            asking = quietAgent = false;
            App.MAIN.removeCallbacks(QUIET_AGENT);
            locking();
            if (marks != null) { marks.wipe(); if (marks.shape.isEmpty()) dropMarks(); else App.MAIN.postDelayed(() -> { if (wm != null && !working && card == null) dropMarks(); }, 15000); }
            if (leaf == null) addButton(); else leaf.busy(false);
            touchable(true);
        });
    }

    /** Brings the bar, the plan and the button in line with what is going on. */
    private static void stage() {
        if (listening && question == null) stopHearing();
        dropCard();
        locking();
        if (marks == null) { marks = new Marks(context); put(marks, params(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, false)); }
        if (leaf != null) leaf.busy(!held);
        boolean fresh = bar == null;
        if (fresh) buildBar();
        String by = agent.isEmpty() ? "OpenAir" : agent;
        String count = steps.isEmpty() ? "" : done >= steps.size() ? "Finishing" : "Step " + (done + 1) + " of " + steps.size();
        boolean fix = !spoken.isEmpty() && done == 0 && !held;
        caption.setText(fix ? "Heard: " + spoken + ". Touch to fix" : count.isEmpty() ? by : agent.isEmpty() ? count : by + ", " + count.toLowerCase(java.util.Locale.ENGLISH));
        stepNow.setText(veiled ? "Unlock the phone to go on" : held ? "You have the phone" : nudged + 2000 > SystemClock.uptimeMillis() ? "Touch Take control first" : now.isEmpty() ? "Starting" : now);
        stepNow.setAlpha(thinking && !held ? 0.65f : 1f);
        control.setText(held ? "Hand back" : "Take control");

        List<String> shown = held || veiled ? Collections.emptyList() : steps;
        if (shown.isEmpty()) { drop(plan); plan = null; } else fillPlan(shown);
        int before = barHeight;
        place();
        if (fresh) { put(bar, barAt); appear(bar, true); } else if (before != barHeight) move(bar, barAt);
        if (plan != null) { if (plan.getTag() == null) { plan.setTag("on"); put(plan, planAt); appear(plan, true); } else move(plan, planAt); }
    }

    private static void buildBar() {
        bar = new LinearLayout(context);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(new Glass(context, px(28), false));
        bar.setPadding(px(16), px(6), px(6), px(6));
        LinearLayout words = new LinearLayout(context);
        words.setOrientation(LinearLayout.VERTICAL);
        caption = text("", 12, color(R.color.glass_ink2), false);
        caption.setMaxLines(1);
        stepNow = text("", 14, color(R.color.ink), true);
        stepNow.setMaxLines(2);
        for (TextView t : new TextView[] {caption, stepNow}) { t.setEllipsize(TextUtils.TruncateAt.END); words.addView(t); }
        words.setOnClickListener(v -> {
            if (spoken.isEmpty()) return;
            String was = spoken;
            App.the.runner.stop();
            AskActivity.open(context, false, was);
        });
        bar.addView(words, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        control = button("Take control", false);
        control.setOnClickListener(v -> App.the.runner.hold(!held));
        Button stop = button("Stop", true);
        stop.setOnClickListener(v -> App.the.runner.stop());
        for (Button b : new Button[] {control, stop}) {
            b.setTextSize(14);
            b.setPadding(px(13), 0, px(13), 0);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, px(46));
            p.leftMargin = px(6);
            bar.addView(b, p);
        }
        barAt = params(width(), WindowManager.LayoutParams.WRAP_CONTENT, true);
        // A phone that goes dark in the middle of a task locks, and then nothing works any more.
        barAt.flags |= WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        barHeight = 0;
    }

    private static final int LINES = 5;

    private static void fillPlan(List<String> list) {
        if (plan == null) {
            plan = new LinearLayout(context);
            plan.setOrientation(LinearLayout.VERTICAL);
            plan.setBackground(new Glass(context, px(20), false));
            plan.setPadding(px(14), px(8), px(14), px(8));
            planAt = params(width(), WindowManager.LayoutParams.WRAP_CONTENT, false);
        }
        plan.removeAllViews();
        int from = Math.max(0, Math.min(done - 1, list.size() - LINES));
        for (int i = from; i < list.size() && i < from + LINES; i++) {
            boolean ticked = i < done, current = i == done;
            LinearLayout row = new LinearLayout(context);
            row.setPadding(0, px(2), 0, px(2));
            row.addView(text(ticked ? "\u2713" : String.valueOf(i + 1), 13, color(ticked || current ? R.color.action : R.color.glass_ink2), true), new LinearLayout.LayoutParams(px(22), -2));
            TextView t = text(list.get(i), 13, color(current ? R.color.ink : R.color.glass_ink2), current);
            t.setMaxLines(1);
            t.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
            plan.addView(row);
        }
    }

    private static int tall(View v) {
        v.measure(View.MeasureSpec.makeMeasureSpec(width(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        return v.getMeasuredHeight();
    }

    /** The bar is always under the status bar, with the plan below it, so Stop is where the person last saw it. */
    private static void place() {
        Point s = size();
        Insets e = edges();
        int x = (s.x - width()) / 2, gap = px(6);
        barHeight = tall(bar);
        planHeight = plan == null ? 0 : tall(plan);
        barAt.width = width();
        barAt.x = x;
        barAt.y = e.top + gap;
        if (plan == null) return;
        planAt.width = width();
        planAt.x = x;
        planAt.y = barAt.y + barHeight + gap;
    }

    /**
     * Before a real touch. The bar and the button stay exactly where they are, because the person may be reaching for
     * Stop. When the touch belongs under one of them, that one lets touches through for the moment the finger goes down.
     */
    static void clear(int x, int y) {
        boolean[] changed = {false};
        uiWait(() -> {
            boolean onBar = bar != null && new Rect(barAt.x, barAt.y, barAt.x + barAt.width, barAt.y + barHeight).contains(x, y);
            boolean onLeaf = leaf != null && new Rect(leafAt.x, leafAt.y, leafAt.x + px(60), leafAt.y + px(60)).contains(x, y);
            if (!onBar && !onLeaf) return;
            changed[0] = true;
            if (onBar) through(bar, barAt, true);
            if (onLeaf) touchable(false);
            App.MAIN.removeCallbacks(SOLID);
            App.MAIN.postDelayed(SOLID, 260);
        });
        if (changed[0]) SystemClock.sleep(60); // Android needs a moment before touches go through.
    }

    private static final Runnable SOLID = () -> { if (wm != null) { through(bar, barAt, false); touchable(true); } };

    private static void through(View v, WindowManager.LayoutParams p, boolean yes) {
        if (v == null || p == null) return;
        int f = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, flags = yes ? p.flags | f : p.flags & ~f;
        if (flags == p.flags) return;
        p.flags = flags;
        move(v, p);
    }

    /** The plan takes no touches, so it only has to get out of sight when something under it is touched. */
    private static void unveil(Rect spot) {
        if (plan == null || !Rect.intersects(new Rect(planAt.x, planAt.y, planAt.x + planAt.width, planAt.y + planHeight), spot)) return;
        View p = frame(plan);
        p.animate().cancel();
        p.setAlpha(0.15f);
        App.MAIN.postDelayed(() -> p.setAlpha(1), 1100);
    }

    private static void touchable(boolean yes) { through(leaf, leafAt, !yes); }

    /** For a picture of the screen: what the AI sees is the app, not OpenAir's own drawings. */
    static void hide(boolean yes) {
        uiWait(() -> {
            for (View v : new View[] {leaf, bar, plan, marks, callCard}) if (v != null) frame(v).setVisibility(yes ? View.INVISIBLE : View.VISIBLE);
            if (card != null) frame(card).setVisibility(yes || veiled ? View.GONE : View.VISIBLE);
        });
    }

    // ---- small parts ----

    private static GradientDrawable shape(int fill, int radius, int line) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(px(radius));
        if (line != 0) d.setStroke(Math.max(1, px(1)), line);
        return d;
    }

    private static TextView text(String s, float size, int color, boolean bold) {
        TextView t = new TextView(context);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create(Typeface.DEFAULT, 600, false));
        return t;
    }

    private static Button button(String s, boolean main) {
        Button b = new Button(context, null, 0, android.R.style.Widget_DeviceDefault_Button_Borderless);
        b.setText(s);
        b.setAllCaps(false);
        b.setMaxLines(1);
        b.setTextSize(15);
        b.setTypeface(Typeface.create(Typeface.DEFAULT, 600, false));
        b.setTextColor(color(main ? R.color.action_text : R.color.action));
        b.setBackground(shape(color(main ? R.color.action : R.color.brand_soft), 24, 0));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(px(46));
        b.setMinimumHeight(px(46));
        b.setPadding(px(12), 0, px(12), 0);
        return b;
    }

    private static LinearLayout panel() {
        LinearLayout l = new LinearLayout(context);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(new Glass(context, px(26), false));
        l.setPadding(px(16), px(14), px(16), px(14));
        return l;
    }

    private static LinearLayout row(Button... all) {
        LinearLayout row = new LinearLayout(context);
        for (Button b : all) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, px(48), 1);
            if (row.getChildCount() > 0) p.leftMargin = px(8);
            row.addView(b, p);
        }
        return row;
    }

    private static int width() { return Math.min(size().x - px(20), px(460)); }

    // ---- the answer, and listening for the next thing ----

    /** Stays until the person closes it, touches something else or says the next thing. brief goes away by itself. */
    static void answer(String s, boolean good, boolean brief) {
        idle();
        ui(() -> {
            if (working) return; // the next task is already on its way
            cardHead = good ? "Done" : "Not finished";
            cardText = s;
            cardBrief = brief;
            drawCard(brief ? 4500 : 0);
        });
    }

    private static void dropCard() {
        App.MAIN.removeCallbacks(HIDE_CARD);
        drop(card);
        card = null;
        heard = null;
        small = false;
        unsure = "";
        if (!working && marks != null) { marks.shape = ""; dropMarks(); }
    }

    private static void dropMarks() { drop(marks); marks = null; }

    private static void drawCard(int hideAfter) {
        App.MAIN.removeCallbacks(HIDE_CARD);
        hidden = false;
        boolean fresh = card == null;
        drop(card);
        LinearLayout c = panel();
        boolean free = handsFree();
        c.addView(text(listening && !unsure.isEmpty() ? cardHead + " Say yes or no" : listening ? small ? "Listening. Say what you want done" : "Listening" : free && unsure.isEmpty() ? cardHead + ". Touch the button to talk" : cardHead, 12, color(R.color.glass_ink2), listening));
        if (!cardText.isEmpty()) {
            TextView t = text(cardText, 16, color(R.color.ink), false);
            t.setPadding(0, px(2), 0, px(10));
            ScrollView scroll = new ScrollView(context);
            scroll.addView(t);
            c.addView(scroll, new LinearLayout.LayoutParams(-1, cardText.length() > 420 ? px(220) : -2));
        }
        heard = null;
        if (listening && !small && unsure.isEmpty()) {
            heard = text(cardText.isEmpty() ? "Say what you want done" : "Say the next thing", 16, color(R.color.ink), true);
            heard.setPadding(0, 0, 0, px(10));
            c.addView(heard);
        }
        Button talk = button("Talk", true), type = button("Type", listening), close = button("Close", false);
        talk.setOnClickListener(v -> hear(false));
        type.setOnClickListener(v -> type());
        close.setOnClickListener(v -> {
            boolean on = talking || listening && handsFree();
            if (!on) endTalk(); else if (!listening) App.the.voice.quiet();
            dropCard();
            hidden = on;
            if (on && !listening) hear(true);
        });
        Button mic = button("Mic off", false);
        mic.setOnClickListener(v -> micOff());
        if (!unsure.isEmpty()) {
            String words = unsure;
            Button yes = button("Do it", true);
            yes.setOnClickListener(v -> { dropCard(); App.the.runner.ask(words, true); });
            type.setText("Fix it");
            talk.setText("Again");
            talk.setBackground(shape(color(R.color.brand_soft), 24, 0));
            talk.setTextColor(color(R.color.action));
            c.addView(row(yes, type, talk));
        } else if (!free) c.addView(listening ? row(type, close) : row(talk, type, close));
        else if (!small) c.addView(talking || listening ? row(mic, close) : row(close));
        if (small) c.setPadding(px(16), px(8), px(16), px(8));
        c.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() != MotionEvent.ACTION_OUTSIDE ) return false;
            // The person uses the phone. The card gets out of the way, and the microphone stays on.
            if (listening && unsure.isEmpty()) { if (!small && saying.isEmpty()) shrink(); return true; }
            if (!talking) endTalk();
            dropCard();
            hidden = talking;
            return true;
        });
        card = c;
        WindowManager.LayoutParams at = params(width(), WindowManager.LayoutParams.WRAP_CONTENT, true);
        at.flags |= WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
        boolean up = small || marks != null && !marks.shape.isEmpty() && marks.at.centerY() > size().y * 0.55f;
        at.gravity = (up ? Gravity.TOP : Gravity.BOTTOM) | Gravity.CENTER_HORIZONTAL;
        at.y = px(8) + (up ? edges().top : edges().bottom);
        put(c, at);
        if (veiled) frame(c).setVisibility(View.GONE); else if (fresh) appear(c, false);
        if (hideAfter > 0 && !listening) App.MAIN.postDelayed(HIDE_CARD, hideAfter);
    }

    /**
     * Listens on the card, over whatever app is open. again means that a spoken conversation goes on: OpenAir has
     * answered and listens for the next thing. A pause does not end it. It ends when the person says so, touches the
     * button or stays quiet for some minutes, and it never goes on in a phone call or while music plays.
     */
    static void hear(boolean again) {
        ui(() -> {
            if (working || listening || veiled || Calls.busy()) return;
            if (!again) stayOff = hidden = false;
            // Whoever touches the button starts a spoken conversation, and Close must not end it.
            if (!again && handsFree()) talking = App.the.flag("keep_listening", true);
            if (again && (!talking || context.getSystemService(AudioManager.class).isMusicActive())) { talking = false; return; }
            boolean may = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
            if (!may || App.the.flag("talk_in_sheet", false)) {
                // The sheet is a window of its own, so there it can ask for the microphone and listen on every phone.
                if (!again || may) { boolean go = again; if (!again) dropCard(); talking = true; AskActivity.listen(context, go); }
                return;
            }
            quietSince = SystemClock.uptimeMillis();
            troubles = wordless = 0;
            asked = false;
            small = false;
            if (card == null || !unsure.isEmpty()) cardText = "";
            unsure = "";
            listeningAlone = again;
            listenNow();
            if (!hidden) drawCard(0);
        });
    }

    /** How long it goes on listening while nobody says anything. */
    private static final long QUIET = 5 * 60000L, QUIET_WITH_BUTTONS = 15000;
    /** After a pause it waits this long for more words before it starts. */
    private static final int PAUSE = 1500;
    private static final int BLOCKED_ROUNDS = 3, TROUBLES = 4;
    private static int round, troubles, wordless;
    /** "Did you say this?" is asked once at most. Saying it again means yes. */
    private static boolean asked;
    private static long quietSince;
    /** What was said so far. A pause does not end the sentence. */
    private static String saying = "";
    private static List<String> sayingOthers = Collections.emptyList();
    private static float sayingSure = -1;
    private static final Runnable SAID = Leaf::act;

    private static void listenNow() {
        listening = true;
        final int mine = ++round;
        if (leaf != null) leaf.listen(true);
        App.the.voice.listen(context, new Voice.Heard() {
            private boolean over() { return !listening || wm == null || round != mine; }
            @Override public void partly(String s) {
                if (over()) return;
                App.MAIN.removeCallbacks(SAID);
                show((saying + " " + s).trim());
            }
            @Override public void loud(float level) { if (leaf != null) leaf.loud(level); }
            @Override public void all(String s, List<String> others, float sure) {
                if (over()) return;
                App.MAIN.removeCallbacks(SAID);
                silent = troubles = wordless = 0;
                quietSince = SystemClock.uptimeMillis();
                if (!App.the.flag("heard_here", false)) App.the.store.set("heard_here", "1");
                if (!unsure.isEmpty()) {
                    String was = unsure;
                    unsure = "";
                    if (Instant.yes(s)) { stopHearing(); dropCard(); App.the.runner.ask(was, true); return; }
                    cardText = "";
                    if (Instant.over(s)) { drawCard(0); listenNow(); return; }
                }
                boolean more = !saying.isEmpty();
                if (!more && Instant.over(s)) { micOff(); return; }
                if (more && Instant.over(s)) {
                    // "send hi to Priya ... thanks" goes ahead, "send hi to Priya ... no, stop" does not.
                    if (s.toLowerCase(java.util.Locale.ROOT).matches(".*(thank|that|ok|bas|\u092c\u0938).*")) { act(); return; }
                    saying = "";
                    show("Say what you want done");
                    listenNow();
                    return;
                }
                saying = (saying + " " + s).trim();
                sayingOthers = more ? Collections.emptyList() : new ArrayList<>(others);
                sayingSure = more && sayingSure >= 0 && sure >= 0 ? Math.min(sayingSure, sure) : sure;
                if (!more && Instant.of(s) != null) { act(); return; }
                show(saying);
                listenNow();
                App.MAIN.postDelayed(SAID, PAUSE);
            }
            @Override public void failed(String why, int kind) {
                if (over()) return;
                if (!saying.isEmpty()) { act(); return; }
                // Some phones give a service no sound at all. The sheet is a normal window, and there it works.
                silent = kind == NO_SOUND ? silent + 1 : 0;
                if (kind == BLOCKED || silent >= BLOCKED_ROUNDS && (!App.the.flag("heard_here", false) || !listeningAlone && silent == wordless + 1)) {
                    boolean again = listeningAlone;
                    stopHearing();
                    App.the.store.set("talk_in_sheet", "1");
                    dropCard();
                    AskActivity.listen(context, again);
                    return;
                }
                troubles = kind == TROUBLE ? troubles + 1 : 0;
                // Says what goes wrong instead of only going on listening.
                if (++wordless == 3 && !listeningAlone && kind != NO_SOUND) {
                    show("I hear something, but this phone's speech recognition gives me no words. I'm trying another way. You can also touch and hold the button to type.");
                    String how = App.the.voice.how();
                    App.WORK.execute(() -> App.the.store.addProblem("speech", "no words, kind " + kind + ", " + how));
                }
                if (troubles >= TROUBLES) {
                    endTalk();
                    cardHead = "I stopped listening";
                    cardText = why;
                    drawCard(0);
                    return;
                }
                AudioManager sound = context.getSystemService(AudioManager.class);
                long quiet = SystemClock.uptimeMillis() - quietSince;
                // Never during a phone call, and not over music, which would be heard as words.
                if (quiet > (handsFree() ? QUIET : QUIET_WITH_BUTTONS) || sound.getMode() != AudioManager.MODE_NORMAL || sound.isMusicActive()) {
                    boolean keep = !cardText.isEmpty() && !cardBrief;
                    endTalk();
                    if (!keep) dropCard();
                    return;
                }
                if (quiet > 12000 && !small && !hidden) shrink();
                App.MAIN.postDelayed(() -> { if (!over() && !working) listenNow(); }, 150 + 900L * troubles);
            }
        });
    }

    /** Puts the words on the card while they are spoken, and brings the full card back when it was small. */
    private static void show(String words) {
        if (small || heard == null) { small = false; drawCard(0); }
        if (heard != null) heard.setText(words);
    }

    /** One line at the top, so it is out of the way and it is still plain to see that it listens. */
    private static void shrink() {
        small = true;
        cardText = "";
        drawCard(0);
    }

    /** The person has finished the sentence. */
    private static void act() {
        App.MAIN.removeCallbacks(SAID);
        String s = saying;
        if (!listening || s.isEmpty() || wm == null) return;
        List<String> others = sayingOthers;
        float sure = sayingSure;
        stopHearing();
        if (sure >= 0 && sure < 0.4f && !asked && !BuildConfig.TESTING) {
            asked = true;
            cardHead = "Did you say this?";
            cardText = s;
            unsure = s;
            small = false;
            listenNow();
            drawCard(0);
            return;
        }
        dropCard();
        App.the.runner.ask(s, true, others);
    }

    private static void stopHearing() {
        listening = false;
        round++;
        saying = "";
        App.MAIN.removeCallbacks(SAID);
        App.the.voice.stopListening();
        if (leaf != null) leaf.listen(false);
    }

    /** The spoken conversation is over: no more listening and no more talking. */
    private static void endTalk() {
        talking = false;
        App.the.voice.quiet();
        if (listening) { stopHearing(); if (card != null && cardText.isEmpty()) dropCard(); else if (card != null) drawCard(0); }
    }

    // ---- questions: touched, spoken or typed ----

    interface Answer { void accept(boolean yes, boolean always, String words); }

    /** Starts to listen for the answer to the question that is open, or null when it takes a touch. */
    private static Runnable questionHear;
    private static TextView questionLine;
    private static volatile boolean typing, typed;

    /** The person is writing the answer now. */
    static boolean typing() { return typing; }

    /** True once after an answer that was typed. */
    static boolean typed() { boolean was = typed; typed = false; return was; }

    private static void line(String s) { if (questionLine != null) questionLine.setText(s); }

    /** Listens until take knows what the words mean, or the question goes away. */
    private static void hearAnswer(View c, java.util.function.BiPredicate<String, Float> take) {
        if (question != c || wm == null || typing) return;
        listening = true;
        final int mine = ++round;
        if (leaf != null) leaf.listen(true);
        line("Listening for your answer");
        App.the.voice.listen(context, new Voice.Heard() {
            private boolean over() { return question != c || round != mine || !listening; }
            @Override public void partly(String s) { if (!over()) line("\u201c" + s + "\u201d"); }
            @Override public void loud(float level) { if (leaf != null) leaf.loud(level); }
            @Override public void all(String s, List<String> others, float sure) { if (!over() && !take.test(s, sure)) again(150); }
            @Override public void failed(String why, int kind) {
                if (over()) return;
                if (kind == BLOCKED) { quietQuestion(); return; }
                again(kind == TROUBLE ? 1500 : 150);
            }
            private void again(int ms) { App.MAIN.postDelayed(() -> { if (!over()) hearAnswer(c, take); }, ms); }
        });
    }

    /** The microphone goes off and the question stays. */
    private static void quietQuestion() {
        App.the.voice.quiet();
        if (listening) stopHearing();
        line("The microphone is off. Touch the OpenAir button to speak");
    }

    /** Opens the sheet to write the answer in, or to say it on phones that only hear there. */
    private static void typeAnswer(View c, String ask, boolean listen, java.util.function.Consumer<String> take) {
        if (question != c) return;
        quietQuestion();
        typing = asking = true;
        locking();
        frame(c).setVisibility(View.GONE);
        AskActivity.answer(context, ask, listen, s -> {
            typing = false;
            if (question != c) return;
            typed = true;
            take.accept(s);
        });
    }

    /** The sheet was closed without an answer. */
    static void untyped() {
        ui(() -> {
            typing = false;
            if (question == null) return;
            asking = question.getTag() != null;
            frame(question).setVisibility(View.VISIBLE);
            locking();
            if (questionHear != null && !stayOff && context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED && !App.the.flag("talk_in_sheet", false)) questionHear.run();
        });
    }

    /** Takes the question away. False when it was not the one that is open. */
    private static boolean closed(View c) {
        if (question != c || c == null) return false;
        if (listening) stopHearing();
        App.the.voice.quiet();
        drop(question);
        question = null;
        questionHear = null;
        questionLine = null;
        asking = false;
        if (leaf != null && leafAt.y != homeY) flow(leaf, leafAt, homeX, homeY);
        locking();
        return true;
    }

    /** Shows the question and lets it be answered aloud. free means that the person may use the phone meanwhile. */
    private static void put(LinearLayout c, String ask, boolean free, java.util.function.BiPredicate<String, Float> spoken, java.util.function.Consumer<String> written) {
        question = c;
        c.setTag(free ? "free" : null);
        asking = free;
        locking();
        WindowManager.LayoutParams at = params(width(), WindowManager.LayoutParams.WRAP_CONTENT, true);
        at.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        at.y = px(8) + edges().bottom;
        put(c, at);
        // The card may ask the person to touch the button, so it must not lie over it.
        View f = frame(c);
        f.post(() -> {
            int top = size().y - at.y - f.getHeight();
            if (question == c && leaf != null && !leaf.isPressed() && homeY + px(60) > top) flow(leaf, leafAt, homeX, Math.max(edges().top, top - px(68)));
        });
        if (spoken == null) return;
        // Some phones hear nothing here, and without the permission Android has to ask first. Both work in the sheet.
        boolean here = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED && !App.the.flag("talk_in_sheet", false);
        questionHear = () -> { if (here) hearAnswer(c, spoken); else typeAnswer(c, ask, true, written); };
        if (!here || stayOff || !talking && !handsFree()) { line("Touch the OpenAir button to speak"); return; }
        if (talking) App.the.voice.say(ask, questionHear); else questionHear.run();
    }

    private static TextView hint() {
        questionLine = text("", 13, color(R.color.glass_ink2), false);
        questionLine.setPadding(0, 0, 0, px(4));
        questionLine.setMaxLines(2);
        questionLine.setEllipsize(TextUtils.TruncateAt.START);
        return questionLine;
    }

    /** A question with choices. It can be answered by a touch, in words or in writing, and with something else too. */
    static void choose(String ask, List<String> choices, java.util.function.Consumer<String> reply) {
        ui(() -> {
            closed(question);
            LinearLayout c = panel();
            c.addView(text("OpenAir asks", 12, color(R.color.glass_ink2), false));
            TextView head = text(ask, 17, color(R.color.ink), true);
            head.setPadding(0, px(2), 0, px(4));
            c.addView(head);
            c.addView(hint());
            java.util.function.Consumer<String> once = s -> { if (closed(c)) reply.accept(s); };
            java.util.function.Consumer<String> words = s -> once.accept(Instant.choice(s, choices));
            for (String s : choices) {
                Button b = button(s, false);
                b.setEllipsize(TextUtils.TruncateAt.END);
                b.setOnClickListener(v -> once.accept(s));
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, px(48));
                p.topMargin = px(6);
                c.addView(b, p);
            }
            Button write = button("Type an answer", false);
            write.setBackground(shape(color(R.color.sunken), 24, 0));
            write.setOnClickListener(v -> typeAnswer(c, ask, false, words));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, px(48));
            p.topMargin = px(6);
            c.addView(write, p);
            put(c, ask + " " + String.join(", ", choices) + "?", true, (s, sure) -> {
                // Something else than the choices counts only when it was heard well.
                if (sure >= 0 && sure < 0.4f && !choices.contains(Instant.choice(s, choices))) return false;
                words.accept(s);
                return true;
            }, words);
        });
    }

    // ---- while OpenAir is in a call ----

    private static LinearLayout callCard;
    private static TextView callHead, callLine;
    private static String callButtons = "";

    static void call(String head, String line, String first, Runnable onFirst, String second, Runnable onSecond) { call(head, line, first, onFirst, second, onSecond, false); }

    /**
     * Who calls and what goes on, with two buttons, and a row for the camera in a call that can have pictures. It
     * stays in one place, so a button never moves away from a finger.
     */
    static void call(String head, String line, String first, Runnable onFirst, String second, Runnable onSecond, boolean camera) {
        ui(() -> {
            if (callCard == null || !callButtons.equals(first + second + camera)) {
                drop(callCard);
                callCard = panel();
                callHead = text("", 13, color(R.color.glass_ink2), true);
                callLine = text("", 16, color(R.color.ink), false);
                callLine.setMinLines(2);
                callLine.setMaxLines(2);
                callLine.setEllipsize(TextUtils.TruncateAt.END);
                callLine.setPadding(0, px(2), 0, px(10));
                Button one = button(first, false), two = button(second, true);
                one.setOnClickListener(v -> onFirst.run());
                two.setOnClickListener(v -> onSecond.run());
                callCard.addView(callHead);
                callCard.addView(callLine);
                callCard.addView(row(one, two));
                if (camera) {
                    Button on = button("Camera on", false), off = button("Camera off", false), turn = button("Front / back", false);
                    on.setOnClickListener(v -> Calls.camera("on"));
                    off.setOnClickListener(v -> Calls.camera("off"));
                    turn.setOnClickListener(v -> Calls.camera("turn"));
                    LinearLayout more = row(on, off, turn);
                    for (Button b : new Button[] {on, off, turn}) { b.setTextSize(13); b.setPadding(px(4), 0, px(4), 0); }
                    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
                    p.topMargin = px(8);
                    callCard.addView(more, p);
                    if (Calls.busy()) {
                        Button face = button("Show OpenAir's face", false);
                        face.setOnClickListener(v -> Calls.face());
                        callCard.addView(row(face), p);
                    }
                }
                callButtons = first + second + camera;
                WindowManager.LayoutParams at = params(width(), WindowManager.LayoutParams.WRAP_CONTENT, true);
                at.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                // Between the notice of a call at the top and the buttons of the call screen at the bottom.
                at.y = size().y * 26 / 100;
                // Android lets a service hear a call only while the screen is on.
                at.flags |= WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
                put(callCard, at);
                locking();
                appear(callCard, true);
            }
            boolean locked = context.getSystemService(KeyguardManager.class).isKeyguardLocked();
            callHead.setText(head);
            // What the caller says is nobody's business on a locked phone.
            callLine.setText(locked && line.startsWith("\u201c") ? "Thinking" : line);
        });
    }

    static void callOver() { ui(() -> { drop(callCard); callCard = null; callButtons = ""; locking(); }); }

    /** A call needs the microphone and the voice for itself. */
    static void callStarts() { ui(() -> { endTalk(); dropCard(); }); }

    // ---- a question before a risky step ----

    static void question(SafetyGate.Ask a, Answer reply) {
        ui(() -> {
            closed(question);
            LinearLayout c = panel();
            c.setFilterTouchesWhenObscured(true);
            boolean pay = a.kind == SafetyGate.Kind.PAY;
            c.addView(text((a.caller.equals("you") ? "OpenAir" : a.caller) + " asks" + (Text.blank(a.app) ? "" : ", in " + a.app), 13, color(R.color.glass_ink2), false));
            TextView head = text(a.action + "?", 18, color(R.color.ink), true);
            head.setPadding(0, px(2), 0, px(4));
            c.addView(head);
            if (!Text.blank(a.detail)) {
                TextView d = text(a.detail, 15, color(R.color.ink), false);
                d.setBackground(shape(color(R.color.sunken), 12, 0));
                d.setPadding(px(12), px(10), px(12), px(10));
                ScrollView s = new ScrollView(context);
                s.addView(d);
                c.addView(s, new LinearLayout.LayoutParams(-1, a.detail.length() > 300 ? px(180) : -2));
            }
            if (pay) {
                TextView w = text("This spends money, so it needs your touch.", 14, color(R.color.ink), true);
                w.setPadding(0, px(8), 0, 0);
                c.addView(w);
            }
            boolean aloud = !pay && a.caller.equals("you");
            if (aloud) { TextView h = hint(); h.setPadding(0, px(6), 0, 0); c.addView(h); }
            Button no = button("Don't", false), yes = button(pay ? "Pay" : "Allow", true);
            no.setOnClickListener(v -> { if (closed(c)) reply.accept(false, false, ""); });
            yes.setOnClickListener(v -> { if (closed(c)) reply.accept(true, false, ""); });
            // A tap that was on its way to something else must not count as a yes.
            yes.setEnabled(false);
            yes.setAlpha(0.5f);
            App.MAIN.postDelayed(() -> { yes.setEnabled(true); yes.setAlpha(1f); }, 700);
            LinearLayout row = row(no, yes);
            row.setPadding(0, px(12), 0, 0);
            c.addView(row);
            if (!a.setting.isEmpty()) {
                Button always = button("Always allow this kind of step", false);
                always.setOnClickListener(v -> { if (closed(c)) reply.accept(true, true, ""); });
                always.setEnabled(false);
                always.setAlpha(0.5f);
                App.MAIN.postDelayed(() -> { always.setEnabled(true); always.setAlpha(1f); }, 700);
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, px(48));
                p.topMargin = px(8);
                c.addView(always, p);
            }
            // Anything but a clear yes is a no, and more than a no goes to the model as what they want instead.
            java.util.function.Consumer<String> words = s -> {
                boolean ok = Instant.yes(s);
                if (closed(c)) reply.accept(ok, false, ok || Instant.over(s) ? "" : s);
            };
            if (aloud) {
                Button write = button("Type an answer", false);
                write.setBackground(shape(color(R.color.sunken), 24, 0));
                write.setOnClickListener(v -> typeAnswer(c, a.action + "?", false, words));
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, px(48));
                p.topMargin = px(8);
                c.addView(write, p);
            }
            put(c, a.action + "? Yes or no?", false, !aloud ? null : (s, sure) -> {
                // Other people's talk is no answer, and neither is a yes that was hardly heard.
                if (Instant.yes(s) && sure >= 0 && sure < 0.5f || !Instant.yes(s) && !Instant.no(s)) return false;
                words.accept(s);
                return true;
            }, words);
        });
    }

    static void closeQuestion() { ui(() -> { typing = false; AskActivity.closeAnswer(); closed(question); }); }

    // ---- showing every touch ----

    static final int TAP = 0, HOLD = 1, SWIPE = 2, TYPE = 3, WAY = 4;

    /** Shows a touch while it happens. It waits for nothing. at is what is touched, or the way of a swipe. */
    static void mark(int kind, int x1, int y1, int x2, int y2, int ms) {
        ui(() -> {
            if (marks == null) return;
            Rect spot = new Rect(Math.min(x1, x2), Math.min(y1, y2), Math.max(x1, x2) + 1, Math.max(y1, y2) + 1);
            if (kind != SWIPE) unveil(spot);
            marks.add(kind, x1, y1, x2, y2, ms);
        });
    }

    /** Shows the finger on its way along a drawn line, which the app itself makes visible. */
    static void trail(int[] way, int ms) {
        ui(() -> {
            if (marks == null) return;
            Rect all = new Rect(way[0], way[1], way[0] + 1, way[1] + 1);
            for (int i = 2; i + 1 < way.length; i += 2) all.union(way[i], way[i + 1]);
            unveil(all);
            marks.follow(way, ms);
        });
    }

    /** Points something out without pressing. shape: box, circle, arrow, clear. */
    static void show(String shape, Rect at, String label) {
        ui(() -> {
            if (marks == null) return;
            if (shape.equals("clear")) { marks.shape = ""; marks.invalidate(); return; }
            unveil(at);
            marks.point(shape, at, label);
        });
    }

    /** One layer over the whole screen that never takes a touch. */
    private static final class Marks extends View {
        private static final class Touch { int kind, ms; float x1, y1, x2, y2; long from; int[] way; }
        private static final int AFTER = 420;
        private final List<Touch> touches = new ArrayList<>();
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG), words = new Paint(Paint.ANTI_ALIAS_FLAG);
        String shape = "", label = "";
        final RectF at = new RectF();

        Marks(Context c) {
            super(c);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            line.setColor(color(R.color.brand));
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeCap(Paint.Cap.ROUND);
            line.setStrokeWidth(px(4));
            edge.set(line);
            edge.setColor(Color.WHITE);
            edge.setStrokeWidth(px(7));
            fill.setColor(color(R.color.brand));
            words.setColor(color(R.color.action_text));
            words.setTextSize(15 * getResources().getDisplayMetrics().scaledDensity);
            words.setTypeface(Typeface.create(Typeface.DEFAULT, 600, false));
        }

        void add(int kind, float x1, float y1, float x2, float y2, int ms) {
            Touch t = new Touch();
            t.kind = kind;
            t.x1 = x1;
            t.y1 = y1;
            t.x2 = x2;
            t.y2 = y2;
            t.ms = Math.max(1, ms);
            t.from = SystemClock.uptimeMillis();
            touches.add(t);
            invalidate();
        }

        void follow(int[] way, int ms) {
            add(way.length < 4 ? TAP : WAY, way[0], way[1], way[way.length - 2], way[way.length - 1], ms);
            touches.get(touches.size() - 1).way = way;
        }

        void wipe() { touches.clear(); invalidate(); }

        void point(String shape, Rect r, String label) {
            this.shape = shape;
            this.label = label;
            at.set(r);
            at.inset(-px(6), -px(6));
            invalidate();
        }

        private void alpha(float a) {
            int v = Math.round(255 * Math.max(0, Math.min(1, a)));
            line.setAlpha(v);
            edge.setAlpha(v);
            fill.setAlpha(v);
        }

        @Override protected void onDraw(Canvas c) {
            long t = SystemClock.uptimeMillis();
            for (Iterator<Touch> i = touches.iterator(); i.hasNext(); ) {
                Touch m = i.next();
                float age = t - m.from, way = Math.min(1, age / m.ms), fade = age <= m.ms ? 0 : (age - m.ms) / AFTER;
                if (fade >= 1) { i.remove(); continue; }
                alpha(1 - fade * fade);
                if (m.kind == WAY) {
                    int at = Math.min(m.way.length / 2 - 1, Math.round(way * (m.way.length / 2 - 1)));
                    dot(c, m.way[at * 2], m.way[at * 2 + 1]);
                } else if (m.kind == SWIPE) {
                    float x = m.x1 + (m.x2 - m.x1) * way, y = m.y1 + (m.y2 - m.y1) * way;
                    c.drawLine(m.x1, m.y1, x, y, edge);
                    c.drawLine(m.x1, m.y1, x, y, line);
                    dot(c, x, y);
                } else if (m.kind == TYPE) {
                    RectF r = new RectF(m.x1 - px(3), m.y1 - px(3), m.x2 + px(3), m.y2 + px(3));
                    c.drawRoundRect(r, px(10), px(10), edge);
                    c.drawRoundRect(r, px(10), px(10), line);
                } else {
                    dot(c, m.x1, m.y1);
                    if (m.kind == HOLD) {
                        RectF r = new RectF(m.x1 - px(26), m.y1 - px(26), m.x1 + px(26), m.y1 + px(26));
                        c.drawArc(r, -90, 360 * way, false, edge);
                        c.drawArc(r, -90, 360 * way, false, line);
                    } else {
                        float r = px(14) + px(20) * Math.min(1, age / (m.ms + AFTER));
                        c.drawCircle(m.x1, m.y1, r, edge);
                        c.drawCircle(m.x1, m.y1, r, line);
                    }
                }
            }
            alpha(1);
            if (!shape.isEmpty()) pointOut(c);
            if (!touches.isEmpty()) postInvalidateOnAnimation();
        }

        private void dot(Canvas c, float x, float y) {
            float r = px(11);
            c.drawCircle(x, y, r + px(1), edge);
            c.drawCircle(x, y, r, fill);
        }

        private void pointOut(Canvas c) {
            for (Paint p : new Paint[] {edge, line}) if (shape.equals("circle")) c.drawOval(at, p); else c.drawRoundRect(at, px(12), px(12), p);
            boolean above = at.top > px(110);
            float y = above ? at.top - px(46) : at.bottom + px(46);
            if (shape.equals("arrow")) {
                float x = at.centerX(), tip = above ? at.top - px(4) : at.bottom + px(4), way = above ? -1 : 1;
                for (Paint p : new Paint[] {edge, line}) {
                    c.drawLine(x, tip, x, tip + way * px(34), p);
                    c.drawLine(x, tip, x - px(9), tip + way * px(11), p);
                    c.drawLine(x, tip, x + px(9), tip + way * px(11), p);
                }
            }
            if (label.isEmpty()) return;
            String s = TextUtils.ellipsize(label, new TextPaint(words), getWidth() - px(56), TextUtils.TruncateAt.END).toString();
            float w = words.measureText(s) + px(28), x = Math.max(px(12), Math.min(at.centerX() - w / 2, getWidth() - w - px(12)));
            Paint back = new Paint(fill);
            back.setColor(color(R.color.action));
            c.drawRoundRect(new RectF(x, y - px(18), x + w, y + px(18)), px(18), px(18), back);
            c.drawText(s, x + px(14), y + px(5), words);
        }
    }

    /**
     * The floating button: a drop of green glass with OpenAir's own mark in it. It lies still while it waits, which
     * costs no battery. While it listens it moves with the voice, and while it works a light runs around it.
     */
    private static final class LeafView extends View {
        private final Paint body = new Paint(Paint.ANTI_ALIAS_FLAG), glow = new Paint(Paint.ANTI_ALIAS_FLAG), rim = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG), white = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path drop = new android.graphics.Path();
        private final Drawable mark;
        private final boolean solid, moves;
        private boolean busy, listen;
        private float level;

        LeafView(Context c) {
            super(c);
            mark = c.getDrawable(R.drawable.mark);
            solid = Glass.level(c) == Glass.SOLID;
            moves = Glass.moves();
            int green = color(R.color.icon_back), r = Color.red(green), g = Color.green(green), b = Color.blue(green);
            float m = px(30), size = px(26);
            // Clearer in the middle, denser at the edge. The white mark stays easy to see over any app.
            body.setShader(new android.graphics.RadialGradient(m, m - px(6), size * 1.25f, new int[] {Color.argb(solid ? 255 : 205, r, g, b), Color.argb(solid ? 255 : 225, r, g, b), Color.argb(255, r * 3 / 4, g * 3 / 4, b * 3 / 4)}, new float[] {0, 0.62f, 1}, android.graphics.Shader.TileMode.CLAMP));
            glow.setShader(new android.graphics.LinearGradient(0, m - size, 0, m, Color.argb(solid ? 0 : 120, 255, 255, 255), Color.argb(0, 255, 255, 255), android.graphics.Shader.TileMode.CLAMP));
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(px(1.5f));
            rim.setShader(new android.graphics.LinearGradient(m - size, m - size, m + size, m + size, new int[] {Color.WHITE, Color.argb(90, 255, 255, 255), Color.argb(210, 255, 255, 255)}, null, android.graphics.Shader.TileMode.CLAMP));
            ring.setColor(color(R.color.brand));
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(px(3));
            ring.setStrokeCap(Paint.Cap.ROUND);
            white.setColor(Color.WHITE);
            say();
        }

        private void say() { setContentDescription(busy ? "OpenAir is working. Touch to take control." : listen ? "The microphone is on. Touch to turn it off." : handsFree() ? "OpenAir. Touch to talk, hold to type." : "OpenAir. Touch to type, hold to talk."); }
        void busy(boolean b) { if (busy != b) { busy = b; say(); invalidate(); } }
        void listen(boolean b) { listen = b; level = 0; say(); invalidate(); }
        void loud(float v) { level = level * 0.6f + v * 0.4f; }

        /** Gives way under the finger and springs back. */
        void press(boolean down) {
            setPressed(down);
            if (!moves) return;
            animate().scaleX(down ? 0.88f : 1).scaleY(down ? 0.88f : 1).setDuration(down ? 90 : 340).setInterpolator(down ? new android.view.animation.DecelerateInterpolator() : new android.view.animation.OvershootInterpolator(3));
        }

        /** A circle whose edge swings a little, like a drop. how is 0 for a plain circle. */
        private void shape(float m, float r, float how, float t) {
            drop.reset();
            int n = 48;
            for (int i = 0; i <= n; i++) {
                double a = 2 * Math.PI * i / n;
                double x = r + px(3) * how * (0.6 * Math.sin(3 * a + t * 3.1) + 0.4 * Math.sin(2 * a - t * 2.3));
                float px = (float) (m + x * Math.cos(a)), py = (float) (m + x * Math.sin(a));
                if (i == 0) drop.moveTo(px, py); else drop.lineTo(px, py);
            }
            drop.close();
        }

        @Override protected void onDraw(Canvas c) {
            float m = getWidth() / 2f, r = px(24), t = (SystemClock.uptimeMillis() % 1000000) / 1000f;
            if (listen) {
                ring.setAlpha(110);
                c.drawCircle(m, m, r + px(1) + px(4) * level, ring);
                ring.setAlpha(255);
            }
            shape(m, busy ? r - px(1) : r, moves && listen ? 0.25f + 0.75f * level : 0, t);
            c.drawPath(drop, body);
            c.save();
            c.clipPath(drop);
            c.drawOval(new RectF(m - px(17), m - px(23), m + px(17), m - px(2)), glow);
            c.restore();
            c.drawPath(drop, rim);
            int half = px(15);
            if (listen) { mic(c, m); postInvalidateDelayed(moves ? 24 : 120); return; }
            mark.setBounds(Math.round(m) - half, Math.round(m) - half, Math.round(m) + half, Math.round(m) + half);
            mark.draw(c);
            if (busy) {
                float turn = (SystemClock.uptimeMillis() % 1100) / 1100f * 360, o = r + px(3);
                c.drawArc(new RectF(m - o, m - o, m + o, m + o), turn, 250, false, ring);
                postInvalidateDelayed(24);
            }
        }

        /** A microphone in place of the mark, so it is plain to see that it is on. */
        private void mic(Canvas c, float m) {
            white.setStyle(Paint.Style.FILL);
            c.drawRoundRect(new RectF(m - px(4), m - px(11), m + px(4), m + px(3)), px(4), px(4), white);
            white.setStyle(Paint.Style.STROKE);
            white.setStrokeWidth(px(2));
            c.drawArc(new RectF(m - px(8), m - px(8), m + px(8), m + px(7)), 0, 180, false, white);
            c.drawLine(m, m + px(7), m, m + px(11), white);
        }
    }
}
