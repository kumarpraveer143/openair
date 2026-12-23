package com.timidlly.openair;

import android.app.Application;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.timidlly.openair.core.*;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Puts the parts together. There is one of each for the whole app. */
public final class App extends Application {
    static App the;
    static final Handler MAIN = new Handler(Looper.getMainLooper());
    static final ExecutorService WORK = Executors.newCachedThreadPool();
    static final int PORT = 8765;

    final Http http = new Http.Live();
    final Store.Clock clock = System::currentTimeMillis;
    final HostGuard guard = new HostGuard(HostGuard.DNS);
    final SafetyGate.Rules rules = new SafetyGate.Rules();
    final Requests requests = new Requests(clock);
    Vault vault;
    Store store;
    SafetyGate gate;
    ScreenTools screen;
    SiteTools sites;
    ToolBox box;
    AgentAccess access;
    McpServer mcp;
    Runner runner;
    Voice voice;
    private HttpServer server;
    private Relay relay;
    volatile String serverState = "off", relayState = "off";

    @Override public void onCreate() {
        super.onCreate();
        the = this;
        store = new Store(new AndroidDb(this), clock);
        keepCrashes();
        vault = new Vault(this, store);
        voice = new Voice(this);
        loadRules();
        gate = new SafetyGate(rules, new Confirm(), getPackageName());
        ScreenDriver hands = new Hands.Driver();
        screen = new ScreenTools(hands, (app, name) -> store.appNotes(app));
        sites = new SiteTools(store, http, guard, new SiteActivity.Watch(), host -> {
            String s = vault.get("site:" + host);
            int nl = s.indexOf('\n');
            return nl < 0 ? null : new String[] {s.substring(0, nl), s.substring(nl + 1)};
        });
        rebuildTools(new ArrayList<>());
        runner = new Runner(this);
        Calls.watch(this);
        WORK.execute(() -> {
            store.closeLeftovers();
            connectRemotes();
            if (flag("mcp_on", false)) startServer();
            if (flag("relay_on", false)) startRelay();
        });
    }

