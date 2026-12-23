package com.timidlly.openair;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.provider.Settings;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import com.timidlly.openair.core.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The app's own window: setup, memory, websites, agents and settings. Its pages come from the app itself, never the internet. */
public final class MainActivity extends Activity {
    private static final String HOST = "appassets.androidplatform.net"; // Google keeps this name for pages inside an app.
    private static final String CSP = "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; font-src 'self'; img-src 'self' data:; base-uri 'none'; form-action 'none'";
    private WebView web;
    private String toSave;

    @SuppressLint("SetJavaScriptEnabled")
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        web = new WebView(this);
        web.setBackgroundColor(getColor(R.color.bg));
        FrameLayout root = new FrameLayout(this);
        root.addView(web);
        root.setBackgroundColor(getColor(R.color.bg));
        setContentView(root);
        getWindow().setDecorFitsSystemWindows(false);
        root.setOnApplyWindowInsetsListener((v, in) -> {
            android.graphics.Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime() | WindowInsets.Type.displayCutout());
            root.setPadding(i.left, i.top, i.right, i.bottom);
            return WindowInsets.CONSUMED;
        });
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        web.addJavascriptInterface(new Bridge(), "Phone");
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return true; }
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) { return asset(r.getUrl()); }
        });
        web.loadUrl("https://" + HOST + "/index.html");
        if (Build.VERSION.SDK_INT >= 33) getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::back);
    }

    @SuppressLint("GestureBackNavigation")
    @SuppressWarnings("deprecation") // Only phones before Android 13 still call this.
    @Override public void onBackPressed() { back(); }

    private void back() { web.evaluateJavascript("goBack()", r -> { if (!"true".equals(r)) moveTaskToBack(true); }); }

    private WebResourceResponse asset(Uri u) {
        String path = u.getPath() == null ? "" : u.getPath().substring(1);
        Map<String, String> headers = new HashMap<>();
        headers.put("Content-Security-Policy", CSP);
        headers.put("X-Content-Type-Options", "nosniff");
        if (HOST.equals(u.getHost()) && path.matches("[a-z0-9-]+\\.(html|js|css|woff2)")) {
            try {
                InputStream in = getAssets().open("ui/" + path);
                String type = path.endsWith(".html") ? "text/html" : path.endsWith(".js") ? "text/javascript" : path.endsWith(".css") ? "text/css" : "font/woff2";
                return new WebResourceResponse(type, path.endsWith("woff2") ? null : "utf-8", 200, "OK", headers, in);
            } catch (IOException e) { /* not found */ }
        }
        return new WebResourceResponse("text/plain", "utf-8", 404, "Not found", headers, new ByteArrayInputStream(new byte[0]));
    }

    @Override protected void onResume() {
        super.onResume();
        App.the.runner.listener = this::refresh;
        refresh();
        if (Calls.wantsFace()) startActivity(new Intent(this, FaceActivity.class));
    }

    @Override protected void onPause() {
        super.onPause();
        App.the.runner.listener = null;
    }

    @Override protected void onDestroy() {
        web.destroy();
        super.onDestroy();
    }

    private void refresh() { web.evaluateJavascript("window.refresh&&refresh()", null); }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        super.onRequestPermissionsResult(code, names, results);
        // Android shows no question after a second no, so the app page is the only way left.
        for (int i = 0; i < names.length && i < results.length; i++) {
            if (results[i] != PackageManager.PERMISSION_GRANTED && !shouldShowRequestPermissionRationale(names[i]) && App.the.flag("asked_" + names[i], false)) { appPage(); break; }
        }
        for (String n : names) App.the.store.set("asked_" + n, "1");
        if (may(Manifest.permission.RECORD_AUDIO)) App.the.store.set("talk_in_sheet", "0");
        refresh();
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        String text = toSave;
        toSave = null;
        if (code != 7 || result != RESULT_OK || data == null || data.getData() == null || text == null) return;
        Uri to = data.getData();
        App.WORK.execute(() -> {
            String said = "Saved.";
            try (OutputStream out = getContentResolver().openOutputStream(to, "wt")) {
                if (out == null) throw new IOException();
                out.write(text.getBytes(Text.UTF8));
            } catch (IOException e) {
                said = "The file could not be saved.";
            }
            String s = said;
            App.MAIN.post(() -> web.evaluateJavascript("toast(" + Json.write(s) + ")", null));
        });
    }

    private void appPage() { go(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null))); }

    private void go(Intent i) {
        try {
            startActivity(i);
        } catch (ActivityNotFoundException | SecurityException e) {
            startActivity(new Intent(Settings.ACTION_SETTINGS));
        }
    }

    private void save(String name, String type, String text) {
        App.MAIN.post(() -> {
            toSave = text;
            try {
                startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type).putExtra(Intent.EXTRA_TITLE, name), 7);
            } catch (ActivityNotFoundException e) { toSave = null; }
        });
    }

    // ---- what the pages can ask for ----

    private static final class Wrong extends Exception { Wrong(String s) { super(s); } }

    private final class Bridge {
        @JavascriptInterface public void call(int id, String name, String json) {
            App.WORK.execute(() -> {
                Object out;
                try {
                    out = Json.obj("ok", true, "value", answer(name, Json.parseObject(json)));
                } catch (Wrong e) {
                    out = Json.obj("ok", false, "problem", e.getMessage());
                } catch (Exception e) {
                    out = Json.obj("ok", false, "problem", Text.clip(Text.redact(e.getMessage() == null ? "That did not work." : e.getMessage()), 300));
                }
                String js = "answered(" + id + "," + Json.write(out).replace("\u2028", " ").replace("\u2029", " ") + ")";
                App.MAIN.post(() -> { if (!isDestroyed()) web.evaluateJavascript(js, null); });
            });
        }
    }

    private static final Set<String> SETTINGS = new HashSet<>(Arrays.asList("brain", "mode", "ask_send", "ask_call", "ask_delete", "ask_accept", "ask_prompts", "ask_unknown", "ask_every", "touch_lock", "only_app", "always_talk", "talk_with", "voice_style",
            "gemini_voice", "fish_voice", "calls_phone", "calls_net", "calls_video", "chats_on", "calls_who", "calls_list", "calls_after", "calls_direct", "calls_direct_net", "calls_mute", "calls_written", "learn", "my_name", "about_me", "voice_language", "voice_here", "keep_listening", "hands_free", "careful", "claude_model", "gemini_model", "other_name", "other_url", "other_model", "google_client", "google_project", "relay_url", "agreed", "leaf_off", "glass"));
    private static final Set<String> KEYS = new HashSet<>(Arrays.asList("claude_key", "gemini_key", "fish_key", "other_key", "google_secret", "relay_key"));

    private boolean may(String permission) { return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED; }

    private Object answer(String name, Map<String, Object> a) throws Exception {
        App app = App.the;
        Store store = app.store;
        switch (name) {
            case "state": return state();
            case "set": {
                String k = Json.str(a, "name"), v = Json.str(a, "value").trim();
                if (!SETTINGS.contains(k)) throw new Wrong("There is no such setting.");
                if (k.equals("other_url")) {
                    String bad = v.isEmpty() ? null : McpClient.badAddress(v);
                    if (bad != null) throw new Wrong(bad);
                }
                store.set(k, v);
                app.loadRules();
                app.forgetSignIn();
                if (k.equals("glass")) Leaf.turned();
                if (k.equals("leaf_off")) Leaf.visible(!v.equals("1"));
                return null;
            }
            case "key": {
                String k = Json.str(a, "name"), v = Json.str(a, "value").trim();
                if (!KEYS.contains(k)) throw new Wrong("There is no such key.");
                if (v.matches("(?s).*\\s.*")) throw new Wrong("A key has no spaces in it. Copy it again.");
                if (!app.vault.put(k, v)) throw new Wrong("Android could not keep the key safely, so it was not saved.");
                app.forgetSignIn();
                return null;
            }
            case "test": {
                String bad = Model.test(app.model());
                if (bad != null) throw new Wrong(bad);
                return null;
            }
            case "ask": {
                if (Hands.on == null) throw new Wrong("Switch on OpenAir in Accessibility first.");
                App.MAIN.post(() -> { moveTaskToBack(true); app.runner.ask(Json.str(a, "text"), false); });
                return null;
            }
            case "stop": app.runner.stop(); return null;

            case "fresh": app.runner.forget(); return null;
            case "tasks": return store.history(Json.num(a, "before", 0), 20);
            case "task": return store.task(Json.num(a, "id", 0), Json.num(a, "after", 0), 40);
            case "task_again": {
                if (Hands.on == null) throw new Wrong("Switch on OpenAir in Accessibility first.");
                Map<String, Object> t = store.task(Json.num(a, "id", 0), 0, 1);
                if (t == null) throw new Wrong("That task is no longer saved.");
                String plan = store.plan(Json.num(a, "id", 0));
                String go = Json.str(t, "request") + (plan.isEmpty() ? "" : "\n\nThis was started before and not finished. Look first, then go on where this list stopped:\n" + plan);
                App.MAIN.post(() -> { moveTaskToBack(true); app.runner.ask(go, false); });
                return null;
            }
            case "problems": return store.problems();
            case "problems_copy": {
                StringBuilder sb = new StringBuilder("OpenAir " + BuildConfig.VERSION_NAME + ", Android " + Build.VERSION.RELEASE + ", " + Build.MANUFACTURER + " " + Build.MODEL + "\n");
                java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ENGLISH);
                for (Map<String, Object> p : store.problems()) sb.append(f.format(new java.util.Date(Json.num(p, "at", 0)))).append("  ").append(Json.str(p, "kind")).append("  ").append(Json.str(p, "detail")).append('\n');
                App.MAIN.post(() -> getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("OpenAir", sb.toString())));
                return null;
            }
            case "problems_delete": store.deleteProblems(); return null;
            case "task_delete": store.deleteTask(Json.num(a, "id", 0)); return null;
            case "tasks_delete": store.deleteTasks(); return null;

            case "notes": {
                String w = Json.str(a, "words").trim();
                return w.isEmpty() ? store.notes(500) : store.search(w, 100);
            }
            case "note_add": {
                String t = Json.str(a, "title").trim(), b = Json.str(a, "body").trim();
                if (b.isEmpty()) throw new Wrong("Write what to remember.");
                store.addNote(Store.KINDS.contains(Json.str(a, "kind")) ? Json.str(a, "kind") : "fact", "", t.isEmpty() ? Text.clip(Text.oneLine(b), 40) : t, b, "you");
                return null;
            }
            case "note_edit": store.editNote(Json.num(a, "id", 0), Json.str(a, "title"), Json.str(a, "body")); return null;
            case "note_delete": store.deleteNote(Json.num(a, "id", 0)); return null;
            case "export": save("openair-memory.json", "application/json", Json.pretty(store.export())); return null;

            case "sites": return store.sites();
            case "site": {
                Map<String, Object> s = store.site(Json.str(a, "host"));
                if (s == null) throw new Wrong("That website is no longer saved.");
                Map<String, Object> out = new LinkedHashMap<>(s);
                out.remove("spec");
                out.put("calls", store.siteCalls(Json.str(a, "host")));
                out.put("key", app.vault.has("site:" + Json.str(a, "host")));
                return out;
            }
            case "site_analyse": return app.sites.analyse(Json.str(a, "url"), 20, new Tool.Cancel());
            case "site_key": {
                String host = Json.str(a, "host"), header = Json.str(a, "header").trim(), v = Json.str(a, "value").trim();
                if (v.isEmpty()) { app.vault.put("site:" + host, ""); return null; }
                if (!header.matches("[A-Za-z0-9-]{2,60}") || v.contains("\n")) throw new Wrong("That is not a header name and value.");
                app.vault.put("site:" + host, header + "\n" + v);
                return null;
            }
            case "site_export": {
                Map<String, Object> s = store.site(Json.str(a, "host"));
                if (s != null) save(Json.str(a, "host") + "-openapi.json", "application/json", Json.pretty(Json.parse(Json.str(s, "spec"))));
                return null;
            }
            case "site_delete": store.deleteSite(Json.str(a, "host")); app.vault.put("site:" + Json.str(a, "host"), ""); return null;

            case "agent_add": {
                Tool.Scope scope;
                try { scope = Tool.Scope.valueOf(Json.str(a, "scope", "ACT")); } catch (IllegalArgumentException e) { scope = Tool.Scope.MEMORY; }
                return store.addConnection(Json.str(a, "name"), scope, Json.bool(a, "main", false));
            }
            case "agent_main": store.setMain(Json.num(a, "id", 0)); return null;
            case "agent_delete": store.deleteConnection(Json.num(a, "id", 0)); return null;
            case "server": {
                store.set("mcp_on", Json.bool(a, "on", false) ? "1" : "0");
                store.set("mcp_wifi", Json.bool(a, "wifi", false) ? "1" : "0");
                if (Json.bool(a, "on", false)) app.startServer(); else app.stopServer();
                return app.serverState;
            }
            case "relay": {
                store.set("relay_on", Json.bool(a, "on", false) ? "1" : "0");
                if (Json.bool(a, "on", false)) app.startRelay(); else app.stopRelay();
                return app.relayState;
            }
            case "remote_add": {
                String n = Json.str(a, "name").trim().toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", "_"), url = Json.str(a, "url").trim();
                if (n.isEmpty() || n.length() > 20) throw new Wrong("Give it a short name, like rea.");
                String bad = McpClient.badAddress(url);
                if (bad != null) throw new Wrong(bad);
                McpClient c = new McpClient(app.http, n, url, Json.str(a, "key").trim());
                c.connect();
                int count = c.tools().size();
                app.vault.put("remote:" + n, Json.str(a, "key").trim());
                store.saveRemote(n, url);
                app.connectRemotes();
                return count;
            }
            case "remote_delete": store.deleteRemote(Json.str(a, "name")); app.vault.put("remote:" + Json.str(a, "name"), ""); app.connectRemotes(); return null;

            case "google_in": {
                GoogleSignIn.Attempt t = app.google().begin(token -> app.vault.put("google_refresh", token));
                App.MAIN.post(() -> go(new Intent(Intent.ACTION_VIEW, Uri.parse(t.browserAddress))));
                String bad = t.waitForIt(300000);
                app.forgetSignIn();
                if (bad != null) throw new Wrong(bad);
                store.set("brain", "google");
                return null;
            }
            case "google_out": app.vault.put("google_refresh", ""); app.forgetSignIn(); return null;

            case "allow": {
                String what = Json.str(a, "what");
                String[] p = what.equals("mic") ? new String[] {Manifest.permission.RECORD_AUDIO} : what.equals("contacts") ? new String[] {Manifest.permission.READ_CONTACTS}
                        : what.equals("calls") ? new String[] {Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.CALL_PHONE, Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CONTACTS}
                        : new String[] {Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR};
                App.MAIN.post(() -> requestPermissions(p, 2));
                return null;
            }
            case "page": {
                String p = Json.str(a, "page");
                App.MAIN.post(() -> {
                    switch (p) {
                        case "accessibility": go(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); break;
                        case "notifications": go(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); break;
                        case "assistant": go(new Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)); break;
                        case "defaults": go(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)); break;
                        case "battery": battery(); break;
                        case "claude": go(web("https://platform.claude.com/settings/keys")); break;
                        case "fish": go(web("https://fish.audio/")); break;
                        case "shizuku": {
                            Intent open = getPackageManager().getLaunchIntentForPackage(Shizuku.APP);
                            go(open != null ? open : web("https://play.google.com/store/apps/details?id=" + Shizuku.APP));
                            break;
                        }
                        case "developer": go(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)); break;
                        case "gemini": go(web("https://aistudio.google.com/apikey")); break;
                        default: appPage();
                    }
                });
                return null;
            }
            case "direct_ask":
                try { Shizuku.ask(); } catch (android.os.RemoteException | RuntimeException e) { throw new Wrong("Shizuku did not answer. Open it and see whether it is running."); }
                return null;
            case "direct_check": {
                String s = Direct.check();
                if (!s.equals("yes") && !s.equals("no")) throw new Wrong("The check did not work: " + Text.clip(s, 120));
                return s;
            }
            case "copy": {
                ClipData c = ClipData.newPlainText("OpenAir", Json.str(a, "text"));
                if (Json.bool(a, "secret", false)) {
                    PersistableBundle hidden = new PersistableBundle();
                    hidden.putBoolean(Build.VERSION.SDK_INT >= 33 ? ClipDescription.EXTRA_IS_SENSITIVE : "android.content.extra.IS_SENSITIVE", true);
                    c.getDescription().setExtras(hidden);
                }
                App.MAIN.post(() -> getSystemService(ClipboardManager.class).setPrimaryClip(c));
                return null;
            }
            case "licences":
                try (InputStream in = getAssets().open("licences.txt")) { return new String(Text.readAll(in, 200000), Text.UTF8); }
            case "say": app.voice.fresh(); app.voice.say(Voice.manner().equals("machine") ? "OpenAir is online. State your command." : "Good evening. OpenAir is ready. What would you like me to do?", null); return null;
            default: throw new Wrong("OpenAir does not know that.");
        }
    }

    private static Intent web(String url) { return new Intent(Intent.ACTION_VIEW, Uri.parse(url)); }

    @SuppressLint("BatteryLife") // It has to answer its button at any time, so this is what the exception is for.
    private void battery() {
        boolean already = getSystemService(android.os.PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
        go(already ? new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) : new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.fromParts("package", getPackageName(), null)));
    }

    private String secure(String name) {
        try {
            String s = Settings.Secure.getString(getContentResolver(), name);
            return s == null ? "" : s;
        } catch (SecurityException e) {
            return ""; // newer phones keep some of these to themselves
        }
    }

    private boolean assistant() {
        try {
            return getSystemService(android.app.role.RoleManager.class).isRoleHeld(android.app.role.RoleManager.ROLE_ASSISTANT) || secure("assistant").startsWith(getPackageName() + "/");
        } catch (RuntimeException e) {
            return false;
        }
    }

    private Map<String, Object> state() {
        App app = App.the;
        Map<String, Object> settings = new LinkedHashMap<>();
        for (String s : SETTINGS) settings.put(s, app.store.setting(s, s.startsWith("ask_") && !s.equals("ask_every") || s.equals("touch_lock") || s.equals("keep_listening") || s.equals("hands_free") || s.equals("glass") || s.equals("calls_direct") || s.equals("calls_direct_net") || s.equals("calls_written") || s.equals("learn") ? "1" : s.equals("mode") ? "DO" : s.equals("voice_style") ? "butler" : s.equals("calls_who") ? "list" : s.equals("calls_after") ? "15" : ""));
        List<Object> keys = new ArrayList<>();
        for (String k : KEYS) if (app.vault.has(k)) keys.add(k);
        if (app.vault.has("google_refresh")) keys.add("google_refresh");
        List<Map<String, Object>> apps = new ArrayList<>();
        PackageManager pm = getPackageManager();
        for (android.content.pm.ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
            if (!r.activityInfo.packageName.equals(getPackageName())) apps.add(Json.obj("id", r.activityInfo.packageName, "name", r.loadLabel(pm).toString()));
        }
        Collections.sort(apps, (x, y) -> Json.str(x, "name").compareToIgnoreCase(Json.str(y, "name")));
        String listeners = String.valueOf(Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners"));
        return Json.obj("testing", BuildConfig.TESTING, "glass", Glass.level(MainActivity.this) != Glass.SOLID, "switched_on", secure(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).contains(getPackageName() + "/"),
                // Android's own floating accessibility button for OpenAir. Touching that one switches OpenAir off.
                "shortcut", (secure("accessibility_button_targets") + secure("accessibility_shortcut_target_service")).contains(getPackageName() + "/"),
                "assistant", assistant(), "battery", getSystemService(android.os.PowerManager.class).isIgnoringBatteryOptimizations(getPackageName()), "maker", Build.MANUFACTURER,
                "mixed", Voice.mixedByDefault(), "broken", new ArrayList<Object>(app.vault.broken()), "going_on", app.runner.goingOnFrom(), "version", BuildConfig.VERSION_NAME, "android", Build.VERSION.SDK_INT, "hands", Hands.on != null,
                "notices", Notices.on != null || listeners.contains(getPackageName() + "/"), "mic", may(Manifest.permission.RECORD_AUDIO), "contacts", may(Manifest.permission.READ_CONTACTS),
                "calendar", may(Manifest.permission.READ_CALENDAR), "answer", may(Manifest.permission.ANSWER_PHONE_CALLS) && may(Manifest.permission.CALL_PHONE), "calls_with", CallEars.with(), "direct", Direct.state(), "direct_last", app.store.setting("direct_last", ""), "speaks", Voice.with(), "settings", settings, "keys", keys, "busy", app.runner.busy(), "server", app.serverState,
                "server_on", app.flag("mcp_on", false), "wifi", app.flag("mcp_wifi", false), "addresses", new ArrayList<Object>(App.ownAddresses()), "port", App.PORT,
                "agent_here", app.requests.agentHere(), "relay", app.relayState, "relay_on", app.flag("relay_on", false), "agents", app.store.connections(), "remotes", app.store.remotes(),
                "tools", app.box.all().size(), "apps", apps, "voices", new ArrayList<Object>(Arrays.asList(GeminiVoice.VOICES)),
                "claude_default", Model.Claude.DEFAULT, "gemini_default", Model.Gemini.DEFAULT);
    }
}
