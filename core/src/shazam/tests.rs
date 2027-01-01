use super::signature::{Bands, Peak, checksum, peaks, pick, written};
use super::*;
use crate::replay::{Replay, answer};
use crate::web_access::{Answer, Trouble};
use base64::Engine as _;
use base64::engine::general_purpose::STANDARD;
use std::f64::consts::{PI, TAU};

/// A thousand times less power, on the magnitude's scale.
fn quieter() -> f64 {
    1477.3 * 1000_f64.ln()
}

/// A tenth of a second of a tone every half second, as notes come and go, with no click.
fn beeps(hz: f64, seconds: f64, amplitude: f64) -> Vec<i16> {
    let sample = |at: usize| {
        let beep = at % 8000;
        let fade = if beep < 1600 { (PI * beep as f64 / 1600.0).sin().powi(2) } else { 0.0 };
        (amplitude * fade * (TAU * hz * at as f64 / SAMPLE_RATE as f64).sin()) as i16
    };
    (0..(SAMPLE_RATE as f64 * seconds) as usize).map(sample).collect()
}

fn hz(peak: Peak) -> f64 {
    f64::from(peak.pitch) * 8000.0 / 1024.0 / 64.0
}

/// The loudest peak, and its band.
fn loudest(samples: &[i16]) -> Option<(u32, Peak)> {
    let bands = peaks(samples);
    let all = bands.iter().flat_map(|(band, peaks)| peaks.iter().map(|peak| (*band, *peak)));
    all.max_by_key(|(_, peak)| peak.magnitude)
}

fn peak(pass: u32, magnitude: u16, pitch: u16) -> Peak {
    Peak { pass, magnitude, pitch }
}

fn numbers(bytes: &[u8]) -> Vec<u32> {
    bytes.as_chunks().0.iter().map(|four| u32::from_le_bytes(*four)).collect()
}

#[test]
fn the_header_says_what_follows_and_its_checksum_covers_it() {
    let bytes = written(&Bands::from([(1, vec![peak(0, 0x1234, 0x5678)])]), 16_000);
    // 48 for the header, 8 for the peaks' start, 8 for the band's, and 5 bytes padded to 8.
    assert_eq!(bytes.len(), 72);
    let wanted =
        [0xCAFE_2580, checksum(&bytes[8..]), 24, 0x9411_9C00, 0, 0, 0, 0x1800_0000, 0, 0, 16_000 + 3840, 0x007C_0000, 0x4000_0000, 24];
    assert_eq!(numbers(&bytes[..56]), wanted);
    assert_eq!(numbers(&bytes[56..64]), [0x6003_0041, 5]);
    assert_eq!(bytes[64..], [0, 0x34, 0x12, 0x78, 0x56, 0, 0, 0]);
    assert_eq!(checksum(b"123456789"), 0xCBF4_3926);
}

#[test]
fn bands_go_in_order_each_counting_time_from_zero() {
    let bytes = written(&Bands::from([(3, vec![peak(7, 1, 2)]), (0, vec![peak(2, 3, 4), peak(5, 6, 8)])]), 0);
    assert_eq!((numbers(&bytes[56..64]), &bytes[64..76]), (vec![0x6003_0040, 10], &[2, 3, 0, 4, 0, 3, 6, 0, 8, 0, 0, 0][..]));
    assert_eq!((numbers(&bytes[76..84]), &bytes[84..]), (vec![0x6003_0043, 5], &[7, 1, 0, 2, 0, 0, 0, 0][..]));
}

#[test]
fn a_long_gap_is_marked_with_the_whole_time() {
    let bytes = written(&Bands::from([(2, vec![peak(10, 1, 1), peak(265, 2, 2), peak(266, 3, 3), peak(520, 4, 4), peak(900, 5, 5)])]), 0);
    let data = [
        &[10, 1, 0, 1, 0][..],
        // 255 after the last: 0xFF, then the time itself.
        &[255, 9, 1, 0, 0, 0, 2, 0, 2, 0],
        &[1, 3, 0, 3, 0],
        &[254, 4, 0, 4, 0],
        &[255, 132, 3, 0, 0, 0, 5, 0, 5, 0],
    ];
    assert_eq!(numbers(&bytes[60..64]), [35]);
    assert_eq!(bytes[64..99], data.concat());
    assert_eq!(bytes.len(), 100);
}

