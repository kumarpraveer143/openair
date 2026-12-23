package com.timidlly.openair.core;

/**
 * OpenAir's own face for video calls: a drop of green glass with eyes, a mouth and a hand. It is drawn from a few
 * numbers that follow what goes on in the call. It looks like nobody, on purpose, and says below that it is an AI.
 */
public final class Face {
    public enum Mood { HELLO, LISTEN, THINK, TALK, BYE }

    /** What draws it. Android's canvas in the app, and a picture file on a computer. */
    public interface Pen {
        void push(double x, double y, double degrees, double scale);
        void pop();
        /** An outline from numbers: a start point, then three points for each curve. Closed and filled. */
        void fill(int color, double... curve);
        void line(int color, double width, double... curve);
        void oval(int color, double x, double y, double rx, double ry);
    }

    private static final int GREEN = 0xff019961, DEEP = 0xff017a4e, SHINE = 0x40ffffff, WHITE = 0xffffffff, INK = 0xff0a2922, SOFT = 0x33019961;

    // Where everything is now. Each number runs after its goal, so nothing jumps.
    private double open = 1, lookX, lookY, brow, mouth, smile = 0.6, tilt, nod, hand, wave, swell;
    private double clock, last = -1, blinkAt = 2, glanceAt = 1, glanceX, glanceY, nodAt = 3, showAt = 1;
    private boolean show;
    private long seed = 7;

    private double chance() { seed = seed * 6364136223846793005L + 1442695040888963407L; return (seed >>> 40) / (double) (1 << 24); }

    private static double after(double now, double goal, double speed, double dt) { return now + (goal - now) * (1 - Math.exp(-speed * dt)); }

    /**
     * Moves on to the time now, in seconds. loud is how loud the voice is at this moment, from 0 to 1, or below 0
     * when nobody knows, and then the mouth moves by itself while it talks.
     */
    public void at(double now, Mood mood, boolean talking, double loud) {
        double dt = last < 0 ? 0 : Math.max(0, Math.min(0.1, now - last));
        last = now;
        clock += dt;
        double t = clock;

        if (t > blinkAt + 0.16) blinkAt = t + 1.8 + 3.4 * chance();
        boolean blink = t > blinkAt;
        open = after(open, blink ? 0.05 : mood == Mood.LISTEN ? 1.08 : 1, blink ? 45 : 22, dt);

        if (t > glanceAt) { glanceAt = t + 0.9 + 2 * chance(); boolean away = chance() < 0.3; glanceX = away ? chance() * 1.2 - 0.6 : 0; glanceY = away ? chance() * 0.6 - 0.3 : 0; }
        boolean think = mood == Mood.THINK && !talking;
        lookX = after(lookX, think ? 0.75 + 0.15 * Math.sin(t * 1.3) : glanceX, 9, dt);
        lookY = after(lookY, think ? -0.85 : glanceY, 9, dt);
        brow = after(brow, think ? 1 : talking ? 0.35 + 0.4 * Math.sin(t * 1.7) : mood == Mood.LISTEN ? 0.25 : 0.1, 7, dt);

        double say = !talking ? 0 : loud >= 0 ? Math.min(1, loud * 1.5) : Math.max(0, 0.5 + 0.35 * Math.sin(t * 17) + 0.3 * Math.sin(t * 26 + 1)) * (Math.sin(t * 2.6) > -0.86 ? 1 : 0);
        mouth = after(mouth, say, 26, dt);
        smile = after(smile, think ? 0.1 : mood == Mood.HELLO || mood == Mood.BYE ? 1 : 0.6, 6, dt);

        // It nods now and then while it listens, as people do.
        if (mood == Mood.LISTEN && !talking && t > nodAt + 0.9) nodAt = t + 2.2 + 3 * chance();
        double inNod = t - nodAt;
        nod = after(nod, mood == Mood.LISTEN && !talking && inNod > 0 && inNod < 0.9 ? Math.sin(inNod / 0.9 * 4 * Math.PI) * 0.5 + 0.35 : talking ? 0.12 * Math.sin(t * 3.1) : 0, 16, dt);
        tilt = after(tilt, think ? 7 : mood == Mood.LISTEN && !talking ? -5 : 2.2 * Math.sin(t * 0.9), 5, dt);

        // The hand waves for hello and goodbye, and comes up now and then to go with the words.
        if (t > showAt) { show = !show; showAt = t + (show ? 1.6 + chance() : 2 + 2.5 * chance()); }
        boolean waving = mood == Mood.HELLO || mood == Mood.BYE;
        hand = after(hand, waving ? 1 : talking && show ? 0.72 : 0, 7, dt);
        wave = after(wave, waving ? Math.sin(t * 9) : 0.35 * Math.sin(t * 4), 20, dt);
        swell = Math.sin(t * 1.6) * 0.012 + mouth * 0.012;
    }

