package com.timidlly.openair.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * What a paired agent may do. One connection can be the person's main agent: it then does the thinking for
 * OpenAir with no API key, under the same questions the person set for themselves. Every other agent is
 * always asked about.
 */
public final class AgentAccess implements McpServer.Phone {
    /** Tells the app what an agent is doing, for the floating status and the Stop button. */
    public interface Watcher { void agentStep(String agent, String step, boolean working); }

    /** Starts a task with OpenAir's own model. Returns the task number, or throws with the reason. */
    public interface Runner { long start(String text, String caller) throws Exception; }

    private final Store store;
    private final ToolBox box;
    private final SafetyGate gate;
    private final Requests requests;
    private final Runner runner;
    private final Watcher watcher;
    private final Store.Clock clock;
    private final String version;
    /** One pair of hands. The person's own tasks take this lock too. */
    public final ReentrantLock hands = new ReentrantLock(true);
    private volatile Tool.Cancel cancel = new Tool.Cancel();
    private volatile long stoppedAt;
    private final List<Tool> own;

    private static final class Session { long task, last; boolean fromPhone; }
    private final Map<Long, Session> sessions = new HashMap<Long, Session>();
    private static final long IDLE = 180000;

    public AgentAccess(Store store, ToolBox box, SafetyGate gate, Requests requests, Runner runner, Watcher watcher, Store.Clock clock, String version) {
        this.store = store;
        this.box = box;
        this.gate = gate;
        this.requests = requests;
        this.runner = runner;
        this.watcher = watcher;
        this.clock = clock;
        this.version = version;
        own = Arrays.asList(waitForRequest, finishRequest, runTask, taskStatus);
    }

    @Override public String version() { return version; }
    @Override public Map<String, Object> connection(String key) { return store.connectionFor(key); }

    @Override public List<Tool> tools(Tool.Scope scope) {
        List<Tool> out = new ArrayList<Tool>();
        for (Tool t : own) if (t.scope.compareTo(scope) <= 0) out.add(t);
        out.addAll(box.upTo(scope));
        return out;
    }

    /** The person takes the phone, or hands it back. */
    public void hold(boolean yes) { if (yes) cancel.hold(); else cancel.go(); }

    /** The person pressed Stop: everything agents are doing ends, and queued requests are dropped. */
    public void stop() {
        cancel.now();
        stoppedAt = clock.now();
        for (long task : requests.stop()) store.endTask(task, "stopped", "Stopped.");
        synchronized (sessions) {
            for (Session s : sessions.values()) if (!s.fromPhone) store.endTask(s.task, "stopped", "Stopped.");
            sessions.clear();
        }
        watcher.agentStep("", "", false);
    }

