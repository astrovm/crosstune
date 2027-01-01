//! What was found: songs to pick from, and an item with where it opens.

use super::covers::Covers;
use super::header::tool;
use super::{Card, Crosstune, kind};
use crate::texts::Phrase;
use crosstune_core::Song;
use crosstune_core::services::{ItemType, Service};
use gpui_kit::assets::IconName;
use gpui_kit::component::button::{Button, ButtonVariants};
use gpui_kit::component::menu::{DropdownMenu, PopupMenuItem};
use gpui_kit::component::scroll::ScrollableElement;
use gpui_kit::component::{ActiveTheme, Disableable, Icon};
use gpui_kit::prelude::FluentBuilder;
use gpui_kit::*;

impl Crosstune {
    /// Songs to pick from.
    pub(super) fn songs(&self, songs: &[Song], cx: &mut Context<Self>) -> impl IntoElement {
        div().id("songs").role(Role::List).flex_1().min_h_0().px_2().pb_2().overflow_y_scrollbar().children(self.rows(songs, cx))
    }

    fn rows(&self, songs: &[Song], cx: &mut Context<Self>) -> Vec<AnyElement> {
        let row = |(at, song): (usize, &Song)| {
            let picked = song.clone();
            div()
                .id(("song", at))
                .test_support()
                .role(Role::Button)
                .aria_label(if song.artist.is_empty() { song.title.clone() } else { format!("{}, {}", song.title, song.artist) })
                .flex()
                .items_center()
                .gap_3()
                .p_2()
                .rounded(cx.theme().radius)
                .cursor_pointer()
                .hover(|row| row.bg(cx.theme().accent))
                .child(cover(song.artwork.as_deref(), 44., 6., &self.covers, cx))
                .child(names(&song.title, &song.artist, cx))
                .tab_index(0)
                .on_click(cx.listener(move |this, _, _, cx| this.show_song(picked.clone(), cx)))
                .into_any_element()
        };
        songs.iter().enumerate().map(row).collect()
    }

    pub(super) fn card_view(&self, card: &Card, cx: &mut Context<Self>) -> impl IntoElement {
        let song = &card.item.song;
        let about = self.about(song);
        div()
            .id("card")
            .test_support()
            .flex_1()
            .min_h_0()
            .px_4()
            .pb_4()
            .overflow_y_scrollbar()
            .child(
                div()
                    .flex()
                    .flex_col()
                    .items_center()
                    .gap_4()
                    .py_4()
                    .child(cover(song.artwork.as_deref(), 200., 16., &self.covers, cx))
                    .child(
                        div()
                            .id("item")
                            .test_support()
                            .role(Role::Heading)
                            .aria_label(format!("{}, {about}", song.title))
                            .w_full()
                            .text_center()
                            .child(div().text_xl().font_weight(FontWeight::SEMIBOLD).child(song.title.clone()))
                            .child(div().text_color(cx.theme().muted_foreground).child(about)),
                    )
                    .child(self.where_to(card, cx)),
            )
            .children(self.rows(&song.tracks, cx))
    }

    /// "Artist", or what it is for an album, an artist or a playlist.
    fn about(&self, song: &Song) -> String {
        let kind = kind(song.item).map(|kind| self.text(kind));
        let parts = [kind.unwrap_or_default(), song.artist.as_str(), song.album.as_deref().unwrap_or_default()];
        let parts: Vec<&str> = parts.into_iter().filter(|part| !part.is_empty()).collect();
        parts.join(" · ")
    }

