package com.timidlly.openair.core;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Looks into websites and uses what it found. */
public final class SiteTools {
    /** Opens the page in a browser view that the person can see, and records what the page asks for. */
    public interface Browser { List<SiteApi.Seen> visit(String url, int seconds, SiteApi into, Tool.Cancel cancel) throws Exception; }

    /** A key the person gave for one site: {header name, value}, or null. */
    public interface SiteKeys { String[] header(String host); }

    private final Store store;
    private final Http http;
    private final HostGuard guard;
    private final Browser browser;
    private final SiteKeys keys;
    private static final String AGENT = "Mozilla/5.0 (Linux; Android) OpenAir/1.0";
    private static final int MAX_SCRIPTS = 25;

    public SiteTools(Store store, Http http, HostGuard guard, Browser browser, SiteKeys keys) {
        this.store = store;
        this.http = http;
        this.guard = guard;
        this.browser = browser;
        this.keys = keys;
    }

    public List<Tool> tools() { return new ArrayList<Tool>(Arrays.asList(read, analyse, list, api, call)); }

    /** Follows redirects by hand, checking each address, so a site cannot send OpenAir to the home network. */
    private Http.Response get(String url, int max, String stayOn) throws IOException {
        String at = url;
        for (int hop = 0; hop < 6; hop++) {
            URI u = guard.check(at);
            if (stayOn != null && !HostGuard.site(u.getHost()).equals(stayOn)) throw new IOException("The site sent OpenAir to another site, " + u.getHost() + ".");
            Http.Request q = new Http.Request("GET", at).header("User-Agent", AGENT).header("Accept", "text/html,application/json;q=0.9,*/*;q=0.5");
            q.timeoutMs = 25000;
            q.maxBytes = max;
            Http.Response r = http.send(q);
            if (r.status < 300 || r.status >= 400 || r.header("location").isEmpty()) {
                r.headers.put("x-openair-url", at);
                return r;
            }
            URI next = SiteApi.uri(at, r.header("location"));
            if (next == null) throw new IOException("The site sent a broken redirect.");
            at = next.toString();
        }
        throw new IOException("The site kept redirecting.");
    }

    static String withScheme(String url) { return url.matches("(?i)[a-z][a-z0-9+.-]*:.*") && !url.matches("(?i)[^/:]+:\\d+(/.*)?") ? url : "https://" + url; }

    private static boolean guarded(int status, String body) {
        return (status == 403 || status == 429 || status == 503) && body.matches("(?is).*(captcha|cf-chl|challenge-platform|are you (a )?human|unusual traffic|access denied|datadome|perimeterx).*");
    }

    /** The whole look. Used by the tool and by the Websites page. */
    public String analyse(String address, int seconds, Tool.Cancel cancel) throws Exception {
        URI start = guard.check(withScheme(address));
        String url = start.toString();
        Http.Response page = get(url, 6 * 1024 * 1024, null);
        String landed = page.header("x-openair-url");
        String host = new URI(landed).getHost().toLowerCase(Locale.ROOT);
        if (guarded(page.status, page.text())) {
            return host + " is showing a bot check, so OpenAir stopped there. It does not get past those.";
        }
        String own = HostGuard.site(host);
        SiteApi site = new SiteApi(host);
        PageScan scan = PageScan.of(page.text());
        site.addPage(landed, scan);
        site.source("the page");
        cancel.check();

        int read = 0;
        for (String src : scan.scripts) {
            if (read >= MAX_SCRIPTS) break;
            URI u = SiteApi.uri(landed, src);
            if (u == null) continue;
            cancel.check();
            try {
                Http.Response js = get(u.toString(), 4 * 1024 * 1024, null);
                if (js.ok()) { site.addScript(u.toString(), js.text()); read++; }
            } catch (IOException e) { /* one script less */ }
        }
        if (read > 0) site.source(read + " scripts");

        List<String> places = new ArrayList<String>(scan.descriptions);
        places.addAll(Arrays.asList("/openapi.json", "/swagger.json", "/api/openapi.json", "/v3/api-docs", "/.well-known/openapi.json"));
        for (String p : places) {
            cancel.check();
            URI u = SiteApi.uri(landed, p);
            if (u == null) continue;
            try {
                Http.Response d = get(u.toString(), 8 * 1024 * 1024, own);
                if (d.ok() && d.text().trim().startsWith("{") && site.addPublished(d.header("x-openair-url"), Json.parseObject(d.text())) > 0) break;
            } catch (IOException e) { /* not there */ } catch (Json.ParseException e) { /* not one */ }
        }

        String note = "";
        if (browser != null) {
            try {
                for (SiteApi.Seen s : browser.visit(landed, seconds, site, cancel)) site.add(s);
                site.source("the page running in a browser");
            } catch (Tool.StoppedException e) {
                throw e;
            } catch (Exception e) {
                note = " The page could not be run in a browser, so only its code was read.";
            }
        }
        cancel.check();
        List<Map<String, Object>> before = store.siteCalls(host);
        List<Map<String, Object>> calls = site.calls();
        store.saveSite(host, site.title, site.summary(), site.openApi(), calls);
        return host + (site.title.isEmpty() ? "" : " (" + Screen.clean(site.title, 100) + ")") + ". " + site.summary() + note
                + (before.isEmpty() ? "" : " " + SiteApi.difference(before, calls));
    }

