//! The top of the window: where links and names are typed, the microphone and the settings.

use super::{Crosstune, Page};
use crate::texts::Phrase;
use gpui_kit::assets::IconName;
use gpui_kit::component::button::{Button, ButtonVariants};
use gpui_kit::component::input::Input;
use gpui_kit::component::{ActiveTheme, Icon, Selectable, Sizable, TitleBar};
use gpui_kit::prelude::FluentBuilder;
use gpui_kit::*;

impl Crosstune {
    pub(super) fn header(&self, window: &Window, cx: &mut Context<Self>) -> impl IntoElement + use<> {
        // Some Linux desktops give every window a title bar of their own.
        let has_own_bar = !cfg!(target_os = "linux") || matches!(window.window_decorations(), Decorations::Client { .. });
        let goes_back = self.page == Page::Settings || !self.shown.is_empty();
        let is_listening = self.is_listening();
        div()
            .flex()
            .flex_col()
            .flex_none()
            .when(has_own_bar, |top| {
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
                        row.child(div().px_2().text_lg().font_weight(FontWeight::SEMIBOLD).child(self.text(Phrase::SettingsTitle)))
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
