//! Words the dictionaries take for others that the phrase around them tells: いっぱい, かど, まど and どいつ.

use super::piece::{Piece, before, is_pause, some_from};
use super::small_kana::feature;
use super::{Japanese, Line};

/// Words that ask, which turn a でも after them into "any": 何でも, 誰でも, いつでも, 何時でも, どんな人でも, なんぼでも.
pub(super) const QUESTION_WORDS: [&str; 25] = [
    "何", "なに", "なん", "ナニ", "誰", "だれ", "ダレ", "いつ", "どこ", "何処", "どれ", "どっち", "どちら", "どなた", "どいつ", "いくら",
    "幾ら", "なんぼ", "どんな", "どの", "どういう", "どう", "いずれ", "何者", "何色",
];

const PERSON_WORDS: [&str; 37] = [
    "人", "子", "親", "父", "母", "兄", "姉", "弟", "妹", "祖父", "祖母", "息子", "娘", "友", "友達", "友人", "先生", "先輩", "後輩",
    "彼氏", "彼女", "恋人", "様", "兄貴", "姉貴", "友だち", "ともだち", "少年", "少女",
    // UniDic can keep the count and 人 in one word, 一人 in 僕一人だけが.
    "男", "女", "仲間", "家族", "一人", "二人", "ひとり", "ふたり",
];
const THINGS_WITH_SAN: [&str; 7] = ["日", "月", "星", "天道", "疲れ", "苦労", "駅前"];

/// What follows a turn's corner: leave room for the turn, its endings and a question about it. A distant 聞く can't decide every corner in a
/// line.
const CORNER_CONTEXT: usize = 12;
const CORNER_TURNS: [&str; 5] = ["曲がる", "まがる", "曲る", "回る", "まわる"];
const QUESTION_PREDICATES: [&str; 19] = [
    "聞く", "訊く", "きく", "尋ねる", "訊ねる", "たずねる", "問う", "知る", "しる", "分かる", "わかる", "解る", "判る", "確かめる", "疑う",
    "迷う", "調べる", "聞ける", "問える",
];

/// What a か, ど and the いつも or いつか after them are.
enum CornerChoice {
    /// かど, the corner.
    Corner,
    /// どいつ, which one.
    Question,
    /// As the dictionary has them.
    Dictionary,
}

/// What can follow どいつ in the piece that finishes it, with its tags: も, か or ら (of you lot).
fn after_which_one(rest: &str) -> Option<(&'static str, &'static str)> {
    match rest {
        "も" => Some(("助詞", "係助詞")),
        "か" => Some(("助詞", "副助詞／並立助詞／終助詞")),
        "ら" => Some(("名詞", "接尾")),
        _ => None,
    }
}

/// What a piece adds to どいつ after どい or ど, when its start finishes the word: つら gives ら.
fn which_one<'p>(last: &str, surface: &'p str) -> Option<&'p str> {
    let start = match last {
        "どい" => "つ",
        "ど" => "いつ",
        _ => return None,
    };
    surface.strip_prefix(start).filter(|rest| rest.is_empty() || after_which_one(rest).is_some())
}

/// Whether a piece starts its phrase: nothing, a mark or a particle comes before it. A particle can't start the line, so it's the kana of a
/// word there: か in かど (corner).
pub(super) fn starts_phrase(pieces: &[Piece], at: usize) -> bool {
    let is_particle = before(pieces, at, 1).is_some_and(|last| last.is("助詞")) && before(pieces, at, 2).is_some_and(Piece::is_word);
    is_pause(before(pieces, at, 1)) || is_particle
}

/// Where the subject marked by the が the pieces end in is. Looks past だけ and a plural ending to see who or what it is, 僕 in 僕たちだけが, 足 in
/// 足だけが. Keeps の where it makes a noun of a verb, 走るのが.
pub(super) fn marked_subject(pieces: &[Piece]) -> Option<usize> {
    let (_, rest) = pieces.split_last().filter(|(ga, _)| ga.is("助詞") && ga.surface == "が")?;
    let rest = rest.split_last().filter(|(last, _)| last.surface == "だけ").map_or(rest, |(_, rest)| rest);
    let (last, others) = rest.split_last()?;
    let rest = if last.subkind == "接尾" && last.is_written(&["たち", "ら"]) { others } else { rest };
    rest.len().checked_sub(1)
}

