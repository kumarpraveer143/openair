package com.timidlly.openair.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Reading and working the screen. Every action goes through the safety gate first. */
public final class ScreenTools {
    /** Gives the person's own notes for an app, shown the first time that app is on screen in a task. */
    public interface AppNotes { String forApp(String app, String appName); }

    public static final int PICTURE_SIDE = 1400;

    private static final String OFF = "OpenAir is not switched on in Android's Accessibility settings, so it cannot see or press anything. "
            + "Ask the person to switch it on. The open_settings tool can open the page.";
    private static final String EFFECT = "What pressing it does. none: only opens, moves or selects. send: sends or posts something. "
            + "call: starts a call. pay: spends money or places an order. delete: removes or cancels something. "
            + "accept: installs, allows, agrees, signs up or signs out. change: changes a setting. Be honest: the person sees it.";

    private final ScreenDriver driver;
    private final AppNotes notes;
    private Screen last;
    private int pictureWidth;
    private int pictureHeight;
    /** The screen the model saw when it chose the steps of this turn. */
    private Screen seen;
    private Tool.Cancel breaksOf;
    private int breaks;
    private final Set<String> noted = new HashSet<String>();

    public ScreenTools(ScreenDriver driver, AppNotes notes) {
        this.driver = driver;
        this.notes = notes;
    }

    /** Called when a task starts, so app notes are given again. */
    public synchronized void newTask() {
        noted.clear();
        last = null;
        seen = null;
    }

    public synchronized Screen lastScreen() { return last; }

    public List<Tool> tools() {
        return new ArrayList<Tool>(Arrays.asList(look, picture, tap, tapAt, type, scroll, swipe, draw, pinch, doubleTap, key, wait, show));
    }

    // ---- shared steps ----

    private synchronized String look(Tool.Context c) {
        String back = breaksOf == c.cancel && breaks != c.cancel.breaks() ? "The person used the phone themselves for a while, then handed it back. This is the screen now.\n" : "";
        breaksOf = c.cancel;
        breaks = c.cancel.breaks();
        last = driver.read();
        return back + shown(c);
    }

    /** Waits while the person has the phone. Afterwards the old plan for this step no longer counts, so it says what is there now. */
    private Tool.Result handedBack(Tool.Context c) throws Tool.StoppedException {
        c.cancel.check();
        if (breaksOf != c.cancel || breaks == c.cancel.breaks()) return null;
        return Tool.Result.fail("Not run. " + look(c));
    }

    private String shown(Tool.Context c) {
        String no = c.gate.refusal(last.app, last.allText(), "");
        if (no != null && !Text.blank(c.gate.rules().onlyApp)) {
            return "App: " + last.appName + ". " + no + " Its screen is not shown.";
        }
        String s = last.describe();
        if (no != null) s += "\n" + no;
        String own = notes == null || c.external || !noted.add(last.app) ? "" : notes.forApp(last.app, last.appName);
        if (!Text.blank(own)) s += "\nThe person's own notes for this app: " + Text.clip(own, 1500);
        return s;
    }

    private Tool.Result after(String done, SafetyGate.Decision d, Tool.Context c) throws Tool.StoppedException {
        String before = last == null ? "" : last.fingerprint();
        driver.settle(c.more ? 900 : 1800);
        c.cancel.check();
        String now = look(c);
        if (c.more && !now.startsWith("The person used")) return Tool.Result.ok(done).decided(d.tag());
        String same = last != null && last.fingerprint().equals(before) ? " The screen did not change." : "";
        return Tool.Result.ok(done + same + "\n" + now).decided(d.tag());
    }

    private SafetyGate.Step step(SafetyGate.Kind declared, Screen.Element e, String action) {
        SafetyGate.Step s = new SafetyGate.Step();
        s.declared = declared;
        s.app = last.app;
        s.appName = last.appName;
        s.screenText = last.allText();
        s.action = action;
        if (e != null) {
            s.label = e.text.isEmpty() ? e.hint : e.text;
            s.editable = e.editable;
        }
        return s;
    }

    private static Tool.Result refused(SafetyGate.Decision d) { return Tool.Result.fail(d.why).decided(d.tag()); }

    private static String name(Screen.Element e) {
        String t = e.password ? "password field" : !e.text.isEmpty() ? e.text : !e.hint.isEmpty() ? e.hint : e.role;
        return "\"" + Text.clip(Text.oneLine(t), 60) + "\"";
    }