    public double mouth() { return mouth; }
    public double hand() { return hand; }
    public double eyes() { return open; }
    public double nod() { return nod; }

    /** Draws it around the middle of a space of w by h. */
    public void draw(Pen p, double w, double h) {
        double s = Math.min(w / 300, h / 300);
        p.push(w / 2, h / 2 + 8 * s, 0, s);
        p.oval(SOFT, 0, 128, 62 - 40 * swell, 9);
        p.push(0, 100, tilt, 1);
        p.push(0, -100 + nod * 9, 0, 1 + swell);
        // The drop, with its tip leaning like the leaf of the logo.
        p.fill(GREEN, 14, -122, 26, -104, 92, -62, 92, 6, 92, 62, 52, 98, 0, 98, -52, 98, -92, 62, -92, 6, -92, -46, -44, -70, -20, -92, -8, -103, 2, -116, 14, -122);
        p.fill(SHINE, -70, -14, -62, -44, -38, -58, -24, -70, -34, -48, -54, -36, -58, -10, -59, 2, -72, 2, -70, -14);
        double down = nod * 5;
        for (int side = -1; side <= 1; side += 2) {
            double x = side * 34 + lookX * 4, y = -4 + lookY * 4 + down, tall = 21 * Math.max(0.06, open);
            p.oval(WHITE, x, y, 17, tall);
            if (open > 0.3) {
                double px = x + lookX * 6.5, py = y + lookY * 7;
                p.oval(INK, px, py, 9, 10.5 * Math.min(1, open));
                p.oval(WHITE, px + 3, py - 4, 2.8, 2.8);
            }
            double up = -34 - brow * 9 - (side > 0 ? brow * 3 : 0) + lookY * 3 + down;
            p.line(DEEP, 6, x - 13, up + 3, x - 6, up - 3, x + 6, up - 3, x + 13, up + 3);
        }
        double my = 45 + down + lookY * 2, mx = lookX * 4, wide = 23 + 5 * smile - 5 * mouth, deep = 24 * mouth;
        if (deep < 2.5) {
            p.line(WHITE, 6, mx - wide, my - 3 * smile, mx - wide * 0.5, my + 11 * smile, mx + wide * 0.5, my + 11 * smile, mx + wide, my - 3 * smile);
        } else {
            double top = my - 4 - deep * 0.15, low = my + 6 + deep;
            p.fill(INK, mx - wide, top, mx - wide * 0.5, top + 3, mx + wide * 0.5, top + 3, mx + wide, top, mx + wide * 0.8, low, mx - wide * 0.8, low, mx - wide, top);
            p.fill(WHITE, mx - wide * 0.72, top + 1.6, mx - wide * 0.4, top + 3, mx + wide * 0.4, top + 3, mx + wide * 0.72, top + 1.6, mx + wide * 0.5, top + 7, mx - wide * 0.5, top + 7, mx - wide * 0.72, top + 1.6);
        }
        p.pop();
        p.pop();
        if (hand > 0.03) {
            // An open hand beside the face, that comes up from below.
            p.push(100, 150 - 112 * hand, 12 + 17 * wave, Math.min(1, 0.55 + 0.45 * hand));
            for (int i = 0; i < 4; i++) {
                double a = Math.toRadians(-24 + 15 * i), x = Math.sin(a), y = -Math.cos(a);
                p.line(DEEP, 11, x * 12, y * 12 - 2, x * 20, y * 20 - 2, x * 28, y * 28 - 2, x * 33, y * 33 - 2);
            }
            p.line(DEEP, 11, -8, 6, -16, 2, -22, -3, -25, -9);
            p.oval(DEEP, 0, 0, 17, 18);
            p.oval(SHINE, 0, 1, 9, 10);
            p.pop();
        }
        p.pop();
    }
}
