//! Timidlly's look: one green plus neutrals, its two typefaces, and the few
//! controls the window is made of.

use eframe::egui::{
    self, Align2, Color32, ColorImage, Context, CornerRadius, FontData, FontDefinitions, FontFamily, FontId, Image,
    Margin, Pos2, Rect, Response, RichText, Role, Sense, Stroke, StrokeKind, TextureHandle, TextureOptions, Ui, Vec2,
    WidgetInfo, vec2,
};

#[derive(Clone, Copy)]
pub struct Pal {
    pub bg: Color32,
    pub surface: Color32,
    pub sunken: Color32,
    pub ink: Color32,
    pub ink2: Color32,
    pub ink3: Color32,
    pub line: Color32,
    pub line_strong: Color32,
    pub brand: Color32,
    pub action: Color32,
    pub soft: Color32,
    pub on_action: Color32,
}

const fn c(rgb: u32) -> Color32 {
    Color32::from_rgb((rgb >> 16) as u8, (rgb >> 8) as u8, rgb as u8)
}

pub const LIGHT: Pal = Pal {
    bg: c(0xF4F6F5),
    surface: c(0xFFFFFF),
    sunken: c(0xEDF1EF),
    ink: c(0x0A2922),
    ink2: c(0x47605A),
    ink3: c(0x5F756E),
    line: c(0xD9E0DD),
    line_strong: c(0xBECAC5),
    brand: c(0x019961),
    action: c(0x017A4E),
    soft: c(0xDDF1E8),
    on_action: c(0xFFFFFF),
};
pub const DARK: Pal = Pal {
    bg: c(0x071814),
    surface: c(0x0E2620),
    sunken: c(0x0A1E19),
    ink: c(0xF1F6F4),
    ink2: c(0xAEC2BB),
    ink3: c(0x86A097),
    line: c(0x1E3A32),
    line_strong: c(0x31544A),
    brand: c(0x14B87A),
    action: c(0x5FDDAA),
    soft: c(0x123D2F),
    on_action: c(0x06231B),
};

pub fn pal(ctx: &Context) -> Pal {
    if ctx.theme() == egui::Theme::Dark { DARK } else { LIGHT }
}

#[derive(Clone, Copy, PartialEq)]
#[allow(dead_code)] // the order of assets/icons.a8
pub enum Icon {
    House,
    History,
    Settings,
    Info,
    ArrowUp,
    Square,
    Check,
    X,
    Hand,
    Eye,
    Play,
    Sparkles,
    AppWindow,
    Monitor,
    Trash,
    Key,
    CircleCheck,
    Pointer,
}
const ICONS: usize = 18;
const ICON_SIDE: usize = 48;

pub struct Look {
    icons: Vec<TextureHandle>,
    pub openair: TextureHandle,
    pub timidlly_mark: TextureHandle,
    pub timidlly_light: TextureHandle,
    pub timidlly_dark: TextureHandle,
}

pub const OPENAIR_RGBA: &[u8] = include_bytes!("../assets/openair.rgba");

pub fn semi(size: f32) -> FontId {
    FontId::new(size, FontFamily::Name("semi".into()))
}
pub fn body(size: f32) -> FontId {
    FontId::new(size, FontFamily::Proportional)
}
pub fn display(size: f32) -> FontId {
    FontId::new(size, FontFamily::Name("display".into()))
}

