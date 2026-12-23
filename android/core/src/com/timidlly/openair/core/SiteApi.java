package com.timidlly.openair.core;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Turns what was seen on a website into one described API. Only names and shapes are kept: no values of
 * parameters, no cookies, no tokens, no answers.
 */
public final class SiteApi {
    /** One request that the page made. */
    public static final class Seen {
        public String method = "GET";
        public String url = "";
        public int status;
        public String type = "";
        public final Set<String> headerNames = new LinkedHashSet<String>();
        public Map<String, Object> sent;
        public Map<String, Object> got;
    }

    public static final class Operation {
        public String name = "", method = "", base = "", path = "/", how = "", summary = "";
        public final Map<String, Map<String, Object>> query = new LinkedHashMap<String, Map<String, Object>>();
        public List<String> pathNames = new ArrayList<String>();
        public Map<String, Object> body;
        public String bodyType = "";
        public final Map<String, Map<String, Object>> answers = new LinkedHashMap<String, Map<String, Object>>();
        public boolean signIn;
        public int times;

        String key() { return method + " " + base + " " + path; }

        public Map<String, Object> toMap() {
            Map<String, Object> q = Json.obj();
            q.putAll(query);
            Map<String, Object> a = Json.obj();
            a.putAll(answers);
            return Json.obj("name", name, "method", method, "base", base, "path", path, "path_names", new ArrayList<Object>(pathNames),
                    "query", q, "body", body, "body_type", bodyType, "answers", a, "sign_in", signIn, "how", how, "times", times, "summary", summary);
        }
    }

    private static final Set<String> NOISE = new HashSet<String>(Arrays.asList(
            "google-analytics.com", "googletagmanager.com", "doubleclick.net", "googlesyndication.com", "googleadservices.com", "facebook.net", "facebook.com",
            "hotjar.com", "segment.io", "segment.com", "mixpanel.com", "amplitude.com", "clarity.ms", "sentry.io", "bugsnag.com", "newrelic.com", "nr-data.net",
            "datadoghq.com", "fullstory.com", "branch.io", "appsflyer.com", "criteo.com", "taboola.com", "outbrain.com", "scorecardresearch.com", "cookielaw.org", "onetrust.com"));

    public final String host;
    public String title = "", description = "";
    private final Map<String, Operation> operations = new LinkedHashMap<String, Operation>();
    private final Set<String> sockets = new LinkedHashSet<String>();
    private final Set<String> otherHosts = new LinkedHashSet<String>();
    private final Set<String> graphql = new LinkedHashSet<String>();
    private final List<String> sources = new ArrayList<String>();
    private static final int MAX = 300;

    public SiteApi(String host) { this.host = host.toLowerCase(Locale.ROOT); }

    public void source(String s) { if (!sources.contains(s)) sources.add(s); }

    private boolean own(String h) { return HostGuard.site(h).equals(HostGuard.site(host)); }

    static URI uri(String base, String ref) {
        try {
            // Placeholders are not legal in an address, so they travel as letters.
            String safe = ref.trim().replace("{", "%7B").replace("}", "%7D").replace(" ", "%20").replace("|", "%7C").replace("\"", "%22");
            URI u = new URI(base).resolve(safe);
            return u.getHost() == null || u.getScheme() == null ? null : u;
        } catch (Exception e) {
            return null;
        }
    }

    private static String origin(URI u) { return u.getScheme().toLowerCase(Locale.ROOT) + "://" + u.getRawAuthority().toLowerCase(Locale.ROOT); }

