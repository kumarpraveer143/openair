package com.timidlly.openair.core;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads a page's HTML and scripts for the addresses they mention. Nothing in them is run. */
public final class PageScan {
    public String title = "";
    public String description = "";
    public final Set<String> links = new LinkedHashSet<String>();
    public final Set<String> scripts = new LinkedHashSet<String>();
    public final List<String> inline = new ArrayList<String>();
    public final Set<String> descriptions = new LinkedHashSet<String>();
    /** action, method, fields [{name, type, required}] */
    public final List<Map<String, Object>> forms = new ArrayList<Map<String, Object>>();

    private static final Pattern ATTR = Pattern.compile("([a-zA-Z_:@][-a-zA-Z0-9_:.@]*)(?:\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+)))?");
    private static final int MAX_LINKS = 400;

    public static PageScan of(String html) {
        PageScan s = new PageScan();
        s.read(html);
        return s;
    }

    private void read(String h) {
        int i = 0;
        Map<String, Object> form = null;
        while (i < h.length()) {
            int lt = h.indexOf('<', i);
            if (lt < 0 || lt + 1 >= h.length()) break;
            if (h.startsWith("<!--", lt)) {
                int end = h.indexOf("-->", lt + 4);
                i = end < 0 ? h.length() : end + 3;
                continue;
            }
            char c = h.charAt(lt + 1);
            boolean closing = c == '/';
            int nameAt = closing ? lt + 2 : lt + 1;
            if (nameAt >= h.length() || !Character.isLetter(h.charAt(nameAt))) { i = lt + 1; continue; }
            int gt = tagEnd(h, nameAt);
            if (gt < 0) break;
            int nameEnd = nameAt;
            while (nameEnd < gt && Character.isLetterOrDigit(h.charAt(nameEnd))) nameEnd++;
            String tag = h.substring(nameAt, nameEnd).toLowerCase(Locale.ROOT);
            i = gt + 1;
            if (closing) {
                if (tag.equals("form")) form = null;
                continue;
            }
            Map<String, Object> a = attrs(h.substring(nameEnd, gt));
            if (tag.equals("script") || tag.equals("style") || tag.equals("title") || tag.equals("textarea")) {
                int end = find(h, "</" + tag, i);
                String body = h.substring(i, end < 0 ? h.length() : end);
                i = end < 0 ? h.length() : end;
                if (tag.equals("title") && title.isEmpty()) title = Text.oneLine(plain(body));
                if (tag.equals("script")) {
                    if (!Json.str(a, "src").isEmpty()) scripts.add(Json.str(a, "src"));
                    else if (!body.trim().isEmpty() && inline.size() < 60) inline.add(body);
                }
                if (tag.equals("textarea") && form != null) field(form, a, "text");
            } else if (tag.equals("a") && links.size() < MAX_LINKS && !Json.str(a, "href").isEmpty()) {
                links.add(Json.str(a, "href"));
            } else if (tag.equals("meta") && Json.str(a, "name").equalsIgnoreCase("description")) {
                description = Text.oneLine(Json.str(a, "content"));
            } else if (tag.equals("link")) {
                String rel = Json.str(a, "rel").toLowerCase(Locale.ROOT);
                if (rel.contains("service-desc") || rel.contains("api") || rel.contains("alternate") && Json.str(a, "type").matches(".*(json|rss|atom).*")) {
                    descriptions.add(Json.str(a, "href"));
                }
                if (rel.contains("modulepreload") || rel.contains("preload") && Json.str(a, "as").equals("script")) scripts.add(Json.str(a, "href"));
            } else if (tag.equals("form") && forms.size() < 40) {
                form = Json.obj("action", Json.str(a, "action"), "method", Json.str(a, "method", "get").toUpperCase(Locale.ROOT), "fields", new ArrayList<Object>());
                forms.add(form);
            } else if ((tag.equals("input") || tag.equals("select")) && form != null) {
                field(form, a, tag.equals("select") ? "choice" : Json.str(a, "type", "text").toLowerCase(Locale.ROOT));
            }
        }
    }

