//! The window: Home, History, Settings and About, and the small bar that
//! floats over the other apps while OpenAir works.

use std::sync::mpsc::{Receiver, Sender, channel};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use eframe::egui::{
    self, Align, Context, CornerRadius, Frame, Image, Key, Layout, Margin, Pos2, RichText, ScrollArea, Sense, Stroke,
    StrokeKind, Ui, ViewportCommand, WindowLevel, vec2,
};
use openair_client_core::protocol::Mode;

use crate::look::{self, DARK, Icon, Look, Pal, body, card, display, input, pal, semi, text};
use crate::steps;
use crate::store::{History, Keys, Past, SERVICES, Settings, service};
use crate::worker::{self, Brain, FromRun, Task, ToRun};

pub const FULL: [f32; 2] = [980.0, 700.0];
pub const BAR: [f32; 2] = [400.0, 64.0];
const BAR_ASKING: f32 = 196.0;
/// How long the brain waits for an answer before it takes silence as a no.
const ASK_WAIT: Duration = Duration::from_secs(60);

const MODES: [(Mode, &str, &str); 3] = [
    (
        Mode::DryRun,
        "Dry run",
        "Shows every step it would take. Nothing on your computer changes.",
    ),
    (
        Mode::Background,
        "Background",
        "Works inside the app you pick. Your pointer stays put.",
    ),
    (Mode::Guide, "Guide", "Points and explains. You do the clicking."),
];

#[derive(Clone, Copy, PartialEq)]
enum Page {
    Home,
    History,
    Settings,
    About,
}

struct Step {
    id: String,
    text: String,
    start: Instant,
    end: Option<(Duration, Option<String>)>,
}

struct Run {
    task: Task,
    start: Instant,
    end: Option<(Duration, Result<(), String>)>,
    now: String,
    steps: Vec<Step>,
    said: Vec<String>,
    ask: Option<(String, String, Instant)>,
    consent: Option<(Vec<String>, Option<String>)>,
    stopping: bool,
    /// The MCP settings to paste in the user's AI agent.
    connect: Option<String>,
    to: Sender<ToRun>,
    from: Receiver<FromRun>,
}

impl Run {
    fn live(&self) -> bool {
        self.end.is_none()
    }
    fn time(&self) -> String {
        let s = self
            .end
            .as_ref()
            .map_or_else(|| self.start.elapsed(), |e| e.0)
            .as_secs();
        format!("{}:{:02}", s / 60, s % 60)
    }
    /// What to show in one line.
    fn line(&self) -> String {
        match (&self.end, &self.ask, self.stopping) {
            (Some((_, Ok(()))), ..) => "Done".into(),
            (Some((_, Err(e))), ..) => e.lines().next().unwrap_or("Stopped").into(),
            (None, _, true) => "Stopping".into(),
            (None, Some(_), _) => "Waiting for you".into(),
            // Between steps the last one stays up, not a bare "Working".
            _ => match self.steps.last() {
                Some(s) if s.end.is_none() || self.now == "Working" => s.text.clone(),
                _ => self.now.clone(),
            },
        }
    }
}

pub struct App {
    look: Look,
    demo: bool,
    settings: Settings,
    keys: Keys,
    history: History,
    brain: Arc<Mutex<Brain>>,
    page: Page,
    command: String,
    key_text: String,
    model_text: String,
    note: Option<String>,
    run: Option<Run>,
    floating: bool,
    /// The bar came up by itself for this task and goes when it ends.
    floated_for_run: bool,
    bar_height: f32,
}

impl App {
    pub fn new(cc: &eframe::CreationContext, demo: bool) -> Self {
        let settings = if demo {
            Settings {
                mode: "background".into(),
                app: "Mail".into(),
                ask: true,
                ..Default::default()
            }
        } else {
            Settings::load()
        };
        let look = Look::load(&cc.egui_ctx);
        look::set_theme(&cc.egui_ctx, &settings.theme);
        App {
            look,
            demo,
            model_text: settings.model(),
            settings,
            keys: Keys::default(),
            history: if demo { History::default() } else { History::load() },
            brain: Arc::default(),
            page: Page::Home,
            command: String::new(),
            key_text: String::new(),
            note: None,
            run: None,
            floating: false,
            floated_for_run: false,
            bar_height: BAR[1],
        }
    }

    fn save(&mut self) {
        if !self.demo
            && let Err(e) = self.settings.save()
        {
            self.note = Some(e);
        }
    }

    fn has_key(&mut self) -> bool {
        self.demo || self.keys.has(service(&self.settings.service))
    }

    fn mode(&self) -> Mode {
        Mode::parse(&self.settings.mode)
            .filter(|m| MODES.iter().any(|x| x.0 == *m))
            .unwrap_or(Mode::DryRun)
    }

    fn app_name(&self) -> Option<String> {
        Some(self.settings.app.trim().to_string()).filter(|a| !a.is_empty())
    }

