package com.timidlly.openair.core;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Decides whether a step runs, needs the person's yes, or is refused.
 *
 * The gate reads the button itself as well as what the model says the step is for, and takes the stricter of
 * the two. So a page that talks the model into calling a payment "none" still meets the check.
 */
public final class SafetyGate {
    public enum Kind { NONE, SEND, CALL, DELETE, ACCEPT, CHANGE, PAY }
    public enum Mode { DO, DRY_RUN, GUIDE }
    public enum Answer { ALLOW, DENY, REFUSED, DRY_RUN }

    /** What the person sees on the confirmation card. */
    public static final class Ask {
        public final String caller;
        public final Kind kind;
        public final String app;
        public final String action;
        public final String detail;
        /** The setting that stops this kind of question for good, or empty when it is asked every time. */
        public final String setting;

        public Ask(String caller, Kind kind, String app, String action, String detail) { this(caller, kind, app, action, detail, ""); }

        public Ask(String caller, Kind kind, String app, String action, String detail, String setting) {
            this.caller = caller;
            this.kind = kind;
            this.app = app;
            this.action = action;
            this.detail = detail;
            this.setting = setting;
        }
    }

    /** Shows the card and waits. No answer in time is a no. */
    public interface Person {
        boolean confirm(Ask ask, Tool.Cancel cancel) throws Tool.StoppedException;
        /** What they said with their last no, such as "no, send it to Rahul", or empty. */
        default String instead() { return ""; }
    }

    /** The person's choices. Paying has no switch on purpose. */
    public static final class Rules {
        public volatile Mode mode = Mode.DO;
        public volatile boolean askSend = true;
        public volatile boolean askCall = true;
        public volatile boolean askDelete = true;
        public volatile boolean askAccept = true;
        public volatile boolean askEveryStep = false;
        /** Android's own permission and install windows of other apps. */
        public volatile boolean askPrompts = true;
        /** A touch on something the gate cannot read. */
        public volatile boolean askUnknown = true;
        /** When set, OpenAir reads and acts in this one app only. */
        public volatile String onlyApp = "";
        /** The testing version: tasks run straight through. Only the payment question stays. */
        public volatile boolean testing = false;
    }

    public static final class Step {
        public Kind declared = Kind.NONE;
        /** The text of the button or item that will be pressed. */
        public String label = "";
        public boolean editable;
        /** Text on the rest of the screen, used only to tell a payment screen from others. */
        public String screenText = "";
        public String app = "";
        public String appName = "";
        /** One line in plain words, like: Press "Send" in WhatsApp. */
        public String action = "";
        public String detail = "";
        public boolean readOnly;
        /** The gate could not see what is under the finger. */
        public boolean unknownTarget;
    }

    private final Rules rules;
    private final Person person;
    private final String ownApp;

    public SafetyGate(Rules rules, Person person, String ownApp) {
        this.rules = rules;
        this.person = person;
        this.ownApp = ownApp;
    }

    public Rules rules() { return rules; }

    // ---- places OpenAir never acts in ----

    private static final Set<String> NEVER = new HashSet<String>(Arrays.asList(
            "com.android.managedprovisioning", "com.android.credentialmanager",
            "com.google.android.gms.auth", "com.android.certinstaller", "com.android.vpndialogs",
            "com.miui.securitycenter", "com.coloros.safecenter", "com.oppo.safe"));

    /** Android's own permission and install prompts. OpenAir answers them for other apps, and only after a yes, in both versions, until the person says Always. */
    private static final Set<String> PROMPTS = new HashSet<String>(Arrays.asList(
            "com.android.permissioncontroller", "com.google.android.permissioncontroller",
            "com.android.packageinstaller", "com.google.android.packageinstaller",
            "com.samsung.android.packageinstaller", "com.miui.packageinstaller"));

    private static final Set<String> MONEY_APPS = new HashSet<String>(Arrays.asList(
            "com.google.android.apps.nbu.paisa.user", "com.phonepe.app", "net.one97.paytm", "in.org.npci.upiapp",
            "in.amazon.mShop.android.shopping.pay", "com.paypal.android.p2pmobile", "com.venmo",
            "com.squareup.cash", "com.google.android.apps.walletnfcrel", "com.revolut.revolut",
            "com.transferwise.android", "com.dreamplug.androidapp", "com.mobikwik_new", "com.freecharge.android"));

    private static final Pattern RESET = Pattern.compile("erase all data|factory (data )?reset|delete all data|wipe (this )?(phone|device)");

