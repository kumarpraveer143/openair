package com.timidlly.openair.core;

import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Simple requests that need no AI model: "scroll down", "go back", "open Maps", "volume 40". Works offline. */
public final class Instant {
    public final String tool;
    public final Map<String, Object> args;
    public final String said;

    private Instant(String tool, Map<String, Object> args, String said) {
        this.tool = tool;
        this.args = args;
        this.said = said;
    }

    private static final Pattern OPEN = Pattern.compile("(?:open|launch|start)(?: the)?(?: app)? (.{2,40}?)(?: app)?");
    private static final Pattern SITE = Pattern.compile("(?:open|go to|visit) ((?:https?://)?(?:[a-z0-9-]+\\.)+[a-z]{2,}(?:/\\S*)?)");
    private static final Pattern VOLUME = Pattern.compile("(?:set )?(?:the )?volume(?: to| at)? (\\d{1,3})(?: ?%| percent)?");
    private static final Pattern TIMER = Pattern.compile("(?:set |start )?(?:a )?(?:timer (?:for )?)?(\\d{1,3})[ -](second|minute|hour)s?(?: timer)?");

    /** The person ends the conversation: "no thanks", "that's all", "bas". */
    public static boolean over(String said) {
        String s = said.toLowerCase(Locale.ROOT).replaceAll("[.!,\u0964]+", "").trim();
        return s.matches("(ok(ay)? )?(no|nope|no thanks?|no thank you|nothing( else)?|that'?s (all|it)|that is (all|it)|stop( listening)?|cancel|close|(good)?bye|thanks?|thank you|"
                + "bas|bas karo|band karo|ruko|nahi|nahin|kuch nahi|\u092c\u0938|\u0930\u0941\u0915\u094b|\u092c\u0902\u0926 \u0915\u0930\u094b|\u0928\u0939\u0940\u0902|\u0915\u0941\u091b \u0928\u0939\u0940\u0902)");
    }

    /** A spoken yes, in English or Hindi. */
    public static boolean yes(String said) {
        String s = said.toLowerCase(Locale.ROOT).replaceAll("[.!,\u0964]+", "").replaceAll("\\s+", " ").trim();
        return s.matches("(yes|yeah|yep|yup|ok(ay)?|sure|correct|right|do it|yes do it|yes please|haa?n?( ji)?|ji( haa?n)?|theek hai|thik hai|sahi( hai)?|kar do|haa?n kar do"
                + "|\u0939\u093e\u0901|\u0939\u093e\u0902|\u091c\u0940( \u0939\u093e\u0901| \u0939\u093e\u0902)?|\u0920\u0940\u0915 \u0939\u0948)");
    }

    /** A spoken no, also when more comes after it, such as "no, send it to Rahul". */
    public static boolean no(String said) {
        String s = said.toLowerCase(Locale.ROOT).replaceAll("[.!,\u0964\u2019']+", "").replaceAll("\\s+", " ").trim();
        return over(said) || s.matches("(no|nope|dont|do not|nahi|nahin|mat|\u0928\u0939\u0940\u0902|\u092e\u0924)( .*)?|.* (mat karo|mat bhejo|\u092e\u0924 \u0915\u0930\u094b)");
    }

    private static final String[][] PLACES = {{"first", "one", "pehla", "pehle", "pahla", "ek"}, {"second", "two", "doosra", "dusra", "do"}, {"third", "three", "teesra", "tisra", "teen"}, {"fourth", "four", "chautha", "char"}};

    /** Which choice was said, by its words or its place. What fits none comes back as it was heard. */
    public static String choice(String said, java.util.List<String> choices) {
        String s = said.toLowerCase(Locale.ROOT).replaceAll("[.!?,]+", " ").replaceAll("\\s+", " ").trim(), found = null;
        for (String c : choices) {
            String x = c.toLowerCase(Locale.ROOT).trim();
            if (x.equals(s)) return c;
            if ((" " + s + " ").contains(" " + x + " ") || (" " + x + " ").contains(" " + s + " ")) { if (found != null) return said; found = c; }
        }
        if (found != null) return found;
        String place = s.replaceAll("^(the|number) | (one|wala|wali|option)$", "");
        for (int i = 0; i < choices.size() && i < PLACES.length; i++) if (java.util.Arrays.asList(PLACES[i]).contains(place)) return choices.get(i);
        return said;
    }