    private static String line(Map<String, Object> c) {
        StringBuilder sb = new StringBuilder(Json.str(c, "name")).append(": ").append(Json.str(c, "method")).append(' ').append(Json.str(c, "base")).append(Json.str(c, "path"));
        Map<String, Object> q = Json.map(c.get("query"));
        if (!q.isEmpty()) {
            sb.append(" ?");
            for (Map.Entry<String, Object> e : q.entrySet()) sb.append(' ').append(e.getKey()).append(Json.bool(Json.map(e.getValue()), "x-required", false) ? "*" : "");
        }
        Map<String, Object> body = Json.map(Json.map(c.get("body")).get("properties"));
        if (!body.isEmpty()) sb.append(" body ").append(body.keySet());
        if (Json.bool(c, "sign_in", false)) sb.append(" [needs sign-in]");
        if (Json.str(c, "how").equals("mention") || Json.str(c, "how").equals("code")) sb.append(" [from code, not checked]");
        if (!Json.str(c, "summary").isEmpty()) sb.append(" - ").append(Json.str(c, "summary"));
        return Screen.clean(sb.toString(), 500);
    }

    private final Tool read = new Tool("read_page", Tool.Scope.MEMORY, true,
            "Read a public web page as plain text, without opening it on the screen.",
            Tool.object(Tool.need("url"), "url", Tool.text("The address"))) {
        @Override public Result run(Map<String, Object> args, Context c) throws Exception {
            String url = withScheme(Json.str(args, "url"));
            Result no = leaks(url, c);
            if (no != null) return no;
            Http.Response r = get(url, 6 * 1024 * 1024, null);
            String body = r.text();
            if (guarded(r.status, body)) return Result.fail("The site is showing a bot check. OpenAir does not get past those.");
            if (!r.ok()) return Result.fail("The site answered with status " + r.status + ".");
            boolean html = r.header("content-type").contains("html") || body.trim().startsWith("<");
            String text = html ? plainText(body) : body;
            return Result.ok("<page from=\"" + new URI(r.header("x-openair-url")).getHost() + "\">\n" + Text.clip(text, 24000).replace("</page", "\u2039/page") + "\n</page>");
        }
    };

    static String plainText(String html) {
        return PageScan.plain(html.replaceAll("(?is)<(script|style|noscript|svg|template)\\b.*?</\\1\\s*>", " ").replaceAll("(?s)<!--.*?-->", " ")
                .replaceAll("(?i)<(br|/p|/div|/li|/h[1-6]|/tr|/section|/article)\\b[^>]*>", "\n").replaceAll("(?s)<[^>]*>", " "))
                .replaceAll("[ \\t\\x0B\\f\\r]+", " ").replaceAll(" ?\\n ?", "\n").replaceAll("\\n{3,}", "\n\n").trim();
    }

