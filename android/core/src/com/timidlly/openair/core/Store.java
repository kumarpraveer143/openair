package com.timidlly.openair.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Everything OpenAir remembers, in one SQLite file. Keys are in it only encrypted; see Vault in the app. */
public final class Store {
    public static final int VERSION = 2;
    public static final String FILE = "openair.db";

    private static final String PROBLEMS = "CREATE TABLE problems (id INTEGER PRIMARY KEY AUTOINCREMENT, at INTEGER NOT NULL, kind TEXT NOT NULL, detail TEXT NOT NULL)";

    /** Keys and sign-ins, already encrypted by the app with a key from Android's Keystore. They never come in here readable. */
    private static final String SEALED = "CREATE TABLE sealed (name TEXT PRIMARY KEY, value TEXT NOT NULL)";

    /** Makes the database from nothing. Each later version adds an array to UPGRADES. */
    public static final String[] CREATE = {
        "CREATE TABLE tasks (id INTEGER PRIMARY KEY AUTOINCREMENT, request TEXT NOT NULL, caller TEXT NOT NULL,"
            + " state TEXT NOT NULL CHECK (state IN ('queued','running','done','failed','stopped')),"
            + " result TEXT NOT NULL DEFAULT '', started INTEGER NOT NULL, ended INTEGER,"
            + " plan TEXT NOT NULL DEFAULT '', plan_done INTEGER NOT NULL DEFAULT 0)",
        "CREATE INDEX tasks_started ON tasks (started DESC)",
        "CREATE TABLE steps (id INTEGER PRIMARY KEY AUTOINCREMENT, task INTEGER NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,"
            + " at INTEGER NOT NULL, tool TEXT NOT NULL, args TEXT NOT NULL, result TEXT NOT NULL, decision TEXT NOT NULL DEFAULT '', ok INTEGER NOT NULL)",
        "CREATE INDEX steps_task ON steps (task, id)",
        "CREATE TABLE notes (id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, app TEXT NOT NULL DEFAULT '', title TEXT NOT NULL,"
            + " body TEXT NOT NULL, source TEXT NOT NULL, created INTEGER NOT NULL, updated INTEGER NOT NULL)",
        "CREATE INDEX notes_app ON notes (kind, app)",
        "CREATE VIRTUAL TABLE notes_fts USING fts4(content=\"notes\", title, body, tokenize=unicode61)",
        "CREATE TRIGGER notes_bu BEFORE UPDATE ON notes BEGIN DELETE FROM notes_fts WHERE docid = old.id; END",
        "CREATE TRIGGER notes_bd BEFORE DELETE ON notes BEGIN DELETE FROM notes_fts WHERE docid = old.id; END",
        "CREATE TRIGGER notes_au AFTER UPDATE ON notes BEGIN INSERT INTO notes_fts (docid, title, body) VALUES (new.id, new.title, new.body); END",
        "CREATE TRIGGER notes_ai AFTER INSERT ON notes BEGIN INSERT INTO notes_fts (docid, title, body) VALUES (new.id, new.title, new.body); END",
        "CREATE TABLE sites (id INTEGER PRIMARY KEY AUTOINCREMENT, host TEXT NOT NULL UNIQUE, title TEXT NOT NULL, summary TEXT NOT NULL,"
            + " spec TEXT NOT NULL, analysed INTEGER NOT NULL)",
        "CREATE TABLE site_calls (id INTEGER PRIMARY KEY AUTOINCREMENT, site INTEGER NOT NULL REFERENCES sites(id) ON DELETE CASCADE,"
            + " name TEXT NOT NULL, method TEXT NOT NULL, base TEXT NOT NULL, path TEXT NOT NULL, detail TEXT NOT NULL, UNIQUE (site, name))",
        "CREATE TABLE connections (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, scope TEXT NOT NULL, main INTEGER NOT NULL DEFAULT 0,"
            + " key_hash TEXT NOT NULL UNIQUE, created INTEGER NOT NULL, last_used INTEGER)",
        "CREATE TABLE remote_servers (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL UNIQUE, url TEXT NOT NULL, enabled INTEGER NOT NULL DEFAULT 1)",
        "CREATE TABLE settings (name TEXT PRIMARY KEY, value TEXT NOT NULL)",
        PROBLEMS, SEALED,
    };

    /** UPGRADES[n] takes a database from version n+1 to n+2. */
    public static final String[][] UPGRADES = {{
        "ALTER TABLE tasks ADD COLUMN plan TEXT NOT NULL DEFAULT ''",
        "ALTER TABLE tasks ADD COLUMN plan_done INTEGER NOT NULL DEFAULT 0",
        PROBLEMS, SEALED,
    }};

