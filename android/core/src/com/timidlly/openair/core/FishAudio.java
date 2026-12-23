package com.timidlly.openair.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Map;

/** Fish Audio: turns answers into speech and speech into words, with the person's own key. */
public final class FishAudio {
    public static final String BASE = "https://api.fish.audio";

    /** Fish Audio did not take the request. status says why: 401 the key, 402 no credit, 400 often the voice's ID. */
    public static final class Refused extends IOException {
        public final int status;
        Refused(int status) { super("Fish Audio answered with status " + status + "."); this.status = status; }

        /** In words the person can act on. */
        public String plain() {
            return status == 401 || status == 403 ? "Fish Audio did not accept the key." : status == 402 ? "Your Fish Audio account has no credit left."
                    : status == 400 || status == 404 ? "Fish Audio does not know that voice ID." : "Fish Audio did not answer.";
        }
    }

    private FishAudio() {}

    /** How to say it, in brackets, which Fish Audio takes as a direction and does not read out. */
    static String directed(String style, String text) {
        // Brackets in an answer would count as directions too.
        String plain = text.replace('[', '(').replace(']', ')').replace('<', ' ').replace('>', ' ');
        return style.equals("machine") ? "[deep, slow, cold and commanding] " + plain : style.equals("plain") ? plain : "[calm, composed and polished, with a little warmth] " + plain;
    }

    /**
     * voice is the ID of a voice from Fish Audio's library, or empty for its usual one. free allows the free model when
     * the account has no credit. Fish Audio means that one for testing.
     */
    public static GeminiVoice.Sound speak(Http http, String key, String base, String voice, String style, boolean free, String text) throws IOException {
        Http.Response r = null;
        for (String model : free ? new String[] {"s3-pro", "s3-pro-free"} : new String[] {"s3-pro"}) {
            Map<String, Object> body = Json.obj("text", directed(style, text), "format", "wav", "sample_rate", 24000, "latency", "low");
            if (!Text.blank(voice)) body.put("reference_id", voice.trim());
            Http.Request q = new Http.Request("POST", base + "/v1/tts").header("Authorization", "Bearer " + key).header("model", model).json(body);
            q.timeoutMs = 30000;
            r = http.send(q);
            if (r.status != 402) break;
        }
        if (!r.ok()) throw new Refused(r.status);
        if (r.body.length < 100) throw new IOException("Fish Audio sent no sound.");
        GeminiVoice.Sound s = GeminiVoice.plain(r.body, 24000);
        return style.equals("machine") ? GeminiVoice.metal(s) : s;
    }

    /** What is said in a piece of sound, or empty when there are no words in it. */
    public static String hear(Http http, String key, String base, byte[] wav) throws IOException {
        String edge = "openair" + Text.random(12);
        ByteArrayOutputStream b = new ByteArrayOutputStream(wav.length + 600);
        for (String[] f : new String[][] {{"ignore_timestamps", "true"}, {"tag_audio_events", "false"}, {"diarize", "false"}}) {
            b.write(("--" + edge + "\r\nContent-Disposition: form-data; name=\"" + f[0] + "\"\r\n\r\n" + f[1] + "\r\n").getBytes(Text.UTF8));
        }
        b.write(("--" + edge + "\r\nContent-Disposition: form-data; name=\"audio\"; filename=\"said.wav\"\r\nContent-Type: audio/wav\r\n\r\n").getBytes(Text.UTF8));
        b.write(wav);
        b.write(("\r\n--" + edge + "--\r\n").getBytes(Text.UTF8));
        Http.Request q = new Http.Request("POST", base + "/v1/asr").header("Authorization", "Bearer " + key).header("model", "transcribe-1-pro")
                .header("Content-Type", "multipart/form-data; boundary=" + edge);
        q.body = b.toByteArray();
        q.timeoutMs = 20000;
        Http.Response r = http.send(q);
        if (!r.ok()) throw new Refused(r.status);
        try {
            return Text.oneLine(Json.str(Json.parseObject(r.text()), "text"));
        } catch (Json.ParseException e) {
            throw new IOException("Fish Audio's answer could not be read.");
        }
    }
}