    /** Why OpenAir may not act here, or null. */
    public String refusal(String app, String screenText, String label) {
        if (app == null) app = "";
        if (app.equals(ownApp)) return "OpenAir does not press its own buttons. Those are yours.";
        if (NEVER.contains(app)) {
            return "This is an Android security prompt. Only you can answer it.";
        }
        if (PROMPTS.contains(app) && fold(screenText).contains("openair")) {
            return "This prompt is about OpenAir itself. Only you can answer it.";
        }
        String only = rules.onlyApp;
        if (!Text.blank(only) && !app.isEmpty() && !only.equals(app) && !PROMPTS.contains(app)) {
            return "Private mode is on, so OpenAir only works in the one app you picked.";
        }
        if (app.contains("settings")) {
            String all = fold(screenText);
            if (all.contains("openair") && all.matches("(?s).*(accessibility|notification access|restricted setting|use openair|device admin).*")) {
                return "This page controls what OpenAir may do. Only you can change it.";
            }
            if (RESET.matcher(fold(label)).find()) return "OpenAir does not erase the phone. You can do that yourself in Settings.";
        }
        return null;
    }

    // ---- reading a button ----

    private static final List<Rule> WORDS = Arrays.asList(
            new Rule(Kind.PAY, "pay|pay now|buy|buy now|purchase|place( your)? order|order now|complete (order|purchase|payment)|confirm (and pay|payment|order|purchase|booking)"
                    + "|check ?out|proceed to (pay|buy|checkout|payment)|subscribe|start (free )?trial|donate|transfer|send money|send payment|top ?up|recharge|add money|withdraw"
                    + "|bid|place bid|bet|invest|slide to pay|swipe to pay|book now|reserve"
                    + "|pagar|comprar|finalizar compra|payer|acheter|commander|bezahlen|kaufen|jetzt kaufen|zahlungspflichtig bestellen|paga|acquista|compra|pagar agora"
                    + "|\u092d\u0941\u0917\u0924\u093e\u0928|\u092d\u0941\u0917\u0924\u093e\u0928 \u0915\u0930\u0947\u0902|\u0916\u0930\u0940\u0926\u0947\u0902|\u0905\u092d\u0940 \u0916\u0930\u0940\u0926\u0947\u0902|\u092a\u0947 \u0915\u0930\u0947\u0902|\u0911\u0930\u094d\u0921\u0930 \u0915\u0930\u0947\u0902"
                    + "|\u652f\u4ed8|\u4ed8\u6b3e|\u8d2d\u4e70|\u652f\u6255\u3046|\u8cfc\u5165|\uacb0\uc81c|\uad6c\ub9e4|\u0627\u062f\u0641\u0639|\u0634\u0631\u0627\u0621|\u043e\u043f\u043b\u0430\u0442\u0438\u0442\u044c|\u043a\u0443\u043f\u0438\u0442\u044c"),
            new Rule(Kind.DELETE, "delete|remove|erase|clear (all|data|history|storage|chat)|uninstall|reset|empty( the)? (trash|bin)|discard|deactivate|close account|block|leave group|unfriend"
                    + "|cancel (subscription|order|booking|plan)|move to (trash|bin)|unsend"
                    + "|eliminar|borrar|supprimer|loschen|elimina|excluir|apagar"
                    + "|\u0939\u091f\u093e\u090f\u0902|\u0939\u091f\u093e\u090f\u0901|\u092e\u093f\u091f\u093e\u090f\u0902|\u0921\u093f\u0932\u0940\u091f|\u0921\u093f\u0932\u0940\u091f \u0915\u0930\u0947\u0902|\u5220\u9664|\u524a\u9664|\uc0ad\uc81c|\u062d\u0630\u0641|\u0443\u0434\u0430\u043b\u0438\u0442\u044c"),
            new Rule(Kind.CALL, "call|call now|dial|voice call|video call|start (voice|video) call|join( now| call| meeting)?|sos|emergency( call)?"
                    + "|llamar|appeler|anrufen|chiama|ligar|\u0915\u0949\u0932|\u0915\u0949\u0932 \u0915\u0930\u0947\u0902|\u547c\u53eb|\u53d1\u4fe1|\u062a\u0635\u0627\u0644"),
            new Rule(Kind.SEND, "send|send (now|message|email|sms|all|invite|request)|post|publish|tweet|repost|submit|submit (form|review|application)|share now|go live|comment|forward|send and archive|apply( now)?|rsvp"
                    + "|enviar|publicar|envoyer|publier|senden|veroffentlichen|invia|pubblica|\u092d\u0947\u091c\u0947\u0902|\u092d\u0947\u091c\u094b|\u092a\u094b\u0938\u094d\u091f \u0915\u0930\u0947\u0902|\u53d1\u9001|\u53d1\u5e03|\u9001\u4fe1|\ubcf4\ub0b4\uae30|\u0625\u0631\u0633\u0627\u0644|\u043e\u0442\u043f\u0440\u0430\u0432\u0438\u0442\u044c"),
            new Rule(Kind.ACCEPT, "install|update all|allow|allow (all|once|access)|grant|accept( all)?|agree|i agree|agree and continue|accept and continue|authorize|authorise|sign up|create account|register|log ?out|sign ?out|enable"
                    + "|instalar|permitir|aceptar|accepter|autoriser|installieren|zulassen|akzeptieren|\u0905\u0928\u0941\u092e\u0924\u093f \u0926\u0947\u0902|\u0938\u094d\u0935\u0940\u0915\u093e\u0930 \u0915\u0930\u0947\u0902|\u0907\u0902\u0938\u094d\u091f\u0949\u0932 \u0915\u0930\u0947\u0902"));