    /**
     * The element a number means. For a later step of the same turn the number is from the screen before the first
     * step, so the same element is looked up on the screen as it is now. Two that look alike count as none.
     */
    private Screen.Element element(Map<String, Object> args, Tool.Context c) {
        if (last == null) return null;
        int id = (int) Json.num(args, "element", -1);
        if (c.before == 0) seen = last;
        if (c.before == 0 || seen == null) return last.find(id);
        Screen.Element old = seen.find(id), found = null;
        if (old == null || !seen.app.equals(last.app)) return null;
        for (Screen.Element e : last.elements) {
            boolean words = old.editable ? e.hint.equals(old.hint) : e.text.equals(old.text) && e.hint.equals(old.hint);
            if (!e.role.equals(old.role) || !words) continue;
            if (e.left == old.left && e.top == old.top) return e;
            if (found != null) return null;
            found = e;
        }
        return found;
    }

    private static Tool.Result gone(Map<String, Object> args) {
        return Tool.Result.fail("There is no element " + args.get("element") + " on the screen now. Call look, then use a number from it.");
    }

    // ---- tools ----

    private final Tool look = new Tool("look", Tool.Scope.SCREEN, true,
            "Read the screen: the app in front and its numbered elements. Actions already return the new screen, so use this to start or after waiting.",
            Tool.object(Tool.need())) {
        @Override public Result run(Map<String, Object> args, Context c) {
            if (!driver.ready()) return Result.fail(OFF);
            return Result.ok(look(c));
        }
    };

    private final Tool picture = new Tool("screenshot", Tool.Scope.SCREEN, true,
            "Take a picture of the screen, for maps, photos, games or anything look does not list. tap_at uses this picture's pixels.",
            Tool.object(Tool.need())) {
        @Override public Result run(Map<String, Object> args, Context c) {
            if (!driver.ready()) return Result.fail(OFF);
            String text = look(c);
            synchronized (ScreenTools.this) {
                if (last.hidden || last.locked || text.contains("Its screen is not shown")) return Result.fail(text);
                for (Screen.Element e : last.elements) {
                    if (e.password && !e.text.isEmpty() && !e.text.matches("[\u2022*\u25cf\u00b7\\s]*")) {
                        return Result.fail("A password is showing on this screen, so no picture was taken.\n" + text);
                    }
                }
                Image img = driver.picture(PICTURE_SIDE);
                if (img == null) return Result.fail("Android did not allow a picture of this screen.\n" + text);
                int[] size = jpegSize(img.data);
                pictureWidth = size[0];
                pictureHeight = size[1];
                return Result.ok("Picture " + pictureWidth + "x" + pictureHeight + ".\n" + text, img);
            }
        }
    };

    private final Tool tap = new Tool("tap", Tool.Scope.ACT, false,
            "Press an element by its number from the last screen.",
            Tool.object(Tool.need("element", "effect"),
                    "element", Tool.integer("The number in brackets"),
                    "effect", Tool.choice(EFFECT, "none", "send", "call", "pay", "delete", "accept", "change"),
                    "detail", Tool.text("For anything but none: what exactly, such as the message and who gets it, or the item and price. The person reads this before saying yes."),
                    "hold", Tool.flag("Press and hold"))) {
        @Override public Result run(Map<String, Object> args, Context c) throws StoppedException {
            if (!driver.ready()) return Result.fail(OFF);
            Result back = handedBack(c);
            if (back != null) return back;
            Screen.Element e = element(args, c);
            if (e == null) return gone(args);
            if (!e.enabled) return Result.fail(name(e) + " is disabled right now.");
            boolean hold = Json.bool(args, "hold", false);
            SafetyGate.Step s = step(SafetyGate.kind(Json.str(args, "effect")), e, (hold ? "Hold " : "Press ") + name(e));
            s.detail = Text.clip(Json.str(args, "detail"), 600);
            SafetyGate.Decision d = c.gate.check(s, c);
            if (d.answer != SafetyGate.Answer.ALLOW) return refused(d);
            String problem = driver.press(e, hold);
            if (problem != null) return Result.fail(problem + "\n" + look(c)).decided(d.tag());
            return after("Pressed " + name(e) + ".", d, c);
        }
    };

