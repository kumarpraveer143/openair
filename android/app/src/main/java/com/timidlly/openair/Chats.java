package com.timidlly.openair;

import android.app.Notification;
import android.os.Parcelable;
import android.service.notification.StatusBarNotification;

import com.timidlly.openair.core.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Answers chat messages from their notifications, for the people the person chose. Every answer says that it comes
 * from an AI. Only in apps in which people write to people, never in groups, to bots or in a chat the person has open,
 * and at most five times in ten minutes and twelve in an hour to one person.
 */
final class Chats {
    private static final class Talk { OnBehalf with; final java.util.ArrayDeque<Long> times = new java.util.ArrayDeque<>(); long last, answered; String key = ""; }
    private static final Map<String, Talk> TALKS = new HashMap<>();
    private static final long PAUSE = 6 * 3600000L;
    /** People write in several short messages, so it waits for the rest. */
    private static final int WAIT = 7000;

    private Chats() {}

    @SuppressWarnings("deprecation") // The typed one is only there from Android 13 on.
    private static List<Notification.MessagingStyle.Message> messages(Notification n) {
        Parcelable[] p = n.extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        return p == null ? java.util.Collections.emptyList() : Notification.MessagingStyle.Message.getMessagesFromBundleArray(p);
    }

    static void posted(Notices from, StatusBarNotification s) {
        App app = App.the;
        if (!app.flag("chats_on", false)) return;
        if (!OnBehalf.messenger(s.getPackageName(), android.provider.Telephony.Sms.getDefaultSmsPackage(app))) return;
        Notification n = s.getNotification();
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0 || Notices.reply(n) == null || n.extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)) return;
        if (!app.rules.onlyApp.isEmpty() && !app.rules.onlyApp.equals(s.getPackageName())) return;
        String who = Notices.extra(n, Notification.EXTRA_TITLE);
        List<Notification.MessagingStyle.Message> all;
        try { all = messages(n); } catch (RuntimeException e) { return; }
        if (all.isEmpty()) return;
        Notification.MessagingStyle.Message last = all.get(all.size() - 1);
        // Without a sender it is the person's own message, or the answer OpenAir just sent.
        if (last.getSenderPerson() == null || last.getSenderPerson().isBot() || OnBehalf.machine(who) || System.currentTimeMillis() - last.getTimestamp() > 120000) return;
        String id = s.getPackageName() + "|" + who;
        long at = last.getTimestamp();
        Talk t;
        synchronized (TALKS) {
            t = TALKS.computeIfAbsent(id, k -> new Talk());
            if (at <= t.last) return;
            t.last = at;
            t.key = s.getKey();
        }
        App.MAIN.postDelayed(() -> { if (t.last == at) App.WORK.execute(() -> answer(t, who, s.getPackageName())); }, WAIT);
    }

    private static void answer(Talk t, String who, String pkg) {
        App app = App.the;
        synchronized (t) {
            Notices from = Notices.on;
            if (from == null || Calls.busy() || !Calls.allowed(who) || Hands.showing(pkg)) return;
            StatusBarNotification s = null;
            for (StatusBarNotification x : from.getActiveNotifications()) if (x.getKey().equals(t.key)) s = x;
            if (s == null) return; // read or cleared by the person meanwhile
            StringBuilder said = new StringBuilder();
            for (Notification.MessagingStyle.Message m : messages(s.getNotification())) {
                if (m.getSenderPerson() == null || m.getTimestamp() <= t.answered || m.getText() == null) continue;
                String words = m.getText().toString();
                // Another OpenAir on the other side: two of them would never stop.
                if (words.startsWith(OnBehalf.MARK.trim())) return;
                // One-time codes and keys go to nobody, not even to the AI, so such a message is left for the person.
                if (!Text.redact(words).equals(words)) return;
                said.append(said.length() == 0 ? "" : "\n").append(words);
            }
            if (said.length() == 0) return;
            long now = System.currentTimeMillis();
            if (!OnBehalf.room(t.times, now)) return;
            long task = 0;
            try {
                boolean first = t.with == null || now - t.answered > PAUSE;
                String owner = app.store.setting("my_name", "");
                if (first) t.with = new OnBehalf(app.model(), true, owner, who, app.store.setting("about_me", ""), "");
                t.answered = t.last;
                String say = t.with.hear(said.toString(), new Tool.Cancel()).say;
                if (say.isEmpty()) return;
                String hello = first ? "I'm the AI assistant of " + (owner.isEmpty() ? "the person you wrote to" : owner) + ", who is busy right now. " : "";
                Notification.Action a = Notices.reply(s.getNotification());
                if (a == null) return;
                task = app.store.startTask("Chat with " + who + " in " + App.appName(app, pkg), "chat", "running");
                boolean sent = Notices.send(from, a, OnBehalf.MARK + hello + say);
                if (sent) { t.times.addLast(now); while (t.times.size() > 12) t.times.removeFirst(); }
                app.store.endTask(task, sent ? "done" : "failed", sent ? "They wrote: " + Text.clip(Text.oneLine(said.toString()), 500) + "\nOpenAir answered: " + say : "The app no longer took an answer.");
                if (sent) Leaf.note("OpenAir answered " + who);
            } catch (Model.Problem e) {
                app.store.addProblem(e.kind, app.brain() + " " + e.code);
                t.with = null;
            } catch (Tool.StoppedException e) {
                // Nobody stops this one.
            } catch (RuntimeException e) {
                app.store.addProblem("chat", Store.where(e));
                t.with = null;
                if (task != 0) app.store.endTask(task, "failed", "Something went wrong inside OpenAir.");
            }
        }
    }
}