impl Look {
    pub fn load(ctx: &Context) -> Self {
        let mut f = FontDefinitions::default();
        for (name, bytes) in [
            ("inter", include_bytes!("../assets/Inter-Regular.ttf").as_slice()),
            ("inter-semi", include_bytes!("../assets/Inter-SemiBold.ttf").as_slice()),
            (
                "grotesk",
                include_bytes!("../assets/SpaceGrotesk-SemiBold.ttf").as_slice(),
            ),
        ] {
            f.font_data
                .insert(name.into(), std::sync::Arc::new(FontData::from_static(bytes)));
        }
        // egui's own fonts stay behind ours, for symbols ours lack.
        let rest = f.families.get(&FontFamily::Proportional).cloned().unwrap_or_default();
        for (family, first) in [
            (FontFamily::Proportional, "inter"),
            (FontFamily::Name("semi".into()), "inter-semi"),
            (FontFamily::Name("display".into()), "grotesk"),
        ] {
            let mut list = vec![first.to_string()];
            list.extend(rest.iter().cloned());
            f.families.insert(family, list);
        }
        ctx.set_fonts(f);
        for (theme, p) in [(egui::Theme::Light, LIGHT), (egui::Theme::Dark, DARK)] {
            let mut v = if theme == egui::Theme::Dark {
                egui::Visuals::dark()
            } else {
                egui::Visuals::light()
            };
            v.panel_fill = p.bg;
            v.window_fill = p.surface;
            v.extreme_bg_color = p.sunken;
            v.override_text_color = Some(p.ink);
            v.weak_text_color = Some(p.ink3);
            v.hyperlink_color = p.action;
            v.selection.bg_fill = p.soft;
            v.selection.stroke = Stroke::new(1.5, p.action);
            v.widgets.noninteractive.bg_stroke = Stroke::new(1.0, p.line);
            ctx.set_visuals_of(theme, v);
        }
        // A desktop that doesn't say which it uses gets the light look.
        ctx.options_mut(|o| o.fallback_theme = egui::Theme::Light);
        ctx.all_styles_mut(|s| {
            s.text_styles.insert(egui::TextStyle::Body, body(14.0));
            s.text_styles.insert(egui::TextStyle::Button, semi(13.5));
            s.text_styles.insert(egui::TextStyle::Small, body(12.5));
            s.spacing.item_spacing = vec2(8.0, 8.0);
            s.interaction.selectable_labels = false;
        });
        let rgba = |name: &str, bytes: &[u8], w: usize, h: usize| {
            ctx.load_texture(
                name,
                ColorImage::from_rgba_unmultiplied([w, h], bytes),
                TextureOptions::LINEAR,
            )
        };
        let side = ICON_SIDE * ICON_SIDE;
        let alpha = include_bytes!("../assets/icons.a8");
        let icons = (0..ICONS)
            .map(|i| {
                let px = alpha[i * side..(i + 1) * side]
                    .iter()
                    .flat_map(|a| [255, 255, 255, *a])
                    .collect::<Vec<_>>();
                rgba(&format!("icon{i}"), &px, ICON_SIDE, ICON_SIDE)
            })
            .collect();
        Look {
            icons,
            openair: rgba("openair", OPENAIR_RGBA, 128, 128),
            timidlly_mark: rgba("timidlly-mark", include_bytes!("../assets/timidlly-mark.rgba"), 64, 64),
            timidlly_light: rgba(
                "timidlly-light",
                include_bytes!("../assets/timidlly-light.rgba"),
                222,
                60,
            ),
            timidlly_dark: rgba("timidlly-dark", include_bytes!("../assets/timidlly-dark.rgba"), 222, 60),
        }
    }

    pub fn paint(&self, ui: &Ui, icon: Icon, center: Pos2, size: f32, color: Color32) {
        let uv = Rect::from_min_max(Pos2::ZERO, Pos2::new(1.0, 1.0));
        ui.painter().image(
            self.icons[icon as usize].id(),
            Rect::from_center_size(center, Vec2::splat(size)),
            uv,
            color,
        );
    }

    pub fn icon(&self, ui: &mut Ui, icon: Icon, size: f32, color: Color32) {
        ui.add(
            Image::new(&self.icons[icon as usize])
                .fit_to_exact_size(Vec2::splat(size))
                .tint(color),
        );
    }

    /// A pill button. `main`: the one filled action.
    pub fn button(&self, ui: &mut Ui, label: &str, icon: Option<Icon>, main: bool) -> Response {
        let p = pal(ui.ctx());
        let ink = if main { p.on_action } else { p.ink };
        let text = ui.painter().layout_no_wrap(label.into(), semi(13.5), ink);
        let lead = if icon.is_some() { 22.0 } else { 0.0 };
        let (r, resp) = ui.allocate_exact_size(vec2(text.size().x + lead + 32.0, 34.0), Sense::click());
        named(&resp, Role::Button, ui.is_enabled(), label);
        let fill = match (main, resp.hovered() || resp.is_pointer_button_down_on()) {
            (true, false) => p.action,
            (true, true) => p.action.gamma_multiply(0.88),
            (false, false) => p.surface,
            (false, true) => p.soft,
        };
        ui.painter().rect_filled(r, CornerRadius::same(17), fill);
        if !main {
            ui.painter().rect_stroke(
                r,
                CornerRadius::same(17),
                Stroke::new(1.0, p.line_strong),
                StrokeKind::Inside,
            );
        }
        focus_ring(ui, &resp, r, 17, p);
        if let Some(i) = icon {
            self.paint(ui, i, Pos2::new(r.left() + 24.0, r.center().y), 15.0, ink);
        }
        let at = Pos2::new(r.left() + 16.0 + lead, r.center().y - text.size().y / 2.0);
        ui.painter().galley(at, text, ink);
        resp.on_hover_cursor(egui::CursorIcon::PointingHand)
    }

    /// A round button with only an icon; `label` is what a screen reader says.
    pub fn round(&self, ui: &mut Ui, label: &str, icon: Icon, side: f32, main: bool) -> Response {
        let p = pal(ui.ctx());
        let (r, resp) = ui.allocate_exact_size(Vec2::splat(side), Sense::click());
        named(&resp, Role::Button, ui.is_enabled(), label);
        let (fill, ink) = match (main, resp.hovered()) {
            (true, h) => (if h { p.action.gamma_multiply(0.88) } else { p.action }, p.on_action),
            (false, true) => (p.soft, p.ink),
            (false, false) => (Color32::TRANSPARENT, p.ink2),
        };
        ui.painter().circle_filled(r.center(), side / 2.0, fill);
        focus_ring(ui, &resp, r, (side / 2.0) as u8, p);
        self.paint(ui, icon, r.center(), side * 0.45, ink);
        resp.on_hover_text(label)
            .on_hover_cursor(egui::CursorIcon::PointingHand)
    }

