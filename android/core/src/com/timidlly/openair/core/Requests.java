package com.timidlly.openair.core;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * How a request made in OpenAir reaches an agent that is connected over MCP, so OpenAir works with no API key.
 * MCP has no way to wake a client, so the agent waits here: it calls wait_for_request, does the work with
 * the phone tools, and calls finish_request.
 */
public final class Requests {
    public interface Listener { void changed(); }

    public static final class Item {
        public final long task;
        public final String text;
        public final String background;
        /** queued, taken, done, failed, stopped */
        String state = "queued";
        String result = "";
        String takenBy = "";

        Item(long task, String text, String background) {
            this.task = task;
            this.text = text;
            this.background = background;
        }

        public String state() { return state; }
        public String result() { return result; }
    }

    private final Deque<Item> waiting = new ArrayDeque<Item>();
    private Item current;
    private long lastSeen;
    private int listening;
    private final Store.Clock clock;
    private volatile Listener listener;

    public Requests(Store.Clock clock) { this.clock = clock; }
    public void listen(Listener l) { listener = l; }

    private void changed() {
        Listener l = listener;
        if (l != null) l.changed();
    }

    /** True while an agent is waiting here now, or was within the last 90 seconds. */
    public synchronized boolean agentHere() { return listening > 0 || current != null || lastSeen > 0 && clock.now() - lastSeen < 90000; }

    public Item add(long task, String text, String background) {
        Item item = new Item(task, text, background);
        synchronized (this) {
            waiting.add(item);
            notifyAll();
        }
        changed();
        return item;
    }

    /** Waits for the next request. Null when none came in time. */
    public Item take(String agent, long ms) throws InterruptedException {
        long end = clock.now() + ms;
        Item got;
        synchronized (this) {
            listening++;
            lastSeen = clock.now();
            try {
                if (current != null) return current.takenBy.equals(agent) ? current : null;
                while (waiting.isEmpty()) {
                    long left = end - clock.now();
                    if (left <= 0) return null;
                    wait(left);
                }
                got = current = waiting.poll();
                got.state = "taken";
                got.takenBy = agent;
            } finally {
                listening--;
                lastSeen = clock.now();
            }
        }
        changed();
        return got;
    }

    public synchronized Item current() { return current; }

    /** Ends the request in hand. Returns it, or null when there is none for this agent. */
    public Item finish(String agent, String result, boolean worked) {
        Item done;
        synchronized (this) {
            if (current == null || !current.takenBy.equals(agent)) return null;
            done = current;
            done.state = worked ? "done" : "failed";
            done.result = result;
            current = null;
            lastSeen = clock.now();
            notifyAll();
        }
        changed();
        return done;
    }

    /** Stop: drops what is in hand and what waits. Returns the task numbers that were dropped. */
    public java.util.List<Long> stop() {
        java.util.List<Long> dropped = new java.util.ArrayList<Long>();
        synchronized (this) {
            if (current != null) { current.state = "stopped"; dropped.add(current.task); current = null; }
            for (Item i : waiting) { i.state = "stopped"; dropped.add(i.task); }
            waiting.clear();
            notifyAll();
        }
        changed();
        return dropped;
    }
}