    private Operation operation(String method, URI u, String how) {
        String h = u.getHost().toLowerCase(Locale.ROOT);
        if (NOISE.contains(HostGuard.site(h))) return null;
        if (!own(h)) otherHosts.add(h);
        PathShape.Template t = PathShape.of(u.getRawPath() == null ? "/" : u.getRawPath().replace("%7B", "{").replace("%7D", "}").replace("%7b", "{").replace("%7d", "}"));
        Operation o = new Operation();
        o.method = method;
        o.base = origin(u);
        o.path = t.path;
        o.pathNames = t.names;
        Operation same = operations.get(o.key());
        if (same == null) same = alike(o);
        if (same == null) {
            if (operations.size() >= MAX) return null;
            o.how = how;
            operations.put(o.key(), o);
            same = o;
        } else if (rank(how) > rank(same.how)) {
            same.how = how;
        }
        String q = u.getRawQuery();
        if (q != null) {
            for (String pair : q.split("&")) {
                int eq = pair.indexOf('=');
                String name = Text.urlDecode(eq < 0 ? pair : pair.substring(0, eq));
                if (name.isEmpty() || name.length() > 80 || same.query.size() >= 60 || PathShape.variable(name) != null) continue;
                String v = eq < 0 ? "" : Text.urlDecode(pair.substring(eq + 1));
                Map<String, Object> s = v.matches("-?[0-9]{1,15}") ? Json.obj("type", "integer") : v.matches("-?[0-9]+\\.[0-9]+") ? Json.obj("type", "number")
                        : v.matches("true|false") ? Json.obj("type", "boolean") : Json.obj("type", "string");
                Map<String, Object> old = same.query.get(name);
                if (old != null && !old.equals(s)) s = Json.obj("type", "string");
                same.query.put(name, s);
            }
        }
        return same;
    }

    /** /users/{user_id} from traffic and /users/{id} from a script are the same call. */
    private Operation alike(Operation o) {
        String shape = o.path.replaceAll("\\{[^}]*\\}", "{}");
        for (Operation x : operations.values()) {
            if (x.method.equals(o.method) && x.base.equals(o.base) && x.path.replaceAll("\\{[^}]*\\}", "{}").equals(shape)) return x;
        }
        return null;
    }

    private static int rank(String how) { return how.equals("published") ? 4 : how.equals("seen") ? 3 : how.equals("form") ? 2 : how.equals("code") ? 1 : 0; }

    public void add(Seen s) {
        URI u = uri("https://" + host + "/", s.url);
        if (u == null || !u.getScheme().matches("(?i)https?")) return;
        String path = u.getRawPath() == null ? "/" : u.getRawPath().toLowerCase(Locale.ROOT);
        if (path.matches(".*\\.(js|mjs|css|png|jpe?g|gif|svg|webp|avif|woff2?|ttf|ico|map|mp4|webm|m3u8|ts|html?)")) return;
        String type = s.type.toLowerCase(Locale.ROOT);
        if (type.matches("(text/(html|css|javascript)|application/(javascript|x-javascript)|image/|font/|video/|audio/).*") && s.got == null) return;
        String method = s.method.toUpperCase(Locale.ROOT);
        if (!method.matches("GET|POST|PUT|PATCH|DELETE|HEAD")) return;
        Operation o = operation(method, u, "seen");
        if (o == null) return;
        o.times++;
        for (String h : s.headerNames) if (h.toLowerCase(Locale.ROOT).matches("authorization|x-api-key|x-auth.*|x-csrf.*|x-xsrf.*")) o.signIn = true;
        if (s.status == 401 || s.status == 403) o.signIn = true;
        if (s.sent != null) {
            o.body = o.body == null ? s.sent : Shape.merge(o.body, s.sent);
            o.bodyType = "application/json";
        }
        if (s.status > 0) {
            String code = String.valueOf(s.status);
            Map<String, Object> got = s.got == null ? Json.obj() : s.got;
            o.answers.put(code, o.answers.containsKey(code) ? Shape.merge(o.answers.get(code), got) : got);
        }
    }

    public void addPage(String pageUrl, PageScan p) {
        if (title.isEmpty()) title = p.title;
        if (description.isEmpty()) description = p.description;
        for (Map<String, Object> f : p.forms) {
            URI u = uri(pageUrl, Json.str(f, "action").isEmpty() ? pageUrl : Json.str(f, "action"));
            if (u == null || !u.getScheme().matches("(?i)https?") || !own(u.getHost())) continue;
            String method = Json.str(f, "method").equals("POST") ? "POST" : "GET";
            Operation o = operation(method, u, "form");
            if (o == null) continue;
            Map<String, Object> props = Json.obj();
            List<Object> required = new ArrayList<Object>();
            for (Object x : Json.list(f.get("fields"))) {
                Map<String, Object> field = Json.map(x);
                if (Json.str(field, "type").equals("password")) o.signIn = true;
                Map<String, Object> s = Json.obj("type", Json.str(field, "type").equals("number") ? "integer" : "string");
                if (method.equals("GET")) { if (!o.query.containsKey(Json.str(field, "name"))) o.query.put(Json.str(field, "name"), s); }
                else props.put(Json.str(field, "name"), s);
                if (Json.bool(field, "required", false)) required.add(field.get("name"));
            }
            if (method.equals("POST") && o.body == null) {
                o.body = Json.obj("type", "object", "properties", props, "required", required);
                o.bodyType = "application/x-www-form-urlencoded";
            }
        }
        for (String js : p.inline) addScript(pageUrl, js);
    }

