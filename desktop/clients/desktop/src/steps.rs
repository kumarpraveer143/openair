//! The brain's command lines in words a person reads, and which of them pay.

use openair_client_core::lines::{Line, parse};

/// What a line does, or None for lines that do nothing on the screen.
/// `element`: the name of the control an element line acts on.
pub fn describe(line: &str, element: Option<&str>) -> Option<String> {
    let on = |n: &u32| element.map_or_else(|| format!("item {n}"), |e| format!("“{}”", cut(e, 60)));
    Some(match parse(line).ok()? {
        Line::Move { .. } => "Move the pointer".into(),
        Line::Click { count, .. } if count > 1 => "Double-click".into(),
        Line::Click { x, y, .. } => format!("Click at {x}, {y}"),
        Line::Double { .. } => "Double-click".into(),
        Line::Drag { .. } => "Drag".into(),
        Line::Scroll { dy, .. } => if dy < 0 { "Scroll up" } else { "Scroll down" }.into(),
        Line::Type { text } => format!("Type “{}”", cut(&text, 80)),
        Line::Press { keys } => format!("Press {}", keys.join(" + ")),
        Line::Hold { key } => format!("Hold {key}"),
        Line::Release { key } => format!("Let go of {key}"),
        Line::PressElement { n } => format!("Press {}", on(&n)),
        Line::TypeElement { n, text } => format!("Type “{}” in {}", cut(&text, 80), on(&n)),
        Line::FocusElement { n } => format!("Select {}", on(&n)),
        Line::Open { target } => format!("Open {}", cut(&target, 60)),
        // A wait and the brain's own words are no step.
        Line::Wait { .. } | Line::NoInput { .. } => return None,
    })
}

/// A step the brain asks about, as a question. Its wording is the line and
/// where it lands: `press #2 (button "Send")`.
pub fn question(what: &str) -> String {
    let what = what.trim().trim_end_matches(['.', '?']);
    let (line, on) = match what.split_once(" (") {
        Some((l, r)) => (l, r.split('"').nth(1)),
        None => (what, None),
    };
    let text = describe(line, on).unwrap_or_else(|| {
        let mut c = what.chars();
        c.next().map_or(String::new(), |f| f.to_uppercase().chain(c).collect())
    });
    format!("{text}?")
}

/// Why a step did not work, in plain words.
pub fn problem(error: &str) -> String {
    let code = error.strip_prefix("bad_command: ").unwrap_or(error);
    match code {
        "stale_target" => "It moved or changed, so OpenAir looks again".into(),
        "off_target_window" | "off_target_app" => "That is outside the app you picked".into(),
        "element_disabled" => "That control is turned off".into(),
        "no_target_app" => "Pick an app for OpenAir to work in".into(),
        "no_frame_mapping" => "The screen changed, so OpenAir looks again".into(),
        "stopped by the user" | "interrupted by the user" => "Stopped".into(),
        other if other.starts_with("background_focus") => "That would take over your screen".into(),
        other => cut(other, 120),
    }
}

/// Whether a step the brain asks about spends money. These always ask, also
/// in the test version: a wrong yes here can't be taken back.
pub fn pays(summary: &str) -> bool {
    const WORDS: [&str; 18] = [
        "pay",
        "payment",
        "buy",
        "purchase",
        "order",
        "checkout",
        "subscribe",
        "donate",
        "transfer",
        "send money",
        "place bid",
        "withdraw",
        "deposit",
        "top up",
        "book now",
        "tip",
        "renew",
        "upgrade plan",
    ];
    let words: String = summary
        .to_lowercase()
        .chars()
        .map(|c| if c.is_alphanumeric() { c } else { ' ' })
        .collect();
    let words = format!(" {} ", words.split_whitespace().collect::<Vec<_>>().join(" "));
    WORDS.iter().any(|w| words.contains(&format!(" {w} "))) || summary.contains(['$', '€', '£', '₹', '¥'])
}

pub fn cut(text: &str, max: usize) -> String {
    let t = text.trim();
    if t.chars().count() <= max {
        return t.into();
    }
    let mut s: String = t.chars().take(max).collect();
    s.push('…');
    s
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lines_read_as_plain_words() {
        assert_eq!(describe("type \"hello\"", None).unwrap(), "Type “hello”");
        assert_eq!(describe("press #2", Some("Search")).unwrap(), "Press “Search”");
        assert_eq!(describe("press #2", None).unwrap(), "Press item 2");
        assert_eq!(describe("done \"ok\"", None), None);
        assert_eq!(describe("not a line", None), None);
        assert_eq!(question("press #2 (button \"Send\")"), "Press “Send”?");
        assert_eq!(
            question("type #2 \"at five\" (field \"Message\")"),
            "Type “at five” in “Message”?"
        );
        assert_eq!(question("delete the draft."), "Delete the draft?");
        assert_eq!(cut("ééééé", 3), "ééé…");
    }

    #[test]
    fn paying_is_noticed_and_other_words_are_not() {
        for s in [
            "press #4 (button \"Pay now\")",
            "Click “Place order”",
            "press #1 (button \"Buy\")",
            "Send ₹500",
            "Checkout",
        ] {
            assert!(pays(s), "{s}");
        }
        for s in [
            "press #4 (button \"Send\")",
            "Delete “Report 12”",
            "Open the display settings",
            "press #2 (button \"Payload\")",
        ] {
            assert!(!pays(s), "{s}");
        }
    }
}