    private static void field(Map<String, Object> form, Map<String, Object> a, String type) {
        String name = Json.str(a, "name");
        if (name.isEmpty() || type.equals("submit") || type.equals("button") || type.equals("image")) return;
        List<Object> fields = Json.list(form.get("fields"));
        for (Object f : fields) if (name.equals(Json.map(f).get("name"))) return;
        fields.add(Json.obj("name", name, "type", type, "required", a.containsKey("required")));
    }

    /** The end of a tag, passing over ">" inside quotes. */
    private static int tagEnd(String h, int from) {
        char quote = 0;
        for (int i = from; i < h.length(); i++) {
            char c = h.charAt(i);
            if (quote != 0) { if (c == quote) quote = 0; }
            else if ((c == '"' || c == '\'') && i > 0 && (h.charAt(i - 1) == '=' || Character.isWhitespace(h.charAt(i - 1)))) quote = c;
            else if (c == '>') return i;
        }
        return -1;
    }

    private static int find(String h, String what, int from) {
        for (int i = from; i + what.length() <= h.length(); i++) if (h.regionMatches(true, i, what, 0, what.length())) return i;
        return -1;
    }

    private static Map<String, Object> attrs(String s) {
        Map<String, Object> out = Json.obj();
        Matcher m = ATTR.matcher(s);
        while (m.find()) {
            String v = m.group(2) != null ? m.group(2) : m.group(3) != null ? m.group(3) : m.group(4) != null ? m.group(4) : "";
            String k = m.group(1).toLowerCase(Locale.ROOT);
            if (!out.containsKey(k)) out.put(k, plain(v).trim());
        }
        return out;
    }

    static String plain(String s) {
        return s.replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&#x2F;", "/").replace("&nbsp;", " ").replace("&amp;", "&");
    }

    // ---- scripts ----

    /** An address found in a script. method is empty when the script does not say. */
    public static final class Found {
        public final String method, address, how;
        Found(String method, String address, String how) { this.method = method; this.address = address; this.how = how; }
        @Override public boolean equals(Object o) { return o instanceof Found && ((Found) o).method.equals(method) && ((Found) o).address.equals(address); }
        @Override public int hashCode() { return method.hashCode() * 31 + address.hashCode(); }
        @Override public String toString() { return method + " " + address; }
    }

    private static final String STR = "(\"(?:[^\"\\\\\\n]|\\\\.){1,400}\"|'(?:[^'\\\\\\n]|\\\\.){1,400}'|`(?:[^`\\\\]|\\\\.){1,400}`)";
    private static final Pattern FETCH = Pattern.compile("\\bfetch\\(\\s*(?:new URL\\(\\s*)?" + STR + "((?:\\s*\\+\\s*[\\w.$()\\[\\]]{1,80}(?:\\s*\\+\\s*" + STR + ")?)*)(.{0,200})", Pattern.DOTALL);
    private static final Pattern VERB = Pattern.compile("\\.(get|post|put|patch|delete|head)(?:<[^>()]{0,80}>)?\\(\\s*" + STR);
    private static final Pattern XHR = Pattern.compile("\\.open\\(\\s*[\"'`](GET|POST|PUT|PATCH|DELETE|HEAD)[\"'`]\\s*,\\s*" + STR, Pattern.CASE_INSENSITIVE);
    private static final Pattern METHOD = Pattern.compile("method\\s*:\\s*[\"'`](GET|POST|PUT|PATCH|DELETE|HEAD)[\"'`]", Pattern.CASE_INSENSITIVE);
    private static final Pattern ANY = Pattern.compile(STR);
    private static final Pattern API_LIKE = Pattern.compile(
            "(?:https?:)?(?://[a-zA-Z0-9.-]+(?::\\d+)?)?/(?:[\\w.~%{}:$@-]+/)*(?:(?:api|rest|graphql|gql|ajax|rpc|wp-json|v[1-9]\\d?)(?:/[\\w.~%{}:$@/-]*)?|[\\w.~%{}:$@-]+\\.json)(?:\\?[^\\s]*)?");
    private static final Pattern SOCKET = Pattern.compile("[\"'`](wss?://[^\"'`\\s]{3,300})[\"'`]");
    private static final Pattern GRAPHQL = Pattern.compile("\\b(query|mutation|subscription)\\s+([A-Z_a-z]\\w{1,80})\\s*[({]");

