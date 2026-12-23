package com.timidlly.openair;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Collections;
import java.util.List;

/** The small sheet where a command is typed or spoken. It closes as soon as the work starts. */
@SuppressLint("SetTextI18n")
public final class AskActivity extends Activity {
    private EditText field;
    private TextView title, state, going;
    private Button talk, go;
    private boolean aloud, listening;
    private List<String> others = Collections.emptyList();
    private float dp;

    /** Only OpenAir itself sets these. The activity is also open to Android's assistant button, which sends none. */
    static void open(Context c, boolean listen, String words) {
        pendingListen = listen;
        pendingWords = words;
        c.startActivity(new Intent(c, AskActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NO_ANIMATION));
    }

    /** Opens the sheet to listen. again means after an answer: then it closes by itself when nothing is said. */
    static void listen(Context c, boolean again) {
        pendingAgain = again;
        open(c, true, "");
    }

    private static boolean pendingListen, pendingAgain;
    private boolean again;
    private static String pendingWords = "";

    /** The sheet that is in front now. */
    private static AskActivity front;

    /** Set while the sheet is there to answer a question, and not for a new command. */
    private java.util.function.Consumer<String> answer;
    private static java.util.function.Consumer<String> pendingAnswer;
    private static String pendingQuestion = "";

    /** Opens the sheet to answer a question of OpenAir's in own words. */
    static void answer(Context c, String question, boolean listen, java.util.function.Consumer<String> to) {
        pendingAnswer = to;
        pendingQuestion = question;
        open(c, listen, "");
    }

    /** The question is over, so there is nothing left to answer. */
    static void closeAnswer() {
        pendingAnswer = null;
        AskActivity a = front;
        if (a != null && a.answer != null) { a.answer = null; a.finish(); }
    }

    /** Turns the microphone off. False when it was not on here. */
    static boolean hush() {
        AskActivity a = front;
        if (a == null || !a.listening) return false;
        a.stopListening();
        a.state.setText("The microphone is off. Type, or touch Talk.");
        return true;
    }

    @Override protected void onResume() { super.onResume(); front = this; }

    /** Closed without an answer: the question comes back. */
    private void unanswered() {
        if (answer == null) return;
        answer = null;
        Leaf.untyped();
    }

    @Override protected void onStop() {
        super.onStop();
        if (answer != null) { unanswered(); finish(); }
    }

    private int px(float v) { return Math.round(v * dp); }

    private GradientDrawable shape(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(getColor(color));
        d.setCornerRadius(px(radius));
        return d;
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (handedOver(getIntent())) return;
        dp = getResources().getDisplayMetrics().density;
        FrameLayout back = new FrameLayout(this);
        back.setOnClickListener(v -> finish());
        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setClickable(true);
        sheet.setBackground(new Glass(this, px(28), true));
        if (android.os.Build.VERSION.SDK_INT >= 31 && Glass.level(this) == Glass.BLUR) {
            android.view.WindowManager.LayoutParams w = getWindow().getAttributes();
            w.flags |= android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
            w.setBlurBehindRadius(px(18));
            getWindow().setAttributes(w);
        }
        sheet.setPadding(px(18), px(16), px(18), px(16));

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        title = new TextView(this);
        title.setTextSize(19);
        title.setTypeface(Typeface.create(Typeface.DEFAULT, 600, false));
        title.setTextColor(getColor(R.color.ink));
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        TextView open = new TextView(this);
        open.setText("Open app");
        open.setTextSize(15);
        open.setTextColor(getColor(R.color.action));
        open.setPadding(px(12), px(12), 0, px(12));
        open.setOnClickListener(v -> { startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); finish(); });
        head.addView(open);
        sheet.addView(head);

        state = new TextView(this);
        state.setTextSize(14);
        state.setTextColor(getColor(R.color.glass_ink2));
        state.setPadding(0, 0, 0, px(10));
        sheet.addView(state);

        going = new TextView(this);
        going.setTextSize(14);
        going.setTextColor(getColor(R.color.action));
        going.setPadding(0, 0, 0, px(12));
        going.setOnClickListener(v -> { App.the.runner.forget(); going.setVisibility(View.GONE); });
        sheet.addView(going);

