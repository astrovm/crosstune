// The words in Latin letters, as the app's Readings.kt writes them: Korean as it's sung, Russian,
// Ukrainian, Belarusian, Serbian and Macedonian letter by letter. Worked out in the browser, so nothing
// is sent. Japanese and Chinese need the app's dictionaries, and the other scripts Android's own
// letters-to-Latin, neither of which the extension has.

/** The scripts the extension can write in Latin letters. */
export type Script = "korean" | "cyrillic";

const hangul = /[가-힣]/u;
/** Kana means Japanese, which mixes it with kanji, as Chinese never does. Neither is read here. */
const kana = /[\p{Script=Hiragana}\p{Script=Katakana}]/u;
const han = /\p{Script=Han}/u;
const cyrillicLetter = /\p{Script=Cyrillic}/u;
/** Hangul's letters, its loose jamo too, as in ㅋㅋ, which the reading leaves as they are. */
const hangulLetter = /\p{Script=Hangul}/u;
const letter = /\p{L}/u;

/**
 * The script [lines] are in, when the extension can write it in Latin letters: Korean for any Hangul,
 * Cyrillic when most of the letters are, so a Russian word in an English song doesn't make it Russian.
 * Null when no line can be written, as a Kazakh song, whose own letters only the app has.
 */
export function scriptOf(lines: readonly string[]): Script | null {
  const script = scriptIn(lines.join(""));
  return script !== null && lines.some((line) => latinLine(line, script) !== "") ? script : null;
}

function scriptIn(text: string): Script | null {
  if (kana.test(text)) return null;
  if (hangul.test(text)) return "korean";
  if (han.test(text)) return null;
  const letters = [...text].filter((one) => letter.test(one));
  const cyrillic = letters.filter((one) => cyrillicLetter.test(one)).length;
  return cyrillic * 2 > letters.length ? "cyrillic" : null;
}

/**
 * Whether [line] is Korean, which breaks only between its words: a word split between two syllables
 * reads as two. Not a line with kana or kanji in it, as those break between characters.
 */
export function isKorean(line: string): boolean {
  return hangulLetter.test(line) && !kana.test(line) && !han.test(line);
}

/**
 * [line] in Latin letters; "" for a line that already is, as an English one in a Korean song, and for
 * one that can't all be: a line half in Latin letters, as Kazakh's қ and ү left, reads worse than none.
 */
export function latinLine(line: string, script: Script): string {
  const latin = script === "korean" ? romaja(line) : cyrillicInLatin(line);
  if ((script === "korean" ? hangulLetter : cyrillicLetter).test(latin)) return "";
  return lettersOf(latin) === lettersOf(line) ? "" : latin;
}

function lettersOf(text: string): string {
  return [...text].filter((one) => /[\p{L}\p{N}]/u.test(one)).join("").toLowerCase();
}

/**
 * Russian's letters, with Ukrainian's and Belarusian's own, as they're written in English; then
 * Serbian's and Macedonian's, as their own Latin alphabets write them, without the marks.
 */
const CYRILLIC: Record<string, string> = {
  а: "a", б: "b", в: "v", г: "g", д: "d", е: "e", ё: "yo", ж: "zh", з: "z", и: "i",
  й: "y", к: "k", л: "l", м: "m", н: "n", о: "o", п: "p", р: "r", с: "s", т: "t",
  у: "u", ф: "f", х: "kh", ц: "ts", ч: "ch", ш: "sh", щ: "shch", ъ: "", ы: "y", ь: "",
  э: "e", ю: "yu", я: "ya", є: "ye", і: "i", ї: "yi", ґ: "g", ў: "u",
  ђ: "d", ј: "j", љ: "lj", њ: "nj", ћ: "c", џ: "dz", ѓ: "g", ќ: "k", ѕ: "dz",
};

/** [text] with its Cyrillic letters in Latin ones, a capital still a capital: "Щука" is "Shchuka". */
export function cyrillicInLatin(text: string): string {
  return [...text.normalize("NFC")]
    .map((one) => {
      const lower = one.toLowerCase();
      const latin = CYRILLIC[lower];
      if (latin === undefined) return one;
      return one !== lower ? latin.charAt(0).toUpperCase() + latin.slice(1) : latin;
    })
    .join("");
}

