//! What's said in the middle of the window when there's nothing else to show there.

use gpui_kit::assets::IconName;
use gpui_kit::component::button::Button;
use gpui_kit::component::spinner::Spinner;
use gpui_kit::component::{Icon, Sizable};
use gpui_kit::*;

/// One thing said, with a button for what can be done about it.
pub(super) fn state(icon: IconName, says: impl Into<SharedString>, button: Option<Button>) -> AnyElement {
    let says = says.into();
    middle(says.clone()).child(Icon::new(icon).with_size(px(40.))).child(says).children(button).test_support().into_any_element()
}

/// Something that takes a moment, saying what when it's `said`.
pub(super) fn waiting(says: &'static str, said: bool) -> AnyElement {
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
