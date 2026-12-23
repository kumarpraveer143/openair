package com.timidlly.openair.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** All tools by name, in a fixed order so model prompt caches keep working. */
public final class ToolBox {
    private final Map<String, Tool> tools = new LinkedHashMap<String, Tool>();

    public synchronized ToolBox add(Tool tool) {
        if (!tool.name.matches("[a-zA-Z0-9_-]{1,64}")) throw new IllegalArgumentException("bad tool name " + tool.name);
        if (tools.containsKey(tool.name)) throw new IllegalArgumentException("two tools named " + tool.name);
        tools.put(tool.name, tool);
        return this;
    }

    public synchronized ToolBox addAll(Iterable<? extends Tool> more) {
        for (Tool t : more) add(t);
        return this;
    }

    public synchronized Tool get(String name) { return tools.get(name); }

    public synchronized List<Tool> all() { return Collections.unmodifiableList(new ArrayList<Tool>(tools.values())); }

    public List<Tool> upTo(Tool.Scope scope) {
        List<Tool> out = new ArrayList<Tool>();
        for (Tool t : all()) if (t.scope.compareTo(scope) <= 0) out.add(t);
        return out;
    }

    /** Runs one call. Problems come back as a result the model can read, except Stop. */
    public Tool.Result call(String name, Map<String, Object> args, Tool.Context context) throws Tool.StoppedException {
        Tool tool = get(name);
        if (tool == null) return Tool.Result.fail("There is no tool named " + name + ".");
        String wrong = Tool.invalid(tool.schema, args);
        if (wrong != null) return Tool.Result.fail("The call was not run: " + wrong + ".");
        context.cancel.check();
        try {
            return tool.run(args, context);
        } catch (Tool.StoppedException e) {
            throw e;
        } catch (Exception e) {
            String why = Text.blank(e.getMessage()) ? e.getClass().getSimpleName() : e.getMessage();
            return Tool.Result.fail("That did not work: " + Text.redact(why));
        }
    }
}
