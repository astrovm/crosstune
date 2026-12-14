// The words a video's title says what it is with, shared by the title parsers and the note reader, as the app shares them.

/** Words a video's title says it's an official video, its lyrics or its audio with: "(Official Video)", "[Lyrics]", "公式". */
export const MUSIC_TAG_WORDS = String.raw`\b(?:official|oficial|officiel|offiziell\w*|ufficiale|oficjalny|resmi|videoclip|videoclipe|clipe|audio|lyrics?|letra|visuali[sz]er|mv|m/v)\b|клип|официальн|رسمي|كليب|公式|官方|歌詞|歌词|가사|뮤직비디오`;
/** The same said without brackets at the end, "Song Official Music Video", maybe after a "|" or a dash. */
export const trailingVideoNoiseRegex = /\s*(?:[|\-–]\s*)?\b(?:official\s+(?:music\s+|lyric\s+)?(?:video|audio|visuali[sz]er)|lyric\s+video|music\s+video|animated\s+video|video\s*oficial|video\s*clip(?:\s+oficial)?|audio\s+oficial)\s*$/i;

/**
 * A letter of a word as a phone's `\w` reads one, and where a `\b` finds a word's edge: a letter of any script, a
 * digit, a mark. JavaScript's own read ASCII letters only, so "Official髭男dism" would have a word "Official" in it.
 */
export const WORD_LETTER = String.raw`[\p{Alphabetic}\p{M}\p{Nd}\p{Pc}\u200c\u200d]`;
const WORD_EDGE = `(?:(?<=${WORD_LETTER})(?!${WORD_LETTER})|(?<!${WORD_LETTER})(?=${WORD_LETTER}))`;

/** [pattern] with its word edges and word letters read as the app's are on a phone. */
function phoneWords(pattern: string): RegExp {
  return new RegExp(pattern.replaceAll(String.raw`\b`, WORD_EDGE).replaceAll(String.raw`\w`, WORD_LETTER), "iu");
}

const captionWords = phoneWords(`(?:${MUSIC_TAG_WORDS})`);
const captionNoise = phoneWords(trailingVideoNoiseRegex.source);

/** Whether [word], one of a note, is a caption's, "Letra" or "公式", without reading the words beside it as one, nor a letter of another script beside it as a space. */
export function videoCaptionWord(word: string): boolean {
  return captionWords.test(word) || captionNoise.test(word);
}
