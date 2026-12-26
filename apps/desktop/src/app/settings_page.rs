//! The settings.

use super::Crosstune;
use crate::settings::{Color, LinkOpens, Look, NotFound, Settings};
use crate::texts::{Language, Phrase};
use crosstune_core::services::Service;
use gpui_kit::component::button::{Button, ButtonVariants};
use gpui_kit::component::menu::{DropdownMenu, PopupMenuItem};
use gpui_kit::component::scroll::ScrollableElement;
use gpui_kit::component::{ActiveTheme, Sizable};
use gpui_kit::*;
use std::rc::Rc;

const PRIVACY: &str = "https://crosstune.cc/privacy/";
const CODE: &str = "https://github.com/astrovm/crosstune";

/// One thing to choose, and what choosing it changes.
type Choice = (String, bool, Rc<dyn Fn(&mut Settings)>);

fn choice(says: impl Into<String>, is_now: bool, change: impl Fn(&mut Settings) + 'static) -> Choice {
    (says.into(), is_now, Rc::new(change))
}

impl Crosstune {
    pub(super) fn settings_page(&self, cx: &mut Context<Self>) -> impl IntoElement {
        let now = &self.settings;
        let service = now.service();
        let services = Service::ALL
            .map(|one| choice(one.label(), service == Some(one), move |settings| settings.service = Some(one.key().to_string())));
        let opens = service.map(|service| {
            [
                choice(self.text_of(Phrase::LinkPlaysIn, service), now.link_opens == LinkOpens::InService, |settings| {
                    settings.link_opens = LinkOpens::InService
                }),
                choice(self.text(Phrase::LinkShows), now.link_opens == LinkOpens::Here, |settings| settings.link_opens = LinkOpens::Here),
            ]
        });
        let not_found = [
            (NotFound::Ask, Phrase::NotFoundAsk),
            (NotFound::Original, Phrase::NotFoundOriginal),
            (NotFound::Search, Phrase::NotFoundSearch),
        ]
        .map(|(one, says)| choice(self.text(says), now.not_found == one, move |settings| settings.not_found = one));
        let looks = [(Look::System, Phrase::LanguageSystemDefault), (Look::Light, Phrase::ThemeLight), (Look::Dark, Phrase::ThemeDark)]
            .map(|(one, says)| choice(self.text(says), now.look == one, move |settings| settings.look = one));
        let colors = [
            (Color::Violet, Phrase::PaletteViolet),
            (Color::Ocean, Phrase::PaletteOcean),
            (Color::Forest, Phrase::PaletteForest),
            (Color::Sunset, Phrase::PaletteSunset),
            (Color::Rose, Phrase::PaletteRose),
        ]
        .map(|(one, says)| choice(self.text(says), now.color == one, move |settings| settings.color = one));
        let mut languages =
            vec![choice(self.text(Phrase::LanguageSystemDefault), now.language.is_none(), |settings| settings.language = None)];
        languages.extend(Language::all().map(|one| {
            let is_now = now.language.as_deref() == Some(one.tag());
            choice(one.own_name(), is_now, move |settings| settings.language = Some(one.tag().to_string()))
        }));
        div()
            .id("settings-page")
            .flex_1()
            .min_h_0()
            .px_4()
            .pb_4()
            .overflow_y_scrollbar()
            .child(self.setting("service", Phrase::SettingsDefaultLabel, services.into(), cx))
            .children(opens.map(|opens| self.setting("link-opens", Phrase::SettingLinkOpens, opens.into(), cx)))
            .child(self.setting("not-found", Phrase::SettingNotFound, not_found.into(), cx))
            .child(self.setting("look", Phrase::SettingTheme, looks.into(), cx))
            .child(self.setting("color", Phrase::SettingColor, colors.into(), cx))
            .child(self.setting("language", Phrase::SettingLanguage, languages, cx))
            .child(
                div()
                    .flex()
                    .flex_wrap()
                    .items_center()
                    .gap_2()
                    .pt_4()
                    .text_sm()
                    .text_color(cx.theme().muted_foreground)
                    .child(format!("{} {}", self.text(Phrase::SettingsVersion), env!("CARGO_PKG_VERSION")))
                    .child(leads_to("privacy", self.text(Phrase::PrivacyPolicy), PRIVACY))
                    .child(leads_to("code", "GitHub", CODE)),
            )
    }

    /// A setting by its name, with a menu of what it can be.
    fn setting(&self, id: &'static str, name: Phrase, choices: Vec<Choice>, cx: &mut Context<Self>) -> impl IntoElement + use<> {
        let now = choices
            .iter()
            .find(|(_, is_now, _)| *is_now)
            .map_or_else(|| self.text(Phrase::ChooseAppButton).to_string(), |(says, ..)| says.clone());
        let this = cx.entity().downgrade();
        let name = self.text(name);
        let button = Button::new(id).accessibility_label(format!("{name}: {now}")).label(now).dropdown_caret(true);
        let menu = button.dropdown_menu_with_anchor(Anchor::TopRight, move |menu, _, _| {
            choices.iter().fold(menu.scrollable(true).max_h(px(360.)), |menu, (says, is_now, change)| {
                let (this, change) = (this.clone(), change.clone());
                menu.item(PopupMenuItem::new(says.clone()).checked(*is_now).on_click(move |_, window, cx| {
                    let _ = this.update(cx, |this, cx| this.choose(|settings| change(settings), window, cx));
                }))
            })
        });
        div()
            .flex()
            .items_center()
            .justify_between()
            .gap_4()
            .py_3()
            .border_b_1()
            .border_color(cx.theme().border)
            .child(div().flex_1().min_w_0().child(name))
            .child(menu)
    }
}

/// Something that opens a page.
fn leads_to(id: &'static str, says: &'static str, address: &'static str) -> Button {
    Button::new(id).link().small().label(says).on_click(move |_, _, cx| cx.open_url(address))
}
