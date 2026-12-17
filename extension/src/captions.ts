// Video labels shared by the title parser and the recording notes.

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
export const musicVideoSign = phoneWords(String.raw`\b(official|lyrics?|visuali[sz]er|mv|m/v|audio|music\s+video|remaster(ed)?|remix|feat\.|ft\.)(\b|\s|$)`);

/** Strip quality and subtitle labels too, even though those alone do not identify a music video. */
const videoNoise = phoneWords(String.raw`${MUSIC_TAG_WORDS}|\b(?:video|subtitulado|sub\.?\s*esp\w*|sub\.?\s+español|hd|hq|4k)\b`);
export const trailingVideoNoiseRegex = phoneWords(String.raw`\s*(?:[|\-–]\s*)?\b(?:official\s+(?:music\s+|lyric\s+)?(?:video|audio|visuali[sz]er)|lyric\s+video|music\s+video|animated\s+video|video\s*oficial|video\s*clip(?:\s+oficial)?|audio\s+oficial)\s*$`);

const captionWords = phoneWords(`(?:${MUSIC_TAG_WORDS})`);

/** The brackets around a recording note, paired in the same order as on Android. */
export const TAG_OPENS = "([【〔（［";
export const TAG_CLOSES = ")]】〕）］";

/**
 * Read nested labels as a whole so "(Live [HD])" leaves no stray ")".
 * If the brackets do not pair up, Android reads each label up to the next closing bracket.
 */
function videoTags(title: string, versions: boolean, nested = true): [number, number][] {
  const tags: [number, number][] = [];
  const expected: string[] = [];
  let start = 0;
  const opens = versions ? TAG_OPENS : "([";
  const closes = versions ? TAG_CLOSES : ")]";
  for (let at = 0; at < title.length; at++) {
    const ch = title.charAt(at);
    const kind = opens.indexOf(ch);
    if (kind >= 0) {
      if (expected.length === 0) start = at;
      if (nested || expected.length === 0) expected.push(closes.charAt(kind));
    } else if (closes.includes(ch)) {
      const close = expected.pop();
      if (nested && close !== ch) return videoTags(title, versions, false);
      if (close && expected.length === 0) tags.push([start, at + 1]);
    }
  }
  return nested && expected.length > 0 ? videoTags(title, versions, false) : tags;
}

export function hasMusicTag(title: string): boolean {
  return videoTags(title, false).some(([from, end]) => captionWords.test(title.slice(from, end)));
}

export function withoutVideoNoise(title: string, versions = false): string {
  const kept: string[] = [];
  let from = 0;
  for (const [start, end] of videoTags(title, versions)) {
    if (videoNoise.test(title.slice(start, end))) {
      kept.push(title.slice(from, start).trimEnd());
      from = end;
    }
  }
  return kept.join("") + title.slice(from);
}

/** Whether a recording note names a video label, such as "Letra" or "公式". */
export function videoCaptionWord(word: string): boolean {
  return captionWords.test(word) || trailingVideoNoiseRegex.test(word);
}
