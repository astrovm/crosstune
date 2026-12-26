//! The middle of the window: what was found, or else the words of what plays.

use super::state::{state, waiting};
use super::{Crosstune, Finding, MAY_ASK, Retry};
use crate::texts::Phrase;
use gpui_kit::assets::IconName;
use gpui_kit::component::button::{Button, ButtonVariants};
use gpui_kit::*;

impl Crosstune {
    pub(super) fn body(&self, _: &mut Window, cx: &mut Context<Self>) -> AnyElement {
        if self.is_listening() {
            return state(IconName::AudioLines, self.text(Phrase::ListeningText), None);
        }
        if let Some((is_link, _)) = self.waits.finding {
            return waiting(self.text(if is_link { Phrase::LoadingText } else { Phrase::SearchButton }), is_link);
        }
        match self.shown.last() {
            Some(Finding::Songs { typed, songs }) if songs.is_empty() => {
                state(IconName::SearchX, self.language().say_with(Phrase::SongSearchNone, &[typed]), None)
            }
            Some(Finding::Songs { songs, .. }) => self.songs(songs, cx).into_any_element(),
            Some(Finding::Card(card)) => self.card_view(card, cx).into_any_element(),
            Some(Finding::Words(sheet)) => sheet.clone().into_any_element(),
            Some(Finding::Problem { said, retry }) => {
                let again = retry.clone().map(|retry| {
                    Button::new("retry").primary().label(self.text(Phrase::RetryButton)).on_click(cx.listener(move |this, _, _, cx| {
                        match &retry {
                            Retry::Find { typed, from_outside } => this.find(typed, *from_outside, cx),
                            Retry::Listen => this.listen(cx),
                        }
                    }))
                });
                state(IconName::CircleAlert, self.text(*said), again)
            }
            None if let Some(sheet) = &self.sheet => sheet.clone().into_any_element(),
            None if self.is_refused => {
                let settings = Button::new("allow").primary().label(self.text(Phrase::OpenSettingsButton));
                state(IconName::Music, self.text(Phrase::PlayerFollowAllow), Some(settings.on_click(|_, _, cx| cx.open_url(MAY_ASK))))
            }
            None => state(IconName::Music, self.text(Phrase::AskFollowGets), None),
        }
    }
}
