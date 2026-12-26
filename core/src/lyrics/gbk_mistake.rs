//! Words UTF-8 wrote and a site read as GBK.

use crate::gbk;
use crate::phone::HAN;

/// How many Chinese characters it takes to tell garbled Korean from real Chinese or Japanese.
const MIN_HAN: usize = 10;

/// Whether `words` are Korean kept so, as NetEase has some songs: "누군가" as "雸勱蛋臧". Read back, over half of them is Korean; real
/// Chinese or Japanese, a tenth at most, and a few characters alone can be either.
pub(super) fn is_misread(words: &str) -> bool {
    let han = words.chars().filter(|&letter| HAN.contains(letter)).count();
    if han < MIN_HAN {
        return false;
    }
    let read_back = String::from_utf8_lossy(&gbk::bytes(words)).chars().filter(|letter| matches!(letter, '가'..='힣')).count();
    read_back * 5 >= han * 2
}