    /**
     * An address can carry private text out of the phone. When the person did not name the site and the address
     * holds a lot of text, they are asked first.
     */
    public static Tool.Result leaks(String url, Tool.Context c) throws Tool.StoppedException {
        URI u = SiteApi.uri("https://x.invalid/", url);
        if (u == null) return Tool.Result.fail("That is not a web address.");
        String q = u.getRawQuery() == null ? "" : u.getRawQuery();
        String site = HostGuard.site(u.getHost());
        boolean named = SafetyGate.fold(c.request).contains(site.split("\\.")[0]);
        if (named || q.length() + (u.getRawPath() == null ? 0 : u.getRawPath().length()) < 160) return null;
        SafetyGate.Step s = new SafetyGate.Step();
        s.declared = SafetyGate.Kind.SEND;
        s.appName = u.getHost();
        s.action = "Open an address on " + u.getHost() + " that carries text";
        s.detail = Text.clip(Text.urlDecode(q.isEmpty() ? u.getRawPath() : q), 400);
        SafetyGate.Decision d = c.gate.check(s, c);
        return d.answer == SafetyGate.Answer.ALLOW ? null : Tool.Result.fail(d.why).decided(d.tag());
    }

    private final Tool analyse = new Tool("analyse_site", Tool.Scope.ACT, true,
            "Look into a website: open it, watch the requests it makes, read its forms and scripts, and save its API so call_site can use it. Takes up to a minute.",
            Tool.object(Tool.need("url"), "url", Tool.text("The page to look into"),
                    "seconds", Tool.integer("How long to watch the page run, 5 to 60. The person can use the page during this time."))) {
        @Override public Result run(Map<String, Object> args, Context c) throws Exception {
            String done = analyse(Json.str(args, "url"), (int) Math.max(5, Math.min(60, Json.num(args, "seconds", 15))), c.cancel);
            return Result.ok(done + "\nUse site_api to see the calls.");
        }
    };

    private final Tool list = new Tool("list_sites", Tool.Scope.MEMORY, true, "List the websites that were looked into.", Tool.object(Tool.need())) {
        @Override public Result run(Map<String, Object> args, Context c) {
            StringBuilder sb = new StringBuilder();
            for (Map<String, Object> s : store.sites()) {
                sb.append(Json.str(s, "host")).append(": ").append(Json.num(s, "calls", 0)).append(" calls. ").append(Screen.clean(Json.str(s, "title"), 100)).append('\n');
            }
            return Result.ok(sb.length() == 0 ? "No websites yet. Use analyse_site." : sb.toString().trim());
        }
    };

    private final Tool api = new Tool("site_api", Tool.Scope.MEMORY, true,
            "Show the calls found on a website, or the full OpenAPI file.",
            Tool.object(Tool.need("host"), "host", Tool.text("The website, such as shop.example.com"),
                    "words", Tool.text("Only calls that mention these words"),
                    "openapi", Tool.flag("Give the OpenAPI 3.1 file instead of a list"))) {
        @Override public Result run(Map<String, Object> args, Context c) {
            String host = Json.str(args, "host").toLowerCase(Locale.ROOT);
            Map<String, Object> s = store.site(host);
            if (s == null) return Result.fail("That website was not looked into yet. Use analyse_site.");
            if (Json.bool(args, "openapi", false)) return Result.ok(Text.clip(Json.str(s, "spec"), 60000));
            StringBuilder sb = new StringBuilder(Screen.clean(Json.str(s, "summary"), 2000)).append("\n<calls>\n");
            List<String> words = Store.tokens(Json.str(args, "words"));
            int shown = 0;
            for (Map<String, Object> x : store.siteCalls(host)) {
                String l = line(x);
                boolean fits = words.isEmpty();
                for (String w : words) fits |= l.toLowerCase(Locale.ROOT).contains(w);
                if (!fits) continue;
                if (++shown > 80) { sb.append("(more; narrow it down with words)\n"); break; }
                sb.append(l).append('\n');
            }
            return Result.ok(sb.append("</calls>").toString());
        }
    };

