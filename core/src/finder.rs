//! Everything an app asks about songs and their words, put together here once, so each app asks for them the same way.

use crate::Song;
use crate::destination::{Opening, opening};
use crate::kept::Shelf;
use crate::languages::Linguist;
use crate::links::{link_for, looks_like_a_link, parse};
use crate::lyrics;
use crate::matcher::{Guide, Matcher};
use crate::musicbrainz::MusicBrainz;
use crate::pages::Failure;
use crate::resolver::{Resolved, Resolver};
use crate::search::Searcher;
use crate::services::{ItemType, Service};
use crate::shazam::Shazam;
use crate::translation::{Translation, Translator};
use crate::web_access::{Outside, Waiting};
use std::sync::Arc;

/// How long a song that wasn't in a service is left there before it's looked for again.
const MISSING_FOR_MS: u64 = 30 * 60 * 1000;

/// A device with nothing of its own to tell songs apart by.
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
    /// The songs named like it, the likeliest first.
    Songs(Vec<Song>),
    Problem(Failure),
}

/// What an app brings of its device.
pub struct Device {
    pub outside: Arc<dyn Outside>,
    /// Tells what language words are in, so a song in the reader's own isn't sent anywhere.
    pub linguist: Arc<dyn Linguist>,
    /// The person's country, two letters, or blank when unknown.
    pub country: String,
    /// The app's version, which some services are told.
    pub version: String,
}

pub struct Finder {
    resolver: Resolver,
    matcher: Arc<Matcher>,
    searcher: Searcher,
    translator: Translator,
    linguist: Arc<dyn Linguist>,
    pub lyrics: lyrics::Finder,
    pub shazam: Shazam,
}