    private final Tool tapAt = new Tool("tap_at", Tool.Scope.ACT, false,
            "Press a point on the last screenshot, for things without a number. Take a screenshot first.",
            Tool.object(Tool.need("x", "y", "target", "effect"),
                    "x", Tool.integer("Pixels from the left of the last screenshot"),
                    "y", Tool.integer("Pixels from the top of the last screenshot"),
                    "target", Tool.text("What is there, in a few words"),
                    "effect", Tool.choice(EFFECT, "none", "send", "call", "pay", "delete", "accept", "change"),
                    "detail", Tool.text("For anything but none: what exactly. The person reads this before saying yes."),
                    "hold", Tool.flag("Press and hold"))) {
        @Override public Result run(Map<String, Object> args, Context c) throws StoppedException {
            if (!driver.ready()) return Result.fail(OFF);
            Result back = handedBack(c);
            if (back != null) return back;
            if (last == null || pictureWidth == 0) return Result.fail("Take a screenshot first, then use its pixels.");
            long px = Json.num(args, "x", -1), py = Json.num(args, "y", -1);
            if (px < 0 || py < 0 || px >= pictureWidth || py >= pictureHeight) {
                return Result.fail("That point is outside the last picture, which is " + pictureWidth + "x" + pictureHeight + ".");
            }
            Screen now = driver.read();
            if (!now.app.equals(last.app)) return Result.fail("The app on screen changed since the picture.\n" + look(c));
            int x = (int) (px * last.width / pictureWidth), y = (int) (py * last.height / pictureHeight);
            Screen.Element under = now.at(x, y);
            boolean hold = Json.bool(args, "hold", false);
            String target = Json.str(args, "target");
            SafetyGate.Step s = step(SafetyGate.kind(Json.str(args, "effect")), under,
                    (hold ? "Hold " : "Press ") + (under == null ? "\"" + Text.clip(target, 60) + "\"" : name(under)));
            // The model's own words count too, so a button that is only a picture is still read.
            s.label = (Text.blank(s.label) ? "" : s.label + "\n") + target;
            s.unknownTarget = under == null || Text.blank(under.text) && Text.blank(under.hint);
            s.detail = Text.clip(Json.str(args, "detail"), 600);
            SafetyGate.Decision d = c.gate.check(s, c);
            if (d.answer != SafetyGate.Answer.ALLOW) return refused(d);
            if (d.asked && !driver.read().app.equals(now.app)) return Result.fail("The app on screen changed while waiting.\n" + look(c));
            String problem = driver.pressAt(x, y, hold);
            if (problem != null) return Result.fail(problem + "\n" + look(c)).decided(d.tag());
            return after("Pressed \"" + Text.clip(target, 60) + "\".", d, c);
        }
    };

    private final Tool type = new Tool("type_text", Tool.Scope.ACT, false,
            "Type into a field by its number. Never use it for passwords, PINs, card numbers or one-time codes: ask the person to type those.",
            Tool.object(Tool.need("element", "text"),
                    "element", Tool.integer("The number of the field"),
                    "text", Tool.text("What to type"),
                    "add", Tool.flag("Add to what is there instead of replacing it"),
                    "enter", Tool.flag("Then press the keyboard's Enter, Search or Send key"),
                    "effect", Tool.choice("With enter: what the Enter key does here. " + EFFECT, "none", "send", "call", "pay", "delete", "accept", "change"))) {
        @Override public Result run(Map<String, Object> args, Context c) throws StoppedException {
            if (!driver.ready()) return Result.fail(OFF);
            Result back = handedBack(c);
            if (back != null) return back;
            Screen.Element e = element(args, c);
            if (e == null) return gone(args);
            if (e.password || secretField(e)) {
                return Result.fail("That field is for a password, PIN, card number or code. Only the person types those. Ask them to do it, then go on.").decided("refused");
            }
            if (!e.editable) return Result.fail(name(e) + " is not a field you can type in.");
            String text = Json.str(args, "text");
            if (text.length() > 20000) return Result.fail("That text is too long to type.");
            SafetyGate.Decision d = c.gate.check(step(SafetyGate.Kind.NONE, e, "Type into " + name(e) + ": " + Text.clip(text, 200)), c);
            if (d.answer != SafetyGate.Answer.ALLOW) return refused(d);
            String problem = driver.type(e, text, !Json.bool(args, "add", false));
            if (problem != null) return Result.fail(problem + "\n" + look(c)).decided(d.tag());
            if (!Json.bool(args, "enter", false)) return after("Typed.", d, c);
            driver.settle(400);
            look(c);
            Screen.Element field = focusedOr(e);
            boolean search = search(field) || search(e);
            SafetyGate.Kind effect = SafetyGate.kind(Json.str(args, "effect"));
            // Enter outside a search box or a web address often sends, so the gate treats it as sending.
            if (!search && effect == SafetyGate.Kind.NONE) effect = SafetyGate.Kind.SEND;
            SafetyGate.Step s = step(effect, field, "Press Enter after typing: " + Text.clip(text, 200));
            s.detail = Text.clip(text, 600);
            d = c.gate.check(s, c);
            if (d.answer != SafetyGate.Answer.ALLOW) return Result.fail("Typed, but Enter was not pressed. " + d.why).decided(d.tag());
            problem = driver.enter(field);
            if (problem != null) return Result.fail(problem + "\n" + look(c)).decided(d.tag());
            return after("Typed and pressed Enter.", d, c);
        }
    };