    public void addScript(String scriptUrl, String js) {
        for (PageScan.Found f : PageScan.script(js)) {
            if (f.method.equals("GRAPHQL")) { if (graphql.size() < 100) graphql.add(f.address); continue; }
            if (f.method.equals("SOCKET")) { if (sockets.size() < 30) sockets.add(f.address.replaceAll("\\?.*", "")); continue; }
            // A path in a script belongs to the page's site, not to the host that serves the script.
            URI u = uri("https://" + host + "/", f.address);
            if (u == null || !u.getScheme().matches("(?i)https?")) continue;
            if (!own(u.getHost()) && f.how.equals("text")) continue;
            if (u.getHost().matches("(?i)(www\\.)?(w3\\.org|schema\\.org|example\\.com|reactjs\\.org|github\\.com)")) continue;
            if (f.method.isEmpty() && known(u)) continue;
            operation(f.method.isEmpty() ? "GET" : f.method, u, f.method.isEmpty() ? "mention" : "code");
        }
    }

    private boolean known(URI u) {
        String shape = PathShape.of(u.getRawPath() == null ? "/" : u.getRawPath().replace("%7B", "{").replace("%7D", "}")).path.replaceAll("\\{[^}]*\\}", "{}");
        for (Operation o : operations.values()) if (o.base.equals(origin(u)) && o.path.replaceAll("\\{[^}]*\\}", "{}").equals(shape)) return true;
        return false;
    }

    /** Takes over a site's own OpenAPI or Swagger file. Returns how many calls it held. */
    public int addPublished(String fileUrl, Map<String, Object> doc) {
        if (doc.get("openapi") == null && doc.get("swagger") == null) return 0;
        String base = "";
        List<Object> servers = Json.list(doc.get("servers"));
        if (!servers.isEmpty()) base = Json.str(Json.map(servers.get(0)), "url");
        else if (doc.get("host") != null) base = "https://" + Json.str(doc, "host") + Json.str(doc, "basePath");
        URI root = uri(fileUrl, base.isEmpty() ? "/" : base);
        if (root == null) return 0;
        String prefix = root.getRawPath() == null ? "" : root.getRawPath().replaceAll("/+$", "");
        int n = 0;
        for (Map.Entry<String, Object> p : Json.map(doc.get("paths")).entrySet()) {
            Map<String, Object> item = Json.map(resolve(doc, p.getValue(), 0));
            for (Map.Entry<String, Object> e : item.entrySet()) {
                String method = e.getKey().toUpperCase(Locale.ROOT);
                if (!method.matches("GET|POST|PUT|PATCH|DELETE|HEAD") || !(e.getValue() instanceof Map)) continue;
                Map<String, Object> op = Json.map(e.getValue());
                URI u = uri(origin(root) + "/", prefix + p.getKey());
                Operation o = u == null ? null : operation(method, u, "published");
                if (o == null) continue;
                n++;
                o.summary = Text.clip(Text.oneLine(Json.str(op, "summary", Json.str(op, "description"))), 200);
                if (!Json.str(op, "operationId").isEmpty()) o.name = tidy(Json.str(op, "operationId"));
                List<Object> params = new ArrayList<Object>(Json.list(item.get("parameters")));
                params.addAll(Json.list(op.get("parameters")));
                for (Object x : params) {
                    Map<String, Object> q = Json.map(resolve(doc, x, 0));
                    Map<String, Object> s = Json.map(resolve(doc, q.get("schema"), 0));
                    if (s.isEmpty()) s = Json.obj("type", Json.str(q, "type", "string"));
                    if (Json.str(q, "in").equals("query") && o.query.size() < 60) {
                        s = new LinkedHashMap<String, Object>(s);
                        if (Json.bool(q, "required", false)) s.put("x-required", true);
                        if (!Json.str(q, "description").isEmpty()) s.put("description", Text.clip(Text.oneLine(Json.str(q, "description")), 160));
                        o.query.put(Json.str(q, "name"), s);
                    } else if (Json.str(q, "in").equals("body")) {
                        o.body = s;
                        o.bodyType = "application/json";
                    }
                }
                Map<String, Object> content = Json.map(Json.map(resolve(doc, op.get("requestBody"), 0)).get("content"));
                if (!content.isEmpty()) {
                    o.bodyType = content.containsKey("application/json") ? "application/json" : content.keySet().iterator().next();
                    o.body = Json.map(resolve(doc, Json.map(content.get(o.bodyType)).get("schema"), 0));
                }
                for (Map.Entry<String, Object> r : Json.map(op.get("responses")).entrySet()) {
                    if (!o.answers.containsKey(r.getKey()) && r.getKey().startsWith("2")) o.answers.put(r.getKey(), Json.obj());
                }
                Object sec = op.containsKey("security") ? op.get("security") : doc.get("security");
                if (!Json.list(sec).isEmpty()) o.signIn = true;
            }
        }
        if (n > 0) source("the site's own API description");
        return n;
    }