    /// A row of choices in one track. Returns the one just picked.
    pub fn segments(&self, ui: &mut Ui, width: f32, labels: &[&str], on: usize) -> Option<usize> {
        let p = pal(ui.ctx());
        let (track, _) = ui.allocate_exact_size(vec2(width, 38.0), Sense::hover());
        ui.painter().rect_filled(track, CornerRadius::same(19), p.sunken);
        let w = (width - 6.0) / labels.len() as f32;
        let mut picked = None;
        for (i, label) in labels.iter().enumerate() {
            let r = Rect::from_min_size(track.min + vec2(3.0 + w * i as f32, 3.0), vec2(w, 32.0));
            let resp = ui.interact(r, ui.scope_id().with(("segment", labels[0], i)), Sense::click());
            let (enabled, selected) = (ui.is_enabled(), i == on);
            resp.widget_info(|| WidgetInfo::selected(Role::RadioButton, enabled, selected, *label));
            if selected {
                ui.painter().rect_filled(
                    r,
                    CornerRadius::same(16),
                    if p.on_action == DARK.on_action {
                        p.soft
                    } else {
                        p.surface
                    },
                );
                ui.painter()
                    .rect_stroke(r, CornerRadius::same(16), Stroke::new(1.0, p.line), StrokeKind::Inside);
            }
            focus_ring(ui, &resp, r, 16, p);
            let ink = if selected { p.action } else { p.ink2 };
            ui.painter()
                .text(r.center(), Align2::CENTER_CENTER, label, semi(13.0), ink);
            if resp.on_hover_cursor(egui::CursorIcon::PointingHand).clicked() && !selected {
                picked = Some(i);
            }
        }
        picked
    }

    pub fn toggle(&self, ui: &mut Ui, label: &str, on: &mut bool) -> bool {
        let p = pal(ui.ctx());
        let (r, resp) = ui.allocate_exact_size(vec2(44.0, 26.0), Sense::click());
        if resp.clicked() {
            *on = !*on;
        }
        let (enabled, is_on) = (ui.is_enabled(), *on);
        resp.widget_info(|| WidgetInfo::selected(Role::CheckBox, enabled, is_on, label));
        ui.painter()
            .rect_filled(r, CornerRadius::same(13), if *on { p.brand } else { p.line_strong });
        focus_ring(ui, &resp, r, 13, p);
        let x = if *on { r.right() - 13.0 } else { r.left() + 13.0 };
        ui.painter()
            .circle_filled(Pos2::new(x, r.center().y), 10.0, Color32::WHITE);
        resp.on_hover_cursor(egui::CursorIcon::PointingHand).clicked()
    }
}

/// "system", "light" or "dark".
pub fn set_theme(ctx: &Context, name: &str) {
    ctx.set_theme(match name {
        "light" => egui::ThemePreference::Light,
        "dark" => egui::ThemePreference::Dark,
        _ => egui::ThemePreference::System,
    });
}

pub fn named(resp: &Response, kind: Role, enabled: bool, label: &str) {
    resp.widget_info(|| WidgetInfo::labeled(kind, enabled, label));
}

pub fn focus_ring(ui: &Ui, resp: &Response, r: Rect, radius: u8, p: Pal) {
    if resp.has_focus() {
        ui.painter().rect_stroke(
            r.expand(2.0),
            CornerRadius::same(radius.saturating_add(2)),
            Stroke::new(2.0, p.action),
            StrokeKind::Outside,
        );
    }
}

pub fn text(ui: &mut Ui, s: &str, font: FontId, color: Color32) -> Response {
    ui.label(RichText::new(s).font(font).color(color))
}

pub fn card(fill: Color32) -> egui::Frame {
    egui::Frame::new()
        .fill(fill)
        .corner_radius(CornerRadius::same(14))
        .inner_margin(Margin::same(18))
}

/// A one-line text box in a pill.
pub fn input(ui: &mut Ui, value: &mut String, hint: &str, secret: bool, width: f32, id: &str) -> Response {
    let p = pal(ui.ctx());
    ui.add(
        egui::TextEdit::singleline(value)
            .id(egui::Id::unique(id))
            .hint_text(RichText::new(hint).color(p.ink3))
            .password(secret)
            .font(body(14.0))
            .desired_width(width)
            .frame(
                egui::Frame::new()
                    .fill(p.sunken)
                    .stroke(Stroke::new(1.0, p.line_strong))
                    .corner_radius(CornerRadius::same(18))
                    .inner_margin(Margin::symmetric(16, 9)),
            ),
    )
}
