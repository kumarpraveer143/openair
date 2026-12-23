package com.timidlly.openair;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Intent;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import com.timidlly.openair.core.*;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Reads notifications, once the person has switched it on: when a task asks for them, and to see calls and chats that
 * OpenAir may answer. For those it first looks who it is from, and leaves everybody else's alone.
 */
public final class Notices extends NotificationListenerService {
    static volatile Notices on;

    @Override public void onListenerConnected() { on = this; }
    @Override public void onListenerDisconnected() { on = null; }

    @Override public void onNotificationPosted(StatusBarNotification s) {
        if (s.getPackageName().equals(getPackageName())) return;
        Calls.posted(this, s);
        try { Chats.posted(this, s); } catch (RuntimeException e) { /* another app's notification can hold anything */ }
    }

    @Override public void onNotificationRemoved(StatusBarNotification s) { Calls.gone(s); }

    /** The app that has a call going on, or null. */
    static StatusBarNotification call() {
        Notices n = on;
        if (n == null) return null;
        try {
            for (StatusBarNotification s : n.getActiveNotifications()) {
                Notification x = s.getNotification();
                if (!s.getPackageName().equals(n.getPackageName()) && (x.extras.getInt("android.callType", 0) == 2 || Notification.CATEGORY_CALL.equals(x.category))) return s;
            }
        } catch (RuntimeException e) { /* another app's notification can hold anything */ }
        return null;
    }

    /** A button of the call that is going on, from its notification. */
    @SuppressWarnings("deprecation") // The typed one is only there from Android 13 on.
    static PendingIntent callButton(String pkg, String extra, java.util.regex.Pattern name) {
        Notices n = on;
        if (n == null) return null;
        try {
            for (StatusBarNotification s : n.getActiveNotifications()) {
                Notification x = s.getNotification();
                if (!s.getPackageName().equals(pkg)) continue;
                Object o = x.extras.getParcelable(extra);
                if (o instanceof PendingIntent) return (PendingIntent) o;
                if (x.actions != null) for (Notification.Action a : x.actions) if (a.title != null && name.matcher(a.title.toString().trim()).matches()) return a.actionIntent;
            }
        } catch (RuntimeException e) { /* another app's notification can hold anything */ }
        return null;
    }

    /** Hands a reply to the app through its notification. */
    static boolean send(Notices n, Notification.Action a, String text) {
        Intent fill = new Intent();
        Bundle values = new Bundle();
        for (RemoteInput r : a.getRemoteInputs()) values.putCharSequence(r.getResultKey(), text);
        RemoteInput.addResultsToIntent(a.getRemoteInputs(), fill, values);
        try {
            a.actionIntent.send(n, 0, fill);
            return true;
        } catch (PendingIntent.CanceledException e) {
            return false;
        }
    }

    private static StatusBarNotification find(int number) {
        Notices n = on;
        if (n == null) return null;
        for (StatusBarNotification s : n.getActiveNotifications()) if (number(s) == number) return s;
        return null;
    }

    /** A short number that stays the same for a notification, so an answer cannot go to the wrong one. */
    private static int number(StatusBarNotification s) { return (s.getKey().hashCode() & 0x7fffffff) % 1000000; }

    static String extra(Notification n, String key) {
        CharSequence c = n.extras.getCharSequence(key);
        return c == null ? "" : Text.oneLine(c.toString());
    }

    static Notification.Action reply(Notification n) {
        if (n.actions == null) return null;
        for (Notification.Action a : n.actions) {
            if (a.getRemoteInputs() == null) continue;
            for (RemoteInput r : a.getRemoteInputs()) if (r.getAllowFreeFormInput()) return a;
        }
        return null;
    }

    static final class Tools {
        private static final String OFF = "OpenAir may not read notifications yet. Ask the person to switch it on: open_settings with notification_access opens the page.";

        List<Tool> list() { return Arrays.asList(read, answer, dismiss); }

