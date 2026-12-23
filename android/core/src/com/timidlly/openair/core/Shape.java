package com.timidlly.openair.core;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Describes the shape of JSON as a schema, without keeping any of its values. */
public final class Shape {
    private static final int DEPTH = 7;
    private static final int FIELDS = 120;

    private Shape() {}

    public static Map<String, Object> of(Object v) { return of(v, 0); }

    private static Map<String, Object> of(Object v, int depth) {
        if (v == null) return Json.obj("nullable", true);
        if (v instanceof Boolean) return Json.obj("type", "boolean");
        if (v instanceof Double || v instanceof Float) return Json.obj("type", "number");
        if (v instanceof Number) return Json.obj("type", "integer");
        if (v instanceof String) {
            String s = (String) v;
            if (s.matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}.*")) return Json.obj("type", "string", "format", "date-time");
            if (s.matches("\\d{4}-\\d{2}-\\d{2}")) return Json.obj("type", "string", "format", "date");
            if (s.matches("https?://\\S+")) return Json.obj("type", "string", "format", "uri");
            return Json.obj("type", "string");
        }
        if (depth >= DEPTH) return Json.obj();
        if (v instanceof List) {
            Map<String, Object> items = null;
            int n = 0;
            for (Object o : (List<?>) v) {
                items = items == null ? of(o, depth + 1) : merge(items, of(o, depth + 1));
                if (++n >= 20) break;
            }
            return Json.obj("type", "array", "items", items == null ? Json.obj() : items);
        }
        if (v instanceof Map) {
            Map<String, Object> m = Json.map(v);
            // Names that are themselves data, like {"4821": {...}, "77": {...}}, are not field names.
            int odd = 0;
            for (String k : m.keySet()) if (PathShape.variable(k) != null || k.length() > 60 || k.contains("@")) odd++;
            if (odd > 0 && odd * 2 >= m.size()) {
                Map<String, Object> any = null;
                int n = 0;
                for (Object o : m.values()) {
                    any = any == null ? of(o, depth + 1) : merge(any, of(o, depth + 1));
                    if (++n >= 20) break;
                }
                return Json.obj("type", "object", "additionalProperties", any == null ? Json.obj() : any);
            }
            Map<String, Object> props = Json.obj();
            List<Object> required = new ArrayList<Object>();
            for (Map.Entry<String, Object> e : m.entrySet()) {
                if (props.size() >= FIELDS) break;
                if (PathShape.variable(e.getKey()) != null || e.getKey().contains("@")) continue;
                props.put(e.getKey(), of(e.getValue(), depth + 1));
                required.add(e.getKey());
            }
            return Json.obj("type", "object", "properties", props, "required", required);
        }
        return Json.obj();
    }

    /** One shape that fits both. A field is required only when every sample had it. */
    public static Map<String, Object> merge(Map<String, Object> a, Map<String, Object> b) {
        if (a.isEmpty()) return b;
        if (b.isEmpty()) return a;
        boolean nullable = Json.bool(a, "nullable", false) || Json.bool(b, "nullable", false);
        Object ta = a.get("type"), tb = b.get("type");
        Map<String, Object> out;
        if (ta == null || tb == null) {
            out = Json.obj();
            out.putAll(ta == null ? b : a);
        } else if (!ta.equals(tb)) {
            boolean numbers = (ta.equals("integer") || ta.equals("number")) && (tb.equals("integer") || tb.equals("number"));
            out = numbers ? Json.obj("type", "number") : Json.obj();
        } else if (ta.equals("array")) {
            out = Json.obj("type", "array", "items", merge(Json.map(a.get("items")), Json.map(b.get("items"))));
        } else if (ta.equals("object")) {
            if (a.get("properties") == null || b.get("properties") == null) {
                out = Json.obj("type", "object", "additionalProperties", merge(loose(a), loose(b)));
            } else {
                Map<String, Object> pa = Json.map(a.get("properties")), pb = Json.map(b.get("properties")), props = Json.obj();
                for (Map.Entry<String, Object> e : pa.entrySet()) {
                    props.put(e.getKey(), pb.containsKey(e.getKey()) ? merge(Json.map(e.getValue()), Json.map(pb.get(e.getKey()))) : e.getValue());
                }
                for (Map.Entry<String, Object> e : pb.entrySet()) if (!props.containsKey(e.getKey()) && props.size() < FIELDS) props.put(e.getKey(), e.getValue());
                LinkedHashSet<Object> both = new LinkedHashSet<Object>(Json.list(a.get("required")));
                both.retainAll(Json.list(b.get("required")));
                out = Json.obj("type", "object", "properties", props, "required", new ArrayList<Object>(both));
            }
        } else {
            out = Json.obj("type", ta);
            if (a.get("format") != null && a.get("format").equals(b.get("format"))) out.put("format", a.get("format"));
        }
        if (nullable) out.put("nullable", true);
        return out;
    }

    private static Map<String, Object> loose(Map<String, Object> o) {
        if (o.get("additionalProperties") instanceof Map) return Json.map(o.get("additionalProperties"));
        Map<String, Object> any = Json.obj();
        for (Object v : Json.map(o.get("properties")).values()) any = any.isEmpty() ? Json.map(v) : merge(any, Json.map(v));
        return any;
    }

    /** OpenAPI 3.1 uses JSON Schema, where "may be null" is a second type. */
    public static Map<String, Object> toSchema(Map<String, Object> s) {
        Map<String, Object> out = Json.obj();
        for (Map.Entry<String, Object> e : s.entrySet()) {
            if (e.getKey().equals("nullable")) continue;
            if (e.getKey().equals("properties")) {
                Map<String, Object> p = Json.obj();
                for (Map.Entry<String, Object> f : Json.map(e.getValue()).entrySet()) p.put(f.getKey(), toSchema(Json.map(f.getValue())));
                out.put("properties", p);
            } else if ((e.getKey().equals("items") || e.getKey().equals("additionalProperties")) && e.getValue() instanceof Map) {
                out.put(e.getKey(), toSchema(Json.map(e.getValue())));
            } else if (e.getKey().equals("required") && Json.list(e.getValue()).isEmpty()) {
                continue;
            } else {
                out.put(e.getKey(), e.getValue());
            }
        }
        if (Json.bool(s, "nullable", false) && out.get("type") instanceof String) out.put("type", Json.arr(out.get("type"), "null"));
        return out;
    }
}