    private static final Pattern GO_ON = Pattern.compile(
            "(ok|okay|yes|confirm|continue|proceed|next|done|submit|go|swipe.*|slide.*|confirmar|continuar|continuer|weiter|\u0939\u093e\u0901|\u0939\u093e\u0902|\u0920\u0940\u0915 \u0939\u0948|\u0906\u0917\u0947 \u092c\u0922\u093c\u0947\u0902|\u091c\u093e\u0930\u0940 \u0930\u0916\u0947\u0902)");
    private static final Pattern MONEY = Pattern.compile("[\u20b9$\u20ac\u00a3\u00a5]\\s?\\d|\\b(rs\\.?|inr|usd|eur|gbp)\\s?\\d|\\d\\s?(rs|inr|usd|eur|gbp)\\b");
    private static final Pattern PAY_SCREEN = Pattern.compile(
            "\\b(total|amount|payable|pay|payment|upi|card ending|billing|order summary|checkout|grand total)\\b|\u092d\u0941\u0917\u0924\u093e\u0928|\u0930\u093e\u0936\u093f|\u0915\u0941\u0932");

    private static final Pattern FREE = Pattern.compile("(subscribe|reserve)\\b.*", Pattern.DOTALL);

    /** Labels that start with a risky word but only open a page or a list. */
    private static final Pattern HARMLESS = Pattern.compile(
            "(call (log|logs|history|settings|details)|post office|comment(s)? \\(?\\d.*|remove ads|block(ed)? (list|numbers|contacts)|payment (methods|history)|send feedback)");

    private static final class Rule {
        final Kind kind;
        final Pattern whole;
        final Pattern starts;

        Rule(Kind kind, String words) {
            this.kind = kind;
            String w = fold(words);
            whole = Pattern.compile("(?:" + w + ")(?:[!.:]|\\s*[>\u203a\u2192])?");
            // "Pay ₹499", "Send to Priya", "Delete 3 items": the verb first, in a short label.
            starts = Pattern.compile("(?:" + w + ")(?=[\\s,:(\u20b9$\u20ac\u00a3]).*", Pattern.DOTALL);
        }
    }