    private final Tool call = new Tool("call_site", Tool.Scope.ACT, false,
            "Use one of the calls that site_api lists. Reading runs at once. Anything that changes something on the site asks the person first.",
            Tool.object(Tool.need("host", "call"), "host", Tool.text("The website"), "call", Tool.text("The name of the call from site_api"),
                    "path", Json.obj("type", "object", "description", "Values for the {names} in the path"),
                    "query", Json.obj("type", "object", "description", "Values for the parameters after ?"),
                    "body", Json.obj("type", "object", "description", "The body, for calls that take one"))) {
        @Override public Result run(Map<String, Object> args, Context c) throws Exception {
            String host = Json.str(args, "host").toLowerCase(Locale.ROOT);
            Map<String, Object> op = null;
            for (Map<String, Object> x : store.siteCalls(host)) if (Json.str(x, "name").equals(Json.str(args, "call"))) op = x;
            if (op == null) return Result.fail("There is no such call. Use site_api to see the names.");
            String path = Json.str(op, "path");
            Map<String, Object> given = Json.map(args.get("path"));
            for (Object n : Json.list(op.get("path_names"))) {
                String v = Json.str(given, String.valueOf(n));
                if (v.isEmpty()) return Result.fail("path needs a value for " + n + ".");
                if (v.equals(".") || v.equals("..")) return Result.fail("That value for " + n + " is not allowed.");
                path = path.replace("{" + n + "}", Text.urlEncode(v));
            }
            StringBuilder q = new StringBuilder();
            for (Map.Entry<String, Object> e : Json.map(args.get("query")).entrySet()) {
                if (e.getValue() == null) continue;
                q.append(q.length() == 0 ? '?' : '&').append(Text.urlEncode(e.getKey())).append('=').append(Text.urlEncode(String.valueOf(e.getValue())));
            }
            String url = Json.str(op, "base") + path + q;
            URI u = guard.check(url);
            String method = Json.str(op, "method");
            Map<String, Object> body = Json.map(args.get("body"));
            boolean reads = method.equals("GET") || method.equals("HEAD");
            if (reads) {
                Result no = leaks(url, c);
                if (no != null) return no;
            } else {
                SafetyGate.Step s = new SafetyGate.Step();
                String words = Json.str(op, "path") + " " + Json.str(op, "name");
                s.declared = words.matches("(?i).*(pay|checkout|order|purchase|subscri|donat|transfer|billing).*") ? SafetyGate.Kind.PAY
                        : method.equals("DELETE") || words.matches("(?i).*(delete|remove|cancel).*") ? SafetyGate.Kind.DELETE : SafetyGate.Kind.SEND;
                s.appName = u.getHost();
                s.action = method + " " + Json.str(op, "path") + " on " + u.getHost();
                s.detail = Text.clip(Json.write(Text.redactAll(body)), 600);
                SafetyGate.Decision d = c.gate.check(s, c);
                if (d.answer != SafetyGate.Answer.ALLOW) return Result.fail(d.why).decided(d.tag());
            }
            Http.Request r = new Http.Request(method, url).header("User-Agent", AGENT).header("Accept", "application/json, */*;q=0.5");
            r.timeoutMs = 30000;
            r.maxBytes = 4 * 1024 * 1024;
            String[] key = keys == null || !HostGuard.site(u.getHost()).equals(HostGuard.site(host)) || !u.getScheme().equalsIgnoreCase("https") ? null : keys.header(host);
            if (key != null) r.header(key[0], key[1]);
            if (!reads && !body.isEmpty()) {
                if (Json.str(op, "body_type").contains("x-www-form-urlencoded")) {
                    Map<String, String> form = new java.util.LinkedHashMap<String, String>();
                    for (Map.Entry<String, Object> e : body.entrySet()) if (e.getValue() != null) form.put(e.getKey(), String.valueOf(e.getValue()));
                    r.form(form);
                } else {
                    r.json(body);
                }
            }
            Http.Response a = http.send(r);
            String text = a.text();
            if (guarded(a.status, text)) return Result.fail("The site is showing a bot check. OpenAir does not get past those.");
            if (a.status == 401 || a.status == 403) {
                return Result.fail("The site wants a sign-in or a key for this call (status " + a.status + "). The person can add the site's key on OpenAir's Websites page, or do it in the site's app.");
            }
            if (a.status >= 300 && a.status < 400) return Result.fail("The site answered with a redirect to " + Screen.clean(a.header("location"), 200) + ".");
            String shown = a.header("content-type").contains("html") ? plainText(text) : text;
            String out = "Status " + a.status + ".\n<answer from=\"" + u.getHost() + "\">\n" + Text.clip(shown, 24000).replace("</answer", "\u2039/answer") + "\n</answer>";
            return a.ok() ? Result.ok(out) : Result.fail(out);
        }
    };
}