    public interface Clock { long now(); }

    private final Db db;
    private final Clock clock;

    public Store(Db db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    // ---- tasks and steps ----

    public long startTask(String request, String caller, String state) {
        return db.insert("INSERT INTO tasks (request, caller, state, started) VALUES (?, ?, ?, ?)",
                Text.redact(Text.clip(request, 8000)), caller, state, clock.now());
    }

    public void endTask(long id, String state, String result) {
        db.run("UPDATE tasks SET state = ?, result = ?, ended = ? WHERE id = ?", state, Text.redact(Text.clip(result, 8000)), clock.now(), id);
    }

    public void taskState(long id, String state) { db.run("UPDATE tasks SET state = ? WHERE id = ?", state, id); }

    /** The process may have been killed mid-task. Those tasks are not running any more. */
    public void closeLeftovers() {
        db.run("UPDATE tasks SET state = 'stopped', result = 'OpenAir was closed before this finished.', ended = ? WHERE state IN ('running', 'queued')", clock.now());
    }

    public void addStep(long task, String tool, Map<String, Object> args, Tool.Result result) {
        // Screens are long and private, and the step list only needs the first line.
        String first = result.text.split("\n", 2)[0];
        db.insert("INSERT INTO steps (task, at, tool, args, result, decision, ok) VALUES (?, ?, ?, ?, ?, ?, ?)",
                task, clock.now(), tool, Json.write(Text.redactAll(args)), Text.redact(Text.clip(first, 400)), result.decision, result.error ? 0 : 1);
        if (tool.equals("plan") && !result.error) {
            StringBuilder plan = new StringBuilder();
            for (String s : PlanTool.steps(args)) plan.append(plan.length() == 0 ? "" : "\n").append(s);
            db.run("UPDATE tasks SET plan = ?, plan_done = ? WHERE id = ?", plan.toString(), Json.num(args, "done", 0), task);
        }
    }

    /** The task's to-do list as text, ticked as far as it got, or empty. */
    public String plan(long task) {
        List<Map<String, Object>> rows = db.query("SELECT plan, plan_done FROM tasks WHERE id = ?", String.valueOf(task));
        return rows.isEmpty() ? "" : plan(rows.get(0));
    }

    private static String plan(Map<String, Object> t) {
        if (Json.str(t, "plan").isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        String[] steps = Json.str(t, "plan").split("\n");
        for (int i = 0; i < steps.length; i++) sb.append(sb.length() == 0 ? "" : "\n").append(i < Json.num(t, "plan_done", 0) ? "[done] " : "[to do] ").append(steps[i]);
        return sb.toString();
    }

    public Map<String, Object> task(long id) { return task(id, 0, 1000); }

    /** One task with a page of its steps: the ones after a step number, oldest first. */
    public Map<String, Object> task(long id, long after, int limit) {
        List<Map<String, Object>> rows = db.query("SELECT * FROM tasks WHERE id = ?", String.valueOf(id));
        if (rows.isEmpty()) return null;
        Map<String, Object> t = rows.get(0);
        t.put("steps", db.query("SELECT id, at, tool, args, result, decision, ok FROM steps WHERE task = ? AND id > CAST(? AS INTEGER) ORDER BY id LIMIT " + bounded(limit), String.valueOf(id), String.valueOf(after)));
        return t;
    }

    /** A page of the history for a list: older than a task number, newest first, with only the start of long texts. */
    public List<Map<String, Object>> history(long before, int limit) {
        return db.query("SELECT id, substr(request, 1, 300) AS request, caller, state, substr(result, 1, 300) AS result, started, ended, plan, plan_done FROM tasks WHERE id < CAST(? AS INTEGER) ORDER BY id DESC LIMIT " + bounded(limit),
                String.valueOf(before <= 0 ? Long.MAX_VALUE : before));
    }

    // ---- keys, encrypted before they get here ----

    public String sealed(String name) {
        List<Map<String, Object>> rows = db.query("SELECT value FROM sealed WHERE name = ?", name);
        return rows.isEmpty() ? "" : Json.str(rows.get(0), "value");
    }

    public void setSealed(String name, String value) {
        if (value.isEmpty()) db.run("DELETE FROM sealed WHERE name = ?", name);
        else db.run("INSERT OR REPLACE INTO sealed (name, value) VALUES (?, ?)", name, value);
    }

    public List<String> sealedNames() {
        List<String> out = new ArrayList<String>();
        for (Map<String, Object> r : db.query("SELECT name FROM sealed")) out.add(Json.str(r, "name"));
        return out;
    }

    // ---- what went wrong ----

    /** For the person to copy when they ask for help. Kinds, numbers and places in the code; never words, keys or names. */
    public void addProblem(String kind, String detail) {
        db.insert("INSERT INTO problems (at, kind, detail) VALUES (?, ?, ?)", clock.now(), Text.clip(kind, 40), Text.redact(Text.clip(Text.oneLine(detail), 400)));
        db.run("DELETE FROM problems WHERE id <= (SELECT MAX(id) FROM problems) - 200");
    }

    public List<Map<String, Object>> problems() { return db.query("SELECT at, kind, detail FROM problems ORDER BY id DESC"); }
    public void deleteProblems() { db.run("DELETE FROM problems"); }

    /** The kind of error and OpenAir's own places in the code. The message is left out, because it can hold anything. */
    public static String where(Throwable e) {
        StringBuilder sb = new StringBuilder(e.getClass().getSimpleName());
        int n = 0;
        for (StackTraceElement s : e.getStackTrace()) {
            if (!s.getClassName().startsWith("com.timidlly.") || n++ >= 4) continue;
            sb.append(' ').append(s.getClassName().substring(s.getClassName().lastIndexOf('.') + 1)).append(':').append(s.getLineNumber());
        }
        return sb.toString();
    }

    public List<Map<String, Object>> tasks(int limit, String words) {
        if (Text.blank(words)) return db.query("SELECT * FROM tasks ORDER BY id DESC LIMIT " + bounded(limit));
        String like = "%" + escapeLike(words.trim()) + "%";
        return db.query("SELECT * FROM tasks WHERE request LIKE ? ESCAPE '\\' OR result LIKE ? ESCAPE '\\' ORDER BY id DESC LIMIT " + bounded(limit), like, like);
    }

    /** The last exchanges since a time, oldest first, so a new conversation knows what came just before it. */
    public String recent(long since) {
        List<Map<String, Object>> rows = db.query("SELECT id, request, state, result, plan, plan_done FROM tasks WHERE caller = 'you' AND state IN ('done', 'failed', 'stopped') AND started >= CAST(? AS INTEGER) ORDER BY id DESC LIMIT 4", String.valueOf(since));
        Collections.reverse(rows);
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> t : rows) {
            sb.append(sb.length() == 0 ? "" : "\n").append("They asked: ").append(Text.clip(Text.oneLine(Json.str(t, "request")), 300)).append(" You ")
                    .append(Json.str(t, "state").equals("stopped") ? "were stopped before it was finished." : "answered: " + Text.clip(Text.oneLine(Json.str(t, "result")), 500));
            if (!Json.str(t, "state").equals("done") && !plan(t).isEmpty()) sb.append("\nYour list for it was:\n").append(plan(t));
            for (Map<String, Object> s : db.query("SELECT DISTINCT args FROM steps WHERE task = ? AND tool = 'open_app' AND ok = 1 LIMIT 3", String.valueOf(Json.num(t, "id", 0)))) {
                try { sb.append(" App used: ").append(Text.clip(Json.str(Json.parseObject(Json.str(s, "args")), "app"), 40)).append('.'); } catch (Json.ParseException e) { /* an old one */ }
            }
        }
        return sb.toString();
    }

    public void deleteTask(long id) { db.run("DELETE FROM tasks WHERE id = ?", id); }
    public void deleteTasks() { db.run("DELETE FROM tasks"); }

    // ---- notes ----

    public static final List<String> KINDS = Collections.unmodifiableList(Arrays.asList("fact", "preference", "person", "how_to", "app"));

    public long addNote(String kind, String app, String title, String body, String source) {
        if (!KINDS.contains(kind)) throw new IllegalArgumentException("unknown kind of note: " + kind);
        String t = Text.redact(Text.clip(Text.oneLine(title), 200));
        String b = Text.redact(Text.clip(body.trim(), 8000));
        if (t.isEmpty() && b.isEmpty()) throw new IllegalArgumentException("the note is empty");
        if (t.isEmpty()) t = Text.clip(Text.oneLine(b), 60);
        long now = clock.now();
        List<Map<String, Object>> same = db.query("SELECT id FROM notes WHERE kind = ? AND app = ? AND title = ?", kind, app, t);
        if (!same.isEmpty()) {
            long id = Json.num(same.get(0), "id", 0);
            db.run("UPDATE notes SET body = ?, source = ?, updated = ? WHERE id = ?", b, source, now, id);
            return id;
        }
        return db.insert("INSERT INTO notes (kind, app, title, body, source, created, updated) VALUES (?, ?, ?, ?, ?, ?, ?)", kind, app, t, b, source, now, now);
    }

    public void editNote(long id, String title, String body) {
        db.run("UPDATE notes SET title = ?, body = ?, updated = ? WHERE id = ?",
                Text.redact(Text.clip(Text.oneLine(title), 200)), Text.redact(Text.clip(body.trim(), 8000)), clock.now(), id);
    }

    public void deleteNote(long id) { db.run("DELETE FROM notes WHERE id = ?", id); }

    public List<Map<String, Object>> notes(int limit) {
        return db.query("SELECT * FROM notes ORDER BY updated DESC, id DESC LIMIT " + bounded(limit));
    }

    public String appNotes(String app) {
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> n : db.query("SELECT title, body FROM notes WHERE kind = 'app' AND app = ? ORDER BY updated DESC LIMIT 5", app)) {
            sb.append("- ").append(Json.str(n, "title")).append(": ").append(Text.oneLine(Json.str(n, "body"))).append('\n');
        }
        return sb.toString().trim();
    }

