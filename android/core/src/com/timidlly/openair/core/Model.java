package com.timidlly.openair.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A conversation with one AI model. Each service keeps its own message list in its own format, and only ever
 * adds to it: Claude and Gemini both check that their earlier reasoning comes back unchanged.
 */
public abstract class Model {
    public static final class Call {
        public final String id;
        public final String name;
        public final Map<String, Object> args;
        /** Set when the arguments were not readable. The call is answered with this and not run. */
        public final String broken;

        public Call(String id, String name, Map<String, Object> args, String broken) {
            this.id = id;
            this.name = name;
            this.args = args;
            this.broken = broken;
        }
    }

    public static final class Reply {
        public String text = "";
        public final List<Call> calls = new ArrayList<Call>();
        public long inputTokens, cachedTokens, outputTokens;
    }

    /** Something the person can act on, in plain words. */
    public static final class Problem extends Exception {
        /** The conversation is as it was, so the same thing can be tried again later. */
        public final boolean retry;
        /** For the problem list: shape, network, slow, limit, daily, service, long, refused, key, credit, model, declined. */
        public final String kind;
        /** The service's own status and error word, such as "429 RESOURCE_EXHAUSTED". Never its sentence. */
        public String code = "";

        public Problem(String message, boolean retry) { this(message, retry, retry ? "shape" : "declined"); }
        public Problem(String message, boolean retry, String kind) { super(message); this.retry = retry; this.kind = kind; }

        /** The service did not like this conversation. A new one that starts from a summary may work. */
        public boolean fresh() { return kind.equals("long") || kind.equals("refused"); }
    }

    /** Adds the key or sign-in to a request. The key is read each time and never stored in the model. */
    public interface Auth { void sign(Http.Request request) throws IOException; }

    protected final Http http;
    protected final Auth auth;
    protected final String model;
    protected final String base;
    /** Think less and answer sooner. */
    public boolean quick;
    protected String system = "";
    protected List<Tool> tools = new ArrayList<Tool>();

    protected Model(Http http, Auth auth, String base, String model) {
        this.http = http;
        this.auth = auth;
        this.base = base.replaceAll("/+$", "");
        this.model = model;
    }

    public void begin(String system, List<Tool> tools) {
        this.system = system;
        this.tools = tools;
    }

    /** Told in a few words when it has to wait for the service or the internet. */
    public interface Waiting { void on(String why); }
    public volatile Waiting waiting;

    /** Empties the conversation. What matters from it has to be said again. */
    public abstract void forget();
    public abstract void say(String text);
    public abstract void results(List<Call> calls, List<Tool.Result> results);
    protected abstract Http.Request request();
    protected abstract Reply read(Map<String, Object> body) throws Problem;
    protected abstract String service();

    private static final int TRIES = 6;
    /** How long it may take in all to get one answer, waits included. */
    private static final long PATIENCE = 200000;
    /** Tests make this small. */
    public static int firstWait = 1500;

    private void waits(String why) { Waiting w = waiting; if (w != null) w.on(why); }

    /** Sends the conversation and adds the answer to it. */
    public Reply next(Tool.Cancel cancel) throws Problem, Tool.StoppedException {
        long wait = firstWait, started = System.currentTimeMillis();
        for (int attempt = 1; ; attempt++) {
            boolean last = attempt >= TRIES || System.currentTimeMillis() - started > PATIENCE;
            cancel.check();
            Http.Response r;
            try {
                Http.Request q = request();
                auth.sign(q);
                r = send(q, cancel);
            } catch (IOException e) {
                boolean slow = e instanceof java.net.SocketTimeoutException;
                if (last || slow && attempt >= 3) {
                    throw slow ? new Problem(service() + " took too long to answer. Nothing more was done. Say \"go on\" to try again.", true, "slow")
                            : new Problem("The internet connection dropped, so " + service() + " could not be reached. Say \"go on\" when it is back.", true, "network");
                }
                waits(slow ? service() + " is slow. Trying again" : "No connection. Trying again");
                pause(wait, cancel);
                wait *= 2;
                continue;
            }
            cancel.check();
            if (r.ok()) {
                try {
                    return read(Json.parseObject(r.text()));
                } catch (Json.ParseException e) {
                    throw new Problem(service() + " sent an answer OpenAir could not read.", true);
                }
            }
            boolean busy = r.status == 429 || r.status == 408 || r.status >= 500;
            if (busy && !last && !daily(r)) {
                long after = after(r);
                if (after <= 70000) {
                    long ms = Math.max(after, wait);
                    waits(r.status == 429 ? service() + "'s limit. Going on in " + Math.max(1, ms / 1000) + " s" : service() + " is busy. Trying again");
                    pause(ms, cancel);
                    wait *= 2;
                    continue;
                }
            }
            throw problem(r);
        }
    }

