//! OpenAir by Timidlly for Windows and Linux: the app window.
#![cfg_attr(windows, windows_subsystem = "windows")]

mod app;
mod look;
mod steps;
mod store;
mod worker;

use eframe::egui;

const USAGE: &str = "usage: openair [--demo]\n\nOpens the OpenAir window. --demo plays a scripted run: nothing on this computer is read or touched.";

fn main() -> eframe::Result {
    let mut demo = false;
    for a in std::env::args().skip(1) {
        match a.as_str() {
            "--demo" => demo = true,
            _ => {
                eprintln!("{USAGE}");
                std::process::exit(if a == "--help" || a == "-h" { 0 } else { 2 });
            }
        }
    }
    let icon = egui::IconData {
        rgba: look::OPENAIR_RGBA.to_vec(),
        width: 128,
        height: 128,
    };
    let options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_title("OpenAir")
            .with_app_id("com.timidlly.openair")
            .with_icon(icon)
            .with_inner_size(app::FULL)
            .with_min_inner_size(app::BAR),
        renderer: eframe::Renderer::Glow,
        ..Default::default()
    };
    eframe::run_native(
        "OpenAir",
        options,
        Box::new(move |cc| Ok(Box::new(app::App::new(cc, demo)))),
    )
}
