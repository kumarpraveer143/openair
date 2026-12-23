package com.timidlly.openair.core;

import java.util.ArrayList;
import java.util.List;

/** Turns /users/4821/posts into /users/{user_id}/posts. The rules follow REA's, plus shorter database ids. */
public final class PathShape {
    private PathShape() {}

    /** The kind of changing value a path part or key looks like, or null when it is a fixed word. */
    static String variable(String part) {
        if (part.matches("[0-9]+")) return "id";
        if (part.matches("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) return "uuid";
        if (part.matches("(?i)[0-9a-f]{24,}") && part.matches(".*[0-9].*")) return "hash";
        if (part.matches("[0-9]{4}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])")) return "date";
        if (part.length() >= 20 && part.matches("[A-Za-z0-9_-]+") && part.matches(".*[0-9].*") && part.matches(".*[a-z].*") && part.matches(".*[A-Z].*")) return "token";
        if (part.contains("@")) return "email";
        return null;
    }

    public static final class Template {
        public final String path;
        public final List<String> names;
        Template(String path, List<String> names) { this.path = path; this.names = names; }
    }

    public static Template of(String rawPath) {
        String path = rawPath == null || rawPath.isEmpty() ? "/" : rawPath;
        List<String> names = new ArrayList<String>();
        StringBuilder out = new StringBuilder();
        String before = "";
        String[] parts = path.split("/", -1);
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) out.append('/');
            String p = parts[i];
            String given = p.matches("\\{[^{}/]+\\}") ? p.substring(1, p.length() - 1) : p.matches(":[A-Za-z_][A-Za-z0-9_]*\\??") ? p.replaceAll("[:?]", "") : null;
            String kind = given != null ? given : variable(Text.urlDecode(p));
            if (p.isEmpty() || kind == null) {
                out.append(p);
                if (!p.isEmpty()) before = p;
                continue;
            }
            String name = given != null ? given.replaceAll("[^A-Za-z0-9_]", "_") : single(before) + kind;
            String unique = name;
            for (int n = 2; names.contains(unique); n++) unique = name + n;
            names.add(unique);
            out.append('{').append(unique).append('}');
        }
        return new Template(out.toString(), names);
    }

    private static String single(String word) {
        String w = Text.urlDecode(word).replaceAll("[^A-Za-z0-9]+", "_").replaceAll("^_|_$", "").toLowerCase(java.util.Locale.ROOT);
        if (w.isEmpty() || w.matches("v?[0-9]+|api")) return "";
        if (w.endsWith("ies") && w.length() > 4) w = w.substring(0, w.length() - 3) + "y";
        else if (w.endsWith("s") && !w.endsWith("ss") && w.length() > 3) w = w.substring(0, w.length() - 1);
        return w + "_";
    }
}
