package com.timidlly.openair;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.SystemClock;

import com.timidlly.openair.core.*;

/**
 * Hears the other person in a call: straight from the line when Direct has it, and otherwise through the microphone
 * and the phone's loudspeaker. Android gives an ordinary
 * app silence during a call and makes an exception for accessibility services that listen for speech, which is what
 * this is. One sentence at a time is kept in memory, turned into words, and gone. Nothing is recorded or saved.
 */
final class CallEars {
    private static final int RATE = 16000;
    static final byte[] QUIET = new byte[0];

    /** Set when Android gave only silence. */
    boolean blocked;

    /** The same, with the sound straight from the call. */
    byte[] sentence(int waitMs, java.util.function.BooleanSupplier goOn, Direct line) {
        if (line == null) return sentence(waitMs, goOn);
        Ear ear = new Ear(CallLine.RATE);
        long end = SystemClock.uptimeMillis() + waitMs;
        line.fresh();
        while (goOn.getAsBoolean()) {
            byte[] part = line.next(200), all = part == null ? null : ear.add(part, part.length);
            if (all != null) { blocked = false; return Wave.to(all, CallLine.RATE, RATE); }
            if (line.closed() || !ear.speaking() && SystemClock.uptimeMillis() > end || SystemClock.uptimeMillis() > end + 30000) {
                blocked = line.closed() || !ear.anything();
                return QUIET;
            }
        }
        return null;
    }

    /** Waits for one whole sentence. Returns QUIET when nobody spoke for that long, or null when it is over. */
    @SuppressLint("MissingPermission") // Calls checks it before it answers.
    byte[] sentence(int waitMs, java.util.function.BooleanSupplier goOn) {
        int least = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord mic;
        try {
            mic = new AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                    .setBufferSizeInBytes(Math.max(least * 2, RATE)).build();
        } catch (RuntimeException e) { blocked = true; return QUIET; }
        Ear ear = new Ear(RATE);
        byte[] part = new byte[RATE / 50 * 2];
        try {
            mic.startRecording();
            long end = SystemClock.uptimeMillis() + waitMs, started = SystemClock.uptimeMillis();
            while (goOn.getAsBoolean()) {
                int n = mic.read(part, 0, part.length);
                if (n < 0) { blocked = true; return QUIET; }
                // The very end of OpenAir's own voice is still in the room.
                if (SystemClock.uptimeMillis() - started < 250) continue;
                byte[] all = ear.add(part, n);
                if (all != null) { blocked = false; return all; }
                if (!ear.speaking() && SystemClock.uptimeMillis() > end) {
                    AudioRecordingConfiguration c = mic.getActiveRecordingConfiguration();
                    blocked = !ear.anything() || c != null && c.isClientSilenced();
                    return QUIET;
                }
            }
            return null;
        } catch (IllegalStateException e) {
            blocked = true;
            return QUIET;
        } finally {
            try { mic.stop(); } catch (IllegalStateException e) { /* it never started */ }
            mic.release();
        }
    }

    /** What turns the sentence into words, or empty when this phone has nothing for it. */
    static String with() {
        App app = App.the;
        if (app.vault.has("fish_key")) return "Fish Audio";
        if (app.vault.has("gemini_key") || app.brain().equals("google")) return "Gemini";
        return Build.VERSION.SDK_INT >= 33 ? "this phone's speech recognition" : "";
    }

    static String words(byte[] pcm) {
        App app = App.the;
        String with = with();
        try {
            if (with.equals("Fish Audio")) return FishAudio.hear(app.http, app.vault.get("fish_key"), FishAudio.BASE, Ear.wav(pcm, RATE));
            if (with.equals("Gemini")) return GeminiVoice.hear(app.http, app.geminiAuth(), App.GEMINI, app.store.setting("gemini_model", Model.Gemini.DEFAULT), Ear.wav(pcm, RATE));
        } catch (java.io.IOException e) {
            app.store.addProblem("speech", "in a call: " + e.getMessage());
        }
        return Build.VERSION.SDK_INT >= 33 ? app.voice.written(pcm, RATE) : "";
    }
}