    @Override public Tool.Result call(Map<String, Object> connection, String name, Map<String, Object> args) throws Tool.StoppedException {
        tidy();
        long id = Json.num(connection, "id", 0);
        String agent = Json.str(connection, "name");
        boolean main = Json.bool(connection, "main", false);
        Tool.Scope scope = Tool.Scope.valueOf(Json.str(connection, "scope"));
        for (Tool t : own) {
            if (!t.name.equals(name)) continue;
            String wrong = Tool.invalid(t.schema, args);
            if (wrong != null) return Tool.Result.fail("The call was not run: " + wrong + ".");
            try {
                return t.run(args, new Tool.Context(agent, !main, gate, new Tool.Cancel(), "", id));
            } catch (Tool.StoppedException e) {
                throw e;
            } catch (Exception e) {
                return Tool.Result.fail("That did not work: " + Text.redact(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            }
        }
        Tool tool = box.get(name);
        if (tool == null || tool.scope.compareTo(scope) > 0) return Tool.Result.fail("This connection may not use " + name + ".");

        // After Stop, an agent that keeps calling is told so for a while, not obeyed.
        if (cancel.on()) {
            if (clock.now() - stoppedAt < 30000) throw new Tool.StoppedException();
            cancel = new Tool.Cancel();
        }
        // An agent far away would time out, so it is told to try again and does not wait for long.
        for (int i = 0; i < 100 && cancel.held() && tool.scope != Tool.Scope.MEMORY; i++) {
            try { Thread.sleep(200); } catch (InterruptedException e) { throw new Tool.StoppedException(); }
        }
        if (cancel.held() && tool.scope != Tool.Scope.MEMORY) return Tool.Result.fail("The person is using the phone themselves right now. Wait a little, then call look again.");
        Requests.Item item = requests.current();
        boolean mine = item != null && item.takenBy.equals(String.valueOf(id));
        boolean usesPhone = tool.scope != Tool.Scope.MEMORY;
        Session session = usesPhone ? session(id, agent, mine ? item : null) : null;
        boolean locked = false;
        try {
            if (usesPhone) {
                locked = hands.tryLock(5, TimeUnit.SECONDS);
                if (!locked) return Tool.Result.fail("The phone is busy with another task. Try again in a little while.");
                watcher.agentStep(agent, AgentLoop.describe(name, args), true);
            }
            Tool.Result r = box.call(name, args, new Tool.Context(agent, !main, gate, cancel, mine ? item.text : "", id));
            if (session != null) store.addStep(session.task, name, args, r);
            return r;
        } catch (InterruptedException e) {
            throw new Tool.StoppedException();
        } finally {
            if (locked) hands.unlock();
        }
    }

    private Session session(long id, String agent, Requests.Item item) {
        synchronized (sessions) {
            Session s = sessions.get(id);
            if (s == null || item != null && s.task != item.task) {
                s = new Session();
                s.fromPhone = item != null;
                s.task = item != null ? item.task : store.startTask(agent + " used the phone", agent, "running");
                sessions.put(id, s);
            }
            s.last = clock.now();
            return s;
        }
    }

    /** Closes the entry of an agent that went quiet, so the status does not say "working" for ever. */
    public void tidy() {
        boolean closed = false;
        synchronized (sessions) {
            for (java.util.Iterator<Session> i = sessions.values().iterator(); i.hasNext(); ) {
                Session s = i.next();
                if (s.fromPhone || clock.now() - s.last < IDLE) continue;
                store.endTask(s.task, "done", "");
                i.remove();
                closed = true;
            }
        }
        if (closed) watcher.agentStep("", "", false);
    }

    @Override public List<Map<String, Object>> resources() {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        out.add(Json.obj("uri", "openair://notes", "name", "Notes", "description", "Everything OpenAir remembers", "mimeType", "application/json"));
        out.add(Json.obj("uri", "openair://tasks", "name", "Recent tasks", "description", "The last 50 tasks", "mimeType", "application/json"));
        for (Map<String, Object> s : store.sites()) {
            String host = Json.str(s, "host");
            out.add(Json.obj("uri", "openair://sites/" + host, "name", host + " API", "description", "OpenAPI 3.1, put together by OpenAir", "mimeType", "application/json"));
        }
        return out;
    }

    @Override public String resource(String uri) {
        if (uri.equals("openair://notes")) return Json.write(store.notes(500));
        if (uri.equals("openair://tasks")) return Json.write(store.tasks(50, ""));
        if (uri.startsWith("openair://sites/")) {
            Map<String, Object> s = store.site(uri.substring("openair://sites/".length()));
            return s == null ? null : Json.str(s, "spec");
        }
        return null;
    }

    // ---- tools only paired agents have ----

    private final Tool waitForRequest = new Tool("wait_for_request", Tool.Scope.ACT, true,
            "Wait up to 45 seconds for something the person asks in the OpenAir app on their phone, by voice or typing. "
                    + "Do what it returns, then call finish_request. If it returns none, call it again.",
            Tool.object(Tool.need())) {
        @Override public Result run(Map<String, Object> args, Context c) throws Exception {
            Requests.Item i = requests.take(String.valueOf(c.connection), 45000);
            if (i == null) return Result.ok("No request yet. Call wait_for_request again to keep waiting.");
            cancel = new Cancel();
            store.taskState(i.task, "running");
            watcher.agentStep(c.caller, "Thinking", true);
            return Result.ok("The person asks: " + i.text + (Text.blank(i.background) ? "" : "\n\nBackground from their notes:\n" + i.background)
                    + "\n\nWhen it is done, call finish_request.");
        }
    };

    private final Tool finishRequest = new Tool("finish_request", Tool.Scope.ACT, true,
            "Give the person your answer to the request from wait_for_request. It is shown on the phone, and read aloud if they asked aloud.",
            Tool.object(Tool.need("answer", "worked"),
                    "answer", Tool.text("One or two plain sentences, in the person's language: what is done, and what is left for them"),
                    "worked", Tool.flag("Whether the task succeeded"))) {
        @Override public Result run(Map<String, Object> args, Context c) {
            boolean worked = Json.bool(args, "worked", true);
            Requests.Item i = requests.finish(String.valueOf(c.connection), Json.str(args, "answer"), worked);
            if (i == null) return Result.fail("There is no request in hand. The person may have stopped it.");
            store.endTask(i.task, worked ? "done" : "failed", Json.str(args, "answer"));
            synchronized (sessions) { sessions.remove(c.connection); }
            watcher.agentStep("", "", false);
            return Result.ok("Shown to the person. Call wait_for_request for the next one.");
        }
    };

    private final Tool runTask = new Tool("run_task", Tool.Scope.ACT, false,
            "Hand a whole task to OpenAir's own AI model, in plain words, and get a task number back. Only works when the person has set up a model with a key.",
            Tool.object(Tool.need("task"), "task", Tool.text("What to do, with every detail it needs"))) {
        @Override public Result run(Map<String, Object> args, Context c) throws Exception {
            long id = runner.start(Json.str(args, "task"), c.external ? c.caller : "you");
            return Result.ok("Started as task #" + id + ". Use task_status to follow it.");
        }
    };

    private final Tool taskStatus = new Tool("task_status", Tool.Scope.MEMORY, true, "See how a task is going, with its steps.",
            Tool.object(Tool.need("id"), "id", Tool.integer("The task number"))) {
        @Override public Result run(Map<String, Object> args, Context c) {
            Map<String, Object> t = store.task(Json.num(args, "id", 0));
            if (t == null) return Result.fail("There is no task with that number.");
            StringBuilder sb = new StringBuilder("Task #").append(Json.num(t, "id", 0)).append(" is ").append(Json.str(t, "state")).append(". ").append(Json.str(t, "result"));
            for (Object o : Json.list(t.get("steps"))) {
                Map<String, Object> s = Json.map(o);
                sb.append("\n- ").append(Json.str(s, "tool")).append(": ").append(Json.str(s, "result"));
            }
            return Result.ok(sb.toString());
        }
    };
}