    private static Object resolve(Map<String, Object> doc, Object v, int depth) {
        if (!(v instanceof Map) || depth > 6) return depth > 6 ? Json.obj() : v;
        Map<String, Object> m = Json.map(v);
        if (m.get("$ref") instanceof String) {
            String ref = Json.str(m, "$ref");
            if (!ref.startsWith("#/")) return Json.obj();
            Object at = doc;
            for (String part : ref.substring(2).split("/")) at = Json.map(at).get(part.replace("~1", "/").replace("~0", "~"));
            return resolve(doc, at, depth + 1);
        }
        Map<String, Object> out = Json.obj();
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (e.getKey().equals("example") || e.getKey().equals("examples") || e.getKey().equals("default")) continue;
            out.put(e.getKey(), e.getValue() instanceof Map ? resolve(doc, e.getValue(), depth + 1) : e.getValue());
        }
        return out;
    }

    private static String tidy(String s) {
        String t = s.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
        return t.length() > 60 ? t.substring(0, 60) : t;
    }

    private static String nameFor(Operation o) {
        StringBuilder sb = new StringBuilder(o.method.equals("GET") ? "get" : o.method.equals("POST") ? "post" : o.method.toLowerCase(Locale.ROOT));
        for (String p : o.path.split("/")) {
            if (p.isEmpty() || p.matches("(?i)api|v[0-9]+")) continue;
            sb.append('_').append(p.startsWith("{") ? "by_" + p.substring(1, p.length() - 1) : p.replaceAll("\\.json$", ""));
        }
        return tidy(sb.length() <= 4 ? sb + "_home" : sb.toString());
    }

    /** The calls, best evidence first, each with a name of its own. */
    public List<Operation> operations() {
        List<Operation> out = new ArrayList<Operation>(operations.values());
        Collections.sort(out, new Comparator<Operation>() {
            @Override public int compare(Operation a, Operation b) {
                int d = rank(b.how) - rank(a.how);
                if (d != 0) return d;
                d = a.path.compareTo(b.path);
                return d != 0 ? d : a.method.compareTo(b.method);
            }
        });
        Set<String> used = new HashSet<String>();
        for (Operation o : out) {
            String name = o.name.isEmpty() ? nameFor(o) : o.name, unique = name;
            for (int n = 2; !used.add(unique); n++) unique = name + "_" + n;
            o.name = unique;
        }
        return out;
    }

    public List<Map<String, Object>> calls() {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (Operation o : operations()) out.add(o.toMap());
        return out;
    }

    public String summary() {
        int seen = 0, code = 0, form = 0, published = 0, signIn = 0;
        for (Operation o : operations.values()) {
            if (o.how.equals("seen")) seen++;
            else if (o.how.equals("published")) published++;
            else if (o.how.equals("form")) form++;
            else code++;
            if (o.signIn) signIn++;
        }
        StringBuilder sb = new StringBuilder();
        sb.append(operations.size()).append(" calls found: ").append(published).append(" from the site's own description, ").append(seen).append(" seen while the page ran, ")
                .append(form).append(" from forms, ").append(code).append(" only mentioned in its code (not checked).");
        if (signIn > 0) sb.append(' ').append(signIn).append(" need a sign-in or a key.");
        if (!graphql.isEmpty()) sb.append(" GraphQL operations: ").append(Text.clip(graphql.toString(), 400)).append('.');
        if (!sockets.isEmpty()) sb.append(" Live connections: ").append(Text.clip(sockets.toString(), 300)).append('.');
        if (!otherHosts.isEmpty()) sb.append(" It also talks to: ").append(Text.clip(otherHosts.toString(), 300)).append('.');
        return sb.toString();
    }

    /** OpenAPI 3.1, which other tools can read. */
    public Map<String, Object> openApi() {
        Map<String, Object> paths = Json.obj();
        LinkedHashSet<Object> servers = new LinkedHashSet<Object>();
        List<Operation> all = operations();
        Map<String, Integer> count = new LinkedHashMap<String, Integer>();
        for (Operation o : all) count.put(o.base, count.containsKey(o.base) ? count.get(o.base) + 1 : 1);
        String main = "https://" + host;
        for (Map.Entry<String, Integer> e : count.entrySet()) if (!count.containsKey(main) || e.getValue() > count.get(main) && own(uri(e.getKey(), "/").getHost())) main = e.getKey();
        servers.add(Json.obj("url", main));
        for (Operation o : all) {
            Map<String, Object> item = Json.map(paths.get(o.path));
            List<Object> params = new ArrayList<Object>();
            for (String n : o.pathNames) params.add(Json.obj("name", n, "in", "path", "required", true, "schema", Json.obj("type", "string")));
            for (Map.Entry<String, Map<String, Object>> q : o.query.entrySet()) {
                Map<String, Object> s = new LinkedHashMap<String, Object>(q.getValue());
                boolean required = Json.bool(s, "x-required", false);
                s.remove("x-required");
                Object about = s.remove("description");
                Map<String, Object> p = Json.obj("name", q.getKey(), "in", "query", "required", required, "schema", s);
                if (about != null) p.put("description", about);
                params.add(p);
            }
            Map<String, Object> answers = Json.obj();
            for (Map.Entry<String, Map<String, Object>> a : o.answers.entrySet()) {
                Map<String, Object> r = Json.obj("description", o.how.equals("published") ? "As described by the site" : "Seen by OpenAir");
                if (!a.getValue().isEmpty()) r.put("content", Json.obj("application/json", Json.obj("schema", Shape.toSchema(a.getValue()))));
                answers.put(a.getKey(), r);
            }
            if (answers.isEmpty()) answers.put("default", Json.obj("description", "Not seen"));
            Map<String, Object> op = Json.obj("operationId", o.name, "parameters", params, "responses", answers,
                    "x-openair", Json.obj("found", o.how, "times", o.times, "sign_in", o.signIn));
            if (!o.summary.isEmpty()) op.put("summary", o.summary);
            if (!o.base.equals(main)) op.put("servers", Json.arr(Json.obj("url", o.base)));
            if (o.body != null) op.put("requestBody", Json.obj("content", Json.obj(o.bodyType, Json.obj("schema", Shape.toSchema(o.body)))));
            // The same path on two hosts cannot share one entry, so the first one keeps it.
            if (item.containsKey(o.method.toLowerCase(Locale.ROOT))) continue;
            item.put(o.method.toLowerCase(Locale.ROOT), op);
            paths.put(o.path, item);
        }
        return Json.obj("openapi", "3.1.0",
                "info", Json.obj("title", title.isEmpty() ? host : title, "version", "observed",
                        "description", "Put together by OpenAir from what " + host + " does in a browser. It is not the site's official documentation. " + summary()),
                "servers", new ArrayList<Object>(servers), "paths", paths);
    }

    /** What changed since an earlier look, as names of calls. */
    public static String difference(List<Map<String, Object>> before, List<Map<String, Object>> after) {
        Set<String> a = keys(before), b = keys(after);
        Set<String> added = new LinkedHashSet<String>(b), gone = new LinkedHashSet<String>(a);
        added.removeAll(a);
        gone.removeAll(b);
        if (added.isEmpty() && gone.isEmpty()) return "Nothing changed since the last look.";
        return "Since the last look: new " + Text.clip(added.toString(), 600) + ", gone " + Text.clip(gone.toString(), 600) + ".";
    }

    private static Set<String> keys(List<Map<String, Object>> calls) {
        Set<String> out = new LinkedHashSet<String>();
        for (Map<String, Object> c : calls) out.add(Json.str(c, "method") + " " + Json.str(c, "path"));
        return out;
    }
}