const HANGUL_WORD = /[가-힣]+/gu;
/** Digits a word in Hangul goes on from, 1년, but not ones in English, MP3를, or the end of a time or a decimal, 11:11, 3.5배. */
const NUMBER_IN_A_WORD = /(?<![A-Za-z0-9:.,])(?:0|[1-9][0-9]{0,15})(?=[가-힣])/gu;
/** What's counted in Korean's own numbers rather than those from Chinese: hours, years of age, people, things. */
const COUNTED_IN_KOREAN = ["시", "살", "명", "개", "마리", "잔", "병", "사람", "가지", "곡", "송이", "걸음"];
const KOREAN_TENS = ["", "열", "스물", "서른", "마흔", "쉰", "예순", "일흔", "여든", "아흔"];
const KOREAN_ONES = ["", "한", "두", "세", "네", "다섯", "여섯", "일곱", "여덟", "아홉"];
const SINO_DIGITS = "영일이삼사오육칠팔구";
const SIX_AFTER = /(?<=.)(?:육|여(?=[섯덟]))/gu;
const CONSONANTS = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ";
const START_SOUNDS = ["g", "kk", "n", "d", "tt", "r", "m", "b", "pp", "s", "ss", "", "j", "jj", "ch", "k", "t", "p", "h"];
const VOWELS = ["a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa", "wae", "oe", "yo", "u", "wo", "we", "wi", "yu", "eu", "ui", "i"];
const ENDS = ["", "ㄱ", "ㄲ", "ㄱㅅ", "ㄴ", "ㄴㅈ", "ㄴㅎ", "ㄷ", "ㄹ", "ㄹㄱ", "ㄹㅁ", "ㄹㅂ", "ㄹㅅ", "ㄹㅌ", "ㄹㅍ", "ㄹㅎ", "ㅁ", "ㅂ", "ㅂㅅ", "ㅅ", "ㅆ", "ㅇ", "ㅈ", "ㅊ", "ㅋ", "ㅌ", "ㅍ", "ㅎ"];
const VOWEL_COUNT = 21;
const END_COUNT = 28;
const FIRST_SYLLABLE = 0xac00;

/** What a consonant sounds like closing a syllable, where only seven are told apart. */
const CLOSED: Record<string, string> = { ㄲ: "ㄱ", ㅋ: "ㄱ", ㅅ: "ㄷ", ㅆ: "ㄷ", ㅈ: "ㄷ", ㅊ: "ㄷ", ㅌ: "ㄷ", ㅎ: "ㄷ", ㅍ: "ㅂ" };
const LAST_SOUNDS: Record<string, string> = { ㄱ: "k", ㄴ: "n", ㄷ: "t", ㄹ: "l", ㅁ: "m", ㅂ: "p", ㅇ: "ng" };
const SOFTER: Record<string, string> = { ㄷ: "ㅈ", ㅌ: "ㅊ" };
const HARDER_AFTER_H: Record<string, string> = { ㄱ: "ㅋ", ㄷ: "ㅌ", ㅈ: "ㅊ", ㅅ: "ㅆ" };
const HARDER_BEFORE_H: Record<string, string> = { ㄱ: "ㅋ", ㄲ: "ㅋ", ㅋ: "ㅋ", ㄷ: "ㅌ", ㅅ: "ㅌ", ㅆ: "ㅌ", ㅌ: "ㅌ", ㅈ: "ㅊ", ㅊ: "ㅊ", ㅂ: "ㅍ", ㅍ: "ㅍ" };
const NASAL: Record<string, string> = { ㄱ: "ㅇ", ㄷ: "ㄴ", ㅂ: "ㅁ" };

/**
 * Hangul in Latin letters, the Revised Romanization way: as it's sung, where the end of a syllable
 * changes with the start of the next in the same word. 있어 is "isseo", 좋아 "joa", 같이 "gachi", 몰라 "molla".
 * A number in digits is said too, as the word it's part of: 1년 "illyeon".
 */
export function romaja(text: string): string {
  const spelled = text.replace(NUMBER_IN_A_WORD, (digits: string, at: number) => inHangul(digits, text.slice(at + digits.length)));
  return spelled.replace(HANGUL_WORD, said);
}

/**
 * [digits] as they're said before [counted]: in Korean's own numbers before what's counted with
 * them, as 12시 is 열두 시 and 2살 두 살, and otherwise in the ones from Chinese, as 7월 is 칠월.
 */
function inHangul(digits: string, counted: string): string {
  // After another syllable, six's y sound takes an n: 십육 "simnyuk", 열여섯 "yeollyeoseot".
  return number(BigInt(digits), counted).replace(SIX_AFTER, (six: string) => (six === "육" ? "뉵" : "녀"));
}

function number(value: bigint, counted: string): string {
  if (value >= 1n && value <= 99n && COUNTED_IN_KOREAN.some((word) => counted.startsWith(word)) && !counted.startsWith("개월")) {
    const small = Number(value);
    return small === 20 ? "스무" : `${KOREAN_TENS[Math.floor(small / 10)] ?? ""}${KOREAN_ONES[small % 10] ?? ""}`;
  }
  // June and October drop a sound: 유월, 시월.
  if (counted.startsWith("월") && value === 6n) return "유";
  if (counted.startsWith("월") && value === 10n) return "시";
  if (value === 0n) return "영";
  // In fours, as Korean counts: 만 is ten thousand, 억 a hundred million, 조 a trillion.
  let left = value;
  let words = "";
  for (const big of ["", "만", "억", "조"]) {
    const four = Number(left % 10_000n);
    left /= 10_000n;
    if (four > 0) words = (four === 1 && big === "만" ? "" : upTo9999(four)) + big + words;
  }
  return words;
}

