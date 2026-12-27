//! The bottom of the window: what plays, and its buttons.

use super::Crosstune;
use super::card::{cover, names};
use super::header::tool;
use crate::playing::Playing;
use crate::texts::Phrase;
use crosstune_device::Action;
use gpui_kit::assets::IconName;
use gpui_kit::component::progress::Progress;
use gpui_kit::component::slider::Slider;
use gpui_kit::component::{ActiveTheme, Disableable, Sizable};
use gpui_kit::prelude::FluentBuilder;
use gpui_kit::*;

impl Crosstune {
    pub(super) fn player_bar(&self, _: &mut Window, cx: &mut Context<Self>) -> Option<impl IntoElement + use<>> {
        let playing = self.playing.as_ref()?;
        let can = &playing.session.can;
        let (icon, says) =
            if playing.session.playing { (IconName::Pause, Phrase::LyricsPause) } else { (IconName::Play, Phrase::LyricsPlay) };
        let song = &playing.song;
        let press = |action| cx.listener(move |this: &mut Self, _: &ClickEvent, _, cx| this.press(action, cx));
        let buttons = div()
            .flex()
            .flex_none()
            .child(
                tool("previous", IconName::SkipBack, self.text(Phrase::LyricsPreviousSong))
                    .disabled(!can.previous)
                    .on_click(press(Action::Previous)),
            )
            .child(tool("play", icon, self.text(says)).disabled(!can.play).on_click(press(Action::Toggle)))
            .child(
                tool("next", IconName::SkipForward, self.text(Phrase::LyricsNextSong)).disabled(!can.next).on_click(press(Action::Next)),
            );
        Some(
            div()
                .id("player")
                .flex()
                .flex_col()
                .flex_none()
                .border_t_1()
                .border_color(cx.theme().border)
                .bg(cx.theme().muted)
                .child(self.progress(playing, cx))
                .child(
                    div()
                        .flex()
                        .items_center()
                        .gap_3()
                        .px_3()
                        .pb_3()
                        .pt_2()
                        .child(
                            div()
                                .id("playing")
                                .test_support()
                                .role(Role::Button)
                                .aria_label(format!("{}, {}", song.title, song.artist))
                                .flex()
                                .flex_1()
                                .min_w_0()
                                .items_center()
                                .gap_3()
                                .cursor_pointer()
                                .tab_index(0)
                                .child(cover(self.cover.as_deref(), 44., 6., &self.covers, cx))
                                .child(names(&song.title, &song.artist, cx))
                                .on_click(cx.listener(|this, _, _, cx| this.show_playing(cx))),
                        )
                        .child(buttons),
                ),
        )
    }

    /// How far into the song it is, which can be moved when the player lets it.
    fn progress(&self, playing: &Playing, cx: &mut Context<Self>) -> impl IntoElement + use<> {
        let now = cx.background_executor().now();
        let known = playing.position_ms(now).zip(playing.session.duration_ms).filter(|(_, length)| *length > 0);
        div().h(px(if playing.session.can.seek { 16. } else { 3. })).flex().items_center().when_some(known, |row, (position, length)| {
            let says = playing.song.title.clone();
            if playing.session.can.seek {
                row.px_3().child(Slider::new(&self.slider.0).accessibility_label(says))
            } else {
                row.child(
                    Progress::new("progress").with_size(px(3.)).value(position as f32 * 100. / length as f32).accessibility_label(says),
                )
            }
        })
    }
}
