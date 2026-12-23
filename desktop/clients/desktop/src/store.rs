//! What the window remembers: choices in `~/.openair/desktop.json`, API keys
//! in the system's own password store (Credential Manager on Windows, the
//! Secret Service on Linux). A key is never written to a file.

use std::collections::HashMap;
use std::path::PathBuf;

use serde::{Deserialize, Serialize};

/// A model service: the brain's vendor name, its key variable, and the model
/// used until the user picks another (the same defaults as the Mac app).
pub struct Service {
    pub id: &'static str,
    pub name: &'static str,
    pub about: &'static str,
    pub key_env: &'static str,
    pub model: &'static str,
}

/// The user's own AI agent does the thinking, over MCP. No key.
pub const AGENT: &str = "agent";

pub const SERVICES: [Service; 6] = [
    Service {
        id: "anthropic",
        name: "Claude",
        about: "By Anthropic. Uses your API key.",
        key_env: "ANTHROPIC_API_KEY",
        model: "claude-haiku-5-5",
    },
    Service {
        id: "gemini",
        name: "Gemini",
        about: "By Google. Uses your API key.",
        key_env: "GEMINI_API_KEY",
        model: "gemini-3.1-flash-lite",
    },
    Service {
        id: "openai",
        name: "OpenAI",
        about: "Uses your API key.",
        key_env: "OPENAI_API_KEY",
        model: "gpt-6-luna",
    },
    Service {
        id: "openrouter",
        name: "OpenRouter",
        about: "One key for many models.",
        key_env: "OPENROUTER_API_KEY",
        model: "anthropic/claude-haiku-5.5",
    },
    Service {
        id: "ollama",
        name: "Ollama",
        about: "Runs on this computer. No key, nothing is sent out.",
        key_env: "",
        model: "qwen3-vl:4b-instruct",
    },
    Service {
        id: AGENT,
        name: "My AI agent",
        about: "No key. An AI agent you already use does the thinking and works through OpenAir.",
        key_env: "",
        model: "",
    },
];

pub fn service(id: &str) -> &'static Service {
    SERVICES.iter().find(|s| s.id == id).unwrap_or(&SERVICES[0])
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(default)]
pub struct Settings {
    pub service: String,
    /// A model for a service, when the user changed it.
    pub models: HashMap<String, String>,
    /// Ask before every risky step. Steps that pay ask either way.
    pub ask: bool,
    /// Shrink to a bar over the other apps while a task runs.
    pub float: bool,
    /// "system", "light" or "dark".
    pub theme: String,
    /// "dry-run", "background" or "guide".
    pub mode: String,
    /// The app to work in; empty shares the whole screen.
    pub app: String,
}

impl Default for Settings {
    fn default() -> Self {
        Settings {
            service: SERVICES[0].id.into(),
            models: HashMap::new(),
            ask: cfg!(feature = "production"),
            float: true,
            theme: "system".into(),
            mode: "dry-run".into(),
            app: String::new(),
        }
    }
}

impl Settings {
    pub fn agent(&self) -> bool {
        service(&self.service).id == AGENT
    }
    pub fn model(&self) -> String {
        let s = service(&self.service);
        self.models
            .get(s.id)
            .filter(|m| !m.trim().is_empty())
            .cloned()
            .unwrap_or_else(|| s.model.into())
    }
    /// The planner as the brain names it.
    pub fn provider(&self) -> String {
        if self.agent() {
            // Never asked anything: the agent sends each step itself.
            return "ollama:qwen3-vl:4b-instruct".into();
        }
        format!("{}:{}", service(&self.service).id, self.model())
    }

    /// Who rates how risky a step is: the same company as the planner, so
    /// nobody else gets anything.
    pub fn decider(&self) -> String {
        match service(&self.service).id {
            "openai" => "openai:gpt-6-luna".into(),
            "gemini" => "gemini-decision".into(),
            "ollama" | AGENT => "local".into(),
            _ => format!("structured:{}", self.provider()),
        }
    }

    fn path() -> Option<PathBuf> {
        openair_client_core::consent::default_path().map(|p| p.with_file_name("desktop.json"))
    }
    pub fn load() -> Self {
        Self::path()
            .and_then(|p| std::fs::read_to_string(p).ok())
            .and_then(|t| serde_json::from_str(&t).ok())
            .unwrap_or_default()
    }
    pub fn save(&self) -> Result<(), String> {
        let Some(path) = Self::path() else { return Ok(()) };
        let text = serde_json::to_string_pretty(self).map_err(|e| e.to_string())?;
        if let Some(dir) = path.parent() {
            std::fs::create_dir_all(dir).map_err(|e| format!("Can't save your settings: {e}"))?;
        }
        std::fs::write(&path, text).map_err(|e| format!("Can't save your settings: {e}"))
    }
}