#[test]
fn a_tone_makes_peaks_in_its_band_at_its_pitch() {
    let bands = peaks(&beeps(1000.0, 3.0, 10_000.0));
    let (band, top) = loudest(&beeps(1000.0, 3.0, 10_000.0)).unwrap_or((9, peak(0, 0, 0)));
    assert!(band == 1 && (hz(top) - 1000.0).abs() < 10.0);
    // One for each beep, half a second apart, and anything else is far quieter.
    let beeped: Vec<Peak> =
        bands[&1].iter().copied().filter(|peak| f64::from(peak.magnitude) > f64::from(top.magnitude) - quieter()).collect();
    assert_eq!(beeped.len(), 6);
    assert!(beeped.iter().all(|peak| (hz(*peak) - 1000.0).abs() < 10.0));
    assert!(beeped.windows(2).all(|two| [62, 63].contains(&(two[1].pass - two[0].pass))));
    assert!(bands.values().all(|peaks| peaks.is_sorted_by_key(|peak| peak.pass)));
    // Louder sound, larger magnitude.
    assert!(loudest(&beeps(1000.0, 3.0, 30_000.0)).is_some_and(|(_, louder)| louder.magnitude > top.magnitude));
    // A peak has to stand out in time too, so a tone that never changes has none.
    let tone: Vec<i16> = (0..48_000).map(|at| (10_000.0 * (TAU * 1000.0 * f64::from(at) / 16_000.0).sin()) as i16).collect();
    assert_eq!(peaks(&tone).get(&1), None);
    // Too low, or too high, for any band: only the faint rest is left.
    for hz in [100.0, 7000.0] {
        assert!(
            peaks(&beeps(hz, 3.0, 10_000.0))
                .values()
                .flatten()
                .all(|peak| f64::from(peak.magnitude) < f64::from(top.magnitude) - quieter())
        );
    }
}

#[test]
fn each_band_has_both_its_limits() {
    for (band, limits) in (0..).zip([[250, 519], [520, 1449], [1450, 3499], [3500, 5500]]) {
        for limit in limits {
            // The fraction keeps what's between two pitches from rounding into the band next door.
            let found = loudest(&beeps(f64::from(limit) + 0.25, 1.5, 10_000.0));
            assert_eq!(found.map(|(band, peak)| (band, hz(peak) as i32)), Some((band, limit)));
        }
    }
}

const ONE_KHZ: usize = 128;

/// Where the first pass finds the earliest spread, and where the last of those it holds a peak against.
const EARLIEST: usize = 253;
const LATEST: usize = 249;

/// The first pass over spectra where only the one checked, and the earliest spread, say anything.
fn first_pass(spectrum: &[(usize, f64)], earliest: &[(usize, f64)]) -> Vec<Peak> {
    first_pass_with(spectrum, &earliest.iter().map(|(at, power)| (EARLIEST, *at, *power)).collect::<Vec<_>>())
}

fn first_pass_with(spectrum: &[(usize, f64)], spreads: &[(usize, usize, f64)]) -> Vec<Peak> {
    let mut spectra = vec![vec![0.0; 1025]; 256];
    let mut spread = spectra.clone();
    spectrum.iter().for_each(|(at, power)| spectra[0][*at] = *power);
    spreads.iter().for_each(|(block, at, power)| spread[*block][*at] = *power);
    let mut bands = Bands::new();
    pick(&spectra, &spread, 46, 0, &mut bands);
    bands.into_values().flatten().collect()
}

