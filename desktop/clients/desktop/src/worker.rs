//! One task, on its own thread: start the brain if it is not running, name
//! who receives the screen and wait for a yes, then run the session and tell
//! the window what happens. Same order as the command-line runner.

use std::net::SocketAddr;
use std::path::PathBuf;
use std::rc::Rc;
use std::sync::mpsc::{Receiver, Sender, TryRecvError};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use openair_client_core::backend::Backends;
use openair_client_core::brain::{self, StartedBrain};
use openair_client_core::consent::{self, Gate};
use openair_client_core::owner::{self, Listener, Place};
use openair_client_core::privacy::{AxNode, CaptureScope, TargetBinding, private_display};
use openair_client_core::protocol::{BrainEvent, DEFAULT_BRAIN_URL, Mode};
use openair_client_core::runner::FAKE_TARGET;
use openair_client_core::safety::ConfirmPolicy;
use openair_client_core::session::UserMonitor;
use openair_client_core::transport::{WsTransport, loopback_addr};
use openair_client_core::{Client, ClientConfig, disclosure, fakes};

use crate::steps;

#[derive(Clone)]
pub struct Task {
    pub text: String,
    pub mode: Mode,
    /// Work in and share only this app. None shares the whole screen.
    pub app: Option<String>,
    /// Ask before every risky step, not only the ones that pay.
    pub ask: bool,
    pub provider: String,
    /// Rates how risky a step is.
    pub decider: String,
    /// The user's own AI agent sends the steps over MCP, until Stop.
    pub agent: bool,
    /// The key's variable and value for the brain.
    pub key: Option<(String, String)>,
    /// A scripted brain and pretend screen: nothing on this computer is read.
    pub demo: bool,
}

pub enum ToRun {
    Stop,
    Consent(bool),
    Confirm(String, bool),
}

#[derive(Debug, Clone, PartialEq)]
pub enum FromRun {
    /// What OpenAir is doing now.
    Now(String),
    /// Who gets the screen. The run waits for `ToRun::Consent`.
    Consent {
        recipients: Vec<String>,
        app: Option<String>,
    },
    StepStarted {
        id: String,
        text: String,
    },
    StepEnded {
        id: String,
        problem: Option<String>,
    },
    Said(String),
    /// The user's AI agent can connect: the MCP settings for it.
    AgentReady(String),
    /// The yes is there: from here on OpenAir works.
    Working,
    /// A step waits for `ToRun::Confirm`.
    Ask {
        id: String,
        what: String,
    },
    Answered,
    Ended(Result<(), String>),
}

/// The brain the window started, kept between tasks.
#[derive(Default)]
pub struct Brain {
    running: Option<Running>,
}

struct Running {
    brain: StartedBrain,
    url: String,
    token: String,
    /// What it was started with: another model or key needs a new brain.
    made_for: (String, String, Option<(String, String)>),
}

const TASK_TIME: Duration = Duration::from_secs(15 * 60);

/// The Python that runs the brain: the one in the install, or
/// `OPENAIR_PYTHON` for a run from the source folder.
fn python() -> Option<PathBuf> {
    if let Some(p) = std::env::var_os("OPENAIR_PYTHON").filter(|p| !p.is_empty()) {
        return Some(p.into());
    }
    let exe = std::env::current_exe().ok()?;
    brain::bundled_python(&exe).or_else(|| brain::bundled_python_appimage(&exe))
}

impl Brain {
    /// The brain for this task: `(url, owner token)`.
    fn ensure(&mut self, t: &Task) -> Result<(String, Option<String>), String> {
        let want = (t.provider.clone(), t.decider.clone(), t.key.clone());
        if let Some(r) = &mut self.running {
            if r.made_for == want && r.brain.exited().is_none() {
                return Ok((r.url.clone(), Some(r.token.clone())));
            }
            self.running = None; // drops, and so stops, the old brain
        }
        let Some(python) = python() else {
            // Started by hand from the source folder: use a brain that is there.
            let addr = loopback_addr(DEFAULT_BRAIN_URL)?;
            if owner::listener(addr, Duration::from_secs(1)) == Listener::OpenAir {
                return Ok((DEFAULT_BRAIN_URL.into(), None));
            }
            return Err("OpenAir's own files are missing. Install OpenAir again.".into());
        };
        // Always a brain of our own: only it proves the token and has this key.
        let addr = free_place(loopback_addr(DEFAULT_BRAIN_URL)?)?;
        let token = owner::random_hex()?;
        let mut cmd = brain::command(&python, addr, &token);
        cmd.args(["--provider", &t.provider, "--decider", &t.decider, "--stt", "off"]);
        if t.demo {
            cmd.env("OPENAIR_FAKE_SCRIPT_FILE", demo_script()?);
            cmd.env("OPENAIR_FAKE_TTFT_MS", "700");
        }
        // Only the key picked in the window: one left in the environment
        // must not send anything to its company.
        for (name, _) in std::env::vars_os() {
            if name.to_string_lossy().ends_with("_API_KEY") {
                cmd.env_remove(name);
            }
        }
        cmd.env("OPENAIR_APP_KEYS", t.key.as_ref().map_or("", |k| k.0.as_str()));
        if let Some((name, value)) = &t.key {
            cmd.env(name, value);
        }
        no_console(&mut cmd);
        let brain = StartedBrain::start(cmd, addr, brain::START_WAIT)?;
        let url = owner::url(addr);
        self.running = Some(Running {
            brain,
            url: url.clone(),
            token: token.clone(),
            made_for: want,
        });
        Ok((url, Some(token)))
    }
}