    /// The buttons that open it.
    fn where_to(&self, card: &Card, cx: &mut Context<Self>) -> impl IntoElement {
        let main = match card.service {
            None => self.services_menu(
                Button::new("choose").primary().label(self.text(Phrase::ChooseAppButton)).dropdown_caret(true),
                None,
                true,
                cx,
            ),
            Some(service) if card.is_missing() => {
                let mut offers = div().flex().flex_col().items_center().gap_2().child(
                    div()
                        .id("missing")
                        .test_support()
                        .role(Role::Status)
                        .aria_label(self.text_of(Phrase::NotFoundOn, service))
                        .child(self.text_of(Phrase::NotFoundOn, service)),
                );
                if let Some(source) = card.source() {
                    let open = Button::new("original").primary().label(self.text_of(Phrase::OpenInCustom, source));
                    offers = offers.child(open.on_click(cx.listener(|this, _, _, cx| this.open_original(cx))));
                }
                let search = Button::new("search").label(self.text_of(Phrase::SearchAnyway, service));
                offers.child(search.on_click(cx.listener(|this, _, _, cx| this.open_search(cx)))).into_any_element()
            }
            Some(service) => {
                let opens = card.opens && self.waits.opening.is_some();
                Button::new("open")
                    .primary()
                    .label(self.text_of(Phrase::OpenInCustom, service))
                    .icon(IconName::ExternalLink)
                    .loading(opens)
                    .on_click(cx.listener(move |this, _, _, cx| this.open_in(service, cx)))
                    .into_any_element()
            }
        };
        let more = tool("more", IconName::ChevronDown, self.text(Phrase::ChooseAppButton));
        div()
            .flex()
            .flex_wrap()
            .items_center()
            .justify_center()
            .gap_2()
            .child(main)
            .when(card.service.is_some(), |row| row.child(self.services_menu(more, card.service, false, cx)))
            .when(card.item.song.item == ItemType::Track, |row| {
                let words = tool("words", IconName::MicVocal, self.text(Phrase::LyricsButton));
                row.child(words.on_click(cx.listener(|this, _, window, cx| this.show_words(window, cx))))
            })
            .child(
                tool("copy", IconName::Copy, self.text(Phrase::CopyLinkButton))
                    .disabled(card.link(self.settings.not_found.into()).is_none())
                    .on_click(cx.listener(|this, _, _, cx| this.copy_link(cx))),
            )
    }

    /// Every service, to open the item in, or to `keep` as the one to open things in.
    fn services_menu(&self, button: Button, now: Option<Service>, keep: bool, cx: &mut Context<Self>) -> AnyElement {
        let this = cx.entity().downgrade();
        let menu = button.dropdown_menu(move |menu, _, _| {
            Service::ALL.into_iter().fold(menu.scrollable(true).max_h(px(320.)), |menu, service| {
                let this = this.clone();
                menu.item(PopupMenuItem::new(service.label()).checked(now == Some(service)).on_click(move |_, window, cx| {
                    let _ = this.update(cx, |this, cx| {
                        if keep {
                            this.choose(|settings| settings.service = Some(service.key().to_string()), window, cx);
                        } else {
                            this.open_in(service, cx);
                        }
                    });
                }))
            })
        });
        menu.into_any_element()
    }
}

/// A title over its artist, each cut to a line.
pub(super) fn names(title: &str, artist: &str, cx: &App) -> Div {
    div()
        .flex_1()
        .min_w_0()
        .child(div().truncate().child(title.to_string()))
        .child(div().truncate().text_sm().text_color(cx.theme().muted_foreground).child(artist.to_string()))
}

/// A cover no further than this from the window is loaded, to be there when it's scrolled to. A long playlist's all at once are too many.
const AHEAD: Pixels = px(300.);

/// A cover of this size, its corners this round, or a note where there's none.
pub(super) fn cover(address: Option<&str>, size: f32, radius: f32, covers: &Entity<Covers>, cx: &App) -> Div {
    let note = || Icon::new(IconName::Music).size_2_5();
    let radius = px(radius);
    let (ground, faint) = (cx.theme().secondary, cx.theme().muted_foreground);
    let square = div()
        .flex()
        .flex_none()
        .items_center()
        .justify_center()
        .size(px(size))
        .rounded(radius)
        .overflow_hidden()
        .bg(ground)
        .text_color(faint);
    match address {
        Some(address) => {
            let (address, covers) = (address.to_string(), covers.clone());
            let load = move |at: Bounds<Pixels>, window: &mut Window, cx: &mut App| {
                let shown = Bounds::new(Point::default(), window.viewport_size());
                shown.dilate(AHEAD).intersects(&at).then(|| {
                    let picture = img(address).size(px(size)).rounded(radius).object_fit(ObjectFit::Cover);
                    let picture = picture.image_cache(&covers).with_fallback(move || note().into_any_element());
                    let mut picture = picture.into_any_element();
                    picture.prepaint_as_root(at.origin, at.size.into(), window, cx);
                    picture
                })
            };
            let draw = |_, picture: Option<AnyElement>, window: &mut Window, cx: &mut App| {
                if let Some(mut picture) = picture {
                    picture.paint(window, cx);
                }
            };
            square.child(canvas(load, draw).size_full())
        }
        None => square.child(note()),
    }
}
