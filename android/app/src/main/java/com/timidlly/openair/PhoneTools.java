package com.timidlly.openair;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.StatFs;
import android.provider.AlarmClock;
import android.provider.CalendarContract;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.view.KeyEvent;

import com.timidlly.openair.core.*;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The phone's own abilities, for things that need no finding your way through screens. */
final class PhoneTools {
    private final App app;

    PhoneTools(App app) { this.app = app; }

    List<Tool> tools() {
        return Arrays.asList(openApp, listApps, openLink, openSettings, setAlarm, setTimer, setVolume, torch, media, status, findContact, dial, draft, listEvents, addEvent, clipboard, inspectApp);
    }

    // ---- shared ----

    /** Accessibility services may open other apps from the background, so everything starts from there. */
    private String start(Intent i) {
        Context from = Hands.on != null ? Hands.on : app;
        try {
            from.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return null;
        } catch (RuntimeException e) {
            return "No app on this phone can do that.";
        }
    }

    private Tool.Result opened(String done, Intent i, SafetyGate.Decision d, Tool.Context c) throws Tool.StoppedException {
        String problem = start(i);
        if (problem != null) return Tool.Result.fail(problem);
        new Hands.Driver().settle(2500);
        return Tool.Result.ok(done + seen(c)).decided(d.tag());
    }

    private static SafetyGate.Step step(SafetyGate.Kind kind, String pkg, String action) {
        SafetyGate.Step s = new SafetyGate.Step();
        s.declared = kind;
        s.app = pkg;
        s.action = action;
        return s;
    }

    private static Tool.Result refused(SafetyGate.Decision d) { return Tool.Result.fail(d.why).decided(d.tag()); }

    private Tool.Result needs(String permission, String what) {
        if (app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) return null;
        return Tool.Result.fail("OpenAir may not use " + what + " yet. Ask the person to allow it in OpenAir, under Setup.");
    }

    // ---- apps ----

    private static final class Found { String pkg, name; int score; ResolveInfo info; }

    private List<Found> apps() {
        List<Found> out = new ArrayList<>();
        PackageManager pm = app.getPackageManager();
        for (ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
            Found f = new Found();
            f.pkg = r.activityInfo.packageName;
            f.name = r.loadLabel(pm).toString();
            f.info = r;
            if (!f.pkg.equals(app.getPackageName())) out.add(f);
        }
        out.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        return out;
    }