/// What an AI agent's MCP settings need to work through this window.
fn agent_settings(url: &str) -> Result<String, String> {
    let python = python().ok_or("OpenAir's own files are missing. Install OpenAir again.")?;
    let port = loopback_addr(url)?.port().to_string();
    let server = serde_json::json!({
        "command": python,
        "args": ["-I", "-B", "-m", "openair.cli", "mcp"],
        "env": { "OPENAIR_PORT": port },
    });
    Ok(serde_json::json!({ "mcpServers": { "openair": server } }).to_string())
}

/// The asked port, or the next free one when any program holds it.
fn free_place(asked: SocketAddr) -> Result<SocketAddr, String> {
    let taken = |a| match owner::listener(a, Duration::from_secs(1)) {
        Listener::Nothing => Listener::Nothing,
        // Another OpenAir's brain serves only the window that started it.
        _ => Listener::Other,
    };
    match owner::place(asked, &taken)? {
        Place::Start { addr, .. } | Place::Use(addr) => Ok(addr),
    }
}

#[cfg(windows)]
fn no_console(cmd: &mut std::process::Command) {
    use std::os::windows::process::CommandExt;
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    cmd.creation_flags(CREATE_NO_WINDOW);
}
#[cfg(not(windows))]
fn no_console(_: &mut std::process::Command) {}

struct Screen {
    backends: Backends,
    target: Option<TargetBinding>,
    user: UserMonitor,
}

/// What the scripted brain answers in the demo, one reply per turn.
const DEMO_SCRIPT: &str = concat!(
    "press #1\nwait 900\n---\n",
    "type #2 \"I'll be there at five.\"\nwait 900\n---\n",
    "press #3\nwait 600\n---\n",
    "done \"Your reply is sent.\"\n",
);

/// The demo's pretend mail app.
fn demo_app() -> Vec<AxNode> {
    [
        ("button", "Priya: Dinner tonight", [600, 200, 80, 30]),
        ("field", "Message", [540, 260, 240, 40]),
        ("button", "Send", [600, 330, 80, 30]),
    ]
    .map(|(role, title, rect)| AxNode {
        role: role.into(),
        title: Some(title.into()),
        enabled: true,
        owner: Some(FAKE_TARGET),
        rect,
        ..Default::default()
    })
    .into()
}

fn demo_script() -> Result<PathBuf, String> {
    let path = std::env::temp_dir().join(format!("openair-demo-{}.txt", std::process::id()));
    std::fs::write(&path, DEMO_SCRIPT).map_err(|e| format!("Can't start the demo: {e}"))?;
    Ok(path)
}

fn screen(t: &Task) -> Result<Screen, String> {
    if t.demo {
        let target = t.app.as_ref().map(|_| FAKE_TARGET);
        let (backends, handles) = fakes::backends(target);
        *handles.tree.borrow_mut() = demo_app();
        return Ok(Screen {
            backends,
            target,
            user: Box::new(Vec::new),
        });
    }
    #[cfg(target_os = "linux")]
    {
        let real = openair_linux::real_backends(t.mode, t.app.as_deref())?;
        let monitor = openair_linux::require_monitor(t.mode, real.monitor)
            .map_err(|why| openair_linux::with_cause(why, real.monitor_error))?;
        Ok(Screen {
            backends: real.backends,
            target: real.target,
            user: openair_linux::user_monitor(monitor),
        })
    }
    #[cfg(windows)]
    {
        let real = openair_windows::real_backends(t.mode, t.app.as_deref())?;
        Ok(Screen {
            backends: real.backends,
            target: real.target,
            user: real.user_events,
        })
    }
    #[cfg(not(any(target_os = "linux", windows)))]
    Err("OpenAir's window runs on Windows and Linux. Use the Mac app on a Mac.".into())
}

