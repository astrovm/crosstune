//! Files the app keeps: its settings, and what was found for songs.

use crate::kept::Shelf;
use std::path::{Path, PathBuf};
use std::{fs, io};

/// One file, written whole each time.
pub struct FileShelf {
    path: PathBuf,
}

impl FileShelf {
    #[must_use]
    pub fn new(folder: &Path, name: &str) -> Self {
        Self { path: folder.join(name) }
    }

    /// Written beside it first, so stopping midway leaves what was there.
    fn replace(&self, text: &str) -> io::Result<()> {
        if let Some(folder) = self.path.parent() {
            fs::create_dir_all(folder)?;
        }
        let new = self.path.with_extension("new");
        fs::write(&new, text)?;
        fs::rename(new, &self.path)
    }
}

impl Shelf for FileShelf {
    fn read(&self) -> Option<String> {
        fs::read_to_string(&self.path).ok()
    }

    /// With no room for it, or no right to, it's only known until the app closes.
    fn write(&self, text: &str) {
        if let Err(error) = self.replace(text) {
            eprintln!("couldn't keep {}: {error}", self.path.display());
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
        // A folder where the file goes: it can't be kept, and that's no reason to stop.
        let taken = FileShelf::new(&folder, "deeper");
        taken.write("three");
        assert_eq!(taken.read(), None);
        fs::remove_dir_all(folder)
    }
}
