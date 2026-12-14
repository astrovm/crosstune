// The words a video's title says what it is with, shared by the title parsers and the note reader, as the app shares them.

/** Words a video's title says it's an official video, its lyrics or its audio with: "(Official Video)", "[Lyrics]", "公式". */
export const MUSIC_TAG_WORDS = String.raw`\b(?:official|oficial|officiel|offiziell\w*|ufficiale|oficjalny|resmi|videoclip|videoclipe|clipe|audio|lyrics?|letra|visuali[sz]er|mv|m/v)\b|клип|официальн|رسمي|كليب|公式|官方|歌詞|歌词|가사|뮤직비디오`;
/** The same said without brackets at the end, "Song Official Music Video", maybe after a "|" or a dash. */
export const trailingVideoNoiseRegex = /\s*(?:[|\-–]\s*)?\b(?:official\s+(?:music\s+|lyric\s+)?(?:video|audio|visuali[sz]er)|lyric\s+video|music\s+video|animated\s+video|video\s*oficial|video\s*clip(?:\s+oficial)?|audio\s+oficial)\s*$/i;

const musicTagWords = new RegExp(`(?:${MUSIC_TAG_WORDS})`, "i");

/** Whether [word], one of a note, is a caption's, "Letra" or "公式", without reading the words beside it as one. */
export function videoCaptionWord(word: string): boolean {
  return musicTagWords.test(word) || trailingVideoNoiseRegex.test(word);
}