#[test]
fn the_quietest_peak_passes_unless_the_spread_has_a_stronger_one() {
    let least: f64 = 1.0 / 64.0;
    let at = |power: f64, before: &[(usize, f64)]| first_pass(&[(ONE_KHZ, power)], before);
    assert!(at(least.next_down(), &[(ONE_KHZ - 1, least.next_down())]).is_empty());
    assert_eq!(at(least, &[(ONE_KHZ - 1, least)]).iter().map(|peak| (peak.pass, hz(*peak))).collect::<Vec<_>>(), [(0, 1000.0)]);
    assert!(at(least, &[(ONE_KHZ - 1, 2.0 * least)]).is_empty());
    assert!(at(least, &[(ONE_KHZ - 1, least), (ONE_KHZ + 1, least)]).is_empty());
}

#[test]
fn a_peak_stands_out_from_the_later_spread_a_pitch_below_it() {
    let found = |at: usize| first_pass_with(&[(ONE_KHZ, 1.0)], &[(LATEST, at, 1.0)]).len();
    assert_eq!([ONE_KHZ - 2, ONE_KHZ - 1, ONE_KHZ].map(found), [1, 0, 1]);
}

#[test]
fn a_rounded_flat_peak_stays_at_its_pitch() {
    // The one checked and the one above have the same magnitude; the one below's is a step smaller. Their curve rounds to zero.
    let [center, upper, lower] = [4_616_189_701_403_423_858, 4_616_189_701_403_423_854, 4_616_189_701_403_423_853].map(f64::from_bits);
    let spectrum = [(ONE_KHZ - 1, lower), (ONE_KHZ, center), (ONE_KHZ + 1, upper)];
    let before = [(ONE_KHZ - 3, lower), (ONE_KHZ - 2, center), (ONE_KHZ - 1, center), (ONE_KHZ, center), (ONE_KHZ + 1, upper)];
    assert_eq!(first_pass(&spectrum, &before).into_iter().map(hz).collect::<Vec<_>>(), [1000.0]);
}

fn sent(samples: &[i16]) -> Vec<u8> {
    let uri = signature(samples).unwrap_or_default();
    STANDARD.decode(uri.strip_prefix("data:audio/vnd.shazam.sig;base64,").unwrap_or_default()).unwrap_or_default()
}

#[test]
fn a_sound_is_sent_as_the_app_sends_it() {
    // These notes fall between pitches and span each band, and start off a block's edge.
    let notes = [443.5, 515.25, 1423.75, 2011.25, 3480.75, 4510.5, 1001.25, 5499.25];
    let sample = |at: usize| {
        let beep = at % 8000;
        if !(101..=2802).contains(&beep) {
            return 0;
        }
        let fade = (PI * (beep - 101) as f64 / 2701.0).sin();
        (23_000.0 * fade * fade * (TAU * notes[at / 8000] * at as f64 / 16_000.0).sin()) as i16
    };
    let bytes = sent(&(0..60_513).map(sample).collect::<Vec<_>>());
    assert_eq!(bytes.len(), 196);
    // The Android app's own.
    let digest: String = sha2::Sha256::digest(&bytes).iter().map(|byte| format!("{byte:02x}")).collect();
    assert_eq!(digest, "83cc55d769b51ee562a0c22d6f6dc77c373bb349741a21ec5e9c35cc71f2371a");
}

#[test]
fn silence_is_not_sent_and_a_short_sound_is_padded() {
    assert_eq!(signature(&[]), None);
    assert_eq!(signature(&[0; 48_000]), None);
    assert!(peaks(&[0; 48_000]).is_empty() && peaks(&beeps(1000.0, 0.3, 10_000.0)).is_empty());
    let three = beeps(1000.0, 3.0, 10_000.0);
    let mut padded = three.clone();
    padded.resize(SAMPLES, 0);
    assert_eq!(numbers(&sent(&three)[40..44]), [SAMPLES as u32 + 3840]);
    assert_eq!(signature(&three), signature(&padded));
    // A longer one is cut, and what's past the cut doesn't make it a sound.
    assert_eq!(signature(&beeps(1000.0, 12.0, 10_000.0)), signature(&beeps(1000.0, 15.0, 10_000.0)));
    let mut late = vec![0; SAMPLES + 1];
    late[SAMPLES] = 1;
    assert_eq!(signature(&late), None);
    late[SAMPLES - 1] = 1;
    assert!(signature(&late).is_some());
}

