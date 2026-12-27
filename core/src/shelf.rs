//! Files the app keeps: its settings, and what was found for songs.

use crate::kept::{MOST_BYTES, Shelf};
use std::fs;
use std::io::{self, Read as _, Write as _};
use std::path::{Path, PathBuf};

/// One file, written whole each time.
pub struct FileShelf {
    folder: PathBuf,
    path: PathBuf,
}

impl FileShelf {
    #[must_use]
    pub fn new(folder: &Path, name: &str) -> Self {
        Self { folder: folder.to_path_buf(), path: folder.join(name) }
    }

    /// Written beside it first, so stopping midway leaves what was there.
    ///
    /// # Errors
    ///
    /// When there's no room for it, or no right to.
    pub fn replace(&self, text: &str) -> io::Result<()> {
        fs::create_dir_all(&self.folder)?;
        let new = self.path.with_extension("new");
        // What's there from before may be no file, such as a pipe that no one reads.
        let _ = fs::remove_file(&new);
        fs::File::create_new(&new)?.write_all(text.as_bytes())?;
        fs::rename(new, &self.path)
    }
}

impl Shelf for FileShelf {
    fn read(&self) -> Option<String> {
        // Opening a pipe would wait for someone to write to it.
        fs::metadata(&self.path).ok().filter(fs::Metadata::is_file)?;
        let mut text = String::new();
        // One changed since is only read this far, which leaves it broken: as if there were none.
        fs::File::open(&self.path).ok()?.take(MOST_BYTES as u64).read_to_string(&mut text).ok()?;
        Some(text)
    }

    /// With no room for it, or no right to, it's only known until the app closes.
    fn write(&self, text: &str) {
        if let Err(error) = self.replace(text) {
            // Only its own name, as the folder's has the person's in it.
            eprintln!("couldn't keep {}: {error}", self.path.file_name().unwrap_or_default().display());
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn what_is_written_is_read_back() -> io::Result<()> {
        let folder = std::env::temp_dir().join(format!("crosstune-shelf-{}", std::process::id()));
        let shelf = FileShelf::new(&folder.join("deeper"), "songs.json");
        assert_eq!(shelf.read(), None);
        shelf.write("one");
        shelf.write("two");
        assert_eq!(shelf.read().as_deref(), Some("two"));
        assert_eq!(fs::read_dir(folder.join("deeper"))?.count(), 1);
        // One that would fill the memory is left at that.
        fs::File::options().write(true).open(folder.join("deeper/songs.json"))?.set_len(MOST_BYTES as u64 * 1_000)?;
        assert_eq!(shelf.read().map(|text| text.len() as u64), Some(67_108_864));
        // A folder where the file goes: it can't be kept, and that's no reason to stop.
        let taken = FileShelf::new(&folder, "deeper");
        taken.write("three");
        assert_eq!(taken.read(), None);
        fs::remove_dir_all(folder)
    }

    /// Nothing ever comes from a pipe that no one writes to, nor goes to one that no one reads.
    #[cfg(unix)]
    #[test]
    fn a_pipe_in_a_files_place_isnt_waited_for() -> io::Result<()> {
        let folder = std::env::temp_dir().join(format!("crosstune-pipe-{}", std::process::id()));
        fs::create_dir_all(&folder)?;
        for name in ["songs.json", "songs.new"] {
            assert!(std::process::Command::new("mkfifo").arg(folder.join(name)).status()?.success());
        }
        let shelf = FileShelf::new(&folder, "songs.json");
        assert_eq!(shelf.read(), None);
        shelf.write("one");
        assert_eq!(shelf.read().as_deref(), Some("one"));
        fs::remove_dir_all(folder)
    }
}
