package com.timidlly.openair.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Calls another MCP server, such as REA running on the person's computer, and offers its tools to the agent. */
public final class McpClient {
    private final Http http;
    private final String url;
    private final String name;
    private final String key;
    private String version = McpServer.NEWEST;
    private String session = "";
    private boolean old;
    private long nextId = 1;

    public McpClient(Http http, String name, String url, String key) {
        this.http = http;
        this.name = name;
        this.url = url;
        this.key = key;
    }

    /** Plain http is fine on this phone or the home network, and nowhere else. */
    public static String badAddress(String url) {
        try {
            java.net.URI u = new java.net.URI(url);
            if ("https".equalsIgnoreCase(u.getScheme()) && u.getHost() != null) return null;
            if ("http".equalsIgnoreCase(u.getScheme()) && u.getHost() != null) {
                String h = u.getHost();
                if (h.equals("localhost") || h.endsWith(".local") || HostGuard.isPrivateLiteral(h)) return null;
                return "Use https for an address on the internet. Plain http is only for this phone or your home network.";
            }
        } catch (java.net.URISyntaxException e) { /* below */ }
        return "That is not a web address.";
    }

    public synchronized void connect() throws IOException {
        old = false;
        version = McpServer.NEWEST;
        try {
            rpc("server/discover", Json.obj(), 20000);
            return;
        } catch (RpcError e) {
            // An older server does not know server/discover and wants the handshake.
            old = true;
        }
        version = "2025-11-25";
        session = "";
        Map<String, Object> r = rpc("initialize", Json.obj("protocolVersion", version, "capabilities", Json.obj(),
                "clientInfo", Json.obj("name", "openair-android", "version", "1")), 30000);
        version = Json.str(r, "protocolVersion", version);
        Http.Request note = request(Json.obj("jsonrpc", "2.0", "method", "notifications/initialized"), "notifications/initialized", null, 20000);
        http.send(note);
    }

    static final class RpcError extends IOException { RpcError(String m) { super(m); } }

    private Http.Request request(Map<String, Object> body, String method, String target, int ms) {
        Http.Request q = new Http.Request("POST", url).json(body)
                .header("Accept", "application/json, text/event-stream").header("MCP-Protocol-Version", version);
        if (!old) {
            q.header("Mcp-Method", method);
            if (target != null) {
                q.header("Mcp-Name", target.matches("[\\x21-\\x7e]+") && !target.startsWith("=?") ? target
                        : "=?base64?" + java.util.Base64.getEncoder().encodeToString(target.getBytes(Text.UTF8)) + "?=");
            }
        }
        if (!session.isEmpty()) q.header("Mcp-Session-Id", session);
        if (!Text.blank(key)) q.header("Authorization", "Bearer " + key);
        q.timeoutMs = ms;
        return q;
    }

    private synchronized Map<String, Object> rpc(String method, Map<String, Object> params, int ms) throws IOException {
        if (!old) {
            params.put("_meta", Json.obj("io.modelcontextprotocol/protocolVersion", version,
                    "io.modelcontextprotocol/clientInfo", Json.obj("name", "openair-android", "version", "1"),
                    "io.modelcontextprotocol/clientCapabilities", Json.obj()));
        }
        long id = nextId++;
        String target = method.equals("tools/call") ? Json.str(params, "name") : null;
        Http.Response r = http.send(request(Json.obj("jsonrpc", "2.0", "id", id, "method", method, "params", params), method, target, ms));
        if (r.status == 401 || r.status == 403) throw new IOException(name + " refused the connection. Check its key.");
        if (!r.header("mcp-session-id").isEmpty()) session = r.header("mcp-session-id");
        Map<String, Object> m = message(r, id);
        if (m == null) throw new RpcError(name + " answered with status " + r.status + ".");
        if (m.get("error") != null) throw new RpcError(name + " said: " + Text.clip(Json.str(Json.map(m.get("error")), "message"), 300));
        return Json.map(m.get("result"));
    }