    fn start(&mut self, ctx: &Context) {
        let what = self.command.trim().to_string();
        let agent = self.settings.agent() && !self.demo;
        let what = if agent {
            "Your AI agent works through OpenAir".into()
        } else {
            what
        };
        if what.is_empty() || self.run.as_ref().is_some_and(Run::live) {
            return;
        }
        self.note = None;
        let mode = self.mode();
        let app = self.app_name();
        if mode == Mode::Background && app.is_none() {
            self.note = Some("Background works inside one app. Type its name first.".into());
            return;
        }
        let s = service(&self.settings.service);
        let key = if self.demo || s.key_env.is_empty() {
            None
        } else {
            match self.keys.get(s) {
                Some(k) => Some((s.key_env.to_string(), k)),
                None => {
                    self.note = Some(format!("Add your {} key first.", s.name));
                    return;
                }
            }
        };
        let task = Task {
            text: what,
            mode,
            app,
            ask: self.settings.ask,
            decider: if self.demo {
                "fake".into()
            } else {
                self.settings.decider()
            },
            agent,
            provider: if self.demo {
                "fake".into()
            } else {
                self.settings.provider()
            },
            key,
            demo: self.demo,
        };
        let (tell, from) = channel();
        let wake = ctx.clone();
        let to = worker::start(task.clone(), self.brain.clone(), tell, move || wake.request_repaint());
        self.command.clear();
        self.page = Page::Home;
        self.run = Some(Run {
            task,
            start: Instant::now(),
            end: None,
            now: "Starting".into(),
            steps: vec![],
            said: vec![],
            ask: None,
            consent: None,
            stopping: false,
            connect: None,
            to,
            from,
        });
    }

    /// Take in what the running task said since the last frame.
    fn listen(&mut self, ctx: &Context) {
        let Some(run) = &mut self.run else { return };
        let (mut float, mut unfloat) = (false, false);
        while let Ok(e) = run.from.try_recv() {
            match e {
                FromRun::Now(s) => run.now = s,
                FromRun::Consent { recipients, app } => {
                    run.consent = Some((recipients, app));
                    unfloat = true;
                }
                FromRun::AgentReady(s) => run.connect = Some(s),
                FromRun::Working => {
                    run.consent = None;
                    float = self.settings.float && !run.task.agent && run.task.mode != Mode::DryRun;
                }
                FromRun::StepStarted { id, text } => run.steps.push(Step {
                    id,
                    text,
                    start: Instant::now(),
                    end: None,
                }),
                FromRun::StepEnded { id, problem } => {
                    if let Some(s) = run.steps.iter_mut().find(|s| s.id == id && s.end.is_none()) {
                        s.end = Some((s.start.elapsed(), problem));
                    }
                }
                FromRun::Said(s) => run.said.push(s),
                FromRun::Ask { id, what } => run.ask = Some((id, what, Instant::now())),
                FromRun::Answered => run.ask = None,
                FromRun::Ended(r) => {
                    run.ask = None;
                    run.consent = None;
                    // A step the end cut off did not happen.
                    for s in run.steps.iter_mut().filter(|s| s.end.is_none()) {
                        s.end = Some((s.start.elapsed(), Some("Not done".into())));
                    }
                    let result = match &r {
                        Ok(()) => run.said.last().cloned().unwrap_or_else(|| "Done".into()),
                        Err(e) => e.clone(),
                    };
                    let past = Past {
                        text: run.task.text.clone(),
                        done: r.is_ok(),
                        result,
                        steps: run.steps.iter().filter(|s| matches!(s.end, Some((_, None)))).count(),
                        at: now(),
                    };
                    self.history.add(past);
                    run.end = Some((run.start.elapsed(), r));
                    unfloat |= self.floated_for_run;
                }
            }
        }
        if float && !self.floating {
            self.floated_for_run = true;
            self.set_floating(ctx, true);
        }
        if unfloat && self.floating {
            self.set_floating(ctx, false);
        }
    }

    fn stop(&mut self) {
        if let Some(r) = self.run.as_mut().filter(|r| r.live()) {
            r.stopping = true;
            let _ = r.to.send(ToRun::Stop);
        }
    }

    fn answer(&mut self, yes: bool) {
        if let Some(r) = &mut self.run
            && let Some((id, ..)) = r.ask.take()
        {
            let _ = r.to.send(ToRun::Confirm(id, yes));
        }
    }

    fn set_floating(&mut self, ctx: &Context, on: bool) {
        self.floating = on;
        if !on {
            self.floated_for_run = false;
        }
        let screen = ctx.input(|i| i.viewport().monitor_size).unwrap_or(vec2(1280.0, 800.0));
        ctx.send_viewport_cmd(ViewportCommand::Decorations(!on));
        ctx.send_viewport_cmd(ViewportCommand::WindowLevel(if on {
            WindowLevel::AlwaysOnTop
        } else {
            WindowLevel::Normal
        }));
        let size = if on {
            vec2(BAR[0], BAR[1])
        } else {
            vec2(FULL[0], FULL[1])
        };
        self.bar_height = BAR[1];
        ctx.send_viewport_cmd(ViewportCommand::InnerSize(size));
        let at = if on {
            // Top, in the middle: clear of taskbars and of most apps' work.
            Pos2::new((screen.x - size.x) / 2.0, 24.0)
        } else {
            ((screen - size) / 2.0).max(vec2(0.0, 0.0)).to_pos2()
        };
        ctx.send_viewport_cmd(ViewportCommand::OuterPosition(at));
    }

