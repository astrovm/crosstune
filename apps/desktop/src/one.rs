//! Keeps one Crosstune open at a time: another opened with a link hands it to the first, and closes.

use http_client::Url;
use interprocess::local_socket::prelude::*;
use interprocess::local_socket::{ListenerOptions, Name, Stream};
use smol::channel::{Receiver, bounded};
use std::io::{self, Read, Write};
use std::path::Path;
use std::sync::Arc;

/// More than any link has.
const LONGEST: u64 = 16 * 1024;

/// The most others heard at once, and links kept until they're opened. Each says its link and closes, so there's hardly ever a second.
const MOST: usize = 64;

/// Hands `link`, or nothing, to the Crosstune that's open already and keeps its files in `folder`. With none open, this is the
/// one, and says what later ones hand it. Where the two can't talk, as with a full disk or a folder's name too long for the
/// system, each is open by itself.
pub fn or_hand_over(folder: &Path, link: &str) -> Option<Receiver<String>> {
    handed_over(folder, link).unwrap_or_else(|error| {
        eprintln!("couldn't tell whether another Crosstune is open: {error}");
        Some(bounded(MOST).1)
    })
}

fn handed_over(folder: &Path, link: &str) -> io::Result<Option<Receiver<String>>> {
    if let Ok(mut other) = Stream::connect(name(folder)?) {
        other.write_all(link.as_bytes())?;
        return Ok(None);
    }
    std::fs::create_dir_all(folder)?;
    // One that crashed can have left its name behind.
    let listener = ListenerOptions::new().name(name(folder)?).try_overwrite(true).create_sync()?;
    let (tell, handed) = bounded(MOST);
    let heard = Arc::new(());
    std::thread::Builder::new().name("links".to_string()).spawn(move || {
        for other in listener.incoming().flatten() {
            if tell.is_closed() {
                return;
            }
            if Arc::strong_count(&heard) > MOST {
                continue;
            }
            let (tell, heard) = (tell.clone(), heard.clone());
            // Each by itself, so one that never ends what it says holds up no other.
            let _ = std::thread::Builder::new().name("link".to_string()).spawn(move || {
                let mut link = String::new();
                // One cut short could be another link.
                let is_whole = other.take(LONGEST + 1).read_to_string(&mut link).is_ok_and(|read| read as u64 <= LONGEST);
                drop(heard);
                if is_whole {
                    let _ = tell.try_send(link);
                }
            });
        }
    })?;
    Ok(Some(handed))
}

/// In the person's own folder, where nobody else can reach it.
#[cfg(unix)]
fn name(folder: &Path) -> io::Result<Name<'static>> {
    folder.join("open.sock").to_fs_name::<interprocess::local_socket::GenericFilePath>().map(Name::into_owned)
}

/// Windows keeps these names in one place, so it's told apart by the folder.
#[cfg(windows)]
fn name(folder: &Path) -> io::Result<Name<'static>> {
    let folder: String = folder.to_string_lossy().chars().map(|letter| if letter.is_alphanumeric() { letter } else { '-' }).collect();
    format!("crosstune-{folder}").to_ns_name::<interprocess::local_socket::GenericNamespaced>().map(Name::into_owned)
}

