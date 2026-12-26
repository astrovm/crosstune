//! The icons the app shows: those of its buttons and menus, and those it adds.

use gpui_kit::assets::{Assets, icon_assets};
use gpui_kit::{AssetSource, Result, SharedString};
use std::borrow::Cow;

icon_assets!(Added, [AudioLines, Languages, MicVocal, Music, RotateCcw, SearchX, SkipBack, SkipForward, Square, X]);

pub struct Icons;

impl AssetSource for Icons {
    fn load(&self, path: &str) -> Result<Option<Cow<'static, [u8]>>> {
        match Added.load(path)? {
            Some(icon) => Ok(Some(icon)),
            None => Assets.load(path),
        }
    }

    fn list(&self, path: &str) -> Result<Vec<SharedString>> {
        Ok([Added.list(path)?, Assets.list(path)?].concat())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use gpui_kit::assets::IconName;
    use std::path::Path;

    #[test]
    fn has_every_icon_the_app_shows() -> Result<()> {
        let mut shown = Vec::new();
        for file in std::fs::read_dir(Path::new(env!("CARGO_MANIFEST_DIR")).join("src/app"))? {
            let code = std::fs::read_to_string(file?.path())?;
            let names = code.split("IconName::").skip(1).map(|rest| rest.split(|letter: char| !letter.is_alphanumeric()).next());
            shown.extend(names.flatten().map(str::to_string));
        }
        assert!(shown.len() > 10, "{shown:?}");
        for name in shown {
            let icon = IconName::ALL.iter().find(|icon| format!("{icon:?}") == name);
            let path = icon.map(|icon| icon.path()).unwrap_or_default();
            assert!(Icons.load(&path)?.is_some_and(|icon| icon.starts_with(b"<svg")), "{name} isn't embedded");
        }
        assert!(Icons.list("icons/")?.len() > 100);
        Ok(())
    }
}