        field = new EditText(this);
        field.setHintTextColor(getColor(R.color.glass_ink2));
        field.setTextColor(getColor(R.color.ink));
        field.setTextSize(17);
        field.setBackground(shape(R.color.sunken, 16));
        field.setPadding(px(16), px(14), px(16), px(14));
        field.setMaxLines(5);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_AUTO_CORRECT);
        field.setSingleLine(false);
        field.setHorizontallyScrolling(false);
        field.setImeOptions(EditorInfo.IME_ACTION_SEND | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        field.setOnEditorActionListener((v, id, e) -> { send(); return true; });
        // Whoever starts to type is done talking.
        field.setOnTouchListener((v, e) -> { if (listening && e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) hush(); return false; });
        sheet.addView(field, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout row = new LinearLayout(this);
        row.setPadding(0, px(12), 0, 0);
        talk = button("Talk", false);
        talk.setOnClickListener(v -> { if (listening) stopListening(); else listen(); });
        go = button("Do it", true);
        go.setOnClickListener(v -> send());
        row.addView(talk, new LinearLayout.LayoutParams(0, px(50), 1));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, px(50), 1);
        p.leftMargin = px(10);
        row.addView(go, p);
        sheet.addView(row);

        FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        back.addView(sheet, at);
        setContentView(back);
        getWindow().setDecorFitsSystemWindows(false);
        back.setOnApplyWindowInsetsListener((v, in) -> {
            android.graphics.Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime() | WindowInsets.Type.displayCutout());
            sheet.setPadding(px(18) + i.left, px(16), px(18) + i.right, px(16) + i.bottom);
            return WindowInsets.CONSUMED;
        });
        begin();
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); if (!handedOver(i)) begin(); }

    /**
     * From Android's assistant button or gesture, or a headset's button: OpenAir listens over the app that is open,
     * with no sheet in the way. Without the microphone or the accessibility service the sheet has to do.
     */
    private boolean handedOver(Intent i) {
        String a = i == null ? null : i.getAction();
        boolean assist = Intent.ACTION_ASSIST.equals(a) || Intent.ACTION_VOICE_COMMAND.equals(a);
        if (!assist) return false;
        pendingListen = true;
        if (Hands.on == null || checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED || App.the.flag("talk_in_sheet", false)) {
            if (field == null) return false;
            begin();
            return true;
        }
        pendingListen = false;
        finish();
        overridePendingTransition(0, 0);
        if (Leaf.isWorking()) Leaf.note("OpenAir is still working. Use Take control or Stop."); else Leaf.hear(false);
        return true;
    }

    private void begin() {
        boolean listen = pendingListen;
        String words = pendingWords;
        unanswered();
        answer = pendingAnswer;
        pendingAnswer = null;
        title.setText(answer == null ? "What should I do?" : pendingQuestion);
        go.setText(answer == null ? "Do it" : "Answer");
        field.setHint(answer == null ? "Send Priya the photo I just took" : "Your answer");
        again = pendingAgain;
        pendingListen = pendingAgain = false;
        pendingWords = "";
        aloud = false;
        others = Collections.emptyList();
        field.setText(words);
        field.setSelection(words.length());
        String from = App.the.runner.goingOnFrom();
        going.setText("Goes on from \"" + from + "\". Touch here to start fresh.");
        going.setVisibility(from.isEmpty() || answer != null ? View.GONE : View.VISIBLE);
        String brain = App.the.brain();
        state.setText(Hands.on == null ? "First switch on OpenAir in Accessibility. Touch Open app."
                : brain.isEmpty() ? "Simple commands work now. For the rest, touch Open app and choose what does the thinking."
                : brain.equals("agent") ? "Goes to your own agent" + (App.the.requests.agentHere() ? ", which is connected." : ". It is not connected right now.")
                : "Goes to " + (brain.equals("claude") ? "Claude" : brain.equals("other") ? App.the.store.setting("other_name", "your AI service") : "Gemini") + ".");
        if (answer != null) state.setText("Type your answer, or touch Talk.");
        if (listen) listen();
        else {
            field.requestFocus();
            field.postDelayed(() -> { if (!isFinishing() && field.getWindowInsetsController() != null) field.getWindowInsetsController().show(WindowInsets.Type.ime()); }, 150);
        }
    }

    private Button button(String s, boolean main) {
        Button b = new Button(this, null, 0, android.R.style.Widget_DeviceDefault_Button_Borderless);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setTypeface(Typeface.create(Typeface.DEFAULT, 600, false));
        b.setTextColor(getColor(main ? R.color.action_text : R.color.action));
        b.setBackground(shape(main ? R.color.action : R.color.brand_soft, 25));
        return b;
    }

    private void listen() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, 1);
            return;
        }
        listening = true;
        Leaf.wanted();
        talk.setText("Listening\u2026");
        App.the.voice.listen(this, new Voice.Heard() {
            @Override public void partly(String s) { if (listening) field.setText(s); }
            @Override public void all(String s, List<String> more, float sure) {
                if (!listening) return;
                stopListening();
                if (answer == null && com.timidlly.openair.core.Instant.over(s)) { finish(); return; }
                field.setText(s);
                aloud = true;
                others = more;
                if (sure >= 0 && sure < 0.4f && !BuildConfig.TESTING) { state.setText("Did I hear that right? Change it if not, then touch " + go.getText() + "."); return; }
                send();
            }
            @Override public void failed(String why, int kind) {
                stopListening();
                if (again && kind != TROUBLE) finish(); else state.setText(why);
            }
        });
    }

    private void stopListening() {
        listening = false;
        talk.setText("Talk");
        App.the.voice.stopListening();
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        super.onRequestPermissionsResult(code, names, results);
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) listen();
        else state.setText("To talk to OpenAir, allow the microphone. You can still type.");
    }

    private void send() {
        String s = field.getText().toString().trim();
        if (s.isEmpty()) return;
        if (answer != null) {
            java.util.function.Consumer<String> to = answer;
            answer = null;
            finish();
            overridePendingTransition(0, 0);
            to.accept(s);
            return;
        }
        if (Hands.on == null) { state.setText("First switch on OpenAir in Accessibility. Touch Open app."); return; }
        finish();
        overridePendingTransition(0, 0);
        App.the.runner.ask(s, aloud, others);
    }

    @Override protected void onPause() {
        super.onPause();
        if (listening) stopListening();
        if (front == this) front = null;
        if (isFinishing()) unanswered();
    }
}