fn client_name() -> &'static str {
    #[cfg(target_os = "linux")]
    return openair_linux::CLIENT_NAME;
    #[cfg(windows)]
    return openair_windows::CLIENT_NAME;
    #[cfg(not(any(target_os = "linux", windows)))]
    "openair-desktop/0.3"
}

/// Run `t` to its end and report it. `tell` also wakes the window.
pub fn run(t: Task, brain: Arc<Mutex<Brain>>, inbox: Receiver<ToRun>, tell: impl Fn(FromRun) + 'static) {
    let (tell, inbox) = (Rc::new(tell), Rc::new(inbox));
    let mut brain = brain.lock().unwrap_or_else(|e| e.into_inner());
    let end = go(&t, &mut brain, &inbox, &tell);
    let end = end.map_err(|e| match brain.running.as_mut().and_then(|r| r.brain.exited()) {
        Some(why) => {
            brain.running = None;
            format!("{e}\n{why}")
        }
        None => e,
    });
    tell(FromRun::Ended(end));
}

const STOPPED: &str = "Stopped. Nothing more was done.";

fn go(
    t: &Task,
    brain: &mut Brain,
    inbox: &Rc<Receiver<ToRun>>,
    tell: &Rc<impl Fn(FromRun) + 'static>,
) -> Result<(), String> {
    tell(FromRun::Now("Starting".into()));
    let (url, token) = brain.ensure(t)?;
    if stop_asked(inbox) {
        return Err(STOPPED.into());
    }
    let screen = screen(t)?;
    let mut cfg = ClientConfig::new(client_name());
    cfg.mode = t.mode;
    cfg.confirm = ConfirmPolicy::Ask;
    cfg.owner_token = token;
    if let Some(app) = &t.app {
        let binding = screen
            .target
            .ok_or("OpenAir can't find that app. Open it first, then try again.")?;
        let display = if cfg!(windows) && !t.demo {
            match screen.backends.capture.displays().as_slice() {
                [] => return Err("OpenAir can't find a screen.".into()),
                [only] => only.id,
                many => private_display(binding, many, &screen.backends.capture.windows())
                    .ok_or_else(|| format!("{app} has no window on the screen. Bring it up, then try again."))?,
            }
        } else {
            1
        };
        cfg.scope = CaptureScope::Private {
            display,
            binding,
            name: app.clone(),
        };
    }
    let socket = WsTransport::connect(&url, Duration::from_secs(5))?;
    let mut c = Client::new(cfg, socket, screen.backends);
    c.set_user_monitor(screen.user);
    let created = c.start(Duration::from_secs(10))?;

    // Nothing is captured before this yes. The gate keeps it per company, as
    // the command line does.
    let recipients = if t.agent {
        vec!["The AI agent you connect".to_string()]
    } else {
        disclosure::recipients(&created, &disclosure::env_base_url)
    };
    if !t.demo {
        let (say, answers) = (tell.clone(), inbox.clone());
        let (app, names) = (t.app.clone(), recipients.clone());
        let ask = Box::new(move |_: &str| {
            say(FromRun::Consent {
                recipients: names.clone(),
                app: app.clone(),
            });
            match answers.recv() {
                Ok(ToRun::Consent(true)) => Some("y".to_string()),
                _ => Some("n".to_string()),
            }
        });
        Gate::new(consent::default_path(), false, ask)
            .check(&recipients, &mut |_| {})
            .map_err(|_| "Nothing was sent, because you didn't agree.".to_string())?;
    }

    tell(FromRun::Working);
    tell(FromRun::Now("Looking at the screen".into()));
    if !c.capture_once()? {
        let why = c.log.pop().unwrap_or_default();
        return Err(if why.contains("NoTargetWindow") {
            "That app's window isn't showing. Bring it up, then try again.".into()
        } else {
            format!("OpenAir couldn't see the screen. {why}")
        });
    }
    if t.agent {
        tell(FromRun::AgentReady(agent_settings(&url)?));
        tell(FromRun::Now("Waiting for your AI agent".into()));
    } else {
        c.send_text(&t.text)?;
    }
    follow(t, &mut c, inbox, tell.as_ref())
}

fn stop_asked(inbox: &Receiver<ToRun>) -> bool {
    matches!(inbox.try_recv(), Ok(ToRun::Stop) | Err(TryRecvError::Disconnected))
}