    private static Map<String, Object> error(Http.Response r) {
        try { return Json.map(Json.parseObject(r.text()).get("error")); } catch (RuntimeException e) { return Json.obj(); }
    }

    /** How long the service asks to wait. Claude says it in a header, Gemini inside the answer: "retryDelay": "35s". */
    static long after(Http.Response r) {
        String h = r.header("retry-after");
        for (Object o : Json.list(error(r).get("details"))) {
            String d = Json.str(Json.map(o), "retryDelay");
            if (Text.blank(h) && d.endsWith("s")) h = d.substring(0, d.length() - 1);
        }
        try { return h == null ? 0 : (long) (Double.parseDouble(h.trim()) * 1000) + 250; } catch (NumberFormatException e) { return 0; }
    }

    /** Gemini's limit for a whole day. Waiting a minute does not help with that one. */
    static boolean daily(Http.Response r) {
        for (Object o : Json.list(error(r).get("details"))) {
            for (Object v : Json.list(Json.map(o).get("violations"))) if (Json.str(Json.map(v), "quotaId").contains("PerDay")) return true;
        }
        return false;
    }

    /** Waits on another thread, so that Stop works at once and not only when the service has answered. */
    private Http.Response send(final Http.Request q, Tool.Cancel cancel) throws IOException, Tool.StoppedException {
        final Object[] got = new Object[1];
        final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        Thread t = new Thread("openair-model") {
            @Override public void run() {
                try {
                    got[0] = http.send(q);
                } catch (IOException e) {
                    got[0] = e;
                } catch (RuntimeException e) {
                    got[0] = new IOException(e);
                } finally {
                    done.countDown();
                }
            }
        };
        t.setDaemon(true);
        t.start();
        try {
            while (!done.await(100, java.util.concurrent.TimeUnit.MILLISECONDS)) cancel.check();
        } catch (InterruptedException e) {
            throw new Tool.StoppedException();
        }
        if (got[0] instanceof Http.Response) return (Http.Response) got[0];
        throw got[0] instanceof IOException ? (IOException) got[0] : new IOException("no answer");
    }