impl Finder {
    /// What it finds is kept on the shelf `kept` gives for each name.
    pub fn new(device: Device, kept: impl Fn(&str) -> Arc<dyn Shelf>) -> Self {
        let Device { outside, linguist, country, version } = device;
        let guide = Arc::new(NoGuide);
        let directory = MusicBrainz::new(outside.clone(), &version, Some(kept("artists.json")));
        let matcher = Matcher::new(outside.clone(), guide.clone(), Arc::new(directory), &country);
        let matcher = Arc::new(matcher.remembering(Some(kept("songs.json")), MISSING_FOR_MS));
        Self {
            resolver: Resolver::new(outside.clone(), &country),
            lyrics: lyrics::Finder::new(outside.clone(), matcher.clone(), &version).remembering(kept("lyrics.json")),
            translator: Translator::new(outside.clone(), Some(kept("translations.json"))),
            linguist,
            matcher,
            searcher: Searcher::new(outside.clone(), guide, &country),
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

    /// A song's lines in the language `into`.
    pub async fn translate(&self, lines: &[String], into: &str) -> Translation {
        self.translator.translate_song(lines, into, &[], &*self.linguist).await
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

#[cfg(test)]
mod tests {
    use super::*;
    use crate::destination::named;
    use crate::kept::tests::Paper;
    use crate::languages::Told;
    use crate::replay::{Replay, answer};
    use crate::web_access::Request;
    use serde_json::{Value, json};

    /// One who can't tell.
    struct Unsure;

    impl Linguist for Unsure {
        fn language_of<'a>(&'a self, _: &'a str) -> Waiting<'a, Option<Told>> {
            Box::pin(std::future::ready(None))
        }
    }

    /// A web that gives the first answer whose address is in what's asked, and has nothing else.
    fn web(answers: &[(&'static str, Value)]) -> Arc<Replay> {
        let answers = answers.to_vec();
        Replay::answering(1_800_000_000_000, move |request: &Request| {
            let found = answers.iter().find(|(at, _)| request.url.contains(at));
            found.map_or_else(|| answer(404, "", &[]), |(_, said)| answer(200, &said.to_string(), &[]))
        })
    }

    fn finder(web: &Arc<Replay>) -> Finder {
        let device = Device { outside: web.clone(), linguist: Arc::new(Unsure), country: "AR".to_string(), version: "1.0".to_string() };
        Finder::new(device, |_| Arc::new(Paper::default()))
    }

    #[test]
    fn a_text_is_a_link_or_a_song() {
        let song = json!({"id": 3_135_556, "title": "Song", "duration": 200, "artist": {"name": "Band"}, "album": {"title": "Album"}});
        let typed = json!({"id": 1, "title": "Typed", "duration": 200, "artist": {"name": "Band"}, "album": {"title": "A"}});
        let web = web(&[("api.deezer.com/track/3135556", song), ("api.deezer.com/search", json!({"data": [typed]}))]);
        let finder = finder(&web);
        let Found::Item(item) = web.run(finder.find("https://www.deezer.com/track/3135556")) else { panic!("not an item") };
        assert_eq!((item.song.title.as_str(), item.song.artist.as_str()), ("Song", "Band"));
        let own = web.run(finder.opening(Service::Deezer, &item, None));
        assert_eq!(own.url, "https://www.deezer.com/track/3135556");
        let Found::Songs(songs) = web.run(finder.find("typed band")) else { panic!("not songs") };
        assert_eq!(songs.iter().map(|song| song.title.as_str()).collect::<Vec<_>>(), ["Typed"]);
        assert_eq!(web.run(finder.find("https://example.com/page")), Found::Problem(Failure::InvalidUrl));
        assert_eq!(web.run(finder.find("https://www.deezer.com/track/9")), Found::Problem(Failure::NotFound));
    }

    #[test]
    fn a_song_that_wasnt_there_is_looked_for_again_after_half_an_hour() {
        let web = web(&[("api.deezer.com", json!({"data": []}))]);
        let finder = finder(&web);
        let item = named(Song { length_ms: Some(200_000), ..Song::new("Song", "Band") });
        let asks = |after_minutes: u64| {
            web.run(web.sleep(after_minutes * 60_000));
            let before = web.asked().len();
            assert!(web.run(finder.opening(Service::Deezer, &item, None)).is_missing);
            web.asked().len() > before
        };
        assert_eq!([0, 0, 29, 2, 1].map(asks), [true, false, false, true, false]);
    }

    #[test]
    fn a_video_that_is_no_music_opens_as_it_is() {
        let of = |kind: &str| {
            let music = json!({"watchEndpointMusicConfig": {"musicVideoType": kind}});
            let next = json!({"currentVideoEndpoint": {"watchEndpoint": {"watchEndpointMusicSupportedConfigs": music}}});
            let player = json!({"microformat": {"playerMicroformatRenderer": {"category": "Education"}}});
            web(&[("youtubei/v1/next", next), ("youtubei/v1/player", player)])
        };
        let video = "https://youtu.be/dQw4w9WgXcQ";
        let other = |web: &Arc<Replay>, url: &str| web.run(finder(web).other_video(url));
        let lesson = of("MUSIC_VIDEO_TYPE_UGC");
        assert_eq!(other(&lesson, video).as_deref(), Some("https://www.youtube.com/watch?v=dQw4w9WgXcQ"));
        assert_eq!(other(&lesson, "https://www.deezer.com/track/1"), None);
        assert_eq!(other(&lesson, "https://www.youtube.com/playlist?list=PL12345678901234567"), None);
        assert_eq!(other(&lesson, "https://music.youtube.com/watch?v=dQw4w9WgXcQ"), None);
        assert_eq!(other(&of("MUSIC_VIDEO_TYPE_OMV"), video), None);
        // Nobody can tell.
        assert_eq!(other(&web(&[]), video), None);
    }

    #[test]
    fn a_cover_is_looked_up_only_when_nothing_says_it() {
        let web = web(&[]);
        let finder = finder(&web);
        let song = Song { artwork: Some("https://example.com/cover".to_string()), ..Song::new("Song", "Band") };
        assert_eq!(web.run(finder.cover(&song)).as_deref(), Some("https://example.com/cover"));
        assert!(web.asked().is_empty());
        assert_eq!(web.run(finder.cover(&Song::new("Song", "Band"))), None);
        assert!(!web.asked().is_empty());
    }

    #[test]
    fn a_songs_words_are_found_and_translated() {
        let copy =
            json!([{"trackName": "Song", "artistName": "Band", "duration": 200, "syncedLyrics": "[00:01.00] Hola\n[00:03.00] Chau"}]);
        let web = web(&[("lrclib.net/api/search", copy), ("translate_a/t", json!([["Hi", "es"], ["Bye", "es"]]))]);
        let finder = finder(&web);
        let song = Song { length_ms: Some(200_000), ..Song::new("Song", "Band") };
        let lyrics::Lyrics::Found(found) = web.run(finder.lyrics.lyrics_of(&song)) else { panic!("no words") };
        let lines: Vec<String> = found.lines.iter().map(|line| line.text.clone()).collect();
        assert_eq!(lines, ["Hola", "Chau"]);
        let translated = web.run(finder.translate(&lines, "en-US"));
        assert_eq!(translated, Translation::Lines(vec![Some("Hi".to_string()), Some("Bye".to_string())]));
    }
}