/// Whether the pieces after a word end its phrase: nothing, marks alone, or the particles that end one.
pub(super) fn phrase_ends(after: &[Piece]) -> bool {
    const ENDINGS: [&str; 12] = ["よ", "な", "なあ", "ね", "ぞ", "ぜ", "わ", "さ", "って", "だろ", "じゃん", "っす"];
    let Some((next, rest)) = after.split_first() else { return true };
    let is_end = !next.is_word() && !rest.iter().any(Piece::is_word);
    is_end || (next.is_written(&ENDINGS) && after.iter().take_while(|piece| piece.is_word()).all(|piece| piece.is_written(&ENDINGS)))
}

/// The ん or の of あめえんだ and おせえのか, a noun to the dictionary.
pub(super) fn explains(piece: &Piece) -> bool {
    piece.is_written(&["ん", "の"]) && piece.subkind == "非自立"
}

/// What an adjective goes on with but a command can't: an explaining ん or の, a clause's から, けど or し, かも, まま, and と before 思う, what's thought:
/// おせえかも, いてえまま, いてえと思った.
pub(super) fn goes_on(after: &[Piece]) -> bool {
    let Some(next) = after.first() else { return false };
    match next.kind.as_str() {
        "助詞" => {
            let is_thought = next.surface == "と" && after.get(1).is_some_and(|verb| verb.base == "思う");
            (next.subkind == "接続助詞" && next.is_written(&["から", "けど", "し"])) || next.surface == "かも" || is_thought
        }
        "名詞" => next.surface == "まま" || explains(next),
        _ => explains(next),
    }
}

/// Whether the clause the pieces end in has a noun marked by を.
pub(super) fn has_object(pieces: &[Piece]) -> bool {
    let ends_clause = |piece: &Piece| {
        let is_auxiliary = piece.is("助動詞") && piece.is_listed_as(&["た", "だ", "です", "ない", "ぬ"]);
        piece.is_inflected() || is_auxiliary || piece.surface.contains(['。', '！', '？', '!', '?'])
    };
    let start = pieces.iter().rposition(ends_clause).map_or(0, |at| at + 1);
    pieces[start..].windows(2).any(|pair| pair[0].is("名詞") && pair[1].is("助詞") && pair[1].surface == "を")
}

impl Japanese {
    /// Before の, IPADIC can take いっぱい for the verb いう and one long unknown word starting at ぱい. Reads just the rest of that word again. At a phrase
    /// start, に can't be a particle: にさんの is 二三の, two or three of something.
    pub(super) fn quantities_before_no(&self, line: Line, pieces: Vec<Piece>) -> Vec<Piece> {
        let follows = |end: usize, rest: &str| line.text[end..].iter().copied().take(3).eq(rest.chars());
        let mut out = Vec::with_capacity(pieces.len());
        let mut at = 0;
        while let Some(first) = pieces.get(at) {
            let amount = if first.surface == "いっ" && follows(first.end, "ぱいの") {
                Piece::kana("いっぱい", "副詞", "一般")
            } else if first.surface == "に" && follows(first.end, "さんの") && starts_phrase(&pieces, at) {
                Piece::kana("にさん", "名詞", "副詞可能").listed_as("二三")
            } else {
                out.push(first.clone());
                at += 1;
                continue;
            };
            let amount = amount.ending_at(first.end + 2);
            let taken = pieces[at..].iter().take_while(|piece| piece.end < amount.end).count() + 1;
            let end = pieces.get(at + taken - 1).map_or(amount.end, |last| last.end);
            let rest = self.part_pieces(line, amount.end..end);
            out.push(amount);
            out.extend(rest);
            at += taken;
        }
        out
    }