    /**
     * Finds notes by any of the words. A match in the title counts double, more matched words come first, and
     * newer notes win a tie. Falls back to a plain search, because the word index splits some scripts badly.
     */
    public List<Map<String, Object>> search(String words, int limit) {
        final List<String> tokens = tokens(words);
        if (tokens.isEmpty()) return notes(limit);
        StringBuilder match = new StringBuilder();
        for (String t : tokens) {
            if (match.length() > 0) match.append(" OR ");
            match.append('"').append(t).append("*\"");
        }
        List<Map<String, Object>> found = new ArrayList<Map<String, Object>>(
                db.query("SELECT * FROM notes WHERE id IN (SELECT docid FROM notes_fts WHERE notes_fts MATCH ?) LIMIT 400", match.toString()));
        Set<Long> seen = new LinkedHashSet<Long>();
        for (Map<String, Object> n : found) seen.add(Json.num(n, "id", 0));
        for (String t : tokens) {
            if (t.length() < 2) continue;
            String like = "%" + escapeLike(t) + "%";
            for (Map<String, Object> n : db.query("SELECT * FROM notes WHERE title LIKE ? ESCAPE '\\' OR body LIKE ? ESCAPE '\\' ORDER BY updated DESC LIMIT 100", like, like)) {
                if (seen.add(Json.num(n, "id", 0))) found.add(n);
            }
        }
        Collections.sort(found, new Comparator<Map<String, Object>>() {
            @Override public int compare(Map<String, Object> a, Map<String, Object> b) {
                int d = score(b, tokens) - score(a, tokens);
                if (d != 0) return d;
                return Long.compare(Json.num(b, "updated", 0), Json.num(a, "updated", 0));
            }
        });
        return found.size() > limit ? new ArrayList<Map<String, Object>>(found.subList(0, limit)) : found;
    }