    private static void pause(long ms, Tool.Cancel cancel) throws Tool.StoppedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            cancel.check();
            try { Thread.sleep(100); } catch (InterruptedException e) { throw new Tool.StoppedException(); }
        }
    }

    private Problem problem(Http.Response r) {
        Problem p = plain(r);
        Map<String, Object> e = error(r);
        String word = Json.str(e, "status").isEmpty() ? Json.str(e, "type") : Json.str(e, "status");
        p.code = r.status + (word.matches("[A-Za-z_]{3,40}") ? " " + word : "");
        return p;
    }

    private Problem plain(Http.Response r) {
        String said = "";
        try {
            Object err = Json.parseObject(r.text()).get("error");
            said = err instanceof Map ? Json.str(Json.map(err), "message") : err == null ? "" : String.valueOf(err);
        } catch (RuntimeException e) { /* not JSON */ }
        said = Text.clip(Text.oneLine(Text.redact(said)), 200);
        String tail = said.isEmpty() ? "" : " It said: " + said;
        switch (r.status) {
            case 401: return new Problem(service() + " did not accept the key. Check it in Settings." + tail, false, "key");
            case 403: return new Problem(service() + " does not allow this key to do that." + tail, false, "key");
            case 402: return new Problem(service() + " says the account has no credit left." + tail, false, "credit");
            case 404: return new Problem(service() + " has no model called " + model + "." + tail, false, "model");
            case 413: return new Problem("This task has become too long for " + service() + ".", false, "long");
            case 429: return daily(r) ? new Problem(service() + "'s limit for today is used up. It works again tomorrow, or choose another model in Settings.", true, "daily")
                    : new Problem(service() + " is limiting how much you can use right now. Wait a minute, then say \"go on\"." + tail, true, "limit");
            default:
                return r.status >= 500 ? new Problem(service() + " has a problem on its side. Say \"go on\" in a minute.", true, "service")
                        : new Problem(service() + " refused the request (" + r.status + ")." + tail, false, "refused");
        }
    }

    // ---- Claude ----

    public static final class Claude extends Model {
        public static final String DEFAULT = "claude-opus-5-6";
        private final List<Object> messages = new ArrayList<Object>();
        private final boolean fallbacks;

        public Claude(Http http, Auth auth, String base, String model) {
            super(http, auth, base, model);
            // These models can decline a request; the service then answers with a fallback model in the same call.
            fallbacks = model.matches("claude-(opus-5(-5|-6)?|sonnet-5-[56]|fable-5-[12])");
        }

        /** The user's own key, as a header. */
        public static Auth key(final String key) {
            return new Auth() {
                @Override public void sign(Http.Request r) { r.header("x-api-key", key); }
            };
        }

        @Override protected String service() { return "Claude"; }
        @Override public void forget() { messages.clear(); }

        @Override public void say(String text) {
            messages.add(Json.obj("role", "user", "content", Json.arr(Json.obj("type", "text", "text", text))));
        }

        @Override public void results(List<Call> calls, List<Tool.Result> results) {
            List<Object> blocks = new ArrayList<Object>();
            for (int i = 0; i < calls.size(); i++) {
                Tool.Result r = results.get(i);
                List<Object> content = new ArrayList<Object>();
                if (r.image != null) {
                    content.add(Json.obj("type", "image", "source", Json.obj("type", "base64", "media_type", r.image.mime, "data", r.image.base64())));
                }
                content.add(Json.obj("type", "text", "text", r.text.isEmpty() ? "(nothing)" : r.text));
                Map<String, Object> b = Json.obj("type", "tool_result", "tool_use_id", calls.get(i).id, "content", content);
                if (r.error) b.put("is_error", true);
                blocks.add(b);
            }
            messages.add(Json.obj("role", "user", "content", blocks));
        }

        @Override protected Http.Request request() {
            List<Object> specs = new ArrayList<Object>();
            for (Tool t : tools) specs.add(Json.obj("name", t.name, "description", t.description, "input_schema", t.schema));
            Map<String, Object> body = Json.obj("model", model, "max_tokens", 16000,
                    "system", Json.arr(Json.obj("type", "text", "text", system, "cache_control", Json.obj("type", "ephemeral"))),
                    "tools", specs, "messages", messages,
                    // Also caches the growing conversation, so each step pays only for what is new.
                    "cache_control", Json.obj("type", "ephemeral"),
                    "output_config", Json.obj("effort", quick ? "low" : "medium"));
            if (fallbacks) body.put("fallbacks", "default");
            Http.Request r = new Http.Request("POST", base + "/v1/messages").header("anthropic-version", "2026-10-21").json(body);
            if (fallbacks) r.header("anthropic-beta", "server-side-fallback-2026-07-01");
            return r;
        }

        @Override protected Reply read(Map<String, Object> body) throws Problem {
            String stop = Json.str(body, "stop_reason");
            if (stop.equals("refusal")) throw new Problem("Claude declined to do this.", false);
            if (stop.equals("max_tokens")) throw new Problem("Claude's answer was cut off because it got too long.", true);
            if (stop.equals("schema_enforcement_failed")) throw new Problem("Claude's answer had the wrong shape.", true);
            if (stop.equals("model_context_window_exceeded")) throw new Problem("This task has become too long for Claude.", false, "long");
            Reply out = new Reply();
            List<Object> content = Json.list(body.get("content"));
            StringBuilder text = new StringBuilder();
            for (Object o : content) {
                Map<String, Object> b = Json.map(o);
                String type = Json.str(b, "type");
                if (type.equals("text")) text.append(Json.str(b, "text"));
                else if (type.equals("tool_use") && stop.equals("tool_use")) {
                    boolean good = b.get("input") instanceof Map;
                    out.calls.add(new Call(Json.str(b, "id"), Json.str(b, "name"), Json.map(b.get("input")), good ? null : "the arguments were not an object"));
                }
            }
            out.text = text.toString().trim();
            Map<String, Object> usage = Json.map(body.get("usage"));
            out.cachedTokens = Json.num(usage, "cache_read_input_tokens", 0);
            out.inputTokens = Json.num(usage, "input_tokens", 0) + Json.num(usage, "cache_creation_input_tokens", 0) + out.cachedTokens;
            out.outputTokens = Json.num(usage, "output_tokens", 0);
            // The whole answer goes back next time, reasoning blocks included.
            if (!content.isEmpty()) messages.add(Json.obj("role", "assistant", "content", content));
            return out;
        }
    }

    // ---- Gemini ----

    public static final class Gemini extends Model {
        public static final String DEFAULT = "gemini-3.8-flash";
        private final List<Object> contents = new ArrayList<Object>();

        public Gemini(Http http, Auth auth, String base, String model) { super(http, auth, base, model); }

        public static Auth key(final String key) {
            return new Auth() {
                @Override public void sign(Http.Request r) { r.header("x-goog-api-key", key); }
            };
        }

        @Override protected String service() { return "Gemini"; }
        @Override public void forget() { contents.clear(); }

        @Override public void say(String text) {
            contents.add(Json.obj("role", "user", "parts", Json.arr(Json.obj("text", text))));
        }

        @Override public void results(List<Call> calls, List<Tool.Result> results) {
            List<Object> parts = new ArrayList<Object>();
            for (int i = 0; i < calls.size(); i++) {
                Tool.Result r = results.get(i);
                Map<String, Object> f = Json.obj("name", calls.get(i).name, "response", Json.obj(r.error ? "error" : "result", r.text));
                if (!Text.blank(calls.get(i).id)) f.put("id", calls.get(i).id);
                if (r.image != null) {
                    f.put("parts", Json.arr(Json.obj("inlineData", Json.obj("mimeType", r.image.mime, "data", r.image.base64()))));
                }
                parts.add(Json.obj("functionResponse", f));
            }
            contents.add(Json.obj("role", "user", "parts", parts));
        }

        /** Gemini takes a smaller set of schema words than MCP servers may send. */
        static Object simpler(Object schema) {
            if (!(schema instanceof Map)) return schema;
            Map<String, Object> in = Json.map(schema), out = Json.obj();
            for (String k : new String[] {"type", "description", "enum", "required", "format", "nullable", "minimum", "maximum"}) {
                if (in.get(k) != null) out.put(k, in.get(k));
            }
            if (out.get("type") instanceof List) {
                for (Object t : Json.list(out.get("type"))) if (!"null".equals(t)) { out.put("type", t); break; }
            }
            if (out.get("type") == null) out.put("type", in.get("properties") != null ? "object" : "string");
            if (out.get("enum") != null && !"string".equals(out.get("type"))) out.remove("enum");
            if (out.get("format") != null && !"enum".equals(out.get("format")) && !"date-time".equals(out.get("format"))) out.remove("format");
            if (in.get("properties") != null) {
                Map<String, Object> props = Json.obj();
                for (Map.Entry<String, Object> e : Json.map(in.get("properties")).entrySet()) props.put(e.getKey(), simpler(e.getValue()));
                if (!props.isEmpty()) out.put("properties", props);
            }
            if ("array".equals(out.get("type"))) out.put("items", in.get("items") == null ? Json.obj("type", "string") : simpler(in.get("items")));
            if (Json.list(out.get("required")).isEmpty()) out.remove("required");
            return out;
        }

        @Override protected Http.Request request() {
            List<Object> specs = new ArrayList<Object>();
            for (Tool t : tools) {
                Map<String, Object> d = Json.obj("name", t.name, "description", t.description);
                if (!Json.map(t.schema.get("properties")).isEmpty()) d.put("parameters", simpler(t.schema));
                specs.add(d);
            }
            Map<String, Object> body = Json.obj("systemInstruction", Json.obj("parts", Json.arr(Json.obj("text", system))),
                    "contents", contents, "tools", Json.arr(Json.obj("functionDeclarations", specs)));
            // The 2.5 models have no levels.
            if (quick && model.matches("gemini-([3-9]|[1-9][0-9]).*")) body.put("generationConfig", Json.obj("thinkingConfig", Json.obj("thinkingLevel", "low")));
            return new Http.Request("POST", base + "/v1beta/models/" + Text.urlEncode(model) + ":generateContent").json(body);
        }

        @Override protected Reply read(Map<String, Object> body) throws Problem {
            List<Object> candidates = Json.list(body.get("candidates"));
            if (candidates.isEmpty()) {
                String why = Json.str(Json.map(body.get("promptFeedback")), "blockReason");
                throw new Problem(why.isEmpty() ? "Gemini sent an empty answer." : "Gemini declined to do this (" + why + ").", why.isEmpty());
            }
            Map<String, Object> first = Json.map(candidates.get(0));
            Map<String, Object> content = Json.map(first.get("content"));
            String finish = Json.str(first, "finishReason");
            if (finish.equals("MAX_TOKENS")) throw new Problem("Gemini's answer was cut off because it got too long.", true);
            if (finish.equals("MALFORMED_FUNCTION_CALL") || finish.equals("UNEXPECTED_TOOL_CALL")) throw new Problem("Gemini's answer had the wrong shape.", true);
            List<Object> parts = Json.list(content.get("parts"));
            if (parts.isEmpty()) {
                boolean blocked = !finish.isEmpty() && !finish.equals("STOP");
                throw new Problem(blocked ? "Gemini declined to do this (" + finish + ")." : "Gemini sent an empty answer.", !blocked);
            }
            Reply out = new Reply();
            StringBuilder text = new StringBuilder();
            for (Object o : parts) {
                Map<String, Object> p = Json.map(o);
                if (p.get("functionCall") != null) {
                    Map<String, Object> f = Json.map(p.get("functionCall"));
                    out.calls.add(new Call(Json.str(f, "id"), Json.str(f, "name"), Json.map(f.get("args")), null));
                } else if (p.get("text") != null && !Json.bool(p, "thought", false)) {
                    text.append(Json.str(p, "text"));
                }
            }
            out.text = text.toString().trim();
            Map<String, Object> usage = Json.map(body.get("usageMetadata"));
            out.inputTokens = Json.num(usage, "promptTokenCount", 0);
            out.cachedTokens = Json.num(usage, "cachedContentTokenCount", 0);
            out.outputTokens = Json.num(usage, "candidatesTokenCount", 0) + Json.num(usage, "thoughtsTokenCount", 0);
            // Kept exactly as sent: the thoughtSignature on each part has to come back.
            contents.add(content.get("role") == null ? withRole(content) : content);
            return out;
        }

        private static Map<String, Object> withRole(Map<String, Object> content) {
            Map<String, Object> c = Json.obj("role", "model");
            c.putAll(content);
            return c;
        }
    }

    // ---- anything that speaks the OpenAI chat format, home servers included ----

    public static final class Chat extends Model {
        private final List<Object> messages = new ArrayList<Object>();
        private final String label;

        public Chat(Http http, Auth auth, String base, String model, String label) {
            super(http, auth, base, model);
            this.label = label;
        }

        /** A home server may need no key at all. */
        public static Auth key(final String key) {
            return new Auth() {
                @Override public void sign(Http.Request r) { if (!Text.blank(key)) r.header("Authorization", "Bearer " + key); }
            };
        }

        @Override protected String service() { return label; }
        @Override public void forget() { messages.clear(); }
        @Override public void say(String text) { messages.add(Json.obj("role", "user", "content", text)); }

        @Override public void results(List<Call> calls, List<Tool.Result> results) {
            List<Object> pictures = new ArrayList<Object>();
            for (int i = 0; i < calls.size(); i++) {
                Tool.Result r = results.get(i);
                messages.add(Json.obj("role", "tool", "tool_call_id", calls.get(i).id, "content", (r.error ? "Error: " : "") + r.text));
                if (r.image != null) {
                    pictures.add(Json.obj("type", "image_url", "image_url", Json.obj("url", "data:" + r.image.mime + ";base64," + r.image.base64())));
                }
            }
            if (!pictures.isEmpty()) {
                pictures.add(0, Json.obj("type", "text", "text", "The picture from the screenshot tool:"));
                messages.add(Json.obj("role", "user", "content", pictures));
            }
        }

        @Override protected Http.Request request() {
            List<Object> specs = new ArrayList<Object>();
            for (Tool t : tools) {
                specs.add(Json.obj("type", "function", "function", Json.obj("name", t.name, "description", t.description, "parameters", t.schema)));
            }
            List<Object> all = new ArrayList<Object>();
            all.add(Json.obj("role", "system", "content", system));
            all.addAll(messages);
            return new Http.Request("POST", base + "/chat/completions").json(Json.obj("model", model, "messages", all, "tools", specs));
        }

        @Override protected Reply read(Map<String, Object> body) throws Problem {
            List<Object> choices = Json.list(body.get("choices"));
            if (choices.isEmpty()) throw new Problem(label + " sent an empty answer.", true);
            Map<String, Object> choice = Json.map(choices.get(0));
            if (Json.str(choice, "finish_reason").equals("length")) throw new Problem(label + "'s answer was cut off because it got too long.", true);
            Map<String, Object> m = Json.map(choice.get("message"));
            if (!Json.str(m, "refusal").isEmpty()) throw new Problem(label + " declined to do this.", false);
            Reply out = new Reply();
            out.text = Json.str(m, "content").trim();
            for (Object o : Json.list(m.get("tool_calls"))) {
                Map<String, Object> c = Json.map(o), f = Json.map(c.get("function"));
                Map<String, Object> args = Json.obj();
                String broken = null;
                try {
                    String raw = Json.str(f, "arguments");
                    if (!Text.blank(raw)) args = Json.parseObject(raw);
                } catch (Json.ParseException e) {
                    broken = "the arguments were not valid JSON";
                }
                out.calls.add(new Call(Json.str(c, "id"), Json.str(f, "name"), args, broken));
            }
            Map<String, Object> usage = Json.map(body.get("usage"));
            out.inputTokens = Json.num(usage, "prompt_tokens", 0);
            out.outputTokens = Json.num(usage, "completion_tokens", 0);
            Map<String, Object> kept = Json.obj("role", "assistant", "content", m.get("content"));
            if (!out.calls.isEmpty()) kept.put("tool_calls", m.get("tool_calls"));
            messages.add(kept);
            return out;
        }
    }

    /** One small call that shows whether a key works, without sending anything of the person's. */
    public static String test(Model m) {
        m.begin("Answer with the single word OK.", new ArrayList<Tool>());
        m.say("Are you there?");
        try {
            m.next(new Tool.Cancel());
            return null;
        } catch (Problem e) {
            return e.getMessage();
        } catch (Tool.StoppedException e) {
            return "Stopped.";
        }
    }
}
