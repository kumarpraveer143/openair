package com.timidlly.openair;

import com.timidlly.openair.core.AskTool;
import com.timidlly.openair.core.SafetyGate;
import com.timidlly.openair.core.Tool;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Asks on a card over whatever is on screen. The answer can be touched, spoken or typed. No answer in time is a no. */
final class Confirm implements SafetyGate.Person, AskTool.Person {
    private volatile String instead = "";

    @Override public String instead() { return instead; }

    /** Paying, and what another agent wants to do, take a touch. A word that was heard wrong must not spend money. */
    @Override public synchronized boolean confirm(SafetyGate.Ask ask, Tool.Cancel cancel) throws Tool.StoppedException {
        instead = "";
        if (Hands.on == null) return false;
        CountDownLatch answered = new CountDownLatch(1);
        boolean[] yes = {false};
        App.the.voice.quiet();
        Leaf.question(ask, (a, always, words) -> {
            yes[0] = a;
            instead = words;
            // Only this kind of step, and only because the person touched Always. Settings switches it back on.
            if (a && always && !ask.setting.isEmpty()) App.WORK.execute(() -> { App.the.store.set(ask.setting, "0"); App.the.loadRules(); });
            answered.countDown();
        });
        return waitFor(answered, 120, cancel) && yes[0];
    }

    @Override public synchronized String choose(String question, List<String> choices, Tool.Cancel cancel) throws Tool.StoppedException {
        if (Hands.on == null) return null;
        CountDownLatch answered = new CountDownLatch(1);
        String[] said = {null};
        App.the.voice.quiet();
        Leaf.choose(question, choices, a -> { said[0] = a; answered.countDown(); });
        return waitFor(answered, 120, cancel) ? said[0] : null;
    }

    private static boolean waitFor(CountDownLatch answered, int seconds, Tool.Cancel cancel) throws Tool.StoppedException {
        long end = System.currentTimeMillis() + seconds * 1000L;
        try {
            while (System.currentTimeMillis() < end) {
                if (answered.await(120, TimeUnit.MILLISECONDS)) {
                    if (Leaf.typed()) Hands.waitForOwnSheet();
                    return true;
                }
                // Nobody is hurried while they type.
                if (Leaf.typing()) end = Math.max(end, System.currentTimeMillis() + 20000);
                if (cancel.on()) throw new Tool.StoppedException();
            }
            return false;
        } catch (InterruptedException e) {
            throw new Tool.StoppedException();
        } finally {
            Leaf.closeQuestion();
        }
    }
}