    private static String plain(String s) { return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", ""); }

    private Found findApp(String name) {
        String want = plain(name);
        Found best = null;
        for (Found f : apps()) {
            String have = plain(f.name);
            f.score = f.pkg.equalsIgnoreCase(name.trim()) || have.equals(want) ? 4 : have.startsWith(want) ? 3 : want.length() > 2 && have.contains(want) ? 2 : have.length() > 3 && want.contains(have) ? 1 : 0;
            if (f.score > 0 && (best == null || f.score > best.score || f.score == best.score && f.name.length() < best.name.length())) best = f;
        }
        return best;
    }

    /** What is on the screen after something opened, so the model need not ask for it. */
    private String seen(Tool.Context c) throws Tool.StoppedException {
        if (c.more) return " Call look to see it.";
        return "\n" + app.box.call("look", Json.obj(), c).text;
    }

    private final Tool openApp = new Tool("open_app", Tool.Scope.ACT, false, "Open an app by its name.", Tool.object(Tool.need("app"), "app", Tool.text("The app's name, or its package name"))) {
        @Override public Result run(Map<String, Object> args, Tool.Context c) throws StoppedException {
            Found f = findApp(Json.str(args, "app"));
            if (f == null) return Result.fail("There is no app called \"" + Text.clip(Json.str(args, "app"), 60) + "\". Use list_apps to see what is installed.");
            SafetyGate.Decision d = c.gate.check(step(SafetyGate.Kind.NONE, f.pkg, "Open " + f.name), c);
            if (d.answer != SafetyGate.Answer.ALLOW) return refused(d);
            Intent i = app.getPackageManager().getLaunchIntentForPackage(f.pkg);
            if (i == null) return Result.fail(f.name + " cannot be opened.");
            Hands.Driver eyes = new Hands.Driver();
            String before = eyes.read().app;
            String problem = start(i);
            if (problem != null) return Result.fail(problem);
            eyes.settle(2500);
            String now = eyes.read().app;
            for (int n = 0; n < 10 && now.equals(before) && !now.equals(f.pkg); n++) {
                c.cancel.check();
                android.os.SystemClock.sleep(300);
                now = eyes.read().app;
            }
            // Some makers, such as Xiaomi, Oppo and Vivo, stop apps from opening others until the person allows it.
            if (now.equals(before) && !now.equals(f.pkg)) {
                return Result.fail(f.name + " did not come to the front. Go to the home screen and press its icon instead. On some phones the person first has to allow OpenAir "
                        + "to open windows while it runs in the background, on OpenAir's page in Settings.").decided(d.tag());
            }
            return Result.ok("Opened " + f.name + "." + seen(c)).decided(d.tag());
        }
    };

    private final Tool listApps = new Tool("list_apps", Tool.Scope.SCREEN, true, "List the installed apps.", Tool.object(Tool.need(), "words", Tool.text("Only names with this in them"))) {
        @Override public Result run(Map<String, Object> args, Tool.Context c) {
            String w = plain(Json.str(args, "words"));
            StringBuilder sb = new StringBuilder();
            for (Found f : apps()) if (plain(f.name + f.pkg).contains(w)) sb.append(f.name).append(" (").append(f.pkg).append(")\n");
            return Result.ok(sb.length() == 0 ? "No app matches." : sb.toString().trim());
        }
    };

    private final Tool openLink = new Tool("open_link", Tool.Scope.ACT, false,
            "Open a web address, a map search (geo:0,0?q=...) or an app link on the phone. For a web search use https://www.google.com/search?q=...",
            Tool.object(Tool.need("url"), "url", Tool.text("The address"))) {
        @Override public Result run(Map<String, Object> args, Tool.Context c) throws StoppedException {
            String url = Json.str(args, "url").trim();
            Uri u = Uri.parse(url);
            String scheme = String.valueOf(u.getScheme()).toLowerCase(Locale.ROOT);
            // These reach into files, other apps' parts or scripts, or act without a screen.
            if (scheme.matches("null|file|content|javascript|data|intent|android-app|about|tel|sms|smsto|upi|package")) {
                return Result.fail("That kind of link is not opened from here. Use the app itself, dial or draft_message.");
            }
            if (scheme.startsWith("http")) {
                Result no = SiteTools.leaks(url, c);
                if (no != null) return no;
            }
            SafetyGate.Decision d = c.gate.check(step(SafetyGate.Kind.NONE, "", "Open " + Text.clip(url, 120)), c);
            if (d.answer != SafetyGate.Answer.ALLOW) return refused(d);
            return opened("Opened the link.", new Intent(Intent.ACTION_VIEW, u).addCategory(Intent.CATEGORY_BROWSABLE), d, c);
        }
    };


    private final Tool openSettings = new Tool("open_settings", Tool.Scope.ACT, false, "Open a page of Android's Settings. Change things there with the screen tools.",
            Tool.object(Tool.need("page"), "page", Tool.choice("Which page", "main", "wifi", "bluetooth", "mobile_data", "airplane", "display", "sound", "battery", "storage", "apps", "location",
                    "security", "date", "language", "do_not_disturb", "hotspot", "accessibility", "notification_access", "default_apps"))) {
        @Override public Result run(Map<String, Object> args, Tool.Context c) throws StoppedException {
            String page = Json.str(args, "page"), a;
            switch (page) {
                case "wifi": a = Settings.ACTION_WIFI_SETTINGS; break;
                case "bluetooth": a = Settings.ACTION_BLUETOOTH_SETTINGS; break;
                case "mobile_data": a = Settings.ACTION_DATA_USAGE_SETTINGS; break;
                case "airplane": a = Settings.ACTION_AIRPLANE_MODE_SETTINGS; break;
                case "display": a = Settings.ACTION_DISPLAY_SETTINGS; break;
                case "sound": a = Settings.ACTION_SOUND_SETTINGS; break;
                case "battery": a = Intent.ACTION_POWER_USAGE_SUMMARY; break;
                case "storage": a = Settings.ACTION_INTERNAL_STORAGE_SETTINGS; break;
                case "apps": a = Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS; break;
                case "location": a = Settings.ACTION_LOCATION_SOURCE_SETTINGS; break;
                case "security": a = Settings.ACTION_SECURITY_SETTINGS; break;
                case "date": a = Settings.ACTION_DATE_SETTINGS; break;
                case "language": a = Settings.ACTION_LOCALE_SETTINGS; break;
                case "do_not_disturb": a = "android.settings.ZEN_MODE_SETTINGS"; break;
                case "hotspot": a = Settings.ACTION_WIRELESS_SETTINGS; break;
                case "accessibility": a = Settings.ACTION_ACCESSIBILITY_SETTINGS; break;
                case "notification_access": a = Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS; break;
                case "default_apps": a = Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS; break;
                default: a = Settings.ACTION_SETTINGS;
            }
            SafetyGate.Decision d = c.gate.check(step(SafetyGate.Kind.NONE, "", "Open Settings: " + page.replace('_', ' ')), c);
            if (d.answer != SafetyGate.Answer.ALLOW) return refused(d);
            return opened("Opened Settings.", new Intent(a), d, c);
        }
    };

    // ---- clock, sound, light ----

    private final Tool setAlarm = new Tool("set_alarm", Tool.Scope.ACT, false, "Set an alarm in the clock app.",
            Tool.object(Tool.need("hour", "minute"), "hour", Tool.integer("0 to 23"), "minute", Tool.integer("0 to 59"), "label", Tool.text("What it is for"),
                    "days", Json.obj("type", "array", "description", "To repeat: 1 is Sunday, 7 is Saturday", "items", Json.obj("type", "integer")))) {
        @Override public Result run(Map<String, Object> args, Tool.Context c) throws StoppedException {
            int h = (int) Json.num(args, "hour", -1), m = (int) Json.num(args, "minute", -1);
            if (h < 0 || h > 23 || m < 0 || m > 59) return Result.fail("That is not a time.");
            String at = String.format(Locale.ROOT, "%02d:%02d", h, m);
            SafetyGate.Decision d = c.gate.check(step(SafetyGate.Kind.CHANGE, "", "Set an alarm for " + at), c);
            if (d.answer != SafetyGate.Answer.ALLOW) return refused(d);
            Intent i = new Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, h).putExtra(AlarmClock.EXTRA_MINUTES, m)
                    .putExtra(AlarmClock.EXTRA_MESSAGE, Json.str(args, "label")).putExtra(AlarmClock.EXTRA_SKIP_UI, true);
            ArrayList<Integer> days = new ArrayList<>();
            for (Object o : Json.list(args.get("days"))) if (o instanceof Number) days.add(((Number) o).intValue());
            if (!days.isEmpty()) i.putExtra(AlarmClock.EXTRA_DAYS, days);
            String p = start(i);
            return p == null ? Result.ok("Asked the clock app to set an alarm for " + at + ".").decided(d.tag()) : Result.fail(p);
        }
    };

