package com.timidlly.openair.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Text helpers, and the redaction that runs before anything is saved or logged. */
public final class Text {
    public static final Charset UTF8 = Charset.forName("UTF-8");
    private static final SecureRandom RANDOM = new SecureRandom();

    private Text() {}

    public static boolean blank(String s) { return s == null || s.trim().isEmpty(); }

    public static String clip(String s, int max) {
        if (s == null) return "";
        if (s.length() <= max) return s;
        int end = max;
        if (end > 0 && Character.isHighSurrogate(s.charAt(end - 1))) end--;
        return s.substring(0, end) + "\u2026";
    }

    public static String oneLine(String s) { return s == null ? "" : s.replaceAll("\\s+", " ").trim(); }

    public static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 15, 16));
            sb.append(Character.forDigit(b & 15, 16));
        }
        return sb.toString();
    }

    public static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String sha256Hex(String s) { return hex(sha256(s.getBytes(UTF8))); }

    /** URL-safe random text with the given number of random bytes behind it. */
    public static String random(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    /** Reads at most max bytes and fails if there is more, so a large answer cannot fill the memory. */
    public static byte[] readAll(InputStream in, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            if (out.size() + n > max) throw new IOException("the answer is larger than " + max + " bytes");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    public static String urlEncode(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String urlDecode(String s) {
        try {
            return java.net.URLDecoder.decode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    // ---- redaction ----

    private static final Pattern KEYS = Pattern.compile(
            "sk-[A-Za-z0-9_-]{16,}|AIza[A-Za-z0-9_-]{30,}|AQ\\.[A-Za-z0-9_-]{20,}|gh[pousr]_[A-Za-z0-9]{20,}"
            + "|oair_[A-Za-z0-9_-]{16,}|ya29\\.[A-Za-z0-9_-]{16,}|eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]*");
    private static final Pattern BEARER = Pattern.compile("(?i)\\b(bearer|basic)\\s+[A-Za-z0-9._~+/=-]{12,}");
    private static final Pattern PASSWORD = Pattern.compile(
            "(?i)\\b(password|passcode|passwd|pwd|pin|cvv|cvc|secret|api[_ -]?key|\u092a\u093e\u0938\u0935\u0930\u094d\u0921)"
            + "(\\s*(?:is|:|=)\\s*)(\\S+)");
    private static final Pattern CARD = Pattern.compile("(?<![0-9])(?:[0-9][ -]?){12,18}[0-9](?![0-9])");
    private static final Pattern CODE_WORD = Pattern.compile(
            "(?i)\\b(otp|one[- ]time|verification|verify|security code|login code|2fa|auth(?:entication)? code)\\b");
    private static final Pattern CODE = Pattern.compile("(?<![0-9.,\u20b9$])[0-9]{4,8}(?![0-9])");

    /** Takes keys, passwords, card numbers and one-time codes out of a text. */
    public static String redact(String s) {
        if (s == null || s.isEmpty()) return s;
        String out = KEYS.matcher(s).replaceAll("[key removed]");
        out = BEARER.matcher(out).replaceAll("$1 [removed]");
        out = PASSWORD.matcher(out).replaceAll("$1$2[removed]");
        Matcher m = CARD.matcher(out);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String digits = m.group().replaceAll("[^0-9]", "");
            m.appendReplacement(sb, luhn(digits) ? "[card number removed]" : Matcher.quoteReplacement(m.group()));
        }
        m.appendTail(sb);
        out = sb.toString();
        if (CODE_WORD.matcher(out).find()) out = CODE.matcher(out).replaceAll("[code removed]");
        return out;
    }

    static boolean luhn(String digits) {
        if (digits.length() < 13 || digits.length() > 19) return false;
        int sum = 0;
        boolean twice = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int d = digits.charAt(i) - '0';
            if (twice) { d *= 2; if (d > 9) d -= 9; }
            sum += d;
            twice = !twice;
        }
        return sum % 10 == 0;
    }

    /** Redacts every text inside a JSON value. */
    public static Object redactAll(Object v) {
        if (v instanceof String) return redact((String) v);
        if (v instanceof java.util.Map) {
            java.util.Map<String, Object> out = new java.util.LinkedHashMap<String, Object>();
            for (java.util.Map.Entry<String, Object> e : Json.map(v).entrySet()) {
                boolean secret = e.getKey().toLowerCase(java.util.Locale.ROOT)
                        .matches(".*(password|passwd|secret|token|api_?key|authorization|cookie).*");
                out.put(e.getKey(), secret && e.getValue() instanceof String ? "[removed]" : redactAll(e.getValue()));
            }
            return out;
        }
        if (v instanceof java.util.List) {
            java.util.List<Object> out = new java.util.ArrayList<Object>();
            for (Object o : Json.list(v)) out.add(redactAll(o));
            return out;
        }
        return v;
    }
}