    private Screen.Element focusedOr(Screen.Element e) {
        for (Screen.Element x : last.elements) if (x.focused && x.editable) return x;
        return e;
    }

    private static boolean search(Screen.Element e) {
        return SafetyGate.fold(e.hint + " " + e.text + " " + e.role).matches(
                ".*\\b(search|find|url|web address|address bar|look up|filter|buscar|recherche|suche)\\b.*|.*(\u0916\u094b\u091c|\u641c\u7d22|\u691c\u7d22|\uac80\uc0c9|\u0628\u062d\u062b|\u043f\u043e\u0438\u0441\u043a).*");
    }

    static boolean secretField(Screen.Element e) {
        return SafetyGate.fold(e.hint + " " + (e.editable && e.text.length() < 40 ? e.text : "")).matches(
                ".*\\b(password|passcode|pin|upi pin|mpin|cvv|cvc|card number|otp|one[- ]time (code|password)|verification code|security code|recovery phrase|seed phrase)\\b.*");
    }

    private final Tool scroll = new Tool("scroll", Tool.Scope.ACT, false,
            "Scroll a list or page. Leave element out to scroll the main one.",
            Tool.object(Tool.need("direction"),
                    "direction", Tool.choice("Which way to move through the content", "down", "up", "left", "right"),
                    "element", Tool.integer("A numbered element that scrolls"))) {
        @Override public Result run(Map<String, Object> args, Context c) throws StoppedException {
            if (!driver.ready()) return Result.fail(OFF);
            Result back = handedBack(c);
            if (back != null) return back;
            if (last == null) look(c);
            Screen.Element e = args.get("element") == null ? biggestScroller() : element(args, c);
            SafetyGate.Step s = step(SafetyGate.Kind.NONE, null, "Scroll " + Json.str(args, "direction"));
            SafetyGate.Decision d = c.gate.check(s, c);
            if (d.answer != SafetyGate.Answer.ALLOW) return refused(d);
            String problem = driver.scroll(e, Json.str(args, "direction"));
            if (problem != null) return Result.fail(problem + "\n" + look(c)).decided(d.tag());
            return after("Scrolled " + Json.str(args, "direction") + ".", d, c);
        }
    };

    private Screen.Element biggestScroller() {
        Screen.Element best = null;
        for (Screen.Element e : last.elements) if (e.scrollable && (best == null || e.area() > best.area())) best = e;
        return best;
    }

