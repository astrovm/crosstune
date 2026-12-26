//! What's typed, pasted or heard, turned into songs and their addresses by the shared core.

use crate::shelf::FileShelf;
use crosstune_core::Song;
use crosstune_core::destination::{Opening, opening};
use crosstune_core::links::{link_for, looks_like_a_link, parse};
use crosstune_core::matcher::{Guide, Matcher};
use crosstune_core::musicbrainz::MusicBrainz;
use crosstune_core::pages::Failure;
use crosstune_core::resolver::{Resolved, Resolver};
use crosstune_core::search::Searcher;
use crosstune_core::services::{ItemType, Service};
use crosstune_core::shazam::Shazam;
use crosstune_core::web_access::{Outside, Waiting};
use std::path::Path;
use std::sync::Arc;

/// How long a song a service didn't have isn't looked for there again.
const MISSING_FOR_MS: u64 = 30 * 60 * 1000;

/// This computer has no one to ask which row is the song.
struct NoGuide;

impl Guide for NoGuide {
    fn pick<'a>(&'a self, _: &'a Song, _: &'a [String], _: bool) -> Waiting<'a, Option<usize>> {
        Box::pin(std::future::ready(None))
    }
}

/// What a text came to.
#[derive(Clone, Debug, PartialEq)]
pub enum Found {
    Item(Box<Resolved>),
    /// Songs named like it, none when there are none.
    Songs(Vec<Song>),
    Problem(Failure),
}

pub struct Finder {
    resolver: Resolver,
    matcher: Matcher,
    searcher: Searcher,
    pub shazam: Shazam,
}

impl Finder {
    /// What it finds is kept in `folder`. `country` is the person's, two letters, or blank when unknown.
    pub fn new(outside: Arc<dyn Outside>, folder: &Path, country: &str) -> Self {
        let guide = Arc::new(NoGuide);
        let artists = FileShelf::new(folder, "artists.json");
        let songs = FileShelf::new(folder, "songs.json");
        let directory = MusicBrainz::new(outside.clone(), env!("CARGO_PKG_VERSION"), Some(Arc::new(artists)));
        let matcher = Matcher::new(outside.clone(), guide.clone(), Arc::new(directory), country);
        Self {
            resolver: Resolver::new(outside.clone(), country),
            matcher: matcher.remembering(Some(Arc::new(songs)), MISSING_FOR_MS),
            searcher: Searcher::new(outside.clone(), guide, country),
            shazam: Shazam::new(outside),
        }
    }

    /// The item a link is to, or the songs named like anything else.
    pub async fn find(&self, text: &str) -> Found {
        match parse(text) {
            Some(input) => match self.resolver.resolve(&input).await {
                Ok(item) => Found::Item(Box::new(item)),
                Err(unresolved) => Found::Problem(unresolved.failure),
            },
            None if looks_like_a_link(text) => Found::Problem(Failure::InvalidUrl),
            None => Found::Songs(self.searcher.search(text).await),
        }
    }

    /// The address of an item in `service`. `before` is what was found there the last time.
    pub async fn opening(&self, service: Service, item: &Resolved, before: Option<&Opening>) -> Opening {
        opening(&self.matcher, service, item, before).await
    }

    /// Its cover's address, looked up when nothing says it.
    pub async fn cover(&self, song: &Song) -> Option<String> {
        match &song.artwork {
            Some(cover) => Some(cover.clone()),
            None => self.matcher.cover(song).await,
        }
    }

    /// Where a link to a YouTube video that isn't music leads, as a tutorial, or none for anything else.
    pub async fn other_video(&self, text: &str) -> Option<String> {
        let link = link_for(text).filter(|link| link.service == Service::Youtube && link.item == ItemType::Track)?;
        let is_music = self.matcher.is_music_video(&link.id).await;
        (is_music == Some(false)).then(|| link.frontend_url.unwrap_or(link.url))
    }
}

