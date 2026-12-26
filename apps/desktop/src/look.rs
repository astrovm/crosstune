//! The app's look: light or dark, in the color chosen, the same tones as the Android app's.

use crate::settings::{Color, Look, Settings};
use gpui_kit::component::{Theme, ThemeMode};
use gpui_kit::{App, Hsla, Window, px, rgb, white};

/// What's behind and around the words.
struct Grounds {
    ground: u32,
    low: u32,
    high: u32,
    line: u32,
    text: u32,
    dim: u32,
}

const NIGHT: Grounds = Grounds { ground: 0x0E0D13, low: 0x14131A, high: 0x22212B, line: 0x2D2B38, text: 0xEDEAF4, dim: 0xA7A3B6 };
const DAY: Grounds = Grounds { ground: 0xFBFAFF, low: 0xF5F3FB, high: 0xE9E6F2, line: 0xD9D5E3, text: 0x1B1A22, dim: 0x5D596C };

/// A color's tones: itself, and what's written on it, in the dark and in the light.
fn tones(color: Color, is_dark: bool) -> (Hsla, Hsla) {
    let (light, on_light, dark) = match color {
        Color::Violet => (0xBBAAFF, 0x1F0F66, 0x5132DB),
        Color::Ocean => (0x9CCAFF, 0x003258, 0x0061A4),
        Color::Forest => (0x7FDB9B, 0x003919, 0x006D35),
        Color::Sunset => (0xFFB68B, 0x522300, 0x9A4600),
        Color::Rose => (0xFFB0CB, 0x5E1135, 0xA0365F),
    };
    if is_dark { (rgb(light).into(), rgb(on_light).into()) } else { (rgb(dark).into(), white()) }
}

/// Shows the app as chosen, or as the system is.
pub fn show(settings: &Settings, window: &mut Window, cx: &mut App) {
    match settings.look {
        Look::System => Theme::sync_system_appearance(Some(window), cx),
        Look::Light => Theme::change(ThemeMode::Light, Some(window), cx),
        Look::Dark => Theme::change(ThemeMode::Dark, Some(window), cx),
    }
    Theme::update(cx, |theme| {
        let is_dark = theme.is_dark();
        let grounds = if is_dark { NIGHT } else { DAY };
        let (color, on_color) = tones(settings.color, is_dark);
        let tone = |code: u32| -> Hsla { rgb(code).into() };
        let colors = &mut theme.colors;
        for (part, tone) in [
            (&mut colors.background, tone(grounds.ground)),
            (&mut colors.foreground, tone(grounds.text)),
            (&mut colors.title_bar, tone(grounds.ground)),
            (&mut colors.title_bar_border, tone(grounds.ground)),
            (&mut colors.popover, tone(grounds.low)),
            (&mut colors.popover_foreground, tone(grounds.text)),
            (&mut colors.muted, tone(grounds.low)),
            (&mut colors.muted_foreground, tone(grounds.dim)),
            (&mut colors.accent, tone(grounds.high)),
            (&mut colors.accent_foreground, tone(grounds.text)),
            (&mut colors.secondary, tone(grounds.high)),
            (&mut colors.secondary_foreground, tone(grounds.text)),
            (&mut colors.border, tone(grounds.line)),
            (&mut colors.input, tone(grounds.line)),
            (&mut colors.skeleton, tone(grounds.high)),
            (&mut colors.slider_bar, color),
            (&mut colors.slider_thumb, color),
            (&mut colors.switch, tone(grounds.line)),
            (&mut colors.primary, color),
            (&mut colors.primary_hover, color.opacity(0.9)),
            (&mut colors.primary_active, color.opacity(0.8)),
            (&mut colors.primary_foreground, on_color),
            (&mut colors.button_primary, color),
            (&mut colors.button_primary_hover, color.opacity(0.9)),
            (&mut colors.button_primary_active, color.opacity(0.8)),
            (&mut colors.button_primary_foreground, on_color),
            (&mut colors.ring, color),
            (&mut colors.caret, color),
            (&mut colors.selection, color.opacity(0.3)),
        ] {
            *part = tone;
        }
        theme.radius = px(10.);
        theme.radius_lg = px(16.);
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    /// How much light a color gives, as contrast is told by.
    fn light(color: Hsla) -> f32 {
        let color = color.to_rgb();
        let part = |part: f32| if part <= 0.04045 { part / 12.92 } else { ((part + 0.055) / 1.055).powf(2.4) };
        0.2126 * part(color.r) + 0.7152 * part(color.g) + 0.0722 * part(color.b)
    }

    fn contrast(one: Hsla, other: Hsla) -> f32 {
        let (one, other) = (light(one) + 0.05, light(other) + 0.05);
        one.max(other) / one.min(other)
    }

    #[test]
    fn every_color_can_be_read() {
        for (grounds, is_dark) in [(NIGHT, true), (DAY, false)] {
            let ground: Hsla = rgb(grounds.ground).into();
            for text in [grounds.text, grounds.dim] {
                for behind in [grounds.ground, grounds.low, grounds.high] {
                    assert!(contrast(rgb(text).into(), rgb(behind).into()) >= 4.5, "{text:x} on {behind:x}");
                }
            }
            for color in [Color::Violet, Color::Ocean, Color::Forest, Color::Sunset, Color::Rose] {
                let (color_of, on_color) = tones(color, is_dark);
                assert!(contrast(color_of, on_color) >= 4.5, "{color:?}");
                assert!(contrast(color_of, ground) >= 4.5, "{color:?}");
            }
        }
    }
}
