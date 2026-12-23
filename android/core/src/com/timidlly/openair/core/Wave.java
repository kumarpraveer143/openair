package com.timidlly.openair.core;

/** Changes the speed at which 16-bit mono sound is sampled, for a phone line that wants its own, and reads wav files. */
public final class Wave {
    private static final int REACH = 12;

    private Wave() {}

    /** The same sound at another rate. What the lower rate cannot carry is taken out first, or it would come back as a whistle. */
    public static byte[] to(byte[] pcm, int from, int to) {
        if (from <= 0 || to <= 0) throw new IllegalArgumentException("rate");
        if (from == to) return pcm;
        int n = pcm.length / 2, out = (int) ((long) n * to / from);
        byte[] b = new byte[out * 2];
        double keep = Math.min(1, (double) to / from) * 0.94, reach = REACH / keep;
        for (int i = 0; i < out; i++) {
            double at = (double) i * from / to, sum = 0, all = 0;
            for (int k = (int) Math.ceil(at - reach), last = (int) Math.floor(at + reach); k <= last; k++) {
                double x = k - at, y = Math.PI * x * keep;
                double w = (Math.abs(y) < 1e-9 ? 1 : Math.sin(y) / y) * (0.5 + 0.5 * Math.cos(Math.PI * x / reach));
                all += w;
                if (k >= 0 && k < n) sum += w * (short) (pcm[2 * k] & 255 | pcm[2 * k + 1] << 8);
            }
            int v = (int) Math.round(Math.max(-32768, Math.min(32767, sum / all)));
            b[2 * i] = (byte) v;
            b[2 * i + 1] = (byte) (v >> 8);
        }
        return b;
    }

    /** How loud each stretch of ms thousandths of a second is, from 0 to 1. */
    public static float[] levels(byte[] pcm, int rate, int ms) {
        int n = pcm.length / 2, step = Math.max(1, rate * ms / 1000);
        float[] out = new float[(n + step - 1) / step];
        for (int i = 0; i < out.length; i++) {
            int end = Math.min(n, (i + 1) * step);
            double sum = 0;
            for (int k = i * step; k < end; k++) { int v = (short) (pcm[2 * k] & 255 | pcm[2 * k + 1] << 8); sum += (double) v * v; }
            out[i] = (float) Math.min(1, Math.sqrt(sum / (end - i * step)) / 8000);
        }
        return out;
    }

    /** What a speech engine wrote to a file, as mono, or null when it is not plain 16-bit sound. */
    public static GeminiVoice.Sound read(byte[] w) {
        if (w.length < 12 || !tag(w, 0).equals("RIFF") || !tag(w, 8).equals("WAVE")) return null;
        int rate = 0, channels = 0;
        for (int at = 12; at + 8 <= w.length; ) {
            String name = tag(w, at);
            long size = number(w, at + 4, 4);
            at += 8;
            if (name.equals("fmt ")) {
                if (size < 16 || at + 16 > w.length || number(w, at + 14, 2) != 16) return null;
                channels = (int) number(w, at + 2, 2);
                rate = (int) number(w, at + 4, 4);
            } else if (name.equals("data")) {
                if (channels < 1 || channels > 8 || rate < 4000 || rate > 192000) return null;
                // An engine that never went back to write the length leaves nought or a huge number there.
                int here = size == 0 || size > w.length - at ? w.length - at : (int) size, one = channels * 2, n = here / one;
                byte[] pcm = new byte[n * 2];
                for (int i = 0; i < n; i++) { pcm[2 * i] = w[at + i * one]; pcm[2 * i + 1] = w[at + i * one + 1]; }
                return new GeminiVoice.Sound(pcm, rate);
            }
            long next = at + size + (size & 1);
            if (next > w.length) return null;
            at = (int) next;
        }
        return null;
    }

    private static String tag(byte[] w, int at) { return new String(w, at, 4, java.nio.charset.StandardCharsets.ISO_8859_1); }

    private static long number(byte[] w, int at, int bytes) {
        long v = 0;
        for (int i = bytes - 1; i >= 0; i--) v = v << 8 | w[at + i] & 255;
        return v;
    }
}