        private final Tool read = new Tool("read_notifications", Tool.Scope.SCREEN, true, "List the notifications on the phone, newest first.", Tool.object(Tool.need())) {
            @Override public Result run(Map<String, Object> args, Context c) {
                Notices n = on;
                if (n == null) return Result.fail(OFF);
                StringBuilder sb = new StringBuilder("<notifications>\n");
                StatusBarNotification[] all = n.getActiveNotifications();
                Arrays.sort(all, (a, b) -> Long.compare(b.getPostTime(), a.getPostTime()));
                int shown = 0;
                for (StatusBarNotification s : all) {
                    Notification x = s.getNotification();
                    if (s.isOngoing() || (x.flags & Notification.FLAG_GROUP_SUMMARY) != 0) continue;
                    if (!App.the.rules.onlyApp.isEmpty() && !App.the.rules.onlyApp.equals(s.getPackageName())) continue;
                    String body = extra(x, Notification.EXTRA_BIG_TEXT);
                    if (body.isEmpty()) body = extra(x, Notification.EXTRA_TEXT);
                    sb.append('#').append(number(s)).append(' ').append(App.appName(n, s.getPackageName())).append(": ")
                            .append(Text.redact(Text.clip(extra(x, Notification.EXTRA_TITLE) + " - " + body, 500)).replace('<', '\u2039'))
                            .append(reply(x) != null ? " [can reply]" : "").append('\n');
                    if (++shown >= 40) break;
                }
                return Result.ok(shown == 0 ? "There are no notifications." : sb.append("</notifications>").toString());
            }
        };

        private final Tool answer = new Tool("reply_notification", Tool.Scope.ACT, false, "Reply to a message from its notification, where the app allows it.",
                Tool.object(Tool.need("number", "text"), "number", Tool.integer("The number after #"), "text", Tool.text("The exact reply"))) {
            @Override public Result run(Map<String, Object> args, Context c) throws StoppedException {
                Notices n = on;
                if (n == null) return Result.fail(OFF);
                StatusBarNotification s = find((int) Json.num(args, "number", -1));
                Notification.Action a = s == null ? null : reply(s.getNotification());
                if (a == null) return Result.fail("That notification is gone or cannot be answered from here. Open the app instead.");
                SafetyGate.Step step = new SafetyGate.Step();
                step.declared = SafetyGate.Kind.SEND;
                step.app = s.getPackageName();
                step.appName = App.appName(n, s.getPackageName());
                step.action = "Reply to " + Text.clip(extra(s.getNotification(), Notification.EXTRA_TITLE), 60);
                step.detail = Json.str(args, "text");
                SafetyGate.Decision d = c.gate.check(step, c);
                if (d.answer != SafetyGate.Answer.ALLOW) return Result.fail(d.why).decided(d.tag());
                if (!send(n, a, Json.str(args, "text"))) return Result.fail("The app no longer takes a reply there.").decided(d.tag());
                return Result.ok("Reply handed to " + step.appName + ".").decided(d.tag());
            }
        };

        private final Tool dismiss = new Tool("dismiss_notification", Tool.Scope.ACT, false, "Clear one notification.",
                Tool.object(Tool.need("number"), "number", Tool.integer("The number after #"))) {
            @Override public Result run(Map<String, Object> args, Context c) throws StoppedException {
                Notices n = on;
                if (n == null) return Result.fail(OFF);
                StatusBarNotification s = find((int) Json.num(args, "number", -1));
                if (s == null) return Result.fail("That notification is gone.");
                SafetyGate.Step step = new SafetyGate.Step();
                step.declared = SafetyGate.Kind.CHANGE;
                step.app = s.getPackageName();
                step.action = "Clear a notification";
                SafetyGate.Decision d = c.gate.check(step, c);
                if (d.answer != SafetyGate.Answer.ALLOW) return Result.fail(d.why).decided(d.tag());
                n.cancelNotification(s.getKey());
                return Result.ok("Cleared.").decided(d.tag());
            }
        };
    }
}
