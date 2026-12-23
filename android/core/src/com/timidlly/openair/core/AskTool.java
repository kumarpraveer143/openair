package com.timidlly.openair.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** A short question with choices to tap, for when neither the screen nor the conversation settles something that matters. */
public final class AskTool extends Tool {
    public interface Person {
        /** The choice, what they said instead, OTHER when they want to say it in their own words, or null when nobody answered. */
        String choose(String question, List<String> choices, Cancel cancel) throws StoppedException;
    }

    public static final String OTHER = "\u0000other";
    private final Person person;

    public AskTool(Person person) {
        super("ask_person", Scope.SCREEN, true, "Ask the person one short question with 1 to 4 likely answers, such as who should get a message. They can also say or type something else, so one likely answer is enough for an open question. "
                        + "Only when the screen, their words and the conversation do not settle it. Never for permission to do a step, because OpenAir asks for that itself.",
                object(need("question", "choices"), "question", text("One short question in the person's language"),
                        "choices", Json.obj("type", "array", "description", "1 to 4 short answers, the likeliest first", "items", Json.obj("type", "string"))));
        this.person = person;
    }

    @Override public Result run(Map<String, Object> args, Context c) throws StoppedException {
        List<String> choices = new ArrayList<String>();
        for (Object o : Json.list(args.get("choices"))) {
            String s = Text.clip(Text.oneLine(String.valueOf(o)), 60);
            if (!s.isEmpty() && !choices.contains(s) && choices.size() < 4) choices.add(s);
        }
        String question = Text.clip(Text.oneLine(Json.str(args, "question")), 200);
        if (choices.isEmpty() || question.isEmpty()) return Result.fail("Give a question and at least one likely answer.");
        c.cancel.check();
        String s = person.choose(question, choices, c.cancel);
        c.cancel.check();
        if (s == null) return Result.fail("Nobody answered. Do not guess. End here and say what you still need to know.");
        if (s.equals(OTHER)) return Result.ok("None of these. The person wants to say it in their own words. End here and ask the question in one sentence.");
        return Result.ok((choices.contains(s) ? "The person chose: " : "The person said: ") + s);
    }
}