    /** Null when the request needs thinking. When in doubt it does. */
    public static Instant of(String request) {
        String raw = request.trim();
        String s = raw.toLowerCase(Locale.ROOT).replaceAll("^(please|hey openair,?|openair,?) ", "").replaceAll("[.!]+$", "").replaceAll(" please$", "").trim();
        Matcher m;
        if (s.matches("(scroll|page|go) (down|up)( a (bit|little))?|scroll")) return new Instant("scroll", Json.obj("direction", s.contains("up") ? "up" : "down"), "Scrolled.");
        if (s.matches("(go |press )?back")) return new Instant("press_key", Json.obj("key", "back"), "Went back.");
        if (s.matches("(go |press )?home( screen)?")) return new Instant("press_key", Json.obj("key", "home"), "You're on the home screen.");
        if (s.matches("(show |open )?(my )?(recents|recent apps)")) return new Instant("press_key", Json.obj("key", "recents"), "Here are your recent apps.");
        if (s.matches("(show|open) (my |the )?notifications")) return new Instant("press_key", Json.obj("key", "notifications"), "Here are your notifications.");
        if (s.matches("lock (the |my )?(phone|screen)")) return new Instant("press_key", Json.obj("key", "lock"), "Locked.");
        if (s.matches("(turn |switch )?(the )?(torch|flashlight)( on)?|(turn |switch )on (the )?(torch|flashlight)")) return new Instant("torch", Json.obj("on", true), "The torch is on.");
        if (s.matches("(turn |switch )?(the )?(torch|flashlight) off|(turn |switch )off (the )?(torch|flashlight)")) return new Instant("torch", Json.obj("on", false), "The torch is off.");
        if (s.matches("(play|pause|stop|resume)( the)?( music| song)?")) return new Instant("media", Json.obj("key", s.startsWith("p") && s.startsWith("pl") || s.startsWith("r") ? "play" : "pause"), "OK.");
        if (s.matches("(next|skip)( the)?( song| track)?")) return new Instant("media", Json.obj("key", "next"), "Next one.");
        if ((m = VOLUME.matcher(s)).matches() && Integer.parseInt(m.group(1)) <= 100) {
            return new Instant("set_volume", Json.obj("percent", Long.parseLong(m.group(1))), "Volume is at " + m.group(1) + "%.");
        }
        if ((m = TIMER.matcher(s)).matches() && s.contains("timer")) {
            long n = Long.parseLong(m.group(1)) * (m.group(2).equals("second") ? 1 : m.group(2).equals("minute") ? 60 : 3600);
            if (n > 0 && n <= 86400) return new Instant("set_timer", Json.obj("seconds", n), "The timer is running.");
        }
        if ((m = SITE.matcher(s)).matches()) {
            int at = raw.toLowerCase(Locale.ROOT).indexOf(m.group(1));
            String url = at < 0 ? m.group(1) : raw.substring(at, at + m.group(1).length());
            return new Instant("open_link", Json.obj("url", url.matches("(?i)https?://.*") ? url : "https://" + url), "Opened.");
        }
        if (s.matches("(open|go to|show)( the| my)?( phone)? settings")) return new Instant("open_settings", Json.obj("page", "main"), "Settings is open.");
        if ((m = OPEN.matcher(s)).matches() && !m.group(1).matches(".*\\b(and|then|to|with|in|on|for|my|a|settings?|file|chat|message|email)\\b.*")) {
            return new Instant("open_app", Json.obj("app", m.group(1)), "Opened.");
        }
        return null;
    }
}
