package com.timidlly.openair.core;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Turns SVG path data, which AI models write well, into finger strokes on the screen. */
public final class Strokes {
    public static final int MOST = 80;
    private static final Pattern PART = Pattern.compile("([MmLlHhVvCcSsQqTtAaZz])|([-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?)|([\\s,]+)|(.)");

    private Strokes() {}

    /** Each stroke is x, y, x, y and so on. Throws IllegalArgumentException with the reason in plain words. */
    public static List<double[]> read(String path) {
        List<double[]> out = new ArrayList<double[]>();
        List<Object> parts = new ArrayList<Object>();
        Matcher m = PART.matcher(path);
        while (m.find()) {
            if (m.group(4) != null) throw new IllegalArgumentException("\"" + m.group(4) + "\" does not belong in a path");
            if (m.group(1) != null) parts.add(m.group(1).charAt(0)); else if (m.group(2) != null) parts.add(Double.parseDouble(m.group(2)));
        }
        List<Double> line = new ArrayList<Double>();
        double x = 0, y = 0, sx = 0, sy = 0, cx = 0, cy = 0;
        char last = ' ';
        for (int i = 0; i < parts.size(); ) {
            char c;
            if (parts.get(i) instanceof Character) c = (Character) parts.get(i++);
            else if (last == ' ' || last == 'Z' || last == 'z') throw new IllegalArgumentException("a path starts with M");
            else c = last == 'M' ? 'L' : last == 'm' ? 'l' : last;
            if (last == ' ' && c != 'M' && c != 'm') throw new IllegalArgumentException("a path starts with M");
            char big = Character.toUpperCase(c);
            int need = "MLT".indexOf(big) >= 0 ? 2 : "HV".indexOf(big) >= 0 ? 1 : big == 'C' ? 6 : "SQ".indexOf(big) >= 0 ? 4 : big == 'A' ? 7 : 0;
            double[] n = new double[need];
            for (int k = 0; k < need; k++) {
                if (i >= parts.size() || !(parts.get(i) instanceof Double)) throw new IllegalArgumentException(c + " needs " + need + " numbers");
                n[k] = (Double) parts.get(i++);
            }
            boolean rel = Character.isLowerCase(c);
            double ox = rel ? x : 0, oy = rel ? y : 0;
            if (big == 'M') {
                keep(out, line);
                line = new ArrayList<Double>();
                x = sx = n[0] + ox;
                y = sy = n[1] + oy;
                add(line, x, y);
            } else if (big == 'Z') {
                add(line, x = sx, y = sy);
            } else {
                if (line.isEmpty()) add(line, x, y);
                if (big == 'L') add(line, x = n[0] + ox, y = n[1] + oy);
                else if (big == 'H') add(line, x = n[0] + ox, y);
                else if (big == 'V') add(line, x, y = n[0] + oy);
                else if (big == 'A') {
                    arc(line, x, y, Math.abs(n[0]), Math.abs(n[1]), Math.toRadians(n[2]), n[3] != 0, n[4] != 0, n[5] + ox, n[6] + oy);
                    x = n[5] + ox;
                    y = n[6] + oy;
                } else {
                    boolean cubic = big == 'C' || big == 'S', smooth = big == 'S' || big == 'T';
                    boolean follows = cubic ? "CS".indexOf(Character.toUpperCase(last)) >= 0 : "QT".indexOf(Character.toUpperCase(last)) >= 0;
                    double ax = smooth ? follows ? 2 * x - cx : x : n[0] + ox, ay = smooth ? follows ? 2 * y - cy : y : n[1] + oy;
                    int at = smooth ? 0 : 2;
                    double bx = ax, by = ay;
                    if (cubic) { bx = n[at] + ox; by = n[at + 1] + oy; at += 2; }
                    double ex = n[at] + ox, ey = n[at + 1] + oy;
                    for (int k = 1; k <= 24; k++) {
                        double t = k / 24.0, u = 1 - t;
                        if (cubic) add(line, u * u * u * x + 3 * u * u * t * ax + 3 * u * t * t * bx + t * t * t * ex, u * u * u * y + 3 * u * u * t * ay + 3 * u * t * t * by + t * t * t * ey);
                        else add(line, u * u * x + 2 * u * t * ax + t * t * ex, u * u * y + 2 * u * t * ay + t * t * ey);
                    }
                    cx = bx;
                    cy = by;
                    x = ex;
                    y = ey;
                }
            }
            last = c;
        }
        keep(out, line);
        return out;
    }