/** A number up to 9999 in Korean's numbers from Chinese: 백칠십육 for 176, with no 일 before a ten, a hundred or a thousand. */
function upTo9999(value: number): string {
  return ([[1000, "천"], [100, "백"], [10, "십"], [1, ""]] as const)
    .map(([place, unit]) => {
      const digit = Math.floor(value / place) % 10;
      if (digit === 0) return "";
      if (digit === 1) return unit === "" ? "일" : unit;
      return (SINO_DIGITS[digit] ?? "") + unit;
    })
    .join("");
}

function said(word: string): string {
  const syllables = [...word].map((one) => (one.codePointAt(0) ?? FIRST_SYLLABLE) - FIRST_SYLLABLE);
  const starts = syllables.map((at) => CONSONANTS[Math.floor(at / (VOWEL_COUNT * END_COUNT))] ?? "");
  const vowels = syllables.map((at) => VOWELS[Math.floor((at % (VOWEL_COUNT * END_COUNT)) / END_COUNT)] ?? "");
  const ends = syllables.map((at) => ENDS[at % END_COUNT] ?? "");
  for (let at = 1; at < syllables.length; at++) {
    const [end, start] = joined(ends[at - 1] ?? "", starts[at] ?? "", vowels[at] ?? "");
    ends[at - 1] = end;
    starts[at] = start;
  }
  return syllables
    .map((_, at) => {
      // ㄹ after ㄹ is an l too.
      const start = starts[at] === "ㄹ" && heard(ends[at - 1] ?? "") === "ㄹ" ? "l" : START_SOUNDS[CONSONANTS.indexOf(starts[at] ?? "")];
      const last = heard(ends[at] ?? "");
      return `${start ?? ""}${vowels[at] ?? ""}${last === null ? "" : (LAST_SOUNDS[last] ?? "")}`;
    })
    .join("");
}

function withoutH(end: string): string {
  return end.endsWith("ㅎ") ? end.slice(0, -1) : end;
}

/** The end of one syllable and the start of the next, as they're said together. */
function joined(end: string, start: string, vowel: string): [string, string] {
  // ㄷ and ㅌ before an i sound become ㅈ and ㅊ: 굳이 "guji", 같이 "gachi", 닫혀 "dachyeo".
  const softened = (sound: string) => (vowel === "i" || vowel === "yeo" ? (SOFTER[sound] ?? sound) : sound);
  if (start === "ㅇ") {
    // A vowel takes the sound before it, and ㅎ goes quiet: 있어 "isseo", 없이 "eopsi", 좋아 "joa".
    const left = withoutH(end);
    if (left === "" || left === "ㅇ") return [left, start];
    return [left.slice(0, -1), softened(left.slice(-1))];
  }
  // ㅎ and the sound next to it make one harder sound: 이렇게 "ireoke", 축하 "chuka".
  const afterH = end.endsWith("ㅎ") ? HARDER_AFTER_H[start] : undefined;
  if (afterH !== undefined) return [end.slice(0, -1), afterH];
  const beforeH = start === "ㅎ" ? HARDER_BEFORE_H[end.slice(-1)] : undefined;
  if (beforeH !== undefined) return [end.slice(0, -1), softened(beforeH)];
  // Otherwise ㅎ goes quiet, or is said ㄴ before ㄴ: 놓는 "nonneun", 않는 "anneun".
  let sound = heard(end === "ㅎ" && start === "ㄴ" ? "ㄴ" : withoutH(end), start);
  if (sound === null) return ["", start];
  let next = start;
  // ㄴ and ㄹ together are both l: 신라 "silla", 설날 "seollal".
  if (next === "ㄹ" && sound === "ㄴ") sound = "ㄹ";
  else if (next === "ㄴ" && sound === "ㄹ") next = "ㄹ";
  // ㄹ after any other sound is said n: 심리 "simni", 독립 "dongnip".
  else if (next === "ㄹ" && sound !== "ㄹ") next = "ㄴ";
  // And k, t and p go through the nose before n and m: 국물 "gungmul", 있는 "inneun", 합니다 "hamnida".
  if (next === "ㄴ" || next === "ㅁ") sound = NASAL[sound] ?? sound;
  return [sound, next];
}

/** The one sound [end] makes closing a syllable before [next]: ㄺ is a k, but an l before ㄱ, as in 맑게 "malge". */
function heard(end: string, next?: string): string | null {
  if (end === "") return null;
  const [first = "", second = ""] = [...end];
  const sound = second !== "" && first === "ㄹ" && "ㄱㅁㅍ".includes(second) && !(second === "ㄱ" && next === "ㄱ") ? second : first;
  return CLOSED[sound] ?? sound;
}
