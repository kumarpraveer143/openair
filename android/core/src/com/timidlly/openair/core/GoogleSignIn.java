package com.timidlly.openair.core;

import java.io.IOException;
import java.net.InetAddress;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Sign in with Google for the Gemini API, with a "Desktop app" client that the person makes in their own
 * Google Cloud project, as Google's Gemini OAuth guide describes. The browser comes back to this phone.
 */
public final class GoogleSignIn {
    /** The one permission Google's guide uses for the Gemini API. It gives no access to mail, files or contacts. */
    public static final String SCOPE = "https://www.googleapis.com/auth/generative-language.retriever";
    public static final String AUTH = "https://accounts.google.com/o/oauth2/v2/auth";
    public static final String TOKEN = "https://oauth2.googleapis.com/token";

    public interface Keep { void save(String refreshToken); }

    private final Http http;
    private final String clientId, clientSecret, project;
    private final Store.Clock clock;
    private String access = "";
    private long until;
    private volatile String refresh;

    public GoogleSignIn(Http http, String clientId, String clientSecret, String project, String refresh, Store.Clock clock) {
        this.http = http;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.project = project;
        this.refresh = refresh;
        this.clock = clock;
    }

    /** Opens the way back, and gives the address to open in the browser. */
    public final class Attempt {
        private final String verifier = Text.random(48);
        private final String state = Text.random(24);
        private final Keep keep;
        private String problem;
        private boolean done;
        private final HttpServer server;
        public final String browserAddress;
        private final String back;

        Attempt(Keep keep) throws IOException {
            this.keep = keep;
            server = new HttpServer(new HttpServer.Handler() {
                @Override public HttpServer.Answer handle(HttpServer.Call c) { return returned(c); }
            });
            back = "http://127.0.0.1:" + server.start((InetAddress) null, 0);
            Map<String, String> q = new LinkedHashMap<String, String>();
            q.put("client_id", clientId);
            q.put("redirect_uri", back);
            q.put("response_type", "code");
            q.put("scope", SCOPE);
            q.put("state", state);
            q.put("code_challenge", java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(Text.sha256(verifier.getBytes(Text.UTF8))));
            q.put("code_challenge_method", "S256");
            q.put("access_type", "offline");
            q.put("prompt", "consent");
            StringBuilder sb = new StringBuilder(AUTH).append('?');
            for (Map.Entry<String, String> e : q.entrySet()) sb.append(e.getKey()).append('=').append(Text.urlEncode(e.getValue())).append('&');
            browserAddress = sb.substring(0, sb.length() - 1);
        }

        private HttpServer.Answer returned(HttpServer.Call c) {
            if (!c.path.equals("/")) return HttpServer.Answer.text(404, "Not found");
            Map<String, String> q = new LinkedHashMap<String, String>();
            for (String p : c.query.split("&")) {
                int eq = p.indexOf('=');
                if (eq > 0) q.put(p.substring(0, eq), Text.urlDecode(p.substring(eq + 1)));
            }
            // Someone else's answer must not end this attempt, so a wrong state is only turned away.
            if (!state.equals(q.get("state"))) return HttpServer.Answer.text(400, "This sign-in does not belong to OpenAir.");
            String why = null;
            if (q.get("code") == null) {
                why = "access_denied".equals(q.get("error")) ? "You did not allow it." : "Google did not finish the sign-in.";
            } else {
                Map<String, String> f = base();
                f.put("grant_type", "authorization_code");
                f.put("code", q.get("code"));
                f.put("code_verifier", verifier);
                f.put("redirect_uri", back);
                try {
                    Map<String, Object> t = token(f);
                    if (Json.str(t, "refresh_token").isEmpty()) why = "Google gave no lasting sign-in. Try again.";
                    else { refresh = Json.str(t, "refresh_token"); keep.save(refresh); }
                } catch (IOException e) {
                    why = e.getMessage();
                }
            }
            synchronized (this) { problem = why; done = true; notifyAll(); }
            return HttpServer.Answer.html(200, "<!doctype html><meta name=viewport content=\"width=device-width\"><body style=\"font:18px sans-serif;padding:32px\">"
                    + (why == null ? "You're signed in. Go back to OpenAir." : "That did not work. Go back to OpenAir to try again."));
        }

        /** Waits for the browser. Null when it worked, otherwise why not. */
        public String waitForIt(long ms) throws InterruptedException {
            long end = System.currentTimeMillis() + ms;
            synchronized (this) {
                while (!done && System.currentTimeMillis() < end) wait(Math.max(1, end - System.currentTimeMillis()));
            }
            Thread.sleep(300);
            server.stop();
            return done ? problem : "The sign-in took too long. Try again.";
        }
    }

    public Attempt begin(Keep keep) throws IOException {
        if (Text.blank(clientId)) throw new IOException("Add your Google client ID first.");
        return new Attempt(keep);
    }

    private Map<String, String> base() {
        Map<String, String> f = new LinkedHashMap<String, String>();
        f.put("client_id", clientId);
        if (!Text.blank(clientSecret)) f.put("client_secret", clientSecret);
        return f;
    }

    private Map<String, Object> token(Map<String, String> form) throws IOException {
        Http.Response r = http.send(new Http.Request("POST", TOKEN).form(form));
        Map<String, Object> t;
        try {
            t = Json.parseObject(r.text());
        } catch (Json.ParseException e) {
            throw new IOException("Google sent an answer OpenAir could not read.");
        }
        if (!r.ok()) {
            throw new IOException(Json.str(t, "error").equals("invalid_grant") ? "The Google sign-in has ended. Sign in again in Settings."
                    : "Google refused the sign-in: " + Text.clip(Text.redact(Json.str(t, "error_description", Json.str(t, "error"))), 160));
        }
        synchronized (this) {
            access = Json.str(t, "access_token");
            until = clock.now() + (Json.num(t, "expires_in", 0) - 60) * 1000;
        }
        return t;
    }

    public Model.Auth auth() {
        return new Model.Auth() {
            @Override public void sign(Http.Request q) throws IOException {
                String now;
                synchronized (GoogleSignIn.this) { now = clock.now() < until ? access : ""; }
                if (now.isEmpty()) {
                    if (Text.blank(refresh)) throw new IOException("Sign in with Google first.");
                    Map<String, String> f = base();
                    f.put("grant_type", "refresh_token");
                    f.put("refresh_token", refresh);
                    token(f);
                    synchronized (GoogleSignIn.this) { now = access; }
                }
                q.header("Authorization", "Bearer " + now);
                if (!Text.blank(project)) q.header("x-goog-user-project", project);
            }
        };
    }
}
