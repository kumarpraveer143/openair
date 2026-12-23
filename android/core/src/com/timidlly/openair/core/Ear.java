package com.timidlly.openair.core;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;

/**
 * Finds where someone starts and stops speaking in a stream of 16-bit mono sound. It keeps only the sentence
 * that is being said, in memory, and nothing after it has been handed over.
 */
public final class Ear {
    private static final int START = 4, END = 45, BEFORE = 15, LEAST = 10;
    private final int rate, frame;
    private final byte[] part;
    private int have, loudInRow, quietInRow, loudFrames, frames;
    private double floor = 150, least = Double.MAX_VALUE;
    private boolean speaking, anything;
    private final ArrayDeque<byte[]> before = new ArrayDeque<byte[]>();
    private ByteArrayOutputStream said = new ByteArrayOutputStream();

    public Ear(int rate) {
        this.rate = rate;
        frame = rate / 50 * 2;
        part = new byte[frame];
    }

    public boolean speaking() { return speaking; }
    /** False while only complete silence came in, which is what Android gives when it blocks the microphone. */
    public boolean anything() { return anything; }

    /** Takes the next piece of sound. Returns a whole sentence once the other person has stopped, or null. */
    public byte[] add(byte[] pcm, int length) {
        byte[] out = null;
        for (int i = 0; i < length; i++) {
            part[have++] = pcm[i];
            if (have < frame) continue;
            have = 0;
            byte[] done = one(part.clone());
            if (done != null) out = done;
        }
        return out;
    }

    private byte[] one(byte[] f) {
        double sum = 0;
        for (int i = 0; i + 1 < f.length; i += 2) {
            int v = (short) (f[i] & 255 | f[i + 1] << 8);
            if (v != 0) anything = true;
            sum += (double) v * v;
        }
        double level = Math.sqrt(sum / (f.length / 2));
        boolean loud = level > Math.max(220, floor * 2.6);
        if (!speaking) {
            // The room's own noise. It follows a quiet room at once and a noisy one slowly.
            floor = level < floor ? floor * 0.8 + level * 0.2 : floor * 0.985 + Math.min(level, 4000) * 0.015;
            before.addLast(f);
            if (before.size() > BEFORE) before.removeFirst();
            loudInRow = loud ? loudInRow + 1 : 0;
            if (loudInRow < START) return null;
            speaking = true;
            loudFrames = START;
            quietInRow = 0;
            frames = before.size();
            for (byte[] b : before) said.write(b, 0, b.length);
            before.clear();
            return null;
        }
        said.write(f, 0, f.length);
        frames++;
        // Speech has gaps, so what never gets quieter for two seconds is the line's own noise.
        least = Math.min(least, level);
        if (frames % 100 == 0) { floor = Math.max(floor, least); least = Double.MAX_VALUE; }
        if (loud) { loudFrames++; quietInRow = 0; } else quietInRow++;
        // Twenty-five seconds is enough for one turn, also when the line only hums.
        if (quietInRow < END && frames < 25 * 50) return null;
        byte[] all = said.toByteArray();
        boolean words = loudFrames >= LEAST;
        if (quietInRow < END) floor = Math.max(floor, level);
        reset();
        return words ? all : null;
    }

    /** Forgets what was heard, for example OpenAir's own voice. */
    public void reset() {
        speaking = false;
        least = Double.MAX_VALUE;
        loudInRow = quietInRow = loudFrames = frames = have = 0;
        before.clear();
        said = new ByteArrayOutputStream();
    }

    public static byte[] wav(byte[] pcm, int rate) {
        java.nio.ByteBuffer w = java.nio.ByteBuffer.allocate(44 + pcm.length).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        w.put("RIFF".getBytes(Text.UTF8)).putInt(36 + pcm.length).put("WAVEfmt ".getBytes(Text.UTF8)).putInt(16).putShort((short) 1).putShort((short) 1)
                .putInt(rate).putInt(rate * 2).putShort((short) 2).putShort((short) 16).put("data".getBytes(Text.UTF8)).putInt(pcm.length).put(pcm);
        return w.array();
    }
}