    // ---- the floating bar -------------------------------------------------

    fn bar(&mut self, ui: &mut Ui) {
        let ctx = ui.ctx().clone();
        let p = pal(&ctx);
        let asking = self.run.as_ref().and_then(|r| r.ask.clone());
        let height = if asking.is_some() { BAR_ASKING } else { BAR[1] };
        if height != self.bar_height {
            self.bar_height = height;
            ctx.send_viewport_cmd(ViewportCommand::InnerSize(vec2(BAR[0], height)));
        }
        let all = ui.max_rect();
        ui.painter().rect_filled(all, CornerRadius::same(0), p.surface);
        ui.painter().rect_stroke(
            all,
            CornerRadius::same(0),
            Stroke::new(1.0, p.line_strong),
            StrokeKind::Inside,
        );
        let live = self.run.as_ref().is_some_and(Run::live);
        Frame::new().inner_margin(Margin::symmetric(14, 12)).show(ui, |ui| {
            ui.horizontal(|ui| {
                ui.set_height(40.0);
                let mark = ui.add(
                    Image::new(&self.look.openair)
                        .fit_to_exact_size(vec2(32.0, 32.0))
                        .sense(Sense::drag()),
                );
                if mark.drag_started() {
                    ctx.send_viewport_cmd(ViewportCommand::StartDrag);
                }
                mark.on_hover_text("Drag to move")
                    .on_hover_cursor(egui::CursorIcon::Grab);
                if live {
                    let line = self.run.as_ref().map(Run::line).unwrap_or_default();
                    ui.allocate_ui_with_layout(
                        vec2(ui.available_width() - 142.0, 40.0),
                        Layout::left_to_right(Align::Center),
                        |ui| {
                            ui.add(egui::Label::new(RichText::new(line).font(semi(13.5)).color(p.ink)).truncate());
                        },
                    );
                } else {
                    let r = input(
                        ui,
                        &mut self.command,
                        "Ask OpenAir to do something",
                        false,
                        ui.available_width() - 88.0,
                        "bar",
                    );
                    if r.lost_focus() && ui.input(|i| i.key_pressed(Key::Enter)) {
                        self.start(&ctx);
                    }
                }
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    if self
                        .look
                        .round(ui, "Open the window", Icon::AppWindow, 34.0, false)
                        .clicked()
                    {
                        self.set_floating(&ctx, false);
                    }
                    if live {
                        if self.look.button(ui, "Stop", Some(Icon::Square), false).clicked() {
                            self.stop();
                        }
                    } else if self.look.round(ui, "Start", Icon::ArrowUp, 34.0, true).clicked() {
                        self.start(&ctx);
                    }
                });
            });
            if let Some((_, what, since)) = asking {
                ui.add_space(4.0);
                self.question(ui, &what, since);
            }
        });
    }

    fn question(&mut self, ui: &mut Ui, what: &str, since: Instant) {
        let p = pal(ui.ctx());
        Frame::new()
            .fill(p.soft)
            .corner_radius(CornerRadius::same(14))
            .inner_margin(Margin::same(14))
            .show(ui, |ui| {
                ui.set_width(ui.available_width());
                ui.horizontal(|ui| {
                    self.look.icon(ui, Icon::Hand, 20.0, p.action);
                    ui.add(
                        egui::Label::new(RichText::new(steps::question(what)).font(semi(14.0)).color(p.ink)).truncate(),
                    );
                });
                let left = ASK_WAIT.saturating_sub(since.elapsed()).as_secs();
                text(
                    ui,
                    &format!("If you don't choose in {left} s, OpenAir won't do it."),
                    body(12.5),
                    p.ink2,
                );
                ui.horizontal(|ui| {
                    if self.look.button(ui, "Do it now", None, true).clicked() {
                        self.answer(true);
                    }
                    if self.look.button(ui, "Don't", None, false).clicked() {
                        self.answer(false);
                    }
                });
            });
    }

    // ---- the window -------------------------------------------------------

    fn nav(&mut self, ui: &mut Ui) {
        let p = pal(ui.ctx());
        ui.add_space(18.0);
        ui.horizontal(|ui| {
            ui.add_space(6.0);
            ui.add(Image::new(&self.look.openair).fit_to_exact_size(vec2(30.0, 30.0)));
            text(ui, "OpenAir", display(18.0), p.ink);
        });
        ui.add_space(16.0);
        for (page, name, icon) in [
            (Page::Home, "Home", Icon::House),
            (Page::History, "History", Icon::History),
            (Page::Settings, "Settings", Icon::Settings),
            (Page::About, "About", Icon::Info),
        ] {
            let on = self.page == page;
            let (r, resp) = ui.allocate_exact_size(vec2(ui.available_width(), 42.0), Sense::click());
            let enabled = ui.is_enabled();
            resp.widget_info(|| egui::WidgetInfo::selected(egui::Role::Button, enabled, on, name));
            if on || resp.hovered() {
                ui.painter()
                    .rect_filled(r, CornerRadius::same(12), if on { p.soft } else { p.sunken });
            }
            look::focus_ring(ui, &resp, r, 12, p);
            let ink = if on { p.action } else { p.ink2 };
            self.look
                .paint(ui, icon, Pos2::new(r.left() + 22.0, r.center().y), 18.0, ink);
            ui.painter().text(
                Pos2::new(r.left() + 44.0, r.center().y),
                egui::Align2::LEFT_CENTER,
                name,
                semi(14.0),
                ink,
            );
            if resp.on_hover_cursor(egui::CursorIcon::PointingHand).clicked() {
                self.page = page;
                self.note = None;
            }
        }
        ui.with_layout(Layout::bottom_up(Align::Min), |ui| {
            ui.add_space(18.0);
            ui.horizontal(|ui| {
                ui.add_space(6.0);
                text(ui, "by", body(12.5), p.ink3);
                ui.add(Image::new(&self.look.timidlly_mark).fit_to_exact_size(vec2(20.0, 20.0)));
                let mark = if dark(p) {
                    &self.look.timidlly_dark
                } else {
                    &self.look.timidlly_light
                };
                ui.add(Image::new(mark).fit_to_exact_size(vec2(74.0, 20.0)));
            });
        });
    }

    fn home(&mut self, ui: &mut Ui) {
        let ctx = ui.ctx().clone();
        let p = pal(&ctx);
        let wide = ui.available_width();
        ui.horizontal(|ui| {
            text(ui, "What should I do?", display(26.0), p.ink);
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                if self
                    .look
                    .round(ui, "Float over my apps", Icon::Monitor, 34.0, false)
                    .clicked()
                {
                    self.set_floating(&ctx, true);
                }
                let live = self.run.as_ref().is_some_and(Run::live);
                let state = match &self.run {
                    Some(r) if r.ask.is_some() => "Waiting for you",
                    Some(r) if r.live() => "Working",
                    _ => "Ready",
                };
                text(ui, state, semi(13.0), p.ink);
                let (r, _) = ui.allocate_exact_size(vec2(10.0, 10.0), Sense::hover());
                ui.painter()
                    .circle_filled(r.center(), 4.0, if live { p.action } else { p.brand });
            });
        });
        let has_key = self.has_key();
        ui.horizontal(|ui| {
            self.look.icon(ui, Icon::Eye, 16.0, p.action);
            let what = self
                .app_name()
                .map_or("your whole screen".into(), |a| format!("one app, {a},"));
            let who = service(&self.settings.service);
            let line = match (self.demo, who.key_env.is_empty()) {
                (false, _) if self.settings.agent() => {
                    format!("Your AI agent sees {} while it works.", what.trim_end_matches(','))
                }
                (true, _) => "Demo. Nothing on this computer is read or touched.".into(),
                (_, true) => format!("OpenAir sees {what} and it stays on this computer.").replace(",,", ","),
                _ => format!(
                    "OpenAir sends {} to {} while it works.",
                    what.trim_end_matches(','),
                    who.name
                ),
            };
            text(ui, &line, body(13.0), p.ink2);
        });
        ui.add_space(6.0);
        if !has_key {
            self.key_card(ui);
            ui.add_space(6.0);
        }
        let live = self.run.as_ref().is_some_and(Run::live);
        ui.add_enabled_ui(!live, |ui| {
            if self.settings.agent() && !self.demo {
                if !live {
                    self.agent_card(ui);
                }
                return;
            }
            ui.horizontal(|ui| {
                let r = input(
                    ui,
                    &mut self.command,
                    "Ask OpenAir to do something",
                    false,
                    wide - 50.0,
                    "command",
                );
                let enter = r.lost_focus() && ui.input(|i| i.key_pressed(Key::Enter));
                if self.look.round(ui, "Start", Icon::ArrowUp, 38.0, true).clicked() || enter {
                    self.start(&ctx);
                }
            });
        });
        ui.add_enabled_ui(!live, |ui| {
            ui.add_space(4.0);
            let on = MODES.iter().position(|m| m.0 == self.mode()).unwrap_or(0);
            if let Some(i) = self.look.segments(ui, wide, &MODES.map(|m| m.1), on) {
                self.settings.mode = MODES[i].0.as_str().into();
                self.save();
            }
            ui.horizontal(|ui| {
                ui.set_height(38.0);
                text(ui, MODES[on].2, body(13.0), p.ink2);
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    let hint = if self.mode() == Mode::Background {
                        "App to work in"
                    } else {
                        "One app, or empty for all"
                    };
                    let r = input(ui, &mut self.settings.app, hint, false, 230.0, "app");
                    if r.lost_focus() {
                        self.save();
                    }
                });
            });
        });
        if let Some(n) = self.note.clone() {
            ui.horizontal(|ui| {
                self.look.icon(ui, Icon::Info, 16.0, p.action);
                text(ui, &n, semi(13.0), p.ink);
            });
        }
        ui.add_space(4.0);
        if let Some((_, what, since)) = self.run.as_ref().and_then(|r| r.ask.clone()) {
            self.question(ui, &what, since);
        }
        self.run_card(ui);
        if self.run.is_none() && (self.demo || !self.settings.agent()) {
            text(ui, "Try one of these", semi(13.0), p.ink2);
            for (icon, idea) in [
                (Icon::Sparkles, "Reply to the last mail and say I'll be there at five"),
                (Icon::AppWindow, "Turn on dark mode in this app"),
                (Icon::Pointer, "Show me how to share this file"),
            ] {
                let r = card(p.sunken).inner_margin(Margin::symmetric(16, 12)).show(ui, |ui| {
                    ui.set_width(ui.available_width());
                    ui.horizontal(|ui| {
                        self.look.icon(ui, icon, 17.0, p.action);
                        text(ui, idea, body(14.0), p.ink);
                    });
                });
                let resp = ui.interact(r.response.rect, ui.scope_id().with(idea), Sense::click());
                let enabled = ui.is_enabled();
                look::named(&resp, egui::Role::Button, enabled, idea);
                look::focus_ring(ui, &resp, r.response.rect, 14, p);
                if resp.on_hover_cursor(egui::CursorIcon::PointingHand).clicked() {
                    self.command = idea.into();
                    ctx.memory_mut(|m| m.request_focus(egui::Id::unique("command")));
                }
            }
        }
    }

    fn run_card(&mut self, ui: &mut Ui) {
        let p = pal(ui.ctx());
        let Some(run) = &self.run else { return };
        let (live, time) = (run.live(), run.time());
        let mut stop = false;
        card(p.sunken).show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.horizontal(|ui| {
                ui.set_height(34.0);
                let w = ui.available_width() - 150.0;
                ui.allocate_ui_with_layout(vec2(w, 34.0), Layout::left_to_right(Align::Center), |ui| {
                    ui.add(egui::Label::new(RichText::new(&run.task.text).font(semi(15.0)).color(p.ink)).truncate());
                });
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    if live && self.look.button(ui, "Stop", Some(Icon::Square), false).clicked() {
                        stop = true;
                    }
                    text(ui, &time, body(13.0), p.ink2);
                });
            });
            if let Some(connect) = run.connect.as_ref().filter(|_| live) {
                ui.horizontal(|ui| {
                    text(ui, "Add this to your AI agent's MCP settings", body(13.0), p.ink2);
                    if self.look.button(ui, "Copy", None, false).clicked() {
                        ui.ctx().copy_text(connect.clone());
                    }
                });
                card(p.surface).inner_margin(Margin::same(12)).show(ui, |ui| {
                    ui.set_width(ui.available_width());
                    ui.add(
                        egui::Label::new(RichText::new(connect).font(body(12.5)).color(p.ink))
                            .wrap()
                            .selectable(true),
                    );
                });
            }
            for s in &run.steps {
                ui.horizontal(|ui| {
                    ui.set_height(26.0);
                    let (r, _) = ui.allocate_exact_size(vec2(22.0, 22.0), Sense::hover());
                    let (ink, note) = match &s.end {
                        Some((took, None)) => {
                            ui.painter().circle_filled(r.center(), 10.0, p.soft);
                            self.look.paint(ui, Icon::Check, r.center(), 13.0, p.action);
                            let took = took.as_secs_f32();
                            (
                                p.ink,
                                if took < 0.1 {
                                    String::new()
                                } else {
                                    format!("{took:.1} s")
                                },
                            )
                        }
                        Some((_, Some(why))) => {
                            ui.painter()
                                .circle_stroke(r.center(), 9.5, Stroke::new(1.0, p.line_strong));
                            self.look.paint(ui, Icon::X, r.center(), 12.0, p.ink3);
                            (p.ink3, why.clone())
                        }
                        None => {
                            ui.painter().circle_stroke(r.center(), 9.0, Stroke::new(2.0, p.action));
                            (p.ink, String::new())
                        }
                    };
                    ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                        text(ui, &note, body(12.5), p.ink3);
                        ui.with_layout(Layout::left_to_right(Align::Center), |ui| {
                            let font = if s.end.is_none() { semi(14.0) } else { body(14.0) };
                            ui.add(egui::Label::new(RichText::new(&s.text).font(font).color(ink)).truncate());
                        });
                    });
                });
            }
            if live && run.ask.is_none() && run.steps.last().is_none_or(|s| s.end.is_some()) {
                ui.horizontal(|ui| {
                    ui.set_height(26.0);
                    ui.add_sized([22.0, 22.0], egui::Spinner::new().size(16.0).color(p.action));
                    text(
                        ui,
                        &if run.stopping {
                            "Stopping".into()
                        } else {
                            run.now.clone()
                        },
                        body(14.0),
                        p.ink2,
                    );
                });
            }
            for s in &run.said {
                ui.add_space(2.0);
                ui.add(
                    egui::Label::new(RichText::new(s).font(body(14.0)).color(p.ink))
                        .wrap()
                        .selectable(true),
                );
            }
            match &run.end {
                Some((_, Err(e))) => {
                    ui.horizontal_top(|ui| {
                        self.look.icon(ui, Icon::Info, 17.0, p.action);
                        ui.add(
                            egui::Label::new(RichText::new(e).font(semi(13.5)).color(p.ink))
                                .wrap()
                                .selectable(true),
                        );
                    });
                }
                Some((_, Ok(()))) => {
                    ui.horizontal(|ui| {
                        self.look.icon(ui, Icon::CircleCheck, 17.0, p.action);
                        let what = if run.task.mode == Mode::DryRun {
                            "Dry run finished. Nothing was changed."
                        } else {
                            "Done"
                        };
                        text(ui, what, semi(13.5), p.action);
                    });
                }
                None => {}
            }
        });
        if stop {
            self.stop();
        }
    }

    fn agent_card(&mut self, ui: &mut Ui) {
        let p = pal(ui.ctx());
        let ctx = ui.ctx().clone();
        card(p.soft).show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.horizontal(|ui| {
                self.look.icon(ui, Icon::Sparkles, 18.0, p.action);
                text(ui, "Let your AI agent work through OpenAir", semi(14.5), p.ink);
            });
            text(
                ui,
                "It sees what you choose below and sends each step. You can stop it at any time.",
                body(13.0),
                p.ink2,
            );
            if self.look.button(ui, "Start", None, true).clicked() {
                self.start(&ctx);
            }
        });
    }

    fn key_card(&mut self, ui: &mut Ui) {
        let p = pal(ui.ctx());
        let s = service(&self.settings.service);
        card(p.soft).show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.horizontal(|ui| {
                self.look.icon(ui, Icon::Key, 18.0, p.action);
                text(ui, &format!("Add your {} key to start", s.name), semi(14.5), p.ink);
            });
            text(
                ui,
                "It goes in this computer's password store. You can pick another AI in Settings.",
                body(13.0),
                p.ink2,
            );
            self.key_row(ui);
        });
    }

    fn key_row(&mut self, ui: &mut Ui) {
        let s = service(&self.settings.service);
        ui.horizontal(|ui| {
            let w = (ui.available_width() - 84.0).min(440.0);
            let r = input(ui, &mut self.key_text, "Paste your API key", true, w, "key");
            let enter = r.lost_focus() && ui.input(|i| i.key_pressed(Key::Enter));
            if (self.look.button(ui, "Save", None, true).clicked() || enter) && !self.key_text.trim().is_empty() {
                let stored = self.keys.set(s, self.key_text.trim());
                self.key_text.clear();
                self.note = Some(if stored {
                    format!("Your {} key is saved.", s.name)
                } else {
                    "This computer has no password store that OpenAir can use, so the key works until you close OpenAir.".into()
                });
            }
        });
    }

    fn consent(&mut self, ui: &mut Ui, recipients: &[String], app: Option<&str>) {
        let p = pal(ui.ctx());
        let mut answer = None;
        ui.add_space(24.0);
        text(ui, "What is sent, and to whom", display(26.0), p.ink);
        ui.add_space(6.0);
        let what = app.map_or("Pictures of your whole screen".into(), |a| {
            format!("Pictures of {a}, with the rest blacked out")
        });
        card(p.sunken).show(ui, |ui| {
            ui.set_width(ui.available_width());
            for (icon, head, line) in [
                (
                    Icon::Eye,
                    what.as_str(),
                    "Taken only while a task runs, with the names of buttons and fields.",
                ),
                (
                    Icon::Sparkles,
                    "What you ask for",
                    "Your words, so the AI knows what to do.",
                ),
                (
                    Icon::Key,
                    "Password boxes are never read",
                    "A picture shows only the dots in them, as you see them.",
                ),
            ] {
                ui.horizontal_top(|ui| {
                    self.look.icon(ui, icon, 20.0, p.action);
                    ui.vertical(|ui| {
                        ui.spacing_mut().item_spacing.y = 2.0;
                        text(ui, head, semi(14.5), p.ink);
                        text(ui, line, body(13.0), p.ink2);
                    });
                });
                ui.add_space(4.0);
            }
        });
        ui.add_space(6.0);
        text(ui, "It goes to", semi(13.5), p.ink2);
        for r in recipients {
            text(ui, r, semi(16.0), p.ink);
        }
        ui.add_space(12.0);
        ui.horizontal(|ui| {
            if self.look.button(ui, "I understand", None, true).clicked() {
                answer = Some(true);
            }
            if self.look.button(ui, "Not now", None, false).clicked() {
                answer = Some(false);
            }
        });
        ui.add_space(4.0);
        text(
            ui,
            "OpenAir asks again if someone new would receive it.",
            body(12.5),
            p.ink3,
        );
        if let (Some(yes), Some(r)) = (answer, &mut self.run) {
            r.consent = None;
            let _ = r.to.send(ToRun::Consent(yes));
        }
    }

    fn history_page(&mut self, ui: &mut Ui) {
        let ctx = ui.ctx().clone();
        let p = pal(&ctx);
        let mut again = None;
        ui.horizontal(|ui| {
            text(ui, "History", display(26.0), p.ink);
            if !self.history.items.is_empty() {
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    if self.look.button(ui, "Clear", Some(Icon::Trash), false).clicked() {
                        self.history.clear();
                    }
                });
            }
        });
        ui.add_space(4.0);
        if self.history.items.is_empty() {
            text(
                ui,
                "Tasks you give OpenAir show up here. They stay on this computer.",
                body(14.0),
                p.ink2,
            );
        }
        for h in &self.history.items {
            card(p.sunken).show(ui, |ui| {
                ui.set_width(ui.available_width());
                ui.horizontal(|ui| {
                    let (icon, ink) = if h.done {
                        (Icon::CircleCheck, p.action)
                    } else {
                        (Icon::X, p.ink3)
                    };
                    self.look.icon(ui, icon, 18.0, ink);
                    ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                        if self.look.round(ui, "Ask again", Icon::Play, 32.0, false).clicked() {
                            again = Some(h.text.clone());
                        }
                        text(ui, &ago(now().saturating_sub(h.at)), body(12.5), p.ink3);
                        ui.with_layout(Layout::left_to_right(Align::Center), |ui| {
                            ui.add(egui::Label::new(RichText::new(&h.text).font(semi(14.5)).color(p.ink)).truncate());
                        });
                    });
                });
                let steps = match h.steps {
                    1 => "1 step".into(),
                    n => format!("{n} steps"),
                };
                ui.add(
                    egui::Label::new(
                        RichText::new(format!("{steps}. {}", h.result))
                            .font(body(13.0))
                            .color(p.ink2),
                    )
                    .wrap(),
                );
            });
        }
        if let Some(t) = again {
            self.command = t;
            self.page = Page::Home;
            ctx.memory_mut(|m| m.request_focus(egui::Id::unique("command")));
        }
    }

    fn settings_page(&mut self, ui: &mut Ui) {
        let p = pal(ui.ctx());
        text(ui, "Settings", display(26.0), p.ink);
        ui.add_space(2.0);
        text(ui, "The AI that does the thinking", semi(13.5), p.ink2);
        let live = self.run.as_ref().is_some_and(Run::live);
        ui.add_enabled_ui(!live, |ui| {
            let names = SERVICES.each_ref().map(|s| s.name);
            let on = SERVICES
                .iter()
                .position(|s| s.id == service(&self.settings.service).id)
                .unwrap_or(0);
            if let Some(i) = self.look.segments(ui, ui.available_width(), &names, on) {
                self.settings.service = SERVICES[i].id.into();
                self.model_text = self.settings.model();
                self.key_text.clear();
                self.note = None;
                self.save();
            }
            let s = service(&self.settings.service);
            text(ui, s.about, body(13.0), p.ink2);
            if !s.key_env.is_empty() {
                if self.keys.has(s) {
                    ui.horizontal(|ui| {
                        self.look.icon(ui, Icon::CircleCheck, 18.0, p.action);
                        text(ui, &format!("Your {} key is here", s.name), semi(14.0), p.ink);
                        if self.look.button(ui, "Remove", Some(Icon::Trash), false).clicked() {
                            self.keys.remove(s);
                            self.note = Some(format!("Your {} key is removed from this computer.", s.name));
                        }
                    });
                } else {
                    self.key_row(ui);
                }
            }
            if let Some(n) = self.note.clone() {
                text(ui, &n, semi(13.0), p.action);
            }
            if s.id == crate::store::AGENT {
                return;
            }
            self.row(
                ui,
                "Model",
                "Leave it unless you know which one you want.",
                |app, ui| {
                    let r = input(ui, &mut app.model_text, s.model, false, 300.0, "model");
                    if r.lost_focus() {
                        let m = app.model_text.trim().to_string();
                        if m.is_empty() || m == s.model {
                            app.settings.models.remove(s.id);
                        } else {
                            app.settings.models.insert(s.id.into(), m);
                        }
                        app.model_text = app.settings.model();
                        app.save();
                    }
                },
            );
        });
        ui.add_space(6.0);
        text(ui, "While it works", semi(13.5), p.ink2);
        self.row(
            ui,
            "Ask before sending or deleting",
            "Off: OpenAir asks only before it pays.",
            |app, ui| {
                if app
                    .look
                    .toggle(ui, "Ask before sending or deleting", &mut app.settings.ask)
                {
                    app.save();
                }
            },
        );
        self.row(
            ui,
            "Float over my apps",
            "Shrinks to a small bar while a task runs.",
            |app, ui| {
                if app.look.toggle(ui, "Float over my apps", &mut app.settings.float) {
                    app.save();
                }
            },
        );
        self.row(ui, "Light or dark", "System follows your computer.", |app, ui| {
            const LOOKS: [&str; 3] = ["system", "light", "dark"];
            let on = LOOKS.iter().position(|l| *l == app.settings.theme).unwrap_or(0);
            if let Some(i) = app.look.segments(ui, 260.0, &["System", "Light", "Dark"], on) {
                app.settings.theme = LOOKS[i].into();
                look::set_theme(ui.ctx(), LOOKS[i]);
                app.save();
            }
        });
        self.row(
            ui,
            "Stop everything",
            "Press Esc twice in any app, or press Stop.",
            |_, ui| {
                text(ui, "Always on", semi(13.0), p.action);
            },
        );
        self.row(ui, "Password boxes", "What you type in them is never read.", |_, ui| {
            text(ui, "Always on", semi(13.0), p.action);
        });
    }

    /// A settings line: what it is on the left, its control on the right.
    fn row(&mut self, ui: &mut Ui, name: &str, about: &str, control: impl FnOnce(&mut Self, &mut Ui)) {
        let p = pal(ui.ctx());
        ui.separator();
        ui.horizontal(|ui| {
            ui.vertical(|ui| {
                ui.spacing_mut().item_spacing.y = 2.0;
                text(ui, name, semi(14.0), p.ink);
                text(ui, about, body(12.5), p.ink2);
            });
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| control(self, ui));
        });
    }

    fn about_page(&mut self, ui: &mut Ui) {
        let p = pal(ui.ctx());
        ui.horizontal(|ui| {
            ui.add(Image::new(&self.look.openair).fit_to_exact_size(vec2(64.0, 64.0)));
            ui.vertical(|ui| {
                text(ui, "OpenAir", display(26.0), p.ink);
                let kind = if cfg!(feature = "production") {
                    ""
                } else {
                    ", test version"
                };
                text(
                    ui,
                    &format!("Version {}{kind}. By Timidlly.", env!("CARGO_PKG_VERSION")),
                    body(13.5),
                    p.ink2,
                );
            });
        });
        ui.add_space(8.0);
        text(
            ui,
            "Tell your computer what to do, and OpenAir does it in your apps.",
            body(14.5),
            p.ink,
        );
        text(
            ui,
            "OpenAir is built on Freefall, an open source project under the MIT License.",
            body(13.5),
            p.ink2,
        );
        ui.add_space(8.0);
        for (name, words) in [
            ("Freefall license (MIT)", include_str!("../../../LICENSE")),
            ("Inter font license (OFL)", include_str!("../assets/Inter-OFL.txt")),
            (
                "Space Grotesk font license (OFL)",
                include_str!("../assets/SpaceGrotesk-OFL.txt"),
            ),
        ] {
            egui::CollapsingHeader::new(RichText::new(name).font(semi(14.0)).color(p.ink)).show(ui, |ui| {
                ui.add(
                    egui::Label::new(RichText::new(words).font(body(12.5)).color(p.ink2))
                        .wrap()
                        .selectable(true),
                );
            });
        }
    }
}

