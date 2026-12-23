package com.timidlly.openair.core;

import java.util.ArrayList;
import java.util.List;

/** What is on the screen at one moment, as numbered elements. */
public final class Screen {
    public static final class Element {
        public int id;
        public String role = "text";
        public String text = "";
        public String hint = "";
        public int left, top, right, bottom;
        public boolean clickable, longClickable, editable, password, scrollable, checkable, checked, selected, focused;
        public boolean enabled = true;

        public int x() { return (left + right) / 2; }
        public int y() { return (top + bottom) / 2; }
        public boolean contains(int x, int y) { return x >= left && x < right && y >= top && y < bottom; }
        public long area() { return (long) Math.max(0, right - left) * Math.max(0, bottom - top); }
    }

    public String app = "";
    public String appName = "";
    public String title = "";
    public int width, height;
    /** Set when Android hid the screen from OpenAir. */
    public boolean hidden;
    public boolean locked;
    public boolean keyboard;
    public final List<Element> elements = new ArrayList<Element>();

    public Element find(int id) {
        for (Element e : elements) if (e.id == id) return e;
        return null;
    }

    /** The smallest pressable element under a point. */
    public Element at(int x, int y) {
        Element best = null;
        for (Element e : elements) {
            if (!e.contains(x, y) || !(e.clickable || e.editable || e.longClickable)) continue;
            if (best == null || e.area() <= best.area()) best = e;
        }
        return best;
    }

    public String allText() {
        StringBuilder sb = new StringBuilder(title);
        for (Element e : elements) {
            if (e.password) continue;
            if (!e.text.isEmpty()) sb.append('\n').append(e.text);
        }
        return sb.toString();
    }

    /** Changes when anything a person would notice changes. Used to spot steps that do nothing. */
    public String fingerprint() {
        StringBuilder sb = new StringBuilder(app).append('|').append(title);
        for (Element e : elements) {
            sb.append('|').append(e.role).append(e.text).append(e.checked).append(e.selected).append(e.focused)
                    .append(e.left / 8).append(',').append(e.top / 8);
        }
        return Text.sha256Hex(sb.toString());
    }

    private static final int MAX_ELEMENTS = 220;
    private static final int MAX_CHARS = 14000;

    /**
     * The screen as the model reads it. Everything between the markers came from an app, so the model is told
     * to treat it as information. The end marker cannot be forged, because "<" is taken out of app text.
     */
    public String describe() {
        StringBuilder sb = new StringBuilder();
        sb.append("App: ").append(clean(appName, 60)).append(" (").append(clean(app, 120)).append(")");
        if (!title.isEmpty()) sb.append(", window: ").append(clean(title, 80));
        sb.append(". Size ").append(width).append('x').append(height).append('.');
        if (keyboard) sb.append(" The keyboard is open.");
        if (locked) return sb.append("\nThe phone is locked. Only the person can unlock it.").toString();
        if (hidden) return sb.append("\nThis app hides its screen, so nothing can be read or pressed here.").toString();
        sb.append("\n<screen>\n");
        int shown = 0;
        for (Element e : elements) {
            if (shown >= MAX_ELEMENTS || sb.length() > MAX_CHARS) {
                sb.append("(").append(elements.size() - shown).append(" more elements not shown; scroll to see them)\n");
                break;
            }
            sb.append('[').append(e.id).append("] ").append(e.role);
            if (e.password) sb.append(" \"(password, hidden)\"");
            else if (!e.text.isEmpty()) sb.append(" \"").append(clean(e.text, 300)).append('"');
            if (!e.hint.isEmpty() && !e.hint.equals(e.text)) sb.append(" hint \"").append(clean(e.hint, 80)).append('"');
            if (e.checkable) sb.append(e.checked ? " on" : " off");
            if (e.selected) sb.append(" selected");
            if (e.focused) sb.append(" focused");
            if (e.scrollable) sb.append(" scrolls");
            if (!e.enabled) sb.append(" disabled");
            if (e.clickable || e.editable) sb.append(" @").append(e.x()).append(',').append(e.y());
            sb.append('\n');
            shown++;
        }
        if (shown == 0) sb.append("(no readable elements; take a screenshot to see it)\n");
        return sb.append("</screen>").toString();
    }

    static String clean(String s, int max) {
        return Text.clip(Text.oneLine(s).replace('<', '\u2039').replace('>', '\u203a').replace('"', '\''), max);
    }
}