    /// IPADIC cuts かど (corner) and まど (window) as か or ま and ど, "even though". Where nothing or a mark comes before, か can't be a particle and ま no
    /// filler, as ど follows only a verb: かどいつも曲がる and まどを開けて are the corner and the window, as UniDic reads them.
    pub(super) fn corner_or_window(pieces: Vec<Piece>) -> Vec<Piece> {
        let mut out: Vec<Piece> = Vec::with_capacity(pieces.len());
        for piece in pieces {
            let is_start = is_pause(before(&out, out.len(), 2)) && piece.surface == "ど" && piece.subkind == "接続助詞";
            let noun = out.pop_if(|stem| is_start && stem.is_written(&["か", "ま"]));
            out.push(match noun {
                Some(stem) => Piece::kana(stem.surface + "ど", "名詞", "一般").ending_at(piece.end),
                None => piece,
            });
        }
        out
    }

    /// IPADIC cuts どいつ, which one, wrong: どい, from どく (step aside), and つ or つら, or ど and いつ, いつも (always) or いつか (someday). It's one word, as
    /// UniDic has it, when it starts its phrase. The ど of 待てどいつも goes with the verb, and the ど of まどいつも goes with the window. In このかど
    /// いつも, the か goes with the corner, not どいつ. The で and が that follow どい and つ, as in どいつでも and どいつが, are tagged as a verb's endings,
    /// where after 誰 they're particles.
    pub(super) fn which_one(&self, pieces: &[Piece]) -> Vec<Piece> {
        let mut out: Vec<Piece> = Vec::with_capacity(pieces.len());
        for (at, piece) in pieces.iter().enumerate() {
            let last = out.len().checked_sub(1);
            let rest = last.filter(|&last| starts_phrase(&out, last)).and_then(|last| which_one(&out[last].surface, &piece.surface));
            let Some((last, rest)) = last.zip(rest) else {
                let is_particle = piece.is_written(&["で", "が"]) && out.last().is_some_and(|last| last.surface == "どいつ");
                let particle = || Piece::kana(&piece.surface, "助詞", "格助詞").ending_at(piece.end);
                out.push(if is_particle { particle() } else { piece.clone() });
                continue;
            };
            let end = out[last].end;
            let ka = last.checked_sub(1).filter(|&ka| out[last].surface == "ど" && out[ka].surface == "か" && ["も", "か"].contains(&rest));
            let choice = ka.map_or(CornerChoice::Question, |ka| {
                // A か can't start the line, or it would be かど already.
                self.corner_choice(&out[..ka], rest, some_from(pieces, at + 1, CORNER_CONTEXT))
            });
            match choice {
                CornerChoice::Corner => {
                    out.truncate(last - 1);
                    out.push(Piece::kana("かど", "名詞", "一般").ending_at(end));
                    out.push(piece.clone());
                }
                CornerChoice::Question => {
                    out[last] = Piece::kana("どいつ", "名詞", "代名詞").ending_at(piece.end - rest.chars().count());
                    out.extend(after_which_one(rest).map(|(kind, subkind)| Piece::kana(rest, kind, subkind).ending_at(piece.end)));
                }
                CornerChoice::Dictionary => out.push(piece.clone()),
            }
        }
        out
    }