type Said = Result<Answer, Trouble>;

fn named_by(shazam: &str, store: impl Fn() -> Said + Send + Sync + 'static) -> (Arc<Replay>, Shazam) {
    let shazam = shazam.to_string();
    let web = Replay::answering(0x1_0000_0005, move |asked| if asked.url.contains("shazam") { answer(200, &shazam, &[]) } else { store() });
    (web.clone(), Shazam::new(web))
}

fn named(said: &str) -> Result<Option<Heard>, Silence> {
    let (web, shazam) = named_by(said, || Err(Trouble::Network));
    web.run(shazam.name("data:x"))
}

fn heard(said: &str) -> Heard {
    named(said).ok().flatten().unwrap_or(Heard { song: Song::default(), apple_music_id: None, offset_ms: None, match_id: None, speed: 0.0 })
}

const NO_MATCH: &str = include_str!("../../tests/shazam/silence.json");
const MATCH: &str = r#"{"matches":[{"id":"238534"}],"track":{"title":"Iris","subtitle":"The Goo Goo Dolls","images":{"coverart":"https://example.com/iris.jpg"},
    "hub":{"actions":[{"type":"uri","id":"1"},{"type":"applemusicplay","id":"1109658204"}]}}}"#;

#[test]
fn only_the_fingerprint_is_sent() {
    let (web, shazam) = named_by(NO_MATCH, || Err(Trouble::Network));
    assert_eq!(web.run(shazam.name("data:x")), Ok(None));
    let asked = web.asked();
    let request = &asked[0].1;
    let path = request.url.strip_prefix("https://amp.shazam.com/discovery/v5/en/US/android/-/tag/").unwrap_or_default();
    let (ids, asks) = path.split_once('?').unwrap_or_default();
    assert_eq!(asks, "sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3&sharehub=true&video=v3");
    let (one, other) = ids.split_once('/').unwrap_or_default();
    for id in [one.to_lowercase().as_str(), other] {
        let lengths: Vec<usize> = id.split('-').map(str::len).collect();
        assert_eq!(lengths, [8, 4, 4, 4, 12]);
        assert!(id.as_bytes()[14] == b'4' && b"89ab".contains(&id.as_bytes()[19]));
        assert!(id.chars().all(|letter| letter == '-' || letter.is_ascii_hexdigit() && !letter.is_ascii_uppercase()));
    }
    assert_eq!(one, one.to_uppercase());
    // The time in milliseconds, as an unsigned 32-bit number.
    let body = json!({"geolocation": {"altitude": 300, "latitude": 45, "longitude": 2},
        "signature": {"samplems": 12_000, "timestamp": 5, "uri": "data:x"}, "timestamp": 5, "timezone": "Europe/Paris"});
    assert_eq!(request.json.as_deref().and_then(json::read), Some(body));
    assert!(request.headers.contains(&("Content-Language".to_string(), "en_US".to_string())));
    assert!(request.headers.iter().any(|(name, value)| name == "User-Agent" && value.starts_with("Dalvik/2.1.0 (Linux; U; Android")));
}