    private final Tool swipe = new Tool("swipe", Tool.Scope.ACT, false,
            "Drag a finger from one point to another, in the screen's own size (not the picture's). For sliders, carousels, maps and pulling panels.",
            Tool.object(Tool.need("x1", "y1", "x2", "y2", "purpose", "effect"),
                    "x1", Tool.integer("Start, from the left"), "y1", Tool.integer("Start, from the top"),
                    "x2", Tool.integer("End, from the left"), "y2", Tool.integer("End, from the top"),
                    "purpose", Tool.text("What this does, in a few words"),
                    "effect", Tool.choice(EFFECT, "none", "send", "call", "pay", "delete", "accept", "change"),
                    "slow", Tool.flag("Drag slowly, to move or hold something"))) {
        @Override public Result run(Map<String, Object> args, Context c) throws StoppedException {
            if (!driver.ready()) return Result.fail(OFF);
            Result back = handedBack(c);
            if (back != null) return back;
            if (last == null) look(c);
            int x1 = (int) Json.num(args, "x1", -1), y1 = (int) Json.num(args, "y1", -1);
            int x2 = (int) Json.num(args, "x2", -1), y2 = (int) Json.num(args, "y2", -1);
            if (Math.min(Math.min(x1, y1), Math.min(x2, y2)) < 0 || Math.max(x1, x2) > last.width || Math.max(y1, y2) > last.height) {
                return Result.fail("Those points are outside the screen, which is " + last.width + "x" + last.height + ".");
            }
            String purpose = Json.str(args, "purpose");
            Screen.Element under = last.at(x1, y1);
            SafetyGate.Step s = step(SafetyGate.kind(Json.str(args, "effect")), under, "Swipe: " + Text.clip(purpose, 100));
            s.label = purpose + (under == null ? "" : "\n" + under.text);
            s.editable = false;
            SafetyGate.Decision d = c.gate.check(s, c);
            if (d.answer != SafetyGate.Answer.ALLOW) return refused(d);
            String problem = driver.swipe(x1, y1, x2, y2, Json.bool(args, "slow", false) ? 1200 : 300);
            if (problem != null) return Result.fail(problem).decided(d.tag());
            return after("Swiped.", d, c);
        }
    };

    private final Tool draw = new Tool("draw", Tool.Scope.ACT, false,
            "Draw with a finger in the app that is open, such as a sketch, a shape, handwriting or a mark on a photo. First open a blank page and choose the pen, colour and size with tap. "
                    + "Then take a screenshot to see where the page is. Afterwards take one again to check the drawing.",
            Tool.object(Tool.need("paths", "purpose", "effect"),
                    "paths", Json.obj("type", "array", "description", "SVG path data on a sheet of 1000 by 1000, one line of the pen in each, in the order to draw them. For example: M100 500 L500 100 L900 500", "items", Json.obj("type", "string")),
                    "purpose", Tool.text("What you draw, in a few words"),
                    "left", Tool.integer("The part of the screen to draw in, in the screen's own size. Leave these four out to use the middle of the screen"), "top", Tool.integer("Its top"),
                    "right", Tool.integer("Its right"), "bottom", Tool.integer("Its bottom"),
                    "effect", Tool.choice(EFFECT + " A signature is accept.", "none", "send", "call", "pay", "delete", "accept", "change"))) {
        @Override public Result run(Map<String, Object> args, Context c) throws StoppedException {
            if (!driver.ready()) return Result.fail(OFF);
            Result back = handedBack(c);
            if (back != null) return back;
            if (last == null) look(c);
            int l = (int) Json.num(args, "left", last.width / 12), t = (int) Json.num(args, "top", last.height / 5);
            int r = (int) Json.num(args, "right", last.width - last.width / 12), b = (int) Json.num(args, "bottom", last.height * 4 / 5);
            if (l < 0 || t < 0 || r > last.width || b > last.height || r - l < 40 || b - t < 40) {
                return Result.fail("That part is too small or outside the screen, which is " + last.width + "x" + last.height + ".");
            }
            java.util.List<double[]> read = new ArrayList<double[]>();
            try {
                for (Object p : Json.list(args.get("paths"))) read.addAll(Strokes.read(String.valueOf(p)));
            } catch (IllegalArgumentException e) {
                return Result.fail("Nothing was drawn: " + e.getMessage() + ".");
            }
            if (read.isEmpty()) return Result.fail("There is nothing to draw.");
            if (read.size() > Strokes.MOST) return Result.fail("Nothing was drawn: " + read.size() + " lines are too many at once. Use at most " + Strokes.MOST + ", and draw the rest after that.");
            java.util.List<int[]> ways = Strokes.fit(read, l, t, r, b);
            String purpose = Json.str(args, "purpose");
            SafetyGate.Kind kind = SafetyGate.kind(Json.str(args, "effect"));
            if (kind == SafetyGate.Kind.NONE && purpose.toLowerCase(java.util.Locale.ROOT).matches(".*\\b(signature|sign (here|it|the)|autograph)\\b.*")) kind = SafetyGate.Kind.ACCEPT;
            SafetyGate.Step s = step(kind, null, "Draw " + Text.clip(purpose, 100));
            // A line that starts on a button presses it, so those words count too.
            StringBuilder under = new StringBuilder(purpose);
            for (int[] w : ways) {
                Screen.Element e = last.at(w[0], w[1]);
                if (e != null && e.clickable && under.indexOf(e.text) < 0) under.append('\n').append(e.text);
            }
            s.label = under.toString();
            s.detail = Text.clip(purpose, 600);
            SafetyGate.Decision d = c.gate.check(s, c);
            if (d.answer != SafetyGate.Answer.ALLOW) return refused(d);
            String app = last.app;
            int drawn = 0;
            for (int[] w : ways) {
                c.cancel.check();
                Result taken = handedBack(c);
                if (taken != null) return Result.fail("Only the first " + drawn + " of " + ways.size() + " lines were drawn. " + taken.text).decided(d.tag());
                String problem = driver.fingers(java.util.Collections.singletonList(w), Strokes.time(w));
                if (problem == null && ++drawn % 8 == 0 && !driver.read().app.equals(app)) problem = "Another app came to the front.";
                if (problem != null) return Result.fail(problem + " Only the first " + drawn + " of " + ways.size() + " lines were drawn.\n" + look(c)).decided(d.tag());
            }
            return after("Drew " + drawn + (drawn == 1 ? " line." : " lines."), d, c);
        }
    };

