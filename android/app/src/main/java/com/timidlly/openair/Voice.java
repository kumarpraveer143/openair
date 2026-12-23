package com.timidlly.openair;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import com.timidlly.openair.core.FishAudio;
import com.timidlly.openair.core.GeminiVoice;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Listens with Android's speech recogniser, on the phone itself where it can. Talks with Android's voice or Gemini's. */
final class Voice {
    interface Heard {
        /** Why it failed: no words, the microphone is not allowed, or not a sound came in. */
        int NOTHING = 0, BLOCKED = 1, NO_SOUND = 2, TROUBLE = 3;
        void partly(String s);
        /** others is what else it may have been. sure is from 0 to 1, or -1 when the phone does not say. */
        void all(String s, List<String> others, float sure);
        void failed(String why, int kind);
        /** How loud it is, from 0 to 1. */
        default void loud(float level) { }
    }

    private final Context context;
    private SpeechRecognizer ears;
    private TextToSpeech mouth;
    private volatile AudioTrack track;
    private volatile long turn;
    private volatile Runnable after;
    private volatile boolean talking;

    Voice(Context c) { context = c; }

    boolean talking() { return talking; }

    /** Hindi and English mixed is the usual way of speaking in India, so it is the default there. */
    static boolean mixedByDefault() {
        return Locale.getDefault().getCountry().equals("IN") || java.util.TimeZone.getDefault().getID().matches("Asia/(Kolkata|Calcutta)");
    }

    private static String language() {
        String s = App.the.store.setting("voice_language", "");
        return s.isEmpty() ? mixedByDefault() ? "mixed" : "phone" : s;
    }

    static boolean mixed() { return language().equals("mixed"); }
    static boolean hindi() { return language().equals("hi-IN"); }

    // ---- listening. All of it on the main thread. ----

    void listen(Context from, Heard heard) {
        if (Calls.busy()) { heard.failed(Runner.IN_CALL, Heard.TROUBLE); return; }
        quiet();
        start(from, heard, true);
    }

    /**
     * Phones' recognisers differ. Some take everything OpenAir asks for and then hand back no words. So after two
     * rounds without words it asks in another way, and keeps the way that worked. 0: with every extra. 1: plain.
     * 2: the recogniser on the phone itself.
     */
    private int way = -1, wordless;

