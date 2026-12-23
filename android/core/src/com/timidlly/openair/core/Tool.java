package com.timidlly.openair.core;

import java.util.List;
import java.util.Map;

/** One thing the agent, or a paired agent over MCP, can do. */
public abstract class Tool {
    /** What a paired agent must be allowed before it can use the tool. Each level includes the ones before it. */
    public enum Scope { MEMORY, SCREEN, ACT }

    public final String name;
    public final String description;
    public final Map<String, Object> schema;
    public final Scope scope;
    public final boolean readOnly;

    protected Tool(String name, Scope scope, boolean readOnly, String description, Map<String, Object> schema) {
        this.name = name;
        this.scope = scope;
        this.readOnly = readOnly;
        this.description = description;
        this.schema = schema;
    }

    public abstract Result run(Map<String, Object> args, Context context) throws Exception;

    /** Where a call came from and how it may ask the person. */
    public static final class Context {
        /** "you", or the name of the paired agent. */
        public final String caller;
        public final boolean external;
        public final SafetyGate gate;
        public final Cancel cancel;
        /** What the person asked for in this task, for checks that compare a step with the request. */
        public final String request;
        /** The paired agent's number, or 0 for the person's own tasks. */
        public final long connection;
        /** Steps on the screen that already ran in the same turn, so numbers still mean the screen from before them. */
        public volatile int before;
        /** More steps follow in the same turn, so the whole new screen is not needed yet. */
        public volatile boolean more;

        public Context(String caller, boolean external, SafetyGate gate, Cancel cancel, String request) {
            this(caller, external, gate, cancel, request, 0);
        }

        public Context(String caller, boolean external, SafetyGate gate, Cancel cancel, String request, long connection) {
            this.connection = connection;
            this.caller = caller;
            this.external = external;
            this.gate = gate;
            this.cancel = cancel;
            this.request = request == null ? "" : request;
        }
    }

    /** Stop, set once, and the pause while the person has the phone. Every wait and every step looks at it. */
    public static final class Cancel {
        private boolean on, held;
        private int breaks;

        public synchronized void now() { on = true; notifyAll(); }
        public synchronized boolean on() { return on; }

        /** The person takes the phone. Everything waits at its next check until go(). */
        public synchronized void hold() { held = true; }
        public synchronized void go() { if (held) { held = false; breaks++; notifyAll(); } }
        public synchronized boolean held() { return held; }

        /** How often the person had the phone in between. A step planned before that must not run blind. */
        public synchronized int breaks() { return breaks; }

        public synchronized void check() throws StoppedException {
            while (held && !on) {
                try { wait(); } catch (InterruptedException e) { throw new StoppedException(); }
            }
            if (on) throw new StoppedException();
        }
    }

    public static final class StoppedException extends Exception {
        public StoppedException() { super("Stopped"); }
    }

    public static final class Image {
        public final String mime;
        public final byte[] data;
        public Image(String mime, byte[] data) { this.mime = mime; this.data = data; }
        public String base64() { return java.util.Base64.getEncoder().encodeToString(data); }
    }

    public static final class Result {
        public final String text;
        public final boolean error;
        public final Image image;
        /** What the safety gate decided, for the step list: "allowed", "asked", "refused" or "". */
        public String decision = "";

        private Result(String text, boolean error, Image image) {
            this.text = text;
            this.error = error;
            this.image = image;
        }

        public static Result ok(String text) { return new Result(text, false, null); }
        public static Result ok(String text, Image image) { return new Result(text, false, image); }
        public static Result fail(String text) { return new Result(text, true, null); }
        public Result decided(String how) { this.decision = how; return this; }
    }

    // ---- schema helpers ----

    public static Map<String, Object> object(List<String> required, Object... fields) {
        Map<String, Object> props = Json.obj(fields);
        return Json.obj("type", "object", "properties", props, "required",
                new java.util.ArrayList<Object>(required), "additionalProperties", false);
    }

    public static List<String> need(String... names) { return java.util.Arrays.asList(names); }
    public static Map<String, Object> text(String about) { return Json.obj("type", "string", "description", about); }
    public static Map<String, Object> integer(String about) { return Json.obj("type", "integer", "description", about); }
    public static Map<String, Object> flag(String about) { return Json.obj("type", "boolean", "description", about); }

    public static Map<String, Object> choice(String about, String... values) {
        return Json.obj("type", "string", "description", about, "enum", Json.arr((Object[]) values));
    }

    /**
     * Checks arguments against the simple schemas used here and returns what is wrong, or null.
     * Model output is never trusted to have the right shape.
     */
    public static String invalid(Map<String, Object> schema, Map<String, Object> args) {
        Map<String, Object> props = Json.map(schema.get("properties"));
        for (Object r : Json.list(schema.get("required"))) {
            if (args.get(r) == null) return "\"" + r + "\" is missing";
        }
        for (Map.Entry<String, Object> e : args.entrySet()) {
            if (!props.containsKey(e.getKey())) {
                if (Boolean.FALSE.equals(schema.get("additionalProperties"))) return "there is no \"" + e.getKey() + "\"";
                continue;
            }
            if (e.getValue() == null) continue;
            Map<String, Object> p = Json.map(props.get(e.getKey()));
            Object type = p.get("type");
            Object v = e.getValue();
            boolean fits = !(type instanceof String)
                    || type.equals("string") && v instanceof String
                    || type.equals("integer") && v instanceof Number && ((Number) v).doubleValue() == Math.rint(((Number) v).doubleValue())
                    || type.equals("number") && v instanceof Number
                    || type.equals("boolean") && v instanceof Boolean
                    || type.equals("object") && v instanceof Map
                    || type.equals("array") && v instanceof List;
            if (!fits) return "\"" + e.getKey() + "\" should be of type " + type;
            if (p.get("enum") != null && !Json.list(p.get("enum")).contains(v)) {
                return "\"" + e.getKey() + "\" should be one of " + Json.write(p.get("enum"));
            }
        }
        return null;
    }
}