/// The link in what the app was opened with: the link itself, or one inside the app's own, "crosstune://open?link=…".
pub fn link_in(asked: &str) -> String {
    let own = Url::parse(asked).ok().filter(|url| url.scheme() == "crosstune");
    let inside = own.and_then(|url| url.query_pairs().find(|(name, _)| name == "link").map(|(_, link)| link.into_owned()));
    inside.unwrap_or_else(|| asked.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::pretend::Folder;

    #[test]
    fn a_link_is_handed_to_the_one_open() -> io::Result<()> {
        let folder = Folder::new("one");
        let Some(handed) = or_hand_over(folder.path(), "") else { panic!("nobody else is open") };
        let long = format!("https://www.youtube.com/watch?v=1&about={}", "a".repeat(8000));
        for link in ["https://youtu.be/1", "", &long] {
            assert!(or_hand_over(folder.path(), link).is_none());
            assert_eq!(handed.recv_blocking().ok().as_deref(), Some(link));
        }
        // What isn't text is no link, and the next one still comes.
        Stream::connect(name(folder.path())?)?.write_all(&[0xff, 0xfe])?;
        assert!(or_hand_over(folder.path(), "https://youtu.be/2").is_none());
        assert_eq!(handed.recv_blocking().ok().as_deref(), Some("https://youtu.be/2"));
        // Nor is what's longer than any link, however it would read cut short.
        let limit = usize::try_from(LONGEST).unwrap_or(usize::MAX);
        let as_long = |letters: usize, letter: &str| format!("https://youtu.be/{}", letter.repeat(letters - "https://youtu.be/".len()));
        for (letters, letter, is_heard) in [(limit + 1, "a", false), (limit, "b", true)] {
            assert!(or_hand_over(folder.path(), &as_long(letters, letter)).is_none());
            assert!(or_hand_over(folder.path(), "https://youtu.be/next").is_none());
            let mut links: Vec<String> = (0..1 + usize::from(is_heard)).filter_map(|_| handed.recv_blocking().ok()).collect();
            links.sort_by_key(String::len);
            let expected = [Some("https://youtu.be/next".to_string()), is_heard.then(|| as_long(letters, letter))];
            assert_eq!(links, expected.into_iter().flatten().collect::<Vec<_>>());
        }
        // One still saying its link holds up no other.
        let mut slow = Stream::connect(name(folder.path())?)?;
        slow.write_all(b"https://youtu.be/")?;
        assert!(or_hand_over(folder.path(), "https://youtu.be/3").is_none());
        assert_eq!(handed.recv_blocking().ok().as_deref(), Some("https://youtu.be/3"));
        slow.write_all(b"4")?;
        drop(slow);
        assert_eq!(handed.recv_blocking().ok().as_deref(), Some("https://youtu.be/4"));
        // Another person's is another's.
        let other = Folder::new("another");
        assert!(or_hand_over(other.path(), "").is_some());
        Ok(())
    }

    #[test]
    fn only_so_many_are_heard_at_once() -> io::Result<()> {
        let folder = Folder::new("many");
        let Some(handed) = or_hand_over(folder.path(), "") else { panic!("nobody else is open") };
        let name = name(folder.path())?;
        let silent: Vec<Stream> = (0..MOST).map(|_| Stream::connect(name.borrow())).collect::<io::Result<_>>()?;
        let mut left_out = Stream::connect(name.borrow())?;
        let _ = left_out.write_all(b"https://youtu.be/1");
        // Only one that's left out is hung up on while it can still say more.
        let _ = left_out.read(&mut [0]);
        drop(silent);
        for _ in 0..MOST {
            assert_eq!(handed.recv_blocking().ok().as_deref(), Some(""));
        }
        assert!(or_hand_over(folder.path(), "https://youtu.be/2").is_none());
        assert_eq!(handed.recv_blocking().ok().as_deref(), Some("https://youtu.be/2"));
        Ok(())
    }

    #[test]
    fn one_that_closes_is_followed_by_the_next() -> io::Result<()> {
        let folder = Folder::new("closes");
        drop(or_hand_over(folder.path(), ""));
        // The first link after it finds nobody, and frees its place.
        for _ in 0..100 {
            if or_hand_over(folder.path(), "https://youtu.be/1").is_some() {
                return Ok(());
            }
            std::thread::sleep(std::time::Duration::from_millis(20));
        }
        panic!("nobody took its place");
    }

    #[test]
    #[cfg(unix)]
    fn one_that_crashed_is_not_open() -> io::Result<()> {
        let folder = Folder::new("crashed");
        std::fs::create_dir_all(folder.path())?;
        drop(std::os::unix::net::UnixListener::bind(folder.path().join("open.sock"))?);
        assert!(or_hand_over(folder.path(), "https://youtu.be/1").is_some());
        Ok(())
    }

    #[test]
    fn one_that_cant_talk_to_another_opens_by_itself() -> io::Result<()> {
        let folder = Folder::new("alone");
        std::fs::create_dir_all(folder.path())?;
        // A file where its folder goes.
        let taken = folder.path().join("taken");
        std::fs::write(&taken, "")?;
        for _ in 0..2 {
            assert!(or_hand_over(&taken, "https://youtu.be/1").is_some_and(|handed| handed.recv_blocking().is_err()));
        }
        Ok(())
    }

    #[test]
    fn the_apps_own_link_has_one_inside() {
        for (asked, link) in [
            ("crosstune://open?link=https%3A%2F%2Fyoutu.be%2F1%3Fa%3Db", "https://youtu.be/1?a=b"),
            ("https://youtu.be/1", "https://youtu.be/1"),
            ("crosstune://open", "crosstune://open"),
            ("song band", "song band"),
        ] {
            assert_eq!(link_in(asked), link);
        }
    }
}