    private static int score(Map<String, Object> n, List<String> tokens) {
        String title = Json.str(n, "title").toLowerCase(Locale.ROOT);
        String body = Json.str(n, "body").toLowerCase(Locale.ROOT);
        int s = 0;
        for (String t : tokens) s += (title.contains(t) ? 2 : 0) + (body.contains(t) ? 1 : 0);
        return s;
    }

    private static final Set<String> COMMON = new LinkedHashSet<String>(Arrays.asList(
            "the", "a", "an", "to", "of", "in", "on", "for", "and", "or", "is", "it", "my", "me", "i", "you", "with", "at", "by", "from", "this", "that", "please", "can", "do", "what", "tell"));

    static List<String> tokens(String words) {
        LinkedHashSet<String> out = new LinkedHashSet<String>();
        LinkedHashSet<String> all = new LinkedHashSet<String>();
        for (String w : words.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}\\p{M}]+")) {
            if (w.isEmpty()) continue;
            all.add(w);
            if (!COMMON.contains(w)) out.add(w);
            if (out.size() >= 12) break;
        }
        return new ArrayList<String>(out.isEmpty() ? all : out);
    }

    private static String escapeLike(String s) { return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_"); }
    private static int bounded(int limit) { return Math.max(1, Math.min(500, limit)); }

    // ---- websites ----

    public long saveSite(final String host, final String title, final String summary, final Map<String, Object> spec, final List<Map<String, Object>> calls) {
        final long[] id = new long[1];
        db.together(new Runnable() {
            @Override public void run() {
                db.run("DELETE FROM sites WHERE host = ?", host);
                id[0] = db.insert("INSERT INTO sites (host, title, summary, spec, analysed) VALUES (?, ?, ?, ?, ?)",
                        host, Text.clip(title, 300), Text.clip(summary, 2000), Json.write(spec), clock.now());
                for (Map<String, Object> c : calls) {
                    db.insert("INSERT INTO site_calls (site, name, method, base, path, detail) VALUES (?, ?, ?, ?, ?, ?)", id[0],
                            Json.str(c, "name"), Json.str(c, "method"), Json.str(c, "base"), Json.str(c, "path"), Json.write(c));
                }
            }
        });
        return id[0];
    }

    public List<Map<String, Object>> sites() {
        return db.query("SELECT s.id, s.host, s.title, s.summary, s.analysed, (SELECT COUNT(*) FROM site_calls c WHERE c.site = s.id) AS calls FROM sites s ORDER BY s.analysed DESC");
    }

    public Map<String, Object> site(String host) {
        List<Map<String, Object>> rows = db.query("SELECT * FROM sites WHERE host = ?", host);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public List<Map<String, Object>> siteCalls(String host) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> r : db.query("SELECT c.detail FROM site_calls c JOIN sites s ON s.id = c.site WHERE s.host = ? ORDER BY c.id", host)) {
            out.add(Json.parseObject(Json.str(r, "detail")));
        }
        return out;
    }

    public void deleteSite(String host) { db.run("DELETE FROM sites WHERE host = ?", host); }

    // ---- paired agents ----

    /** Makes a connection and returns its key. The key is shown once; only a hash of it is kept. */
    public String addConnection(String name, Tool.Scope scope, final boolean main) {
        String clean = Text.clip(Text.oneLine(name), 40);
        if (clean.isEmpty()) clean = "Agent";
        String key = "oair_" + Text.random(32);
        if (main) db.run("UPDATE connections SET main = 0");
        db.insert("INSERT INTO connections (name, scope, main, key_hash, created) VALUES (?, ?, ?, ?, ?)",
                clean, scope.name(), main ? 1 : 0, Text.sha256Hex(key), clock.now());
        return key;
    }

    public List<Map<String, Object>> connections() {
        return db.query("SELECT id, name, scope, main, created, last_used FROM connections ORDER BY id");
    }

    /** The connection a key belongs to, or null. Looking up a hash gives nothing away through timing. */
    public Map<String, Object> connectionFor(String key) {
        if (Text.blank(key)) return null;
        List<Map<String, Object>> rows = db.query("SELECT id, name, scope, main FROM connections WHERE key_hash = ?", Text.sha256Hex(key));
        if (rows.isEmpty()) return null;
        db.run("UPDATE connections SET last_used = ? WHERE id = ?", clock.now(), Json.num(rows.get(0), "id", 0));
        return rows.get(0);
    }

    public void deleteConnection(long id) { db.run("DELETE FROM connections WHERE id = ?", id); }

    public void setMain(long id) {
        db.run("UPDATE connections SET main = CASE WHEN id = ? THEN 1 ELSE 0 END", id);
    }

    // ---- other MCP servers, such as REA ----

    public void saveRemote(String name, String url) {
        db.run("DELETE FROM remote_servers WHERE name = ?", name);
        db.insert("INSERT INTO remote_servers (name, url) VALUES (?, ?)", name, url);
    }

    public List<Map<String, Object>> remotes() { return db.query("SELECT * FROM remote_servers ORDER BY name"); }
    public void deleteRemote(String name) { db.run("DELETE FROM remote_servers WHERE name = ?", name); }

    // ---- settings ----

    public String setting(String name, String fallback) {
        List<Map<String, Object>> rows = db.query("SELECT value FROM settings WHERE name = ?", name);
        return rows.isEmpty() ? fallback : Json.str(rows.get(0), "value");
    }

    public void set(String name, String value) { db.run("INSERT OR REPLACE INTO settings (name, value) VALUES (?, ?)", name, value); }

    /** Everything a person may want to take along, without keys. */
    public Map<String, Object> export() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("app", "OpenAir");
        out.put("version", VERSION);
        out.put("notes", db.query("SELECT kind, app, title, body, source, created, updated FROM notes ORDER BY id"));
        out.put("tasks", db.query("SELECT id, request, caller, state, result, started, ended FROM tasks ORDER BY id"));
        List<Object> sites = new ArrayList<Object>();
        for (Map<String, Object> s : db.query("SELECT host, title, spec FROM sites ORDER BY host")) {
            s.put("spec", Json.parse(Json.str(s, "spec")));
            sites.add(s);
        }
        out.put("sites", sites);
        return out;
    }
}
