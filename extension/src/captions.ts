// The words a video's title says what it is with, shared by the title parsers and the note reader, as the app shares them.

/**
 * Android counts letters in any script. JavaScript's own word edges would find "Official" in "Official髭男dism".
 * A word cannot end just before a mark or a format character. After a run of them, Android checks the letter
 * or punctuation before the run. Check the next character first so we only look back once per run.
 */
const WORD_LETTER = String.raw`[\p{Alphabetic}\p{M}\p{Nd}\p{Pc}\u200c\u200d]`;
const MARK = String.raw`[\p{Grapheme_Extend}\p{Cf}]`;
const BEFORE = `(?!${MARK})${WORD_LETTER}${MARK}*`;
export const WORD_EDGE = `(?!${MARK})(?:(?=${WORD_LETTER})(?<!${BEFORE})|(?!${WORD_LETTER})(?<=${BEFORE}))`;

/** [pattern] with its word edges and word letters read as the app's are on a phone. */
export function phoneWords(pattern: string, flags = "iu"): RegExp {
  return new RegExp(pattern.replaceAll(String.raw`\b`, WORD_EDGE).replaceAll(String.raw`\w`, WORD_LETTER), flags);
}

/** Labels such as "(Official Video)", "[Lyrics]" and "公式" help identify a music video. */
const MUSIC_TAG_WORDS = String.raw`\b(?:official|oficial|officiel|offiziell\w*|ufficiale|oficjalny|resmi|videoclip|videoclipe|clipe|audio|lyrics?|letra|visuali[sz]er|mv|m/v)\b|клип|официальн|رسمي|كليب|公式|官方|歌詞|歌词|가사|뮤직비디오`;
export const musicTagRegex = phoneWords(String.raw`\s*[(\[][^)\]]*(?:${MUSIC_TAG_WORDS})[^)\]]*[)\]]`);
export const musicVideoSign = phoneWords(String.raw`\b(official|lyrics?|visuali[sz]er|mv|m/v|audio|music\s+video|remaster(ed)?|remix|feat\.|ft\.)(\b|\s|$)`);

/** Strip quality and subtitle labels too, even though those alone do not identify a music video. */
export const videoNoiseRegex = phoneWords(String.raw`\s*[(\[][^)\]]*(?:${MUSIC_TAG_WORDS}|\b(?:video|subtitulado|sub\.?\s*esp\w*|sub\.?\s+español|hd|hq|4k)\b)[^)\]]*[)\]]`, "giu");
export const trailingVideoNoiseRegex = phoneWords(String.raw`\s*(?:[|\-–]\s*)?\b(?:official\s+(?:music\s+|lyric\s+)?(?:video|audio|visuali[sz]er)|lyric\s+video|music\s+video|animated\s+video|video\s*oficial|video\s*clip(?:\s+oficial)?|audio\s+oficial)\s*$`);

const captionWords = phoneWords(`(?:${MUSIC_TAG_WORDS})`);

/** Whether [word], one of a note, is a caption's, "Letra" or "公式", without reading the words beside it as one, nor a letter of another script beside it as a space. */
export function videoCaptionWord(word: string): boolean {
  return captionWords.test(word) || trailingVideoNoiseRegex.test(word);
}