    private final Tool pinch = new Tool("pinch", Tool.Scope.ACT, false, "Zoom with two fingers, in a photo, a map or a page.",
            Tool.object(Tool.need("zoom"), "zoom", Tool.choice("in makes things bigger", "in", "out"),
                    "x", Tool.integer("The middle, in the screen's own size. Leave both out for the middle of the screen"), "y", Tool.integer("The middle, from the top"))) {
        @Override public Result run(Map<String, Object> args, Context c) throws StoppedException {
            if (!driver.ready()) return Result.fail(OFF);
            Result back = handedBack(c);
            if (back != null) return back;
            if (last == null) look(c);
            int x = (int) Json.num(args, "x", last.width / 2), y = (int) Json.num(args, "y", last.height / 2);
            int near = last.width / 14, far = Math.min(last.width * 2 / 5, Math.min(Math.min(x, last.width - x), Math.min(y, last.height - y)) - 4);
            if (far <= near * 2) return Result.fail("That is too close to the edge, or outside the screen, which is " + last.width + "x" + last.height + ".");
            SafetyGate.Decision d = c.gate.check(step(SafetyGate.Kind.NONE, null, "Zoom " + Json.str(args, "zoom")), c);
            if (d.answer != SafetyGate.Answer.ALLOW) return refused(d);
            int from = Json.str(args, "zoom").equals("in") ? near : far, to = from == near ? far : near;
            String problem = driver.fingers(Arrays.asList(new int[] {x - from, y, x - to, y}, new int[] {x + from, y, x + to, y}), 450);
            if (problem != null) return Result.fail(problem).decided(d.tag());
            return after("Zoomed " + Json.str(args, "zoom") + ".", d, c);
        }
    };

    private final Tool doubleTap = new Tool("double_tap", Tool.Scope.ACT, false, "Press a point twice quickly, for zooming or for what an app does on a double tap.",
            Tool.object(Tool.need("x", "y", "target", "effect"), "x", Tool.integer("From the left, in the screen's own size"), "y", Tool.integer("From the top"), "target", Tool.text("What is there, in a few words"),
                    "effect", Tool.choice(EFFECT, "none", "send", "call", "pay", "delete", "accept", "change"))) {
        @Override public Result run(Map<String, Object> args, Context c) throws StoppedException {
            if (!driver.ready()) return Result.fail(OFF);
            Result back = handedBack(c);
            if (back != null) return back;
            if (last == null) look(c);
            int x = (int) Json.num(args, "x", -1), y = (int) Json.num(args, "y", -1);
            if (x < 0 || y < 0 || x >= last.width || y >= last.height) return Result.fail("That point is outside the screen, which is " + last.width + "x" + last.height + ".");
            String target = Json.str(args, "target");
            Screen.Element under = last.at(x, y);
            SafetyGate.Step s = step(SafetyGate.kind(Json.str(args, "effect")), under, "Double tap " + (under == null ? "\"" + Text.clip(target, 60) + "\"" : name(under)));
            s.label = (Text.blank(s.label) ? "" : s.label + "\n") + target;
            SafetyGate.Decision d = c.gate.check(s, c);
            if (d.answer != SafetyGate.Answer.ALLOW) return refused(d);
            String problem = driver.doubleTap(x, y);
            if (problem != null) return Result.fail(problem).decided(d.tag());
            return after("Double-tapped \"" + Text.clip(target, 60) + "\".", d, c);
        }
    };