    /** The way SVG describes an arc, from its end points to its middle. */
    private static void arc(List<Double> line, double x1, double y1, double rx, double ry, double turn, boolean large, boolean sweep, double x2, double y2) {
        if (rx == 0 || ry == 0 || x1 == x2 && y1 == y2) { add(line, x2, y2); return; }
        double cos = Math.cos(turn), sin = Math.sin(turn), dx = (x1 - x2) / 2, dy = (y1 - y2) / 2;
        double px = cos * dx + sin * dy, py = -sin * dx + cos * dy;
        double over = px * px / (rx * rx) + py * py / (ry * ry);
        if (over > 1) { rx *= Math.sqrt(over); ry *= Math.sqrt(over); }
        double low = rx * rx * py * py + ry * ry * px * px;
        double k = Math.sqrt(Math.max(0, (rx * rx * ry * ry - low) / low)) * (large == sweep ? -1 : 1);
        double mx = k * rx * py / ry, my = -k * ry * px / rx;
        double a = Math.atan2((py - my) / ry, (px - mx) / rx), b = Math.atan2((-py - my) / ry, (-px - mx) / rx), way = b - a;
        if (sweep && way < 0) way += 2 * Math.PI;
        if (!sweep && way > 0) way -= 2 * Math.PI;
        int steps = (int) Math.max(6, Math.ceil(Math.abs(way) / (Math.PI / 24)));
        for (int i = 1; i <= steps; i++) {
            double t = a + way * i / steps, ex = mx + rx * Math.cos(t), ey = my + ry * Math.sin(t);
            add(line, cos * ex - sin * ey + (x1 + x2) / 2, sin * ex + cos * ey + (y1 + y2) / 2);
        }
    }

    private static void add(List<Double> line, double x, double y) { line.add(x); line.add(y); }

    private static void keep(List<double[]> out, List<Double> line) {
        if (line.isEmpty()) return;
        double[] d = new double[line.size()];
        for (int i = 0; i < d.length; i++) d[i] = line.get(i);
        out.add(d);
    }

    /** Fits a drawing on a sheet of 1000 by 1000 into a part of the screen, in the middle of it and with its shape kept. */
    public static List<int[]> fit(List<double[]> strokes, int left, int top, int right, int bottom) {
        double k = Math.min(right - left, bottom - top) / 1000.0, ox = (left + right) / 2.0 - 500 * k, oy = (top + bottom) / 2.0 - 500 * k;
        List<int[]> out = new ArrayList<int[]>();
        for (double[] s : strokes) {
            int[] all = new int[s.length];
            int n = 0;
            for (int i = 0; i + 1 < s.length; i += 2) {
                int x = (int) Math.round(Math.max(left, Math.min(right - 1, ox + s[i] * k))), y = (int) Math.round(Math.max(top, Math.min(bottom - 1, oy + s[i + 1] * k)));
                boolean end = i + 3 >= s.length;
                if (n >= 2 && !end && Math.hypot(x - all[n - 2], y - all[n - 1]) < 3) continue;
                all[n++] = x;
                all[n++] = y;
            }
            out.add(java.util.Arrays.copyOf(all, n));
        }
        return out;
    }

    /** A finger's pace: slow enough for the app to see the curves, quick enough not to wait for. */
    public static int time(int[] stroke) {
        double way = 0;
        for (int i = 2; i + 1 < stroke.length; i += 2) way += Math.hypot(stroke[i] - stroke[i - 2], stroke[i + 1] - stroke[i - 1]);
        return (int) Math.max(60, Math.min(5000, way / 1.4));
    }
}