    public static Set<Found> script(String js) {
        Set<Found> out = new LinkedHashSet<Found>();
        Set<String> known = new LinkedHashSet<String>();
        Matcher m = FETCH.matcher(js);
        while (m.find() && out.size() < 500) {
            String address = literal(m.group(1));
            String more = m.group(2) == null ? "" : m.group(2);
            if (!more.isEmpty()) address += joined(more);
            String rest = m.group(m.groupCount());
            int stop = rest.indexOf("fetch(");
            Matcher how = METHOD.matcher(stop < 0 ? rest : rest.substring(0, stop));
            add(out, known, how.find() ? how.group(1).toUpperCase(Locale.ROOT) : "GET", address, "fetch");
        }
        m = XHR.matcher(js);
        while (m.find() && out.size() < 500) add(out, known, m.group(1).toUpperCase(Locale.ROOT), literal(m.group(2)), "xhr");
        m = VERB.matcher(js);
        while (m.find() && out.size() < 500) {
            String a = literal(m.group(2));
            // map.get("name") is everywhere; only addresses count.
            if (a.startsWith("/") || a.matches("https?://.*")) add(out, known, m.group(1).toUpperCase(Locale.ROOT), a, "client");
        }
        m = ANY.matcher(js);
        while (m.find() && out.size() < 500) {
            String a = literal(m.group(1));
            if (API_LIKE.matcher(a).matches() && !known.contains(a)) add(out, known, "", a, "text");
        }
        m = SOCKET.matcher(js);
        while (m.find() && out.size() < 500) add(out, known, "SOCKET", m.group(1), "socket");
        m = GRAPHQL.matcher(js);
        while (m.find() && out.size() < 500) out.add(new Found("GRAPHQL", m.group(1) + " " + m.group(2), "graphql"));
        return out;
    }

    private static void add(Set<Found> out, Set<String> known, String method, String address, String how) {
        if (!(address.startsWith("/") || address.matches("(?i)(https?|wss?)://.+")) || address.startsWith("//") && address.length() < 5) return;
        if (address.equals("/") || address.matches("(?i).*\\.(js|css|png|jpe?g|gif|svg|webp|woff2?|ico|map|mp4)(\\?.*)?")) return;
        known.add(address);
        out.add(new Found(method, address, how));
    }

    /** The text of a string in code. ${user.id} in a template becomes {id}. */
    static String literal(String quoted) {
        String s = quoted.substring(1, quoted.length() - 1);
        if (quoted.charAt(0) == '`') {
            Matcher m = Pattern.compile("\\$\\{([^{}]*)\\}").matcher(s);
            StringBuffer sb = new StringBuffer();
            while (m.find()) m.appendReplacement(sb, Matcher.quoteReplacement("{" + variableName(m.group(1)) + "}"));
            m.appendTail(sb);
            s = sb.toString();
            // `${API}/users`: a base kept in a variable is not a path part.
            s = s.replaceFirst("^\\{[^}]*\\}(?=/)", "");
        }
        return s.replace("\\/", "/").replace("\\u002F", "/").replace("\\u0026", "&");
    }

    private static String variableName(String code) {
        Matcher m = Pattern.compile("([A-Za-z_$][\\w$]*)\\W*$").matcher(code.replaceAll("\\([^()]*\\)\\s*$", ""));
        String n = m.find() ? m.group(1).replace("$", "") : "";
        return n.length() < 2 ? "value" : n;
    }

    /** The rest of "/users/" + id + "/posts". */
    private static String joined(String more) {
        StringBuilder sb = new StringBuilder();
        Matcher m = Pattern.compile("\\+\\s*(?:" + STR + "|([\\w.$()\\[\\]]{1,80}))").matcher(more);
        while (m.find()) sb.append(m.group(1) != null ? literal(m.group(1)) : "{" + variableName(m.group(2)) + "}");
        return sb.toString();
    }
}