    private final Tool key = new Tool("press_key", Tool.Scope.ACT, false,
            "Press Back, Home or Recents, or open the notification panel or quick settings.",
            Tool.object(Tool.need("key"),
                    "key", Tool.choice("Which", "back", "home", "recents", "notifications", "quick_settings", "lock"))) {
        @Override public Result run(Map<String, Object> args, Context c) throws StoppedException {
            if (!driver.ready()) return Result.fail(OFF);
            Result back = handedBack(c);
            if (back != null) return back;
            c.cancel.check();
            String k = Json.str(args, "key");
            // Leaving a place is always allowed, also from a page where nothing may be pressed.
            if (c.gate.rules().mode != SafetyGate.Mode.DO) {
                return Result.fail("Nothing was pressed, because OpenAir is not in Do it mode. It would have been: " + k + ".").decided("dry run");
            }
            String problem = driver.global(k);
            if (problem != null) return Result.fail(problem);
            driver.settle(1500);
            return Result.ok("Pressed " + k + ".\n" + look(c)).decided("allowed");
        }
    };

    private final Tool wait = new Tool("wait", Tool.Scope.SCREEN, true,
            "Wait for something to load, then read the screen.",
            Tool.object(Tool.need("seconds"), "seconds", Tool.integer("1 to 20"),
                    "until", Tool.text("Stop early when this text is on the screen"))) {
        @Override public Result run(Map<String, Object> args, Context c) throws StoppedException, InterruptedException {
            if (!driver.ready()) return Result.fail(OFF);
            long end = System.currentTimeMillis() + 1000 * Math.max(1, Math.min(20, Json.num(args, "seconds", 2)));
            String until = SafetyGate.fold(Json.str(args, "until"));
            while (System.currentTimeMillis() < end) {
                c.cancel.check();
                if (!until.isEmpty() && SafetyGate.fold(driver.read().allText()).contains(until)) break;
                Thread.sleep(Math.min(300, Math.max(1, end - System.currentTimeMillis())));
            }
            return Result.ok(look(c));
        }
    };

    private final Tool show = new Tool("show", Tool.Scope.SCREEN, true,
            "Draw on the screen to show the person where something is, without pressing it. Use it in Guide mode and when they ask where something is.",
            Tool.object(Tool.need("shape"),
                    "shape", Tool.choice("What to draw", "box", "circle", "arrow", "clear"),
                    "element", Tool.integer("The number of the element to point at"),
                    "label", Tool.text("A few words shown next to it, such as: Press here"))) {
        @Override public Result run(Map<String, Object> args, Context c) {
            if (!driver.ready()) return Result.fail(OFF);
            String shape = Json.str(args, "shape");
            if (shape.equals("clear")) {
                driver.show("clear", 0, 0, 0, 0, "");
                return Result.ok("Cleared.");
            }
            Screen.Element e = element(args, c);
            if (e == null) return gone(args);
            driver.show(shape, e.left, e.top, e.right, e.bottom, Text.clip(Json.str(args, "label"), 80));
            return Result.ok("Shown on " + name(e) + ".");
        }
    };

    /** Width and height from a JPEG's own header, or PNG's. */
    static int[] jpegSize(byte[] d) {
        if (d.length > 24 && (d[0] & 255) == 0x89 && d[1] == 'P') {
            return new int[] {((d[16] & 255) << 24) | ((d[17] & 255) << 16) | ((d[18] & 255) << 8) | (d[19] & 255),
                    ((d[20] & 255) << 24) | ((d[21] & 255) << 16) | ((d[22] & 255) << 8) | (d[23] & 255)};
        }
        int i = 2;
        while (i + 9 < d.length) {
            if ((d[i] & 255) != 0xFF) { i++; continue; }
            int marker = d[i + 1] & 255;
            if (marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                return new int[] {((d[i + 7] & 255) << 8) | (d[i + 8] & 255), ((d[i + 5] & 255) << 8) | (d[i + 6] & 255)};
            }
            if (marker == 0xFF) { i++; continue; }
            if (marker == 0xD8 || marker == 1 || marker >= 0xD0 && marker <= 0xD7) { i += 2; continue; }
            i += 2 + (((d[i + 2] & 255) << 8) | (d[i + 3] & 255));
        }
        return new int[] {0, 0};
    }
}