/// The country in the most wanted of `locales` that says one, as "es-AR" or "zh_Hant_HK", or blank.
pub fn country(locales: impl IntoIterator<Item = String>) -> String {
    let of = |locale: String| {
        let tag = locale.split(['.', '@']).next()?.to_string();
        let is_country = |part: &&str| part.len() == 2 && part.chars().all(|letter| letter.is_ascii_alphabetic());
        tag.split(['-', '_']).skip(1).find(is_country).map(str::to_uppercase)
    };
    locales.into_iter().find_map(of).unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::pretend::{Folder, Pretend, wait};

    #[test]
    fn a_country_is_the_first_a_locale_says() {
        for (locales, wanted) in [
            (vec!["es-AR"], "AR"),
            (vec!["en", "zh_Hant_HK.UTF-8"], "HK"),
            (vec!["de_de@euro"], "DE"),
            (vec!["es-419", "C"], ""),
            (vec![], ""),
        ] {
            assert_eq!(country(locales.iter().map(ToString::to_string)), wanted, "{locales:?}");
        }
    }

    #[test]
    fn a_text_is_a_link_or_a_song() {
        let web = Pretend::answering(&[
            (
                "api.deezer.com/track/3135556",
                r#"{"id":3135556,"title":"Song","duration":200,"artist":{"name":"Band"},"album":{"title":"Album"}}"#,
            ),
            (
                "api.deezer.com/search",
                r#"{"data":[{"id":1,"title":"Typed","duration":200,"artist":{"name":"Band"},"album":{"title":"A"}}]}"#,
            ),
        ]);
        let folder = Folder::new("finder");
        let finder = Finder::new(web, folder.path(), "AR");
        let Found::Item(item) = wait(finder.find("https://www.deezer.com/track/3135556")) else { panic!("not an item") };
        assert_eq!((item.song.title.as_str(), item.song.artist.as_str()), ("Song", "Band"));
        let own = wait(finder.opening(Service::Deezer, &item, None));
        assert_eq!(own.url, "https://www.deezer.com/track/3135556");
        let Found::Songs(songs) = wait(finder.find("typed band")) else { panic!("not songs") };
        assert_eq!(songs.iter().map(|song| song.title.as_str()).collect::<Vec<_>>(), ["Typed"]);
        assert_eq!(wait(finder.find("https://example.com/page")), Found::Problem(Failure::InvalidUrl));
        assert_eq!(wait(finder.find("https://www.deezer.com/track/9")), Found::Problem(Failure::NotFound));
    }

    #[test]
    fn a_video_that_is_no_music_opens_as_it_is() {
        let folder = Folder::new("videos");
        let kind = |kind: &str| {
            let next = format!(
                r#"{{"currentVideoEndpoint":{{"watchEndpoint":{{"watchEndpointMusicSupportedConfigs":{{"watchEndpointMusicConfig":{{"musicVideoType":"{kind}"}}}}}}}}}}"#
            );
            Pretend::answering(&[
                ("youtubei/v1/next", &next),
                ("youtubei/v1/player", r#"{"microformat":{"playerMicroformatRenderer":{"category":"Education"}}}"#),
            ])
        };
        let video = "https://youtu.be/dQw4w9WgXcQ";
        let lesson = Finder::new(kind("MUSIC_VIDEO_TYPE_UGC"), folder.path(), "");
        assert_eq!(wait(lesson.other_video(video)).as_deref(), Some("https://www.youtube.com/watch?v=dQw4w9WgXcQ"));
        assert_eq!(wait(lesson.other_video("https://www.deezer.com/track/1")), None);
        assert_eq!(wait(lesson.other_video("https://music.youtube.com/watch?v=dQw4w9WgXcQ")), None);
        let song = Finder::new(kind("MUSIC_VIDEO_TYPE_OMV"), folder.path(), "");
        assert_eq!(wait(song.other_video(video)), None);
        // Nobody can tell.
        assert_eq!(wait(Finder::new(Pretend::answering(&[]), folder.path(), "").other_video(video)), None);
    }

    #[test]
    fn a_cover_is_looked_up_only_when_nothing_says_it() {
        let folder = Folder::new("covers");
        let finder = Finder::new(Pretend::answering(&[]), folder.path(), "");
        let song = Song { artwork: Some("https://example.com/cover".to_string()), ..Song::new("Song", "Band") };
        assert_eq!(wait(finder.cover(&song)).as_deref(), Some("https://example.com/cover"));
        assert_eq!(wait(finder.cover(&Song::new("Song", "Band"))), None);
    }
}
