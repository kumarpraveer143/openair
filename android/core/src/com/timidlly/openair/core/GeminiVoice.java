package com.timidlly.openair.core;

import java.io.IOException;
import java.util.Map;

/** Turns an answer into speech with a Gemini voice. Returns 16-bit mono sound. */
public final class GeminiVoice {
    public static final String MODEL = "gemini-3.8-flash-lite-tts";
    public static final String[] VOICES = {"Algieba", "Algenib", "Charon", "Iapetus", "Kore", "Puck", "Aoede", "Fenrir", "Leda", "Orus", "Zephyr", "Sulafat"};

    public static final class Sound {
        public final byte[] pcm;
        public final int rate;
        Sound(byte[] pcm, int rate) { this.pcm = pcm; this.rate = rate; }
    }

    /** A way of speaking. These are OpenAir's own and copy nobody's voice. */
    public static final class Style {
        public final String voice, manner;
        public final boolean machine;
        Style(String voice, String manner, boolean machine) { this.voice = voice; this.manner = manner; this.machine = machine; }
    }

    public static Style style(String name) {
        if (name.equals("machine")) return new Style("Algenib", "deep, slow, cold and commanding, like a powerful machine", true);
        if (name.equals("plain")) return new Style("Kore", "", false);
        return new Style("Algieba", "calm, composed and polished, warm with a little dry wit, like a trusted personal assistant", false);
    }

    private GeminiVoice() {}

    public static Sound speak(Http http, Model.Auth auth, String base, String voice, Style style, String text) throws IOException {
        Map<String, Object> part = Json.obj("text", text);
        // What is in the text gets read out, so the manner goes beside it.
        if (!style.manner.isEmpty()) part.put("speech_metadata", Json.obj("style", style.manner));
        Http.Request q = new Http.Request("POST", base.replaceAll("/+$", "") + "/v1beta/models/" + MODEL + ":generateContent").json(Json.obj(
                "contents", Json.arr(Json.obj("role", "user", "parts", Json.arr(part))),
                "generationConfig", Json.obj("responseModalities", Json.arr("AUDIO"),
                        "speechConfig", Json.obj("voiceConfig", Json.obj("prebuiltVoiceConfig", Json.obj("voiceName", Text.blank(voice) ? style.voice : voice))))));
        q.timeoutMs = 30000;
        auth.sign(q);
        Http.Response r = http.send(q);
        if (!r.ok()) throw new IOException("Gemini's voice answered with status " + r.status + ".");
        try {
            Map<String, Object> content = Json.map(Json.map(Json.list(Json.parseObject(r.text()).get("candidates")).get(0)).get("content"));
            Map<String, Object> data = Json.map(Json.map(Json.list(content.get("parts")).get(0)).get("inlineData"));
            int rate = 24000;
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("rate=(\\d+)").matcher(Json.str(data, "mimeType"));
            if (m.find()) rate = Integer.parseInt(m.group(1));
            byte[] pcm = java.util.Base64.getDecoder().decode(Json.str(data, "data"));
            if (pcm.length == 0) throw new IOException("Gemini sent no sound.");
            Sound s = plain(pcm, rate);
            return style.machine ? metal(s) : s;
        } catch (RuntimeException e) {
            throw new IOException("Gemini sent no sound.");
        }
    }

    /** What is said in a piece of sound, or empty when there are no words in it. */
    public static String hear(Http http, Model.Auth auth, String base, String model, byte[] wav) throws IOException {
        Map<String, Object> body = Json.obj("contents", Json.arr(Json.obj("role", "user", "parts", Json.arr(
                Json.obj("inlineData", Json.obj("mimeType", "audio/wav", "data", java.util.Base64.getEncoder().encodeToString(wav))),
                Json.obj("text", "Write down exactly what is said here. It may be English, Hindi or both mixed. Only the words, nothing else, and do not answer them. If there is no speech, write only a dash.")))));
        if (model.matches("gemini-([3-9]|[1-9][0-9]).*")) body.put("generationConfig", Json.obj("thinkingConfig", Json.obj("thinkingLevel", "low")));
        Http.Request q = new Http.Request("POST", base.replaceAll("/+$", "") + "/v1beta/models/" + Text.urlEncode(model) + ":generateContent").json(body);
        q.timeoutMs = 20000;
        auth.sign(q);
        Http.Response r = http.send(q);
        if (!r.ok()) throw new IOException("Gemini answered with status " + r.status + ".");
        try {
            StringBuilder sb = new StringBuilder();
            for (Object o : Json.list(Json.map(Json.map(Json.list(Json.parseObject(r.text()).get("candidates")).get(0)).get("content")).get("parts"))) {
                if (!Json.bool(Json.map(o), "thought", false)) sb.append(Json.str(Json.map(o), "text"));
            }
            String s = Text.oneLine(sb.toString());
            return s.matches("[-\\u2013\\u2014. ]*") ? "" : s;
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** Newer models answer with a whole WAV file. Its head is not sound and would be heard as a click. */
    static Sound plain(byte[] b, int rate) {
        if (b.length < 44 || b[0] != 'R' || b[1] != 'I' || b[2] != 'F' || b[3] != 'F') return new Sound(b, rate);
        for (int at = 12; at + 8 <= b.length; ) {
            int size = whole(b, at + 4);
            if (b[at] == 'f' && b[at + 1] == 'm' && b[at + 2] == 't' && at + 16 <= b.length) rate = whole(b, at + 12);
            if (b[at] == 'd' && b[at + 1] == 'a' && b[at + 2] == 't' && b[at + 3] == 'a') {
                int end = size < 0 || size > b.length - at - 8 ? b.length : at + 8 + size;
                return new Sound(java.util.Arrays.copyOfRange(b, at + 8, end - (end - at) % 2), rate);
            }
            if (size < 0) break;
            at += 8 + size + size % 2;
        }
        return new Sound(b, rate);
    }

    private static int whole(byte[] b, int i) { return b[i] & 255 | (b[i + 1] & 255) << 8 | (b[i + 2] & 255) << 16 | (b[i + 3] & 255) << 24; }

    /** A little lower, with a very short echo that sounds like metal. */
    public static Sound metal(Sound s) {
        int n = s.pcm.length / 2, back = s.rate * 7 / 1000;
        byte[] out = new byte[n * 2];
        for (int i = 0; i < n; i++) {
            double v = 0.72 * at(s.pcm, i) + (i >= back ? 0.38 * at(s.pcm, i - back) : 0) - (i >= back * 2 ? 0.2 * at(s.pcm, i - back * 2) : 0);
            int x = (int) Math.max(-32768, Math.min(32767, v));
            out[i * 2] = (byte) x;
            out[i * 2 + 1] = (byte) (x >> 8);
        }
        return new Sound(out, s.rate * 91 / 100);
    }

    private static int at(byte[] b, int i) { return (short) (b[i * 2] & 255 | b[i * 2 + 1] << 8); }

    private static final java.util.regex.Pattern HINDI = java.util.regex.Pattern.compile("(?i)\\b(hai|hain|hoon|nahi|nahin|kar|karo|kiya|diya|gaya|gayi|aap|aapka|mein|mera|meri|mujhe|ko|ka|ki|ke|se|aur|bhej|raha|rahi|kya|abhi|ho|hua)\\b");

    /** Hindi written in English letters, such as "message bhej diya hai". An English voice cannot say it. */
    public static boolean hinglish(String text) {
        java.util.regex.Matcher m = HINDI.matcher(text);
        int n = 0;
        while (m.find()) n++;
        return n >= 2;
    }
}