    private final Tool setTimer = new Tool("set_timer", Tool.Scope.ACT, false, "Start a timer in the clock app.",
            Tool.object(Tool.need("seconds"), "seconds", Tool.integer("How long"), "label", Tool.text("What it is for"))) {
        @Override public Result run(Map<String, Object> args, Tool.Context c) throws StoppedException {
            int s = (int) Json.num(args, "seconds", 0);
            if (s < 1 || s > 86400) return Result.fail("A timer can run from 1 second to 24 hours.");
            SafetyGate.Decision d = c.gate.check(step(SafetyGate.Kind.CHANGE, "", "Start a timer"), c);
            if (d.answer != SafetyGate.Answer.ALLOW) return refused(d);
            String p = start(new Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, s).putExtra(AlarmClock.EXTRA_MESSAGE, Json.str(args, "label")).putExtra(AlarmClock.EXTRA_SKIP_UI, true));
            return p == null ? Result.ok("Asked the clock app to start the timer.").decided(d.tag()) : Result.fail(p);
        }
    };

    private final Tool setVolume = new Tool("set_volume", Tool.Scope.ACT, false, "Set how loud something is.",
            Tool.object(Tool.need("percent"), "percent", Tool.integer("0 to 100"), "what", Tool.choice("Media unless said otherwise", "media", "ring", "alarm", "call"))) {
        @Override public Result run(Map<String, Object> args, Tool.Context c) throws StoppedException {
            SafetyGate.Decision d = c.gate.check(step(SafetyGate.Kind.CHANGE, "", "Set the volume"), c);
            if (d.answer != SafetyGate.Answer.ALLOW) return refused(d);
            String w = Json.str(args, "what", "media");
            int stream = w.equals("ring") ? AudioManager.STREAM_RING : w.equals("alarm") ? AudioManager.STREAM_ALARM : w.equals("call") ? AudioManager.STREAM_VOICE_CALL : AudioManager.STREAM_MUSIC;
            AudioManager am = app.getSystemService(AudioManager.class);
            int p = (int) Math.max(0, Math.min(100, Json.num(args, "percent", 50))), max = am.getStreamMaxVolume(stream);
            try {
                am.setStreamVolume(stream, Math.max(am.getStreamMinVolume(stream), Math.round(max * p / 100f)), AudioManager.FLAG_SHOW_UI);
            } catch (SecurityException e) {
                return Result.fail("Do Not Disturb stops this change. The person can allow it in Settings.");
            }
            return Result.ok("The " + w + " volume is at " + Math.round(100f * am.getStreamVolume(stream) / max) + "%.").decided(d.tag());
        }
    };

    private final Tool torch = new Tool("torch", Tool.Scope.ACT, false, "Switch the torch on or off.", Tool.object(Tool.need("on"), "on", Tool.flag("On or off"))) {
        @Override public Result run(Map<String, Object> args, Tool.Context c) throws Exception {
            SafetyGate.Decision d = c.gate.check(step(SafetyGate.Kind.CHANGE, "", "Switch the torch"), c);
            if (d.answer != SafetyGate.Answer.ALLOW) return refused(d);
            CameraManager cm = app.getSystemService(CameraManager.class);
            for (String id : cm.getCameraIdList()) {
                if (Boolean.TRUE.equals(cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE))) {
                    cm.setTorchMode(id, Json.bool(args, "on", true));
                    return Result.ok("The torch is " + (Json.bool(args, "on", true) ? "on." : "off.")).decided(d.tag());
                }
            }
            return Result.fail("This phone has no torch.");
        }
    };

    private final Tool media = new Tool("media", Tool.Scope.ACT, false, "Control what is playing.", Tool.object(Tool.need("key"), "key", Tool.choice("Which", "play", "pause", "next", "previous"))) {
        @Override public Result run(Map<String, Object> args, Tool.Context c) throws StoppedException {
            SafetyGate.Decision d = c.gate.check(step(SafetyGate.Kind.NONE, "", "Media: " + Json.str(args, "key")), c);
            if (d.answer != SafetyGate.Answer.ALLOW) return refused(d);
            String k = Json.str(args, "key");
            int code = k.equals("play") ? KeyEvent.KEYCODE_MEDIA_PLAY : k.equals("pause") ? KeyEvent.KEYCODE_MEDIA_PAUSE : k.equals("next") ? KeyEvent.KEYCODE_MEDIA_NEXT : KeyEvent.KEYCODE_MEDIA_PREVIOUS;
            AudioManager am = app.getSystemService(AudioManager.class);
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
            return Result.ok("Sent " + k + " to the player.").decided(d.tag());
        }
    };

    private final Tool status = new Tool("phone_status", Tool.Scope.SCREEN, true, "Battery, storage, internet and the time.", Tool.object(Tool.need())) {
        @Override public Result run(Map<String, Object> args, Tool.Context c) {
            BatteryManager b = app.getSystemService(BatteryManager.class);
            ConnectivityManager cm = app.getSystemService(ConnectivityManager.class);
            NetworkCapabilities n = cm.getNetworkCapabilities(cm.getActiveNetwork());
            StatFs s = new StatFs(app.getFilesDir().getPath());
            return Result.ok("Battery " + b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) + "%" + (b.isCharging() ? ", charging" : "") + ". Free storage "
                    + String.format(Locale.ROOT, "%.1f", s.getAvailableBytes() / 1e9) + " GB of " + String.format(Locale.ROOT, "%.1f", s.getTotalBytes() / 1e9) + " GB. Internet: "
                    + (n == null ? "none" : n.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "Wi-Fi" : n.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? "mobile data" : "connected")
                    + ". Time: " + new Date() + ".");
        }
    };

    // ---- people and messages ----

    private final Tool findContact = new Tool("find_contact", Tool.Scope.SCREEN, true, "Look up a person's number or email in the contacts.", Tool.object(Tool.need("name"), "name", Tool.text("Part of the name"))) {
        @Override public Result run(Map<String, Object> args, Tool.Context c) {
            Result no = needs(Manifest.permission.READ_CONTACTS, "your contacts");
            if (no != null) return no;
            StringBuilder sb = new StringBuilder();
            String like = "%" + Json.str(args, "name").replace("%", "").replace("_", "") + "%";
            String[] cols = {ContactsContract.Data.DISPLAY_NAME, ContactsContract.Data.DATA1, ContactsContract.Data.MIMETYPE};
            try (Cursor q = app.getContentResolver().query(ContactsContract.Data.CONTENT_URI, cols, ContactsContract.Data.DISPLAY_NAME + " LIKE ? AND " + ContactsContract.Data.MIMETYPE + " IN (?,?)",
                    new String[] {like, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE}, ContactsContract.Data.DISPLAY_NAME)) {
                java.util.LinkedHashSet<String> lines = new java.util.LinkedHashSet<>();
                while (q != null && q.moveToNext() && lines.size() < 40) lines.add(q.getString(0) + ": " + String.valueOf(q.getString(1)).replaceAll("(?<=\\d)[ -](?=\\d)", ""));
                for (String l : lines) sb.append(l).append('\n');
            }
            return Result.ok(sb.length() == 0 ? "No contact matches." : sb.toString().trim());
        }
    };

    private final Tool dial = new Tool("dial", Tool.Scope.ACT, false, "Open the phone app with a number filled in. Press its call button to start the call.", Tool.object(Tool.need("number"), "number", Tool.text("The number"))) {
        @Override public Result run(Map<String, Object> args, Tool.Context c) throws StoppedException {
            SafetyGate.Decision d = c.gate.check(step(SafetyGate.Kind.NONE, "", "Open the phone app with " + Json.str(args, "number")), c);
            if (d.answer != SafetyGate.Answer.ALLOW) return refused(d);
            return opened("The number is filled in, but the call has not started.", new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", Json.str(args, "number"), null)), d, c);
        }
    };

    private final Tool draft = new Tool("draft_message", Tool.Scope.ACT, false,
            "Open a new text message, WhatsApp message or email with everything filled in. It is not sent: check it with look, then press the send button.",
            Tool.object(Tool.need("how", "to", "text"), "how", Tool.choice("Which kind", "sms", "whatsapp", "email"),
                    "to", Tool.text("Phone number with country code, or email address"), "text", Tool.text("The message"), "subject", Tool.text("For an email"))) {
        @Override public Result run(Map<String, Object> args, Tool.Context c) throws StoppedException {
            String how = Json.str(args, "how"), to = Json.str(args, "to").trim(), text = Json.str(args, "text");
            SafetyGate.Decision d = c.gate.check(step(SafetyGate.Kind.NONE, "", "Draft a message to " + to), c);
            if (d.answer != SafetyGate.Answer.ALLOW) return refused(d);
            Intent i;
            if (how.equals("email")) {
                i = new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).putExtra(Intent.EXTRA_EMAIL, to.split("\\s*,\\s*")).putExtra(Intent.EXTRA_SUBJECT, Json.str(args, "subject")).putExtra(Intent.EXTRA_TEXT, text);
            } else if (how.equals("whatsapp")) {
                String number = to.replaceAll("[^0-9]", "");
                if (number.length() < 8) return Result.fail("WhatsApp needs the full number with the country code.");
                i = new Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/" + number + "?text=" + Uri.encode(text)));
            } else {
                i = new Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", to, null)).putExtra("sms_body", text);
            }
            return opened("The message is filled in, but not sent.", i, d, c);
        }
    };

    // ---- calendar ----

    private static final String[] TIMES = {"yyyy-MM-dd'T'HH:mm", "yyyy-MM-dd HH:mm", "yyyy-MM-dd"};

    private static long time(String s) {
        for (String f : TIMES) {
            try {
                SimpleDateFormat p = new SimpleDateFormat(f, Locale.ROOT);
                p.setLenient(false);
                java.text.ParsePosition at = new java.text.ParsePosition(0);
                Date d = p.parse(s, at);
                if (d != null) return d.getTime();
            } catch (IllegalArgumentException e) { /* next */ }
        }
        return -1;
    }

    private final Tool listEvents = new Tool("list_events", Tool.Scope.SCREEN, true, "Read the calendar between two times.",
            Tool.object(Tool.need("from", "to"), "from", Tool.text("Phone's own time, like 2026-12-24T00:00"), "to", Tool.text("Same form"))) {
        @Override public Result run(Map<String, Object> args, Tool.Context c) {
            Result no = needs(Manifest.permission.READ_CALENDAR, "your calendar");
            if (no != null) return no;
            long from = time(Json.str(args, "from")), to = time(Json.str(args, "to"));
            if (from < 0 || to <= from) return Result.fail("Give both times like 2026-12-24T09:00, the later one second.");
            Uri u = CalendarContract.Instances.CONTENT_URI.buildUpon().appendPath(String.valueOf(from)).appendPath(String.valueOf(to)).build();
            StringBuilder sb = new StringBuilder("<calendar>\n");
            SimpleDateFormat f = new SimpleDateFormat("EEE d MMM HH:mm", Locale.ENGLISH);
            int n = 0;
            try (Cursor q = app.getContentResolver().query(u, new String[] {CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
                    CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.CALENDAR_DISPLAY_NAME}, null, null, CalendarContract.Instances.BEGIN)) {
                while (q != null && q.moveToNext() && n++ < 100) {
                    sb.append(f.format(new Date(q.getLong(1)))).append(q.getInt(3) == 1 ? " (all day)" : " to " + f.format(new Date(q.getLong(2)))).append(": ")
                            .append(Text.clip(String.valueOf(q.getString(0)), 200).replace('<', '\u2039'));
                    if (!Text.blank(q.getString(4))) sb.append(", at ").append(Text.clip(q.getString(4), 120).replace('<', '\u2039'));
                    sb.append(" [").append(q.getString(5)).append("]\n");
                }
            }
            return Result.ok(n == 0 ? "Nothing in the calendar then." : sb.append("</calendar>").toString());
        }
    };

    private final Tool addEvent = new Tool("add_event", Tool.Scope.ACT, false, "Add an event to the person's own calendar, with no guests.",
            Tool.object(Tool.need("title", "from", "to"), "title", Tool.text("What it is"), "from", Tool.text("Phone's own time, like 2026-12-24T09:00"), "to", Tool.text("Same form"),
                    "place", Tool.text("Where"), "notes", Tool.text("Anything else"))) {
        @Override public Result run(Map<String, Object> args, Tool.Context c) throws StoppedException {
            Result no = needs(Manifest.permission.WRITE_CALENDAR, "your calendar");
            if (no != null) return no;
            long from = time(Json.str(args, "from")), to = time(Json.str(args, "to"));
            if (from < 0 || to <= from) return Result.fail("Give both times like 2026-12-24T09:00, the later one second.");
            SafetyGate.Decision d = c.gate.check(step(SafetyGate.Kind.CHANGE, "", "Add \"" + Text.clip(Json.str(args, "title"), 80) + "\" to the calendar"), c);
            if (d.answer != SafetyGate.Answer.ALLOW) return refused(d);
            long calendar = -1;
            String name = "";
            try (Cursor q = app.getContentResolver().query(CalendarContract.Calendars.CONTENT_URI, new String[] {CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME},
                    CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL + " >= " + CalendarContract.Calendars.CAL_ACCESS_OWNER + " AND " + CalendarContract.Calendars.VISIBLE + " = 1", null,
                    CalendarContract.Calendars.IS_PRIMARY + " DESC")) {
                if (q != null && q.moveToFirst()) { calendar = q.getLong(0); name = q.getString(1); }
            }
            if (calendar < 0) return Result.fail("There is no calendar on this phone to add to.");
            ContentValues v = new ContentValues();
            v.put(CalendarContract.Events.CALENDAR_ID, calendar);
            v.put(CalendarContract.Events.TITLE, Json.str(args, "title"));
            v.put(CalendarContract.Events.DTSTART, from);
            v.put(CalendarContract.Events.DTEND, to);
            v.put(CalendarContract.Events.EVENT_TIMEZONE, java.util.TimeZone.getDefault().getID());
            v.put(CalendarContract.Events.EVENT_LOCATION, Json.str(args, "place"));
            v.put(CalendarContract.Events.DESCRIPTION, Json.str(args, "notes"));
            Uri made = app.getContentResolver().insert(CalendarContract.Events.CONTENT_URI, v);
            return made == null ? Result.fail("The calendar did not take the event.") : Result.ok("Added to the calendar " + name + ".").decided(d.tag());
        }
    };

    private final Tool clipboard = new Tool("copy_text", Tool.Scope.ACT, false, "Put text on the clipboard, ready to paste.", Tool.object(Tool.need("text"), "text", Tool.text("The text"))) {
        @Override public Result run(Map<String, Object> args, Tool.Context c) throws StoppedException {
            SafetyGate.Decision d = c.gate.check(step(SafetyGate.Kind.NONE, "", "Copy text"), c);
            if (d.answer != SafetyGate.Answer.ALLOW) return refused(d);
            app.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("OpenAir", Json.str(args, "text")));
            return Result.ok("Copied.").decided(d.tag());
        }
    };

    // ---- looking into an installed app, from REA's Android side ----

    private final Tool inspectApp = new Tool("inspect_app", Tool.Scope.SCREEN, true,
            "Look into an installed app: its version, permissions, screens that other apps can open, background parts and native libraries.",
            Tool.object(Tool.need("app"), "app", Tool.text("The app's name"))) {
        @Override public Result run(Map<String, Object> args, Tool.Context c) throws Exception {
            Found f = findApp(Json.str(args, "app"));
            if (f == null) return Result.fail("There is no app by that name.");
            PackageManager pm = app.getPackageManager();
            PackageInfo p = pm.getPackageInfo(f.pkg, PackageManager.GET_ACTIVITIES | PackageManager.GET_SERVICES | PackageManager.GET_RECEIVERS | PackageManager.GET_PROVIDERS
                    | PackageManager.GET_PERMISSIONS | PackageManager.GET_SIGNING_CERTIFICATES);
            StringBuilder sb = new StringBuilder(f.name).append(" (").append(f.pkg).append("), version ").append(p.versionName).append(" (").append(p.getLongVersionCode()).append(")\n");
            sb.append("Made for Android API ").append(p.applicationInfo.targetSdkVersion).append(", needs at least ").append(p.applicationInfo.minSdkVersion).append(". Installed ")
                    .append(new Date(p.firstInstallTime)).append(", updated ").append(new Date(p.lastUpdateTime)).append(".\n");
            if (p.signingInfo != null && p.signingInfo.getApkContentsSigners() != null && p.signingInfo.getApkContentsSigners().length > 0) {
                sb.append("Signing certificate SHA-256: ").append(Text.hex(Text.sha256(p.signingInfo.getApkContentsSigners()[0].toByteArray()))).append('\n');
            }
            sb.append("Permissions granted: ");
            StringBuilder not = new StringBuilder();
            if (p.requestedPermissions != null) for (int i = 0; i < p.requestedPermissions.length; i++) {
                String n = p.requestedPermissions[i].replace("android.permission.", "");
                ((p.requestedPermissionsFlags[i] & PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0 ? sb : not).append(n).append(", ");
            }
            sb.append("\nPermissions asked for but not granted: ").append(not).append('\n').append("Screens other apps can open: ");
            if (p.activities != null) for (ActivityInfo a : p.activities) if (a.exported) sb.append(a.name.replace(f.pkg, "")).append(", ");
            sb.append("\nServices: ").append(p.services == null ? 0 : p.services.length).append(", receivers: ").append(p.receivers == null ? 0 : p.receivers.length)
                    .append(", providers: ").append(p.providers == null ? 0 : p.providers.length).append('\n');
            java.util.TreeSet<String> libs = new java.util.TreeSet<>();
            try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(p.applicationInfo.sourceDir)) {
                int dex = 0, entries = 0;
                String kind = "";
                for (java.util.Enumeration<? extends java.util.zip.ZipEntry> e = z.entries(); e.hasMoreElements() && entries < 200000; entries++) {
                    String n = e.nextElement().getName();
                    if (n.matches("classes\\d*\\.dex")) dex++;
                    if (n.startsWith("lib/") && n.endsWith(".so")) libs.add(n.substring(n.lastIndexOf('/') + 1));
                    if (n.equals("assets/index.android.bundle")) kind = "React Native";
                    if (n.startsWith("assets/flutter_assets/")) kind = "Flutter";
                    if (n.startsWith("assets/bin/Data/")) kind = "Unity";
                    if (n.startsWith("assets/www/") && kind.isEmpty()) kind = "a web app in a shell (Cordova or Capacitor)";
                }
                if (libs.contains("libflutter.so")) kind = "Flutter";
                sb.append("Package: ").append(dex).append(" dex files, ").append(entries).append(" files").append(kind.isEmpty() ? "" : ", built with " + kind).append(".\n");
            } catch (java.io.IOException e) {
                sb.append("Its package file could not be opened.\n");
            }
            if (!libs.isEmpty()) sb.append("Native libraries: ").append(libs);
            return Result.ok(Text.clip(sb.toString(), 12000));
        }
    };
}