#[test]
fn a_match_names_the_song() {
    let cover = Some("https://example.com/iris.jpg".to_string());
    let url = Some("https://music.apple.com/us/song/1109658204".to_string());
    let iris = Heard {
        song: Song { artwork: cover, url, ..Song::new("Iris", "The Goo Goo Dolls") },
        apple_music_id: Some("1109658204".to_string()),
        offset_ms: None,
        match_id: Some("238534".to_string()),
        speed: 1.0,
    };
    assert_eq!(named(MATCH), Ok(Some(iris)));
    // Without Apple Music, a cover or an artist, it's still the song.
    let demo = Heard { song: Song::new("Demo", ""), apple_music_id: None, offset_ms: None, match_id: Some("1".to_string()), speed: 1.0 };
    for track in [
        r#"{"title":"Demo"}"#,
        r#"{"title":"Demo","images":{},"hub":{"actions":[{"type":"applemusicplay","id":""}]}}"#,
        r#"{"title":"Demo","hub":{"actions":[{"type":"uri","uri":"https://example.com"},"x"]}}"#,
        r#"{"title":"Demo","subtitle":null,"images":{"coverart":null},"hub":{"actions":[{"type":"applemusicplay","id":null}]}}"#,
        r#"{"title":"Demo","subtitle":" "}"#,
    ] {
        assert_eq!(named(&format!(r#"{{"matches":[{{"id":"1"}}],"track":{track}}}"#)), Ok(Some(demo.clone())));
    }
    for title in ["\" \"", "null"] {
        assert_eq!(named(&format!(r#"{{"matches":[{{"id":"1"}}],"track":{{"title":{title},"subtitle":"Band"}}}}"#)), Ok(None), "{title}");
    }
}

#[test]
fn shazam_not_answering_is_told_apart() {
    for (said, silence) in [
        (Err(Trouble::Network), Silence::Offline),
        (Err(Trouble::Unreadable), Silence::Unavailable),
        (answer(429, NO_MATCH, &[]), Silence::Unavailable),
        (answer(200, "<html>Oops</html>", &[]), Silence::Unavailable),
        (answer(200, "[]", &[]), Silence::Unavailable),
    ] {
        let web = Replay::answering(0, move |_| said.clone());
        assert_eq!(web.run(Shazam::new(web.clone()).name("data:x")), Err(silence));
    }
}

#[test]
fn the_song_is_as_long_as_the_recording_matched() {
    let (web, shazam) = named_by(MATCH, || answer(200, r#"{"results":[{"trackTimeMillis":289453}]}"#, &[]));
    let length = || web.run(shazam.name("data:x")).ok().flatten().and_then(|heard| heard.song.length_ms);
    assert_eq!(length(), Some(289_453));
    assert_eq!(web.asked().last().map(|(_, asked)| asked.url.clone()).as_deref(), Some("https://itunes.apple.com/lookup?id=1109658204"));
    // Asked once for each recording, as listening along names it again and again.
    assert_eq!((length(), web.asked().len()), (Some(289_453), 1));
    // Not known, it's still the song, and asked about again next time.
    for (status, body) in [
        (200, r#"{"results":[]}"#),
        (200, r#"{"results":[{"trackTimeMillis":0}]}"#),
        (200, "not json"),
        (503, r#"{"results":[{"trackTimeMillis":9}]}"#),
    ] {
        let (web, shazam) = named_by(MATCH, move || answer(status, body, &[]));
        for _ in 0..2 {
            assert_eq!(web.run(shazam.name("data:x")).map(|heard| heard.map(|heard| heard.song.length_ms)), Ok(Some(None)));
            assert_eq!(web.asked().len(), 2);
        }
    }
}

#[test]
fn a_shorter_edit_is_not_taken_for_the_recording_matched() {
    let said = Arc::new(Mutex::new((String::new(), 200)));
    let web = Replay::answering(0, {
        let said = said.clone();
        move |asked| {
            let (shazam, status) = locked(&said).clone();
            if asked.url.contains("shazam") {
                answer(200, &shazam, &[])
            } else {
                answer(status, r#"{"results":[{"trackTimeMillis":200000}]}"#, &[])
            }
        }
    });
    let length = |shazam: &Shazam, store: u16, matched: &str| {
        let hub = r#"{"actions":[{"type":"applemusicplay","id":"1109658204"}]}"#;
        *locked(&said) = (format!(r#"{{"matches":[{{{matched}}}],"track":{{"title":"Iris","hub":{hub}}}}}"#), store);
        web.run(shazam.name("data:x")).ok().flatten().and_then(|heard| heard.song.length_ms)
    };
    let shazam = Shazam::new(web.clone());
    for (matched, wanted) in [
        // Near the end of the track, the length stays; at or past it, that edit is shorter than the recording.
        (r#""id":"single","offset":197.0"#, Some(200_000)),
        (r#""id":"single","offset":199.999"#, Some(200_000)),
        (r#""id":"exact","offset":200.0"#, None),
        (r#""id":"extended","offset":250.0"#, None),
        // Once known to go past it, a hearing earlier or with no place drops it too.
        (r#""id":"extended","offset":40.0"#, None),
        (r#""id":"extended""#, None),
        (r#""id":"album","offset":40.0"#, Some(200_000)),
        (r#""id":"album","offset":240.0"#, None),
        (r#""id":"album","offset":40.0"#, None),
        // Another recording linked to the same song still gets it.
        (r#""id":"single","offset":40.0"#, Some(200_000)),
        (r#""id":"placeless""#, Some(200_000)),
        (r#""offset":250.0"#, None),
        (r#""offset":197.0"#, Some(200_000)),
    ] {
        assert_eq!(length(&shazam, 200, matched), wanted, "{matched}");
    }
    // Even when the store couldn't be reached on the late hearing, that recording's place is remembered once it answers.
    let other = Shazam::new(web.clone());
    assert_eq!(length(&other, 503, r#""id":"late","offset":250.0"#), None);
    assert_eq!(length(&other, 200, r#""id":"late","offset":40.0"#), None);
}

#[test]
fn an_upload_sped_up_goes_at_its_own_speed() {
    // Shazam's answers for every 10 s of an upload 3.5% faster than every release it knows.
    let answers = include_str!("../../tests/shazam/faster.jsonl").lines();
    let heard: Vec<Heard> = answers.map(|matches| heard(&format!(r#"{{"matches":{matches},"track":{{"title":"Demo"}}}}"#))).collect();
    assert!(heard.len() > 5);
    for two in heard.windows(2) {
        let [one, next] = [&two[0], &two[1]].map(|heard| heard.offset_ms.unwrap_or_default() as f64);
        assert!((one + 10_000.0 * f64::from(two[0].speed) - next).abs() < 100.0);
    }
}

#[test]
fn a_place_or_a_speed_that_makes_no_sense_is_unknown() {
    let at = |matched: &str| {
        let heard = heard(&format!(r#"{{"matches":{matched},"track":{{"title":"Demo"}}}}"#));
        (heard.offset_ms, heard.speed)
    };
    for (matched, wanted) in [
        (r#"[{"offset":12.5}]"#, (Some(12_500), 1.0)),
        (r#"[{"offset":0,"timeskew":-0.035}]"#, (Some(0), 0.965)),
        (r#"[{"offset":"12.5","timeskew":"0.035"}]"#, (Some(12_500), 1.035)),
        (r#"[{"offset":-3.2,"timeskew":"fast"}]"#, (None, 1.0)),
        (r#"[{"offset":1,"timeskew":-0.5}]"#, (Some(1_000), 0.5)),
        (r#"[{"offset":1,"timeskew":-1}]"#, (Some(1_000), 1.0)),
        (r#"[{"offset":1,"timeskew":-1.5}]"#, (Some(1_000), 1.0)),
        (r#"[{"offset":"soon"}]"#, (None, 1.0)),
        (r#"[{"offset":1.7976931348623157e308,"timeskew":1.7976931348623157e308}]"#, (None, 1.0)),
        (r#"[{"offset":9223372036854775.807}]"#, (None, 1.0)),
        (r#"["1"]"#, (None, 1.0)),
        ("{}", (None, 1.0)),
    ] {
        assert_eq!(at(matched), wanted, "{matched}");
    }
    let matched = |id: &str| heard(&format!(r#"{{"matches":[{{"id":"{id}"}}],"track":{{"title":"Demo"}}}}"#)).match_id;
    assert_eq!((matched(""), matched(&"1".repeat(101))), (None, None));
    assert_eq!(matched(&"1".repeat(100)).map(|id| id.len()), Some(100));
}