    /// The pieces before か and those after いつも or いつか decide what to keep. A person or question word can stand on its own before か, so どいつ is
    /// more plausible there. With an ordinary noun, it looks more like the corner unless the first predicate asks something. A turn
    /// followed by a question か belongs to the corner. Keeps the corner before いつか with an ordinary owner and no asking clue. Otherwise
    /// leaves the dictionary's split rather than taking いつ from いつか to make どいつ.
    fn corner_choice(&self, ahead: &[Piece], rest: &str, after: &[Piece]) -> CornerChoice {
        let Some((last, owners)) = ahead.split_last() else { return CornerChoice::Question };
        if last.is("連体詞") || last.surface == "あの" {
            return CornerChoice::Corner;
        }
        // A comma or space is a pause. Other marks end the scan, even quotes IPADIC calls nouns.
        let is_space = |piece: &&Piece| piece.surface.chars().all(|letter| " \u{3000}\t、,，".contains(letter));
        let clause: Vec<&Piece> = after.iter().filter(|piece| !is_space(piece)).take_while(|piece| piece.is_word()).collect();
        let first = clause.iter().position(|piece| piece.is_inflected());
        let turn = first.filter(|&first| clause[first].is_listed_as(&CORNER_TURNS));
        // ある before か is the verb ending a question, あるか, or "a certain", ある角: only a turn after it is the corner.
        if last.surface == "ある" && last.is("動詞") {
            return if turn.is_some() { CornerChoice::Corner } else { CornerChoice::Question };
        }
        // A quantity like 少し or ぎょうさん can describe the corner with の even when tagged as an adverb.
        let owner = owners.last().filter(|owner| last.surface == "の" && (owner.is_noun() || owner.is("副詞")));
        let Some(owner) = owner else { return CornerChoice::Question };
        let is_person = is_question(owner) || self.is_person_at(owners, owners.len() - 1);
        // A later asking verb can take up a question about someone's things. For an ordinary noun, it must come first and must not already
        // have its own object, as 聞く does in 人に道を聞く.
        let asks = |piece: &&Piece| piece.is_inflected() && piece.is_listed_as(&QUESTION_PREDICATES);
        let is_asked = if is_person {
            clause.iter().any(asks)
        } else {
            first.is_some_and(|first| asks(&clause[first]) && !clause[..first].iter().any(|piece| piece.surface == "を"))
        };
        // The asking verb belongs to the question about the turn, not to the か before どいつ.
        let is_question_after = turn.is_some_and(|turn| {
            let mut rest = clause[turn + 1..].iter().skip_while(|piece| piece.is("助動詞") || piece.is_written(&["の", "ん"]));
            rest.next().is_some_and(|ka| ka.surface == "か") && !rest.next().is_some_and(|mo| mo.surface == "も")
        });
        if (turn.is_some() && (!is_asked || is_question_after)) || (!is_asked && !is_person) {
            CornerChoice::Corner
        } else if rest == "か" {
            CornerChoice::Dictionary
        } else {
            CornerChoice::Question
        }
    }

    pub(super) fn is_person_at(&self, pieces: &[Piece], at: usize) -> bool {
        let piece = &pieces[at];
        if piece.is_pronoun() || piece.is_written(&PERSON_WORDS) {
            return true;
        }
        // さん can also show affection for a thing or end a greeting, as in お月さん and お疲れさん.
        if piece.surface == "さん" && before(pieces, at, 1).is_some_and(|last| last.is_written(&THINGS_WITH_SAN)) {
            return false;
        }
        // The dictionary sometimes keeps the suffix with the person, as in 母さん, or tags it alone, 君 in 田中君. A quantity like たくさん is not a
        // person.
        let has_ending = ["さん", "ちゃん", "くん", "君"].iter().any(|ending| piece.surface.ends_with(ending));
        (has_ending && piece.is_noun() && piece.subkind != "副詞可能")
            || (piece.subkind == "固有名詞" && self.is_person_name(&piece.surface))
    }

    fn is_person_name(&self, name: &str) -> bool {
        self.splitter.known_word(name).is_some_and(|word| self.splitter.feature(&word, feature::NAME) == "人名")
    }
}

pub(super) fn is_question(piece: &Piece) -> bool {
    piece.is_written(&QUESTION_WORDS)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nothing_goes_on_past_the_end() {
        assert!(!goes_on(&[]));
        assert!(goes_on(&[Piece::kana("まま", "名詞", "非自立")]));
    }

    #[test]
    fn a_ka_that_starts_the_line_asks_which_one() {
        let choice = super::super::shipped().map(|japanese| japanese.corner_choice(&[], "か", &[]));
        assert!(matches!(choice, Some(CornerChoice::Question)));
    }
}