/// Answer the brain until the task ends.
fn follow<T: openair_client_core::transport::Transport>(
    t: &Task,
    c: &mut Client<T>,
    inbox: &Receiver<ToRun>,
    tell: &impl Fn(FromRun),
) -> Result<(), String> {
    let start = Instant::now();
    let mut last_frame = Instant::now();
    let (mut said, mut done, mut asked) = (0, 0, None::<String>);
    let mut label = String::new();
    loop {
        match inbox.try_recv() {
            Ok(ToRun::Stop) | Err(TryRecvError::Disconnected) => c.stop()?,
            Ok(ToRun::Confirm(id, yes)) => c.answer_confirm(&id, yes)?,
            Ok(ToRun::Consent(_)) | Err(TryRecvError::Empty) => {}
        }
        c.poll_user()?;
        let event = if c.stopped() {
            None
        } else {
            c.pump(Duration::from_millis(60))?
        };
        // Command names come before the results: a step shows, then ends.
        if let Some(BrainEvent::Commands(batch)) = &event {
            for cmd in &batch.cmds {
                let name = cmd.element.as_ref().and_then(|e| c.element_name(e));
                if let Some(text) = steps::describe(&cmd.line, name.as_deref()) {
                    tell(FromRun::StepStarted {
                        id: cmd.cmd_id.clone(),
                        text,
                    });
                }
            }
        }
        for r in &c.results[done..] {
            let problem = r.error.as_deref().map(steps::problem);
            tell(FromRun::StepEnded {
                id: r.cmd_id.clone(),
                problem,
            });
        }
        done = c.results.len();
        for s in &c.said[said..] {
            tell(FromRun::Said(s.clone()));
        }
        said = c.said.len();
        if let Some(l) = c.labels.last().filter(|l| **l != label) {
            label = l.clone();
            // The brain's word for idle; this window has no microphone.
            let shown = match (label.as_str(), t.agent) {
                ("Listening", true) => "Waiting for your AI agent",
                ("Listening", false) => "Working",
                (l, _) => l,
            };
            tell(FromRun::Now(shown.into()));
        }
        // One question at a time, and only the one on the window can be answered.
        let pending = c.pending_confirm().map(|p| (p.confirm_id.clone(), p.summary.clone()));
        match pending {
            Some((id, what)) if asked.as_ref() != Some(&id) => {
                if t.ask || steps::pays(&what) {
                    asked = Some(id.clone());
                    tell(FromRun::Ask { id, what });
                } else {
                    c.answer_confirm(&id, true)?;
                }
            }
            None if asked.take().is_some() => tell(FromRun::Answered),
            _ => {}
        }
        if c.stopped() {
            c.release_input();
            return if t.agent { Ok(()) } else { Err(STOPPED.into()) };
        }
        match event {
            Some(BrainEvent::TaskUpdated(_)) if t.agent => {}
            Some(BrainEvent::TaskUpdated(t)) if t.state == "done" => {
                // The answer, unless it was already said out loud.
                if let Some(note) = t.last_note().filter(|n| c.said.last().is_none_or(|s| s.trim() != *n)) {
                    tell(FromRun::Said(note.into()));
                }
                return Ok(());
            }
            Some(BrainEvent::TaskUpdated(t)) if t.state == "stopped" => {
                if let Some(note) = t.last_note() {
                    return Err(steps::cut(note, 300));
                }
                return Err(c.log.pop().map_or("OpenAir stopped this task.".into(), |l| plain(&l)));
            }
            Some(BrainEvent::Error(e)) if matches!(e.code.as_str(), "missing_key" | "dry_run_only") => {
                return Err(e.message);
            }
            _ => {}
        }
        if !t.agent && start.elapsed() > TASK_TIME {
            c.stop()?;
            return Err("This took longer than 15 minutes, so OpenAir stopped.".into());
        }
        if last_frame.elapsed() >= Duration::from_secs(1) {
            c.capture_once()?;
            last_frame = Instant::now();
        }
    }
}

/// A session log line without its technical start.
fn plain(line: &str) -> String {
    let text = line
        .strip_prefix("brain error ")
        .and_then(|l| l.split_once(": "))
        .map_or(line, |(_, m)| m);
    steps::cut(text, 300)
}

/// Start `t` on its own thread.
pub fn start(
    t: Task,
    brain: Arc<Mutex<Brain>>,
    tell: Sender<FromRun>,
    wake: impl Fn() + Send + 'static,
) -> Sender<ToRun> {
    let (tx, rx) = std::sync::mpsc::channel();
    std::thread::spawn(move || {
        run(t, brain, rx, move |e| {
            let _ = tell.send(e);
            wake();
        })
    });
    tx
}
