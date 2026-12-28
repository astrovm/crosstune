//! How much of a service's list there's room for.

/// The most bytes of text to keep of a list: a service's whole answer is far shorter.
const MOST_BYTES: usize = 32 * 1024 * 1024;

/// Those of `items` that fit, in order, each as long as `bytes` says: one with no room for it leaves it to the rest. What a list
/// says once for all of them, as their artist or their cover, each keeps a copy of, so a short answer made to be long would fill
/// the memory.
pub(crate) fn as_many_as_fit<T>(items: impl IntoIterator<Item = T>, bytes: impl Fn(&T) -> usize) -> Vec<T> {
    let mut room = MOST_BYTES;
    let fits = |item: &T| {
        let left = room.checked_sub(bytes(item));
        room = left.unwrap_or(room);
        left.is_some()
    };
    items.into_iter().filter(fits).collect()
}
