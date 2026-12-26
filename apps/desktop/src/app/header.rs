//! The top of the window: where links and names are typed, the microphone and the settings.

use super::{Crosstune, Page};
use crate::texts::Phrase;
use crate::updates;
use gpui_kit::assets::IconName;
use gpui_kit::component::button::{Button, ButtonVariants};
use gpui_kit::component::input::Input;
use gpui_kit::component::{ActiveTheme, Icon, Selectable, Sizable, TitleBar};
use gpui_kit::prelude::FluentBuilder;
use gpui_kit::*;

impl Crosstune {
    pub(super) fn header(&self, window: &Window, cx: &mut Context<Self>) -> impl IntoElement + use<> {
        let goes_back = self.page == Page::Settings || !self.shown.is_empty();
        let is_listening = self.is_listening();
        div()
            .flex()
            .flex_col()
            .flex_none()
            .when(has_own_bar(std::env::consts::OS, window.window_decorations()), |top| {
                top.child(TitleBar::new().child(div().text_sm().text_color(cx.theme().muted_foreground).child(self.text(Phrase::AppName))))
            })
            .child(
                div()
                    .flex()
                    .items_center()
                    .gap_1()
                    .px_2()
                    .py_2()
                    .when(goes_back, |row| {
                        row.child(
                            tool("back", IconName::ArrowLeft, self.text(Phrase::BackButton))
                                .on_click(cx.listener(|this, _, _, cx| this.go_back(cx))),
                        )
                    })
                    .when(self.page == Page::Settings, |row| {
                        let says = self.text(Phrase::SettingsTitle);
                        let title = div().id("title").test_support().role(Role::Heading).aria_label(says);
                        row.child(title.px_2().text_lg().font_weight(FontWeight::SEMIBOLD).child(says))
                    })
                    .when(self.page == Page::Songs, |row| {
                        row.child(
                            div().flex_1().min_w_0().child(
                                Input::new(&self.input)
                                    .id("find")
                                    .aria_label(self.text(Phrase::SpotifyLinkPlaceholder))
                                    .prefix(Icon::new(IconName::Search).small().text_color(cx.theme().muted_foreground))
                                    .cleanable(true),
                            ),
                        )
                        .child({
                            let (icon, says) = if is_listening {
                                (IconName::Square, Phrase::LyricsStopListening)
                            } else {
                                (IconName::AudioLines, Phrase::RecognizeButton)
                            };
                            tool("listen", icon, self.text(says))
                                .selected(is_listening)
                                .on_click(cx.listener(|this, _, _, cx| this.listen(cx)))
                        })
                        .child(tool("settings", IconName::Settings, self.text(Phrase::SettingsTitle)).on_click(
                            cx.listener(|this, _, _, cx| {
                                this.page = Page::Settings;
                                cx.notify();
                            }),
                        ))
                    }),
            )
    }

    /// Says a newer app is out, with where to get it.
    pub(super) fn newer_app(&self, version: &str, cx: &mut Context<Self>) -> impl IntoElement + use<> {
        let says = self.language().say_with(Phrase::NoticeUpdate, &[version]);
        let page = updates::page(version);
        div()
            .id("newer")
            .test_support()
            .role(Role::Status)
            .aria_label(says.clone())
            .flex()
            .flex_none()
            .items_center()
            .gap_2()
            .mx_2()
            .pl_3()
            .p_1()
            .rounded(cx.theme().radius)
            .bg(cx.theme().secondary)
            .child(div().flex_1().min_w_0().text_sm().child(says))
            .child(Button::new("update").primary().small().label(self.text(Phrase::UpdateButton)).on_click(cx.listener(
                move |this, _, _, cx| {
                    cx.open_url(&page);
                    this.newer = None;
                    cx.notify();
                },
            )))
            .child(tool("later", IconName::X, self.text(Phrase::DismissButton)).small().on_click(cx.listener(|this, _, _, cx| {
                this.newer = None;
                cx.notify();
            })))
    }
}

/// A button with only an icon, that says what it does when it's pointed at.
pub(super) fn tool(id: &'static str, icon: IconName, says: &'static str) -> Button {
    Button::new(id).ghost().icon(icon).accessibility_label(says).tooltip(says)
}

/// Something said for a moment over the bottom of the window.
pub(super) fn passing_word(says: &'static str, cx: &App) -> impl IntoElement {
    div().flex().flex_none().justify_center().p_2().child(
        div()
            .id("said")
            .test_support()
            .role(Role::Status)
            .aria_label(says)
            .px_4()
            .py_2()
            .rounded_full()
            .bg(cx.theme().foreground)
            .text_color(cx.theme().background)
            .text_sm()
            .child(says),
    )
}

/// Whether the app draws the window's title bar on this system. Some Linux desktops give every window one of their own.
fn has_own_bar(system: &str, decorations: Decorations) -> bool {
    system != "linux" || matches!(decorations, Decorations::Client { .. })
}

#[cfg(test)]
mod tests {
    use super::has_own_bar;
    use gpui_kit::{Decorations, Tiling};

    #[test]
    fn a_window_has_one_title_bar() {
        let own = Decorations::Client { tiling: Tiling::default() };
        assert!(has_own_bar("linux", own) && !has_own_bar("linux", Decorations::Server));
        assert!(has_own_bar("macos", Decorations::Server) && has_own_bar("windows", Decorations::Server));
    }
}
