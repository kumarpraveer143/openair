package com.timidlly.openair.core;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Lets cloud apps such as claude.ai reach the phone. They need a public https address, which a phone does not
 * have, so the phone calls out to a small relay that the person runs and picks up requests there.
 * Each request still carries the agent's own key, and the phone still checks it.
 */
public final class Relay {
    public interface State { void relay(boolean connected, String problem); }

    private final Http http;
    private final String base;
    private final String phoneKey;
    private final HttpServer.Handler server;
    private final State state;
    private volatile boolean running;
    private Thread thread;

    public Relay(Http http, String base, String phoneKey, HttpServer.Handler server, State state) {
        this.http = http;
        this.base = base.replaceAll("/+$", "");
        this.phoneKey = phoneKey;
        this.server = server;
        this.state = state;
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        thread = new Thread("openair-relay") { @Override public void run() { work(); } };
        thread.setDaemon(true);
        thread.start();
    }

    public synchronized void stop() {
        running = false;
        if (thread != null) thread.interrupt();
        thread = null;
    }

    private void work() {
        long wait = 1000;
        while (running) {
            try {
                final Map<String, Object> job = next();
                state.relay(true, "");
                wait = 1000;
                if (job != null) {
                    // Answered on its own thread, so waiting for a request does not hold up other calls.
                    Thread t = new Thread("openair-relay-call") { @Override public void run() { answer(job); } };
                    t.setDaemon(true);
                    t.start();
                }
            } catch (IOException e) {
                if (!running) return;
                state.relay(false, Text.clip(Text.redact(String.valueOf(e.getMessage())), 200));
                try { Thread.sleep(wait); } catch (InterruptedException x) { return; }
                wait = Math.min(60000, wait * 2);
            }
        }
    }

    private Http.Request post(String path) {
        Http.Request q = new Http.Request("POST", base + path).header("Authorization", "Bearer " + phoneKey);
        q.timeoutMs = 40000;
        q.maxBytes = 2 * 1024 * 1024;
        return q;
    }

    Map<String, Object> next() throws IOException {
        Http.Response r = http.send(post("/phone/next").json(Json.obj()));
        if (r.status == 204) return null;
        if (r.status == 401) throw new IOException("The relay did not accept this phone's key.");
        if (!r.ok()) throw new IOException("The relay answered with status " + r.status + ".");
        try {
            return Json.parseObject(r.text());
        } catch (Json.ParseException e) {
            throw new IOException("The relay sent something OpenAir could not read.");
        }
    }

    void answer(Map<String, Object> job) {
        Map<String, String> headers = new LinkedHashMap<String, String>();
        for (Map.Entry<String, Object> h : Json.map(job.get("headers")).entrySet()) headers.put(h.getKey().toLowerCase(java.util.Locale.ROOT), String.valueOf(h.getValue()));
        headers.put("host", "localhost");
        HttpServer.Answer a = server.handle(new HttpServer.Call(Json.str(job, "method", "POST"), McpServer.PATH, headers,
                Json.str(job, "body").getBytes(Text.UTF8), "relay " + Json.str(job, "from")));
        Map<String, Object> back = Json.obj();
        back.putAll(a.headers);
        try {
            http.send(post("/phone/answer").json(Json.obj("id", job.get("id"), "status", a.status, "headers", back, "body", new String(a.body, Text.UTF8))));
        } catch (IOException e) {
            // The agent will see its call time out and ask again.
        }
    }
}
