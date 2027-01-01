//! The covers on screen.

use gpui_kit::*;
use std::collections::HashMap;
use std::sync::Arc;

/// The covers shown now. One that leaves the screen is forgotten, so hours of songs don't fill the memory, and one that couldn't be
/// loaded is asked for again the next time it's shown.
#[derive(Default)]
pub(super) struct Covers(HashMap<Resource, Cover>);

struct Cover {
    picture: ImageCacheItem,
    is_shown: bool,
}

impl Covers {
    /// Forgets those the last frame didn't show, before another is drawn.
    pub(super) fn forget_unseen(&mut self, window: &mut Window, cx: &mut gpui_kit::App) {
        for (_, unseen) in self.0.extract_if(|_, cover| !std::mem::take(&mut cover.is_shown)) {
            if let Some(Ok(picture)) = unseen.picture.get() {
                cx.drop_image(picture, Some(&mut *window));
            }
        }
    }

    #[cfg(test)]
    pub(super) fn count(&self) -> usize {
        self.0.len()
    }
}

impl ImageCache for Covers {
    fn load(
        &mut self,
        address: &Resource,
        window: &mut Window,
        cx: &mut gpui_kit::App,
    ) -> Option<Result<Arc<RenderImage>, ImageCacheError>> {
        let new = || Cover { picture: ImageCacheItem::new(address, cx), is_shown: true };
        let cover = self.0.entry(address.clone()).or_insert_with(new);
        cover.is_shown = true;
        cover.picture.use_image(window)
    }
}