    /** The answer may be plain JSON or a stream of events with the answer last. */
    static Map<String, Object> message(Http.Response r, long id) {
        String text = r.text();
        try {
            if (!r.header("content-type").startsWith("text/event-stream")) return Json.parseObject(text);
            StringBuilder data = new StringBuilder();
            for (String line : (text + "\n\n").split("\r\n|\n|\r", -1)) {
                if (line.startsWith("data:")) {
                    if (data.length() > 0) data.append('\n');
                    data.append(line.substring(line.startsWith("data: ") ? 6 : 5));
                } else if (line.isEmpty() && data.length() > 0) {
                    Map<String, Object> m = Json.parseObject(data.toString());
                    data.setLength(0);
                    if (Json.num(m, "id", -1) == id) return m;
                }
            }
        } catch (Json.ParseException e) { /* not MCP */ }
        return null;
    }

    public List<Tool> tools() throws IOException {
        List<Tool> out = new ArrayList<Tool>();
        Set<String> names = new HashSet<String>();
        String cursor = "";
        for (int page = 0; page < 20; page++) {
            Map<String, Object> r = rpc("tools/list", cursor.isEmpty() ? Json.obj() : Json.obj("cursor", cursor), 60000);
            for (Object o : Json.list(r.get("tools"))) {
                Map<String, Object> t = Json.map(o);
                String own = Json.str(t, "name");
                String safe = Text.clip((prefix(name) + "_" + own).replaceAll("[^A-Za-z0-9_-]", "_"), 64).replace("\u2026", "");
                if (own.isEmpty() || !names.add(safe)) continue;
                out.add(new Remote(safe, own, t));
            }
            cursor = Json.str(r, "nextCursor");
            if (cursor.isEmpty()) break;
        }
        return out;
    }

    static String prefix(String name) {
        String p = name.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", "_").replaceAll("^_|_$", "");
        return p.isEmpty() ? "remote" : p.length() > 16 ? p.substring(0, 16) : p;
    }

    private final class Remote extends Tool {
        private final String own;
        private final boolean harmless, destructive;

        Remote(String safe, String own, Map<String, Object> t) {
            super(safe, Scope.ACT, Json.bool(Json.map(t.get("annotations")), "readOnlyHint", false),
                    "[" + McpClient.this.name + "] " + Text.clip(Json.str(t, "description"), 1500), loose(Json.map(t.get("inputSchema"))));
            this.own = own;
            this.harmless = readOnly;
            this.destructive = Json.bool(Json.map(t.get("annotations")), "destructiveHint", false);
        }

        @Override public Result run(Map<String, Object> args, Context c) throws Exception {
            if (!harmless) {
                SafetyGate.Step s = new SafetyGate.Step();
                s.declared = destructive ? SafetyGate.Kind.DELETE : SafetyGate.Kind.CHANGE;
                s.appName = McpClient.this.name;
                s.action = "Run " + own + " on " + McpClient.this.name;
                s.detail = Text.clip(Json.write(Text.redactAll(args)), 500);
                SafetyGate.Decision d = c.gate.check(s, c);
                if (d.answer != SafetyGate.Answer.ALLOW) return Result.fail(d.why).decided(d.tag());
            }
            Map<String, Object> r = rpc("tools/call", Json.obj("name", own, "arguments", args), 280000);
            if (Json.str(r, "resultType").equals("input_required")) return Result.fail(McpClient.this.name + " needs an answer that OpenAir cannot give. Use it from a computer for this.");
            StringBuilder sb = new StringBuilder();
            Image img = null;
            for (Object o : Json.list(r.get("content"))) {
                Map<String, Object> b = Json.map(o);
                if (Json.str(b, "type").equals("text")) sb.append(Json.str(b, "text")).append('\n');
                else if (Json.str(b, "type").equals("image") && img == null) {
                    try {
                        img = new Image(Json.str(b, "mimeType"), java.util.Base64.getDecoder().decode(Json.str(b, "data")));
                    } catch (IllegalArgumentException e) { sb.append("(a picture that could not be read)\n"); }
                }
            }
            if (sb.length() == 0 && r.get("structuredContent") != null) sb.append(Json.write(r.get("structuredContent")));
            String text = Text.clip(sb.toString().trim(), 30000);
            if (Json.bool(r, "isError", false)) return Result.fail(text);
            return img == null ? Result.ok(text) : Result.ok(text, img);
        }
    }

    /** The other server checks its own arguments, so only the outline is kept here. */
    static Map<String, Object> loose(Map<String, Object> schema) {
        Map<String, Object> s = Json.obj("type", "object", "properties", Json.map(schema.get("properties")), "required", Json.list(schema.get("required")));
        if (schema.get("$defs") != null) s.put("$defs", schema.get("$defs"));
        return s;
    }
}