impl eframe::App for App {
    fn logic(&mut self, ctx: &Context, _: &mut eframe::Frame) {
        self.listen(ctx);
        // The clock and the countdown.
        if self.run.as_ref().is_some_and(Run::live) {
            ctx.request_repaint_after(Duration::from_millis(500));
        }
    }

    fn ui(&mut self, ui: &mut Ui, _: &mut eframe::Frame) {
        let p = pal(ui.ctx());
        if self.floating {
            self.bar(ui);
            return;
        }
        egui::Panel::left("nav")
            .exact_size(200.0)
            .resizable(false)
            .show_separator_line(false)
            .frame(Frame::new().fill(p.bg).inner_margin(Margin::symmetric(14, 0)))
            .show(ui, |ui| self.nav(ui));
        let radius = CornerRadius {
            nw: 22,
            ..CornerRadius::ZERO
        };
        egui::CentralPanel::default()
            .frame(Frame::new().fill(p.bg))
            .show(ui, |ui| {
                Frame::new().fill(p.surface).corner_radius(radius).show(ui, |ui| {
                    ui.set_min_size(ui.available_size());
                    ScrollArea::vertical()
                        .id_salt(self.page as u8)
                        .stick_to_bottom(false)
                        .show(ui, |ui| {
                            Frame::new()
                                .inner_margin(Margin {
                                    left: 32,
                                    right: 32,
                                    top: 26,
                                    bottom: 26,
                                })
                                .show(ui, |ui| {
                                    ui.set_width(ui.available_width());
                                    let consent = self.run.as_ref().and_then(|r| r.consent.clone());
                                    match (consent, self.page) {
                                        (Some((who, app)), _) => self.consent(ui, &who, app.as_deref()),
                                        (_, Page::Home) => self.home(ui),
                                        (_, Page::History) => self.history_page(ui),
                                        (_, Page::Settings) => self.settings_page(ui),
                                        (_, Page::About) => self.about_page(ui),
                                    }
                                });
                        });
                });
            });
    }

    fn on_exit(&mut self, _: Option<&eframe::glow::Context>) {
        self.stop();
        // The task ends within a moment; its brain must not outlive the window.
        let end = Instant::now() + Duration::from_secs(3);
        while Instant::now() < end {
            if let Ok(mut b) = self.brain.try_lock() {
                *b = Brain::default();
                break;
            }
            std::thread::sleep(Duration::from_millis(30));
        }
    }
}

fn dark(p: Pal) -> bool {
    p.surface == DARK.surface
}

fn now() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_secs())
}

fn ago(s: u64) -> String {
    let n = |n: u64, unit: &str| format!("{n} {unit}{} ago", if n == 1 { "" } else { "s" });
    match s {
        0..60 => "Just now".into(),
        60..3600 => format!("{} min ago", s / 60),
        3600..86_400 => n(s / 3600, "hour"),
        _ => n(s / 86_400, "day"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn times_read_as_words() {
        assert_eq!(ago(59), "Just now");
        assert_eq!(ago(7200), "2 hours ago");
        assert_eq!(ago(86_400), "1 day ago");
    }
}
