package com.timidlly.openair.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Shows the person what the agent is going to do and how far it is. It waits for nothing. */
public final class PlanTool extends Tool {
    public interface Board { void plan(List<String> steps, int done); }

    public static final int MOST = 8;
    private final Board board;

    public PlanTool(Board board) {
        super("plan", Scope.SCREEN, true, "Show the person your plan and tick off what is finished. It needs no answer. Call it in the same turn as an action, never alone.",
                object(need("steps", "done"), "steps", Json.obj("type", "array", "description", "2 to 6 short steps in the person's language, such as: Open WhatsApp", "items", Json.obj("type", "string")),
                        "done", integer("How many steps are finished, 0 at the start")));
        this.board = board;
    }

    static List<String> steps(Map<String, Object> args) {
        List<String> steps = new ArrayList<String>();
        for (Object o : Json.list(args.get("steps"))) {
            String s = Text.clip(Text.oneLine(Text.redact(String.valueOf(o))), 70);
            if (!s.isEmpty() && steps.size() < MOST) steps.add(s);
        }
        return steps;
    }

    @Override public Result run(Map<String, Object> args, Context c) {
        List<String> steps = steps(args);
        if (steps.isEmpty()) return Result.fail("The plan has no steps.");
        board.plan(steps, (int) Math.max(0, Math.min(steps.size(), Json.num(args, "done", 0))));
        return Result.ok("Shown.");
    }
}