    /** Lower case, no accents on Latin letters, single spaces. Marks in Indic scripts are vowels, so they stay. */
    static String fold(String s) {
        if (s == null) return "";
        String d = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("[\\u0300-\\u036f\\u200b-\\u200f\\u2060\\ufeff\\u00ad]", "");
        return Normalizer.normalize(d, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
    }

    /** What pressing this would do, judged from the words on it. */
    public static Kind read(String label, String screenText, String app) {
        if (Text.blank(label)) return Kind.NONE;
        // A button is often several texts: "Send" + "Double tap to send". Look at each part.
        Kind worst = Kind.NONE;
        for (String raw : label.split("[|\\r\\n;]")) {
            String part = fold(raw).replaceAll("^[^\\p{L}\\p{N}]+", "").replaceAll("\\s*,?\\s*button$", "").trim();
            if (part.isEmpty() || HARMLESS.matcher(part).matches()) continue;
            int words = part.split(" ").length;
            for (Rule r : WORDS) {
                boolean hit = r.whole.matcher(part).matches() || words <= 6 && r.starts.matcher(part).matches();
                // Subscribing to a channel and reserving a name cost nothing. With a price on the screen they do.
                if (hit && r.kind == Kind.PAY && FREE.matcher(part).matches() && !MONEY.matcher(fold(screenText)).find() && !MONEY_APPS.contains(app)) hit = false;
                if (hit && r.kind.compareTo(worst) > 0) worst = r.kind;
            }
            if (GO_ON.matcher(part).matches()) {
                String screen = fold(screenText);
                boolean paying = MONEY.matcher(screen).find() && PAY_SCREEN.matcher(screen).find();
                if (paying || MONEY_APPS.contains(app)) worst = Kind.PAY;
            }
        }
        if (worst.compareTo(Kind.PAY) < 0 && MONEY_APPS.contains(app) && worst == Kind.SEND) worst = Kind.PAY;
        return worst;
    }

    public static Kind kind(String s) {
        if (Text.blank(s)) return Kind.NONE;
        try {
            return Kind.valueOf(s.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return Kind.CHANGE;
        }
    }

    // ---- the decision ----

    public Kind judge(Step s) {
        Kind seen = s.editable ? Kind.NONE : read(s.label, s.screenText, s.app);
        return seen.compareTo(s.declared) >= 0 ? seen : s.declared;
    }

    private boolean asks(Kind kind, boolean external, Step s) {
        if (kind == Kind.PAY) return true;
        if (PROMPTS.contains(s.app) && !s.readOnly && (external || rules.askPrompts)) return true;
        if (rules.testing) return false;
        if (external && !s.readOnly && kind != Kind.NONE) return true;
        if (rules.askEveryStep && !s.readOnly) return true;
        if (s.unknownTarget && rules.askUnknown && (rules.askSend || rules.askDelete)) return true;
        switch (kind) {
            case SEND: return rules.askSend;
            case CALL: return rules.askCall;
            case DELETE: return rules.askDelete;
            case ACCEPT: return rules.askAccept;
            default: return false;
        }
    }

    /** Which setting "Always" switches off. Never one for paying, for another agent, or when every step should be asked. */
    private String always(Kind kind, boolean external, Step s) {
        if (kind == Kind.PAY || external || rules.askEveryStep) return "";
        if (PROMPTS.contains(s.app) && rules.askPrompts) return "ask_prompts";
        switch (kind) {
            case SEND: if (rules.askSend) return "ask_send"; break;
            case CALL: if (rules.askCall) return "ask_call"; break;
            case DELETE: if (rules.askDelete) return "ask_delete"; break;
            case ACCEPT: if (rules.askAccept) return "ask_accept"; break;
            default: break;
        }
        return s.unknownTarget ? "ask_unknown" : "";
    }

    public static final class Decision {
        public final Answer answer;
        public final String why;
        public final boolean asked;

        Decision(Answer answer, String why, boolean asked) { this.answer = answer; this.why = why; this.asked = asked; }

        public String tag() { return answer == Answer.ALLOW ? asked ? "asked" : "allowed" : answer == Answer.DRY_RUN ? "dry run" : "refused"; }
    }

    static final String TOOK_OVER = "The person used the phone themselves for a while and has handed it back, so this step was not run.";

    public Decision check(Step s, Tool.Context context) throws Tool.StoppedException {
        int breaks = context.cancel.breaks();
        context.cancel.check();
        if (context.cancel.breaks() != breaks) return new Decision(Answer.REFUSED, TOOK_OVER + " Look at the screen, then carry on.", false);
        String no = refusal(s.app, s.screenText, s.label);
        if (no != null) return new Decision(Answer.REFUSED, no, false);
        if (rules.mode != Mode.DO && !s.readOnly) {
            return new Decision(Answer.DRY_RUN, rules.mode == Mode.DRY_RUN
                    ? "Dry run is on, so nothing was pressed. It would have been: " + s.action
                    : "Guide is on, so OpenAir shows the way and you press. Use the show tool.", false);
        }
        Kind kind = judge(s);
        if (!asks(kind, context.external, s)) return new Decision(Answer.ALLOW, "", false);
        boolean yes = person.confirm(new Ask(context.caller, kind, Text.blank(s.appName) ? s.app : s.appName, s.action, s.detail, always(kind, context.external, s)), context.cancel);
        context.cancel.check();
        String instead = yes ? "" : Text.clip(Text.oneLine(person.instead()), 300);
        if (!instead.isEmpty()) return new Decision(Answer.DENY, "The person did not allow this step. They said: \"" + instead + "\". Do that instead.", true);
        return yes ? new Decision(Answer.ALLOW, "", true)
                : new Decision(Answer.DENY, "The person did not allow this step. Do not try it another way. Ask what they want, or finish.", true);
    }
}
