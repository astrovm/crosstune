//! The middle of the window: what was found, or else the words of what plays.

use super::{Crosstune, Finding, Retry};
use crate::texts::Phrase;
use gpui_kit::assets::IconName;
use gpui_kit::component::button::{Button, ButtonVariants};
use gpui_kit::component::spinner::Spinner;
use gpui_kit::component::{Icon, Sizable};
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
            Some(Finding::Problem { said, retry }) => {
                let again = retry.clone().map(|retry| {
                    Button::new("retry").primary().label(self.text(Phrase::RetryButton)).on_click(cx.listener(move |this, _, _, cx| {
                        match &retry {
                            Retry::Find(typed) => this.find(typed, false, cx),
                            Retry::Listen => this.listen(cx),
                        }
                    }))
                });
                state(IconName::CircleAlert, self.text(*said), again)
            }
            None => state(IconName::Music, self.text(Phrase::AskFollowGets), None),
        }
    }
}

/// One thing said in the middle of the window, with a button for what can be done about it.
fn state(icon: IconName, says: impl Into<SharedString>, button: Option<Button>) -> AnyElement {
    let says = says.into();
    middle(says.clone()).child(Icon::new(icon).with_size(px(40.))).child(says).children(button).test_support().into_any_element()
}

/// Something that takes a moment, saying what when it's `said`.
fn waiting(says: &'static str, said: bool) -> AnyElement {
    middle(says.into()).child(Spinner::new().large()).children(said.then_some(says)).test_support().into_any_element()
}

fn middle(says: SharedString) -> Stateful<Div> {
    div()
        .id("state")
        .role(Role::Status)
        .aria_label(says)
        .flex()
        .flex_col()
        .flex_1()
        .min_h_0()
        .items_center()
        .justify_center()
        .gap_4()
        .p_6()
        .text_center()
}