/// A finished task.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Past {
    pub text: String,
    pub done: bool,
    pub result: String,
    pub steps: usize,
    /// Seconds since 1970.
    pub at: u64,
}

const PAST_KEPT: usize = 50;

/// The last tasks, newest first, in `~/.openair/desktop-history.json`.
#[derive(Default)]
pub struct History {
    pub items: Vec<Past>,
    path: Option<PathBuf>,
}

impl History {
    pub fn load() -> Self {
        let path = Settings::path().map(|p| p.with_file_name("desktop-history.json"));
        let items = path
            .as_ref()
            .and_then(|p| std::fs::read_to_string(p).ok())
            .and_then(|t| serde_json::from_str(&t).ok())
            .unwrap_or_default();
        History { items, path }
    }
    pub fn add(&mut self, past: Past) {
        self.items.insert(0, past);
        self.items.truncate(PAST_KEPT);
        self.save();
    }
    pub fn clear(&mut self) {
        self.items.clear();
        self.save();
    }
    /// Best effort: a list that can't be saved is still on the window.
    fn save(&self) {
        if let (Some(p), Ok(t)) = (&self.path, serde_json::to_string(&self.items)) {
            if let Some(dir) = p.parent() {
                let _ = std::fs::create_dir_all(dir);
            }
            let _ = std::fs::write(p, t);
        }
    }
}

/// Keys, by service. One the password store refused lives here until the
/// window closes, and the window says so.
#[derive(Default)]
pub struct Keys {
    session: HashMap<&'static str, String>,
    known: HashMap<&'static str, bool>,
}

const STORE: &str = "com.timidlly.openair";

impl Keys {
    fn entry(s: &Service) -> Option<keyring::Entry> {
        keyring::Entry::new(STORE, s.key_env).ok()
    }
    pub fn get(&self, s: &'static Service) -> Option<String> {
        self.session
            .get(s.id)
            .cloned()
            .or_else(|| Self::entry(s)?.get_password().ok())
    }
    /// Whether a key is there. Asked on every frame, so the answer is kept.
    pub fn has(&mut self, s: &'static Service) -> bool {
        if s.key_env.is_empty() {
            return true;
        }
        if let Some(h) = self.known.get(s.id) {
            return *h;
        }
        let h = self.get(s).is_some();
        self.known.insert(s.id, h);
        h
    }
    /// Save a key. Ok(false): it is only kept until the window closes.
    pub fn set(&mut self, s: &'static Service, key: &str) -> bool {
        self.known.insert(s.id, true);
        let stored = Self::entry(s).is_some_and(|e| e.set_password(key).is_ok());
        if stored {
            self.session.remove(s.id);
        } else {
            self.session.insert(s.id, key.into());
        }
        stored
    }
    pub fn remove(&mut self, s: &'static Service) {
        self.session.remove(s.id);
        self.known.insert(s.id, false);
        if let Some(e) = Self::entry(s) {
            let _ = e.delete_credential();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_changed_model_is_kept_per_service() {
        let mut s = Settings::default();
        assert_eq!(s.provider(), "anthropic:claude-haiku-5-5");
        s.models.insert("anthropic".into(), " ".into());
        assert_eq!(s.model(), "claude-haiku-5-5", "a blank name is no choice");
        s.models.insert("anthropic".into(), "claude-sonnet-5-6".into());
        s.service = "ollama".into();
        assert_eq!(s.provider(), "ollama:qwen3-vl:4b-instruct");
        s.service = "anthropic".into();
        assert_eq!(s.provider(), "anthropic:claude-sonnet-5-6");
        assert_eq!(s.decider(), "structured:anthropic:claude-sonnet-5-6");
        s.service = AGENT.into();
        assert!(s.agent() && s.decider() == "local");
    }

    #[test]
    fn older_settings_files_still_load() {
        let s: Settings = serde_json::from_str(r#"{"service":"gemini","unknown":1}"#).unwrap();
        assert_eq!(s.service, "gemini");
        assert_eq!(s.mode, "dry-run");
        assert_eq!(s.ask, cfg!(feature = "production"));
    }
}
