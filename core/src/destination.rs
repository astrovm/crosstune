//! Where an item goes in the service someone prefers: to the same item there, or to that service's search for it.

use crate::Song;
use crate::links::{Input, Link, parse_address};
use crate::matcher::{Match, Matcher, Retry, can_be_missing};
use crate::resolver::{Resolved, Resolver};
use crate::services::{ItemType, Service, search_query};
use crate::tracking::without_tracking;
use crate::web::address;

/// How an address was found.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum How {
    /// It's the item itself, as the link already is to that service, or to a video or playlist both of YouTube's apps have.
    Itself,
    /// The same item, looked up there.
    Matched,
    /// That service's own search for it.
    Search,
}

/// An address that opens an item.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Opening {
    pub url: String,
    pub how: How,
    /// Whether it may be found otherwise when asked again: nothing answered, or what did is only for now.
    pub is_unsure: bool,
    /// Whether the service is known not to have it, rather than unable to say.
    pub is_missing: bool,
    /// What the lookup held back, to give it when it's asked again.
    pub retry: Option<Retry>,
}

/// What's done with an item the service chosen for it doesn't have.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum Missing {
    /// The person says.
    #[default]
    Ask,
    /// It opens where it's from.
    Original,
    /// The service is searched for it anyway.
    Search,
}

impl Opening {
    /// The address to open for `item`, or none when the person is to say first.
    #[must_use]
    pub fn address<'a>(&'a self, item: &'a Resolved, missing: Missing) -> Option<&'a str> {
        match missing {
            Missing::Ask if self.is_missing => None,
            // Searched too when nobody knows where it's from.
            Missing::Original if self.is_missing => item.original().or(Some(&self.url)),
            _ => Some(&self.url),
        }
    }

    /// The address of `item` to copy or share. One the service doesn't have is shared where it's from, unless it's to be searched
    /// for there anyway.
    #[must_use]
    pub fn shared<'a>(&'a self, item: &'a Resolved, missing: Missing) -> &'a str {
        let missing = if missing == Missing::Ask { Missing::Original } else { missing };
        self.address(item, missing).unwrap_or(&self.url)
    }

    fn itself(url: &str) -> Self {
        Self { url: without_tracking(url), how: How::Itself, is_unsure: false, is_missing: false, retry: None }
    }
}

/// The item's own address on `service`, when it already belongs to it, or is a YouTube video or playlist, which both of its apps
/// have.
#[must_use]
pub fn own_address(link: &Link, service: Service) -> Option<String> {
    if link.service == service { Some(link.url.clone()) } else { link.on_youtube(service) }
}

/// Opens an item in `service`. `before` is what was found for it there the last time, when that wasn't sure.
pub async fn opening(matcher: &Matcher, service: Service, item: &Resolved, before: Option<&Opening>) -> Opening {
    let (song, link) = (&item.song, item.link.as_ref());
    if let Some(url) = link.and_then(|link| own_address(link, service)) {
        return Opening::itself(&url);
    }
    let search = Opening {
        url: service.search_url(&search_query(song)),
        how: How::Search,
        is_unsure: false,
        // A playlist is someone's own, and is on no other service.
        is_missing: can_be_missing(service, song),
        retry: None,
    };
    let held = before.and_then(|before| before.retry).map(|retry| (retry, before.and_then(|before| provisional(before, service))));
    let held = held.as_ref().map(|(retry, video)| (*retry, video.as_deref()));
    let lookup = matcher.lookup(service, song, held, link).await;
    match lookup.found {
        Match::Found { url, is_lasting } => {
            Opening { url: without_tracking(&url), how: How::Matched, is_unsure: !is_lasting, is_missing: false, retry: lookup.retry }
        }
        Match::Missing => Opening { retry: lookup.retry, ..search },
        Match::Failed | Match::WaitingForNames => Opening { is_unsure: true, is_missing: false, retry: lookup.retry, ..search },
    }
}

/// The video found only for now.
fn provisional(before: &Opening, service: Service) -> Option<String> {
    let link = (before.how == How::Matched).then(|| crate::links::link_for(&before.url)).flatten()?;
    link.on_youtube(service)
}

/// Where a link opened in a browser goes for someone who prefers `service`, or nowhere, to leave it alone. Whatever can't be told
/// leaves it alone, so no one is ever stuck.
pub async fn redirect(resolver: &Resolver, matcher: &Matcher, url: &str, service: Service) -> Option<Opening> {
    let input = parse_address(url)?;
    // A link already there is left without asking anyone, and one that isn't an address isn't followed.
    let link = match &input {
        Input::Link(link) => Some(link.clone()),
        Input::ShortLink(url) => Some(resolver.follow(url).await?),
        Input::ShazamTrack(_) | Input::Song { .. } => None,
    }?;
    if link.service == service {
        return None;
    }
    let address = link.on_youtube(service);
    if link.item == ItemType::Playlist {
        return address.as_deref().map(Opening::itself);
    }
    // A video on YouTube is anything, and only a song is the music this is about.
    if link.service == Service::Youtube && matcher.is_music_video(&link.id).await != Some(true) {
        return None;
    }
    if let Some(address) = address {
        return Some(Opening::itself(&address));
    }
    let is_soundcloud = link.service == Service::Soundcloud;
    let item = resolver.resolve(&Input::Link(link)).await.ok()?;
    let opening = opening(matcher, service, &item, None).await;
    // Much of SoundCloud is on no other service, so a search there would only take people away from it.
    let is_worth_it = opening.how == How::Matched || !opening.is_unsure && !is_soundcloud;
    is_worth_it.then_some(opening)
}

/// A song known by its name alone, to open like one read from a link. What a player says it plays can be a file, which is no
/// address to open or share.
#[must_use]
pub fn named(song: Song) -> Resolved {
    let url = song.url.clone().filter(|url| address(url).is_some()).unwrap_or_default();
    Resolved { link: crate::links::link_for(&url), url, song }
}

#[cfg(test)]
mod tests;