    /** Writes down where it crashed, for the problem list. Android then ends the app as usual. */
    private void keepCrashes() {
        Thread.UncaughtExceptionHandler usual = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try { store.addProblem("crash", Store.where(e)); } catch (Throwable x) { /* nothing more to do */ }
            if (usual != null) usual.uncaughtException(t, e);
        });
    }

    boolean flag(String name, boolean fallback) { return store.setting(name, fallback ? "1" : "0").equals("1"); }

    void loadRules() {
        rules.testing = BuildConfig.TESTING;
        rules.askSend = flag("ask_send", true);
        rules.askCall = flag("ask_call", true);
        rules.askDelete = flag("ask_delete", true);
        rules.askAccept = flag("ask_accept", true);
        rules.askEveryStep = flag("ask_every", false);
        rules.askPrompts = flag("ask_prompts", true);
        rules.askUnknown = flag("ask_unknown", true);
        rules.onlyApp = store.setting("only_app", "");
        try {
            rules.mode = SafetyGate.Mode.valueOf(store.setting("mode", "DO"));
        } catch (IllegalArgumentException e) {
            rules.mode = SafetyGate.Mode.DO;
        }
    }

    // ---- tools ----

    private void rebuildTools(List<Tool> remote) {
        ToolBox b = new ToolBox();
        b.addAll(screen.tools()).addAll(new PhoneTools(this).tools()).addAll(new Notices.Tools().list()).add(Calls.TOOL).addAll(new MemoryTools(store).tools()).addAll(sites.tools())
                .add(new PlanTool(Leaf::plan)).add(new AskTool(new Confirm()));
        for (Tool t : remote) if (b.get(t.name) == null && b.all().size() < 120) b.add(t);
        box = b;
        access = new AgentAccess(store, b, gate, requests, (text, caller) -> runner.startFor(text, caller), (agent, step, working) -> Leaf.agent(agent, step, working),
                clock, BuildConfig.VERSION_NAME);
        McpServer m = new McpServer(access);
        m.allowHosts(ownAddresses());
        mcp = m;
    }

    /** Asks each added MCP server, such as REA, for its tools. Returns what went wrong, if anything. */
    synchronized String connectRemotes() {
        List<Tool> all = new ArrayList<>();
        StringBuilder problems = new StringBuilder();
        for (Map<String, Object> r : store.remotes()) {
            String name = Json.str(r, "name");
            try {
                McpClient c = new McpClient(http, name, Json.str(r, "url"), vault.get("remote:" + name));
                c.connect();
                all.addAll(c.tools());
            } catch (Exception e) {
                problems.append(name).append(": ").append(Text.redact(String.valueOf(e.getMessage()))).append(' ');
            }
        }
        rebuildTools(all);
        return problems.toString().trim();
    }

    // ---- letting other agents in ----

    synchronized void startServer() {
        stopServer();
        boolean wifi = flag("mcp_wifi", false);
        HttpServer s = new HttpServer(call -> mcp.handle(call));
        try {
            mcp.allowHosts(ownAddresses());
            s.start(wifi ? InetAddress.getByName("0.0.0.0") : null, PORT);
            server = s;
            serverState = "on";
        } catch (Exception e) {
            serverState = "OpenAir could not open port " + PORT + ". Another app may be using it.";
        }
        Leaf.changed();
    }

    synchronized void stopServer() {
        if (server != null) server.stop();
        server = null;
        serverState = "off";
    }

    static List<String> ownAddresses() {
        List<String> out = new ArrayList<>();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback()) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses())) if (a instanceof Inet4Address && a.isSiteLocalAddress()) out.add(a.getHostAddress());
            }
        } catch (Exception e) { /* no network */ }
        return out;
    }

    synchronized void startRelay() {
        stopRelay();
        String url = store.setting("relay_url", "");
        if (!url.startsWith("https://")) { relayState = "The relay needs an address that starts with https://."; return; }
        relayState = "connecting";
        relay = new Relay(http, url, vault.get("relay_key"), call -> mcp.handle(call), (ok, problem) -> {
            relayState = ok ? "on" : problem;
            Leaf.changed();
        });
        relay.start();
    }

    synchronized void stopRelay() {
        if (relay != null) relay.stop();
        relay = null;
        relayState = "off";
    }

    // ---- the AI model ----

    /** claude, gemini, google, other, agent, or empty when nothing is chosen. */
    String brain() { return store.setting("brain", ""); }

    GoogleSignIn google() {
        return new GoogleSignIn(http, store.setting("google_client", ""), vault.get("google_secret"), store.setting("google_project", ""), vault.get("google_refresh"), clock);
    }

    private GoogleSignIn signedIn;

    synchronized Model.Auth geminiAuth() {
        if (!brain().equals("google")) return Model.Gemini.key(vault.get("gemini_key"));
        if (signedIn == null) signedIn = google();
        return signedIn.auth();
    }

    synchronized void forgetSignIn() { signedIn = null; }

    static final String GEMINI = "https://generativelanguage.googleapis.com";

    /** Everything that makes one model different from another, so a conversation only goes on with the same one. */
    String modelKey() {
        return brain() + '|' + store.setting("claude_model", "") + '|' + store.setting("gemini_model", "") + '|' + store.setting("other_url", "") + '|' + store.setting("other_model", "")
                + '|' + store.setting("mode", "DO") + '|' + store.setting("only_app", "") + '|' + flag("careful", false);
    }

    private void readable(String key, String what) throws Model.Problem {
        if (vault.broken(key)) throw new Model.Problem("Your " + what + " is still saved, but this phone can no longer open it. Please enter it again in OpenAir's Settings.", false, "key");
    }

    /** The chosen model, or a Problem that says what is missing. */
    Model model() throws Model.Problem {
        Model m = chosen();
        m.quick = !flag("careful", false);
        return m;
    }

    private Model chosen() throws Model.Problem {
        switch (brain()) {
            case "claude":
                readable("claude_key", "Claude key");
                if (!vault.has("claude_key")) throw new Model.Problem("Add your Claude key in OpenAir's Settings first.", false);
                return new Model.Claude(http, Model.Claude.key(vault.get("claude_key")), "https://api.anthropic.com", store.setting("claude_model", Model.Claude.DEFAULT));
            case "gemini":
                readable("gemini_key", "Gemini key");
                if (!vault.has("gemini_key")) throw new Model.Problem("Add your Gemini key in OpenAir's Settings first.", false);
                return new Model.Gemini(http, geminiAuth(), GEMINI, store.setting("gemini_model", Model.Gemini.DEFAULT));
            case "google":
                readable("google_refresh", "Google sign-in");
                if (!vault.has("google_refresh")) throw new Model.Problem("Sign in with Google in OpenAir's Settings first.", false);
                return new Model.Gemini(http, geminiAuth(), GEMINI, store.setting("gemini_model", Model.Gemini.DEFAULT));
            case "other":
                String url = store.setting("other_url", "");
                String bad = McpClient.badAddress(url);
                if (bad != null) throw new Model.Problem("The AI service's address is not right. " + bad, false);
                return new Model.Chat(http, Model.Chat.key(vault.get("other_key")), url, store.setting("other_model", ""), store.setting("other_name", "The AI service"));
            default:
                throw new Model.Problem("Choose what does the thinking first: open OpenAir and set up Claude, Gemini or your own agent.", false);
        }
    }

    static String appName(Context c, String pkg) {
        try {
            return c.getPackageManager().getApplicationLabel(c.getPackageManager().getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) {
            return pkg;
        }
    }
}