    private boolean mayHere() { return Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context); }

    private void round(boolean got) {
        if (got) {
            wordless = 0;
            App.the.store.set("hear_way", String.valueOf(way));
        } else if (++wordless % 2 == 0) way = (way + 1) % (mayHere() ? 3 : 2);
    }

    /** Which way it listens now and for how many rounds without a word, for the problem list. */
    String how() { return "way " + way + ", " + wordless + " rounds, " + App.the.store.setting("voice_language", "own language"); }

    private void start(Context from, Heard heard, boolean firstTry) {
        stopListening();
        if (way < 0) try { way = Integer.parseInt(App.the.store.setting("hear_way", "0")); } catch (NumberFormatException e) { way = 0; }
        boolean here = mayHere() && (way == 2 || App.the.flag("voice_here", false));
        if (!here && !SpeechRecognizer.isRecognitionAvailable(context)) { heard.failed("This phone has no speech recognition. You can type instead.", Heard.TROUBLE); return; }
        final SpeechRecognizer mine = here ? SpeechRecognizer.createOnDeviceSpeechRecognizer(from) : SpeechRecognizer.createSpeechRecognizer(from);
        ears = mine;
        mine.setRecognitionListener(new RecognitionListener() {
            private float low = Float.MAX_VALUE, high = -Float.MAX_VALUE;
            private boolean over, ended;
            /** What was understood so far. Some phones never send more than this. */
            private String soFar = "";
            private long changed = android.os.SystemClock.uptimeMillis(), alive = changed;

            { App.MAIN.postDelayed(this::look, 1000); }

            /** A recogniser that goes quiet in the middle would leave OpenAir listening for ever. */
            private void look() {
                if (ears != mine || over) return;
                long now = android.os.SystemClock.uptimeMillis();
                if (!soFar.isEmpty() && now - changed > (ended ? 1500 : 3500)) { take(soFar); return; }
                if (now - alive > 9000 || ended && now - changed > 6000 && now - alive > 4000) {
                    over = true;
                    Voice.this.round(false);
                    heard.failed("This phone's speech recognition does not answer. You can type instead: touch and hold the button.", Heard.TROUBLE);
                    return;
                }
                App.MAIN.postDelayed(this::look, 500);
            }

            private void take(String s) {
                over = true;
                Voice.this.round(true);
                heard.all(s, new ArrayList<>(), -1);
            }

            @Override public void onResults(Bundle b) {
                if (ears != mine || over) return;
                List<String> all = words(b);
                if (all.isEmpty() && !soFar.isEmpty()) { take(soFar); return; }
                over = true;
                Voice.this.round(!all.isEmpty());
                if (all.isEmpty()) { heard.failed("I didn't catch that.", Heard.NOTHING); return; }
                float[] sure = b.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES);
                heard.all(all.get(0), all.subList(1, all.size()), sure == null || sure.length == 0 || sure[0] <= 0 ? -1 : sure[0]);
            }
            @Override public void onPartialResults(Bundle b) {
                List<String> s = words(b);
                if (ears != mine || over || s.isEmpty()) return;
                alive = android.os.SystemClock.uptimeMillis();
                if (!s.get(0).equals(soFar)) { soFar = s.get(0); changed = alive; }
                heard.partly(soFar);
            }
            @Override public void onError(int e) {
                if (ears != mine || over) return;
                if (!soFar.isEmpty()) { take(soFar); return; }
                over = true;
                // 12 and 13: this language is not there. 5, 8 and 11: the recogniser was still busy or just went away.
                if (firstTry && (e == 12 || e == 13 || e == SpeechRecognizer.ERROR_CLIENT || e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || e == 11)) {
                    App.MAIN.postDelayed(() -> { if (ears == mine) start(from, heard, false); }, 350);
                    return;
                }
                boolean none = e == SpeechRecognizer.ERROR_NO_MATCH || e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT;
                // No loudness at all is no sound as well.
                boolean sound = high >= low && high - low >= 0.3f;
                // A quiet room is no reason to listen in another way. Sound without words is.
                if (!none || high - low > 5) Voice.this.round(false);
                if (none) { heard.failed("I didn't catch that.", sound ? Heard.NOTHING : Heard.NO_SOUND); return; }
                App.WORK.execute(() -> App.the.store.addProblem("speech", "error " + e));
                heard.failed(e == SpeechRecognizer.ERROR_NETWORK || e == SpeechRecognizer.ERROR_NETWORK_TIMEOUT ? "Speech recognition needs the internet right now."
                        : e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ? "Allow the microphone to talk to OpenAir."
                        : e == 12 || e == 13 ? "This phone cannot listen in that language yet. Choose another one in Settings." : "Listening did not work. Try again, or type.",
                        e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS || e == SpeechRecognizer.ERROR_AUDIO ? Heard.BLOCKED : Heard.TROUBLE);
            }
            @Override public void onRmsChanged(float v) {
                alive = android.os.SystemClock.uptimeMillis();
                low = Math.min(low, v);
                high = Math.max(high, v);
                heard.loud(Math.max(0, Math.min(1, v / 10f)));
            }
            @Override public void onReadyForSpeech(Bundle b) { alive = android.os.SystemClock.uptimeMillis(); }
            @Override public void onBeginningOfSpeech() { alive = android.os.SystemClock.uptimeMillis(); }
            @Override public void onBufferReceived(byte[] b) { }
            @Override public void onEndOfSpeech() { ended = true; alive = changed = android.os.SystemClock.uptimeMillis(); }
            @Override public void onEvent(int t, Bundle b) { }
        });
        Intent i = speech(firstTry && way == 0);
        try {
            mine.startListening(i);
        } catch (SecurityException e) {
            heard.failed("Allow the microphone to talk to OpenAir.", Heard.BLOCKED);
        }
    }

    private Intent speech(boolean firstTry) {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.getPackageName())
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                // A short pause in the middle of a sentence is not the end of it.
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2000)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        String lang = language();
        if (lang.equals("mixed")) {
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN");
            if (firstTry) {
                // Google's recogniser takes more languages this way. Others leave it aside.
                i.putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", new String[] {"hi-IN"});
                if (Build.VERSION.SDK_INT >= 34) {
                    i.putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_BALANCED);
                    i.putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, new ArrayList<>(Arrays.asList("en-IN", "hi-IN")));
                }
            }
        } else if (!lang.equals("phone") && firstTry) i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang);
        // The names of the apps on this phone, so "open Zomato" is not heard as something else.
        if (Build.VERSION.SDK_INT >= 33) i.putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, appNames());
        return i;
    }

    /**
     * Turns a sentence from a call into words. Android's recogniser may not use the microphone in a call, so it gets
     * the sound itself. Not every phone's recogniser takes that; the one on the phone does more often. Not on the main thread.
     */
    String written(byte[] pcm, int rate) {
        boolean first = App.the.flag("call_here", false);
        for (boolean here : new boolean[] {first, !first}) {
            String s = written(pcm, rate, here);
            if (s.isEmpty()) continue;
            if (here != first) App.the.store.set("call_here", here ? "1" : "0");
            return s;
        }
        return "";
    }

    private String written(byte[] pcm, int rate, boolean here) {
        if (Build.VERSION.SDK_INT < 33 || (here ? !SpeechRecognizer.isOnDeviceRecognitionAvailable(context) : !SpeechRecognizer.isRecognitionAvailable(context))) return "";
        final String[] got = {""};
        final SpeechRecognizer[] ear = {null};
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        android.os.ParcelFileDescriptor[] pipe;
        try { pipe = android.os.ParcelFileDescriptor.createPipe(); } catch (java.io.IOException e) { return ""; }
        App.MAIN.post(() -> {
            try {
                Context from = Hands.on != null ? Hands.on : context;
                SpeechRecognizer r = ear[0] = here ? SpeechRecognizer.createOnDeviceSpeechRecognizer(from) : SpeechRecognizer.createSpeechRecognizer(from);
                r.setRecognitionListener(new RecognitionListener() {
                    @Override public void onResults(Bundle b) { List<String> s = words(b); if (!s.isEmpty()) got[0] = s.get(0); done.countDown(); }
                    @Override public void onPartialResults(Bundle b) { List<String> s = words(b); if (!s.isEmpty()) got[0] = s.get(0); }
                    @Override public void onError(int e) { done.countDown(); }
                    @Override public void onRmsChanged(float v) { }
                    @Override public void onReadyForSpeech(Bundle b) { }
                    @Override public void onBeginningOfSpeech() { }
                    @Override public void onBufferReceived(byte[] b) { }
                    @Override public void onEndOfSpeech() { }
                    @Override public void onEvent(int t, Bundle b) { }
                });
                r.startListening(speech(true).putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0]).putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, rate)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1).putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT));
            } catch (RuntimeException e) { done.countDown(); }
        });
        // A recogniser that never reads would hold the writer for ever, so that is a thread of its own.
        App.WORK.execute(() -> {
            try (java.io.OutputStream out = new android.os.ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
                out.write(pcm);
                out.write(new byte[rate * 2]); // a second of quiet tells it that the sentence is over
            } catch (java.io.IOException e) { /* it stopped reading */ }
        });
        try { done.await(8, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        App.MAIN.post(() -> { if (ear[0] != null) ear[0].destroy(); });
        try { pipe[0].close(); } catch (java.io.IOException e) { /* already closed */ }
        return got[0];
    }

    private ArrayList<String> names;

    private ArrayList<String> appNames() {
        if (names != null) return names;
        ArrayList<String> out = new ArrayList<>();
        PackageManager pm = context.getPackageManager();
        for (ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
            String n = String.valueOf(r.loadLabel(pm));
            if (out.size() < 150 && n.length() < 30 && !out.contains(n)) out.add(n);
        }
        return names = out;
    }

    private static List<String> words(Bundle b) {
        List<String> out = new ArrayList<>();
        ArrayList<String> all = b == null ? null : b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (all != null) for (String s : all) if (s != null && !s.trim().isEmpty() && !out.contains(s.trim())) out.add(s.trim());
        return out;
    }

    void stopListening() {
        SpeechRecognizer e = ears;
        ears = null;
        if (e != null) { e.cancel(); e.destroy(); }
    }

    // ---- talking ----

    /** Says it, then runs then on the main thread, unless something else was said or it was made quiet. */
    void say(String text, Runnable then) {
        quiet();
        final long mine = ++turn;
        loudness = null;
        after = then;
        talking = true;
        String with = with();
        if (with.equals("phone") || System.currentTimeMillis() < again) { App.MAIN.post(() -> phoneVoice(text, mine)); return; }
        App.WORK.execute(() -> {
            try {
                App app = App.the;
                GeminiVoice.Sound s = with.equals("fish") ? FishAudio.speak(app.http, app.vault.get("fish_key"), FishAudio.BASE, app.store.setting("fish_voice", ""), manner(), BuildConfig.TESTING, text)
                        : GeminiVoice.speak(app.http, app.geminiAuth(), App.GEMINI, app.store.setting("gemini_voice", ""), GeminiVoice.style(manner()), text);
                if (turn == mine) play(s, mine);
                said(mine);
            } catch (Exception e) {
                // The phone's own voice does it for a while, so no answer waits for a refusal first.
                String why = e instanceof FishAudio.Refused ? ((FishAudio.Refused) e).plain() : e.getMessage() != null && e.getMessage().matches(".*status 40[0134]\\D.*") ? "Gemini did not accept the key for the voice." : "";
                if (!why.isEmpty()) Leaf.note(why + " This is the phone's own voice.");
                again = System.currentTimeMillis() + 5 * 60000;
                App.the.store.addProblem("voice", with + " " + (e instanceof java.io.IOException ? e.getMessage() : com.timidlly.openair.core.Store.where(e)));
                App.MAIN.post(() -> phoneVoice(text, mine));
            }
        });
    }

    /** What speaks: fish, gemini or phone. Without a choice, Gemini only speaks when it already does the thinking. */
    static String with() {
        App app = App.the;
        String brain = app.brain(), with = app.store.setting("talk_with", "");
        boolean thinks = brain.equals("google") || brain.equals("gemini");
        if (with.equals("fish") && app.vault.has("fish_key")) return "fish";
        if (!with.equals("phone") && (brain.equals("google") || app.vault.has("gemini_key")) && (with.equals("gemini") || thinks)) return "gemini";
        return "phone";
    }

    /** The way straight into the call that goes on, or null. */
    volatile Direct line;

    /** In a call the voice has to come out of the loudspeaker as loud as music, so that the other person hears it. */
    volatile boolean inCall;

    private volatile long again;

    /** After a new key or another style, the next answer tries the better voice again. */
    void fresh() { again = 0; }

    /** butler, machine or plain. */
    static String manner() { return App.the.store.setting("voice_style", "butler"); }

    /** What Google's speech engine calls its male voices. On another engine none matches, and the best voice is taken. */
    private static final java.util.regex.Pattern LOWER = java.util.regex.Pattern.compile("en-gb-x-(rjs|gbb|gbd).*|en-in-x-(end|ene).*|hi-in-x-(hid|hie).*|en-us-x-(iom|tpd|iol).*");

    /** The most natural voice this phone has for the language, in the chosen style. */
    private void dress(Locale want) {
        String style = manner();
        mouth.setPitch(style.equals("machine") ? 0.6f : style.equals("butler") ? 0.88f : 1f);
        mouth.setSpeechRate(style.equals("machine") ? 0.9f : 1f);
        android.speech.tts.Voice best = null;
        int most = -1;
        try {
            for (android.speech.tts.Voice v : mouth.getVoices()) {
                if (!v.getLocale().getLanguage().equals(want.getLanguage()) || v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) continue;
                int score = v.getQuality() + (v.getLocale().getCountry().equals(want.getCountry()) ? 1000 : 0) + (!style.equals("plain") && LOWER.matcher(v.getName().toLowerCase(Locale.ROOT)).matches() ? 500 : 0)
                        - (v.isNetworkConnectionRequired() ? 60 : 0);
                if (score > most) { most = score; best = v; }
            }
        } catch (RuntimeException e) { /* some engines have no list */ }
        if (best == null || mouth.setVoice(best) != TextToSpeech.SUCCESS) mouth.setLanguage(want);
    }

    private void said(long mine) {
        App.MAIN.post(() -> {
            if (turn != mine) return;
            turn++;
            talking = false;
            Runnable r = after;
            after = null;
            if (r != null) r.run();
        });
    }

    private volatile float[] loudness;
    private volatile long loudFrom;

    /** How loud the voice is right now, from 0 to 1, or -1 when it speaks and Android does not say how loud. */
    float level() {
        if (!talking) return 0;
        float[] l = loudness;
        if (l == null) return -1;
        // The sound comes out a moment after it was handed over.
        long at = (android.os.SystemClock.uptimeMillis() - loudFrom - 120) / 40;
        return at < 0 || at >= l.length ? 0 : l[(int) at];
    }

    private void play(GeminiVoice.Sound s, long mine) {
        loudness = com.timidlly.openair.core.Wave.levels(s.pcm, s.rate, 40);
        loudFrom = android.os.SystemClock.uptimeMillis();
        Direct d = line;
        // When the line breaks in the middle, the loudspeaker says all of it once more.
        if (d != null && d.say(com.timidlly.openair.core.Wave.to(s.pcm, s.rate, CallLine.RATE), () -> turn == mine) || turn != mine) return;
        AudioTrack t = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(inCall ? AudioAttributes.USAGE_MEDIA : AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(s.rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(Math.max(8192, AudioTrack.getMinBufferSize(s.rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT))).build();
        track = t;
        try {
            t.play();
            for (int at = 0; at < s.pcm.length && turn == mine; ) {
                int n = t.write(s.pcm, at, Math.min(4096, s.pcm.length - at));
                if (n <= 0) break;
                at += n;
            }
            if (turn == mine) t.stop(); // plays out what is left
            // What the buffer still holds is well under half a second.
            long end = System.currentTimeMillis() + 450;
            while (turn == mine && System.currentTimeMillis() < end) Thread.sleep(30);
        } catch (InterruptedException | IllegalStateException e) {
            // Stopped.
        } finally {
            t.release();
            if (track == t) track = null;
        }
    }

    private void phoneVoice(String text, long mine) {
        if (turn != mine) return;
        Runnable speak = () -> {
            if (turn != mine) return;
            mouth.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) { }
                @Override public void onDone(String id) { said(Long.parseLong(id)); }
                @Override @SuppressWarnings("deprecation") public void onError(String id) { said(Long.parseLong(id)); }
            });
            String lang = language();
            mouth.setAudioAttributes(new AudioAttributes.Builder().setUsage(inCall ? AudioAttributes.USAGE_MEDIA : AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            dress(lang.equals("mixed") || lang.equals("phone") ? guess(text) : Locale.forLanguageTag(lang));
            if (line != null) { intoLine(text, mine); return; }
            if (mouth.speak(text, TextToSpeech.QUEUE_FLUSH, null, String.valueOf(mine)) != TextToSpeech.SUCCESS) said(mine);
        };
        if (mouth != null) { speak.run(); return; }
        mouth = new TextToSpeech(context, status -> App.MAIN.post(() -> {
            if (status == TextToSpeech.SUCCESS && mouth != null) speak.run(); else { mouth = null; said(mine); }
        }));
    }

    /** The phone's own voice can only speak aloud or into a file. The file holds one answer of OpenAir and is gone at once. */
    private void intoLine(String text, long mine) {
        java.io.File f = new java.io.File(context.getCacheDir(), "say-" + mine + ".wav");
        mouth.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) { }
            @Override public void onStop(String id, boolean begun) { f.delete(); }
            @Override @SuppressWarnings("deprecation") public void onError(String id) { f.delete(); said(mine); }
            @Override public void onDone(String id) {
                App.WORK.execute(() -> {
                    GeminiVoice.Sound s = null;
                    try (java.io.InputStream in = new java.io.FileInputStream(f)) {
                        s = com.timidlly.openair.core.Wave.read(com.timidlly.openair.core.Text.readAll(in, 20000000));
                    } catch (java.io.IOException e) { /* it wrote nothing */ }
                    f.delete();
                    if (s == null) App.the.store.addProblem("voice", "the phone's voice wrote no sound for the call");
                    else if (turn == mine) play(s, mine);
                    said(mine);
                });
            }
        });
        if (mouth.synthesizeToFile(text, new Bundle(), f, String.valueOf(mine)) != TextToSpeech.SUCCESS) { f.delete(); said(mine); }
    }

    /** Hindi letters need a Hindi voice even when the phone is set to English. Hindi in English letters sounds best in an Indian one. */
    private static Locale guess(String s) {
        int hindi = 0, letters = 0;
        for (int i = 0; i < s.length(); i++) {
            if (Character.isLetter(s.charAt(i))) letters++;
            if (Character.UnicodeBlock.of(s.charAt(i)) == Character.UnicodeBlock.DEVANAGARI) hindi++;
        }
        if (hindi * 3 > letters) return Locale.forLanguageTag("hi-IN");
        if (manner().equals("butler") && !GeminiVoice.hinglish(s)) return Locale.UK;
        return language().equals("mixed") ? Locale.forLanguageTag("en-IN") : Locale.getDefault();
    }

    void quiet() {
        turn++;
        after = null;
        talking = false;
        App.MAIN.post(() -> { if (mouth != null && !talking) mouth.stop(); });
        AudioTrack t = track;
        if (t != null) try { t.pause(); t.flush(); } catch (IllegalStateException e) { /* already over */ }
    }
}
