// The words in another language, line by line, as the app's Translator.kt does: from Google Translate,
// or from MyMemory where Google can't. Neither asks for an account; MyMemory only translates so much a
// day. Asked only once someone turns translation on, and never for a song already in their language.

import type { Fetcher } from "./http.ts";
import { decodeEntities } from "./parsers.ts";

export const GOOGLE_URL = "https://clients5.google.com/translate_a/t";
export const MYMEMORY_URL = "https://api.mymemory.translated.net/get";

/** Lines asked of Google at once: a whole song, most of the time. */
const GOOGLE_LINES = 100;
/** MyMemory's limit on what's sent at once is 500 bytes; a little under, to be safe. */
const MYMEMORY_BYTES = 450;
/** What MyMemory says, as a 403, for words already in the language asked for. */
const SAME_LANGUAGE = "DISTINCT LANGUAGES";
const AUTO = "auto";
const ENGLISH = "en";
const YORUBA = "yo";
/** Letters Yoruba writes and English doesn't, e.g. "ọmọ", "ṣé". */
const yorubaLetters = /[ẹọṣẸỌṢ]/u;
/** The last of the letters English borrows, as in café and Pérignon. */
const LATIN_1 = 0xff;
/** Spoken Korean forms, each a word of its own, and how they're written; the longer first, as one holds another. */
const SPOKEN_KOREAN = ([["암만해도", "아무래도"], ["암만", "아무리"], ["글구", "그리고"], ["멀", "뭘"]] as const)
  .map(([spoken, writtenAs]) => [new RegExp(`(?<![가-힣])${spoken}(?![가-힣])`, "gu"), writtenAs] as const);

/** The languages lyrics are translated into, as the app has them. */
const TRANSLATION_TAGS = ["en-US", "en-GB", "es-AR", "es-ES", "es-MX", "pt-BR", "pt-PT", "de", "fr-FR", "fr-CA", "it", "nl", "pl", "ru", "tr", "id", "hi", "ja", "ko", "zh-CN", "zh-TW"];
/** The languages a song can be told to be in, Chinese by how it's written. */
const UNTRANSLATED_TAGS = ["en", "es", "pt", "de", "fr", "it", "nl", "pl", "ru", "tr", "id", "hi", "ja", "ko", "zh-CN", "zh-TW"];

/** Languages a browser can name by their old codes, and how they're written now: Indonesian, Hebrew and Norwegian. */
const WRITTEN_AS: Record<string, string> = { in: "id", iw: "he", no: "nb" };

/** Each line translated, kept under the service and the language it went into. */
export type Kept = Map<string, string>;

/**
 * The language lyrics are translated into for the browser's [uiLanguage], e.g. "es-419": where it's
 * spoken there when that's one the app translates into, e.g. "es-ES", else the language's first.
 */
export function translationTarget(uiLanguage: string): string {
  const [first = "", ...rest] = uiLanguage.replace(/_/g, "-").split("-");
  // The same name as a song's language is told by, so a song in the reader's own is known for it.
  const language = WRITTEN_AS[first.toLowerCase()] ?? first.toLowerCase();
  const region = rest.find((part) => /^[a-z]{2}$/i.test(part))?.toUpperCase() ?? "";
  const script = rest.find((part) => /^[a-z]{4}$/i.test(part))?.toLowerCase() ?? "";
  // Traditional Chinese is written in Taiwan, Hong Kong and Macao.
  const regional = `${language}-${language === "zh" && (script === "hant" || region === "HK" || region === "MO") ? "TW" : region}`;
  if (TRANSLATION_TAGS.includes(regional)) return regional;
  return TRANSLATION_TAGS.find((tag) => tag === language || tag.startsWith(`${language}-`)) ?? language;
}

/** [tag], a language lyrics are translated into, as a song is told to be in: "es" for "es-AR", but Chinese by how it's written. */
export function untranslatedTag(tag: string): string {
  return UNTRANSLATED_TAGS.includes(tag) ? tag : (tag.split("-")[0] ?? tag);
}

/** Common characters written one way in simplified Chinese and another in traditional, each beside its other. */
const SIMPLIFIED = "们这说时国来对会过还发么问为门开关见长东车书学买卖听话语网电写飞爱经现让应头员边气马鸟龙梦泪恋";
const TRADITIONAL = "們這說時國來對會過還發麼問為門開關見長東車書學買賣聽話語網電寫飛愛經現讓應頭員邊氣馬鳥龍夢淚戀";

/** What the browser told of a text's language: chrome.i18n.detectLanguage's answer. */
export interface Detected {
  isReliable: boolean;
  languages: { language: string; percentage: number }[];
}

/** Only a sure answer counts, so a song mixing languages isn't taken for one of them. */
const SURE_PERCENT = 80;

/** Which Chinese [lines] are written in, by the characters the two write apart; null with none of them, or as many of each. */
function chineseOf(lines: readonly string[]): string | null {
  const text = lines.join("\n");
  const count = (set: string) => [...text].filter((letter) => set.includes(letter)).length;
  const [simplified, traditional] = [count(SIMPLIFIED), count(TRADITIONAL)];
  if (simplified === traditional) return null;
  return traditional > simplified ? "zh-TW" : "zh-CN";
}

/**
 * What Chinese that its characters don't tell is taken for by someone reading in [target]: their own
 * when that's Chinese, as it reads the same to them and needs sending nowhere; simplified for anyone else.
 */
export function untoldChinese(target: string): string {
  const reader = untranslatedTag(target);
  return reader.startsWith("zh-") ? reader : "zh-CN";
}

/**
 * The language [lines] are in, as a song is told to be in, e.g. "en"; null when the browser isn't sure.
 * Chinese is told by how it's written, and is [untold] where its characters don't say.
 */
export function sungIn(detected: Detected, lines: readonly string[], untold = "zh-CN"): string | null {
  const top = detected.languages[0];
  if (!detected.isReliable || top === undefined || top.percentage < SURE_PERCENT) return null;
  const language = top.language.toLowerCase();
  if (language.startsWith("zh")) {
    if (language === "zh-tw" || language === "zh-hant") return "zh-TW";
    if (language === "zh-cn" || language === "zh-hans") return "zh-CN";
    return chineseOf(lines) ?? untold;
  }
  const base = language.split("-")[0] ?? language;
  return WRITTEN_AS[base] ?? base;
}

/**
 * Of [lines], those to send to be translated into [target]: each but the ones [tell], the browser
 * asked line by line, is sure are in [target]'s language already. A line it can't tell, null, is sent.
 */
export async function linesToSend(lines: readonly string[], target: string, tell: (line: string) => Promise<Detected | null>): Promise<string[]> {
  const reader = untranslatedTag(target);
  const words = [...new Set(lines.filter(worthTranslating))];
  // A Chinese line with none of the characters the two write apart is written as the rest of the song is.
  const untold = chineseOf(words) ?? untoldChinese(target);
  const told = await Promise.all(words.map(async (line) => {
    const detected = await tell(line);
    return detected === null ? null : sungIn(detected, [line], untold);
  }));
  return words.filter((_, at) => told[at] !== reader);
}

/** Enough of the words to tell their language, and no more for the browser to read through. */
export const DETECT_CHARS = 1_000;

/** The words the browser is asked the language of. */
export function wordsToDetect(lines: readonly string[]): string {
  return lines.filter(worthTranslating).join("\n").slice(0, DETECT_CHARS);
}

function worthTranslating(line: string): boolean {
  return /\p{L}/u.test(line);
}

/**
 * [line] with the spoken Korean the services read as other words written out, as a lyric sings it:
 * "암만 봐도" ("no matter how I look") came back about cancer, 암.
 */
function written(line: string): string {
  return SPOKEN_KOREAN.reduce((text, [spoken, writtenAs]) => text.replace(spoken, writtenAs), line);
}

/**
 * [lines] in [target], each one's translation where it reads differently, or null where there's nothing
 * to translate; null for all of them when it couldn't be done, maybe offline or out of the day's translations.
 */
export async function translate(lines: readonly string[], target: string, fetcher: Fetcher, kept: Kept = new Map()): Promise<(string | null)[] | null> {
  const words = [...new Set(lines.filter(worthTranslating))];
  const found = new Map<string, string>();
  // Google's, kept or asked now; for the lines it can't do, e.g. turned away, MyMemory's.
  const done =
    (await translated(words, found, kept, (line) => `google|${target}|${line}`, (missing, onFound) => google(missing, target, fetcher, onFound))) ||
    (await translated(words, found, kept, (line) => `mymemory|${target}|${line}`, (missing, onFound) => myMemory(missing, target, fetcher, onFound)));
  if (!done) return null;
  // A line already in [target] comes back as it was, and is no use under itself.
  return lines.map((line) => {
    const translation = found.get(line);
    return translation === undefined || translation.toLowerCase() === line.trim().toLowerCase() ? null : translation;
  });
}

type Service = (missing: string[], onFound: (line: string, translation: string) => void) => Promise<boolean>;

/**
 * Into [found], each of [words] not there yet, as [kept] under [key] or else from [service]. Each line
 * translated is kept as it comes, so one batch failing later doesn't lose those. Whether they all were.
 */
async function translated(words: string[], found: Map<string, string>, kept: Kept, key: (line: string) => string, service: Service): Promise<boolean> {
  for (const line of words) {
    const known = found.has(line) ? undefined : kept.get(key(line));
    if (known !== undefined && known.trim() !== "") found.set(line, known);
  }
  const missing = words.filter((line) => !found.has(line));
  if (missing.length === 0) return true;
  try {
    return await service(missing, (line, translation) => {
      found.set(line, translation);
      kept.set(key(line), translation);
    });
  } catch {
    // Offline, or an answer that isn't what it should be: the next service, or none.
    return false;
  }
}

/** Google's rows for [lines], from [source]: each line in [target], with the language it was read as; null for other rows than the lines asked. */
async function googleRows(lines: string[], source: string, target: string, fetcher: Fetcher): Promise<[string, string][] | null> {
  const url = `${GOOGLE_URL}?${new URLSearchParams({ client: "dict-chrome-ex", sl: source, tl: target })}`;
  const body = new URLSearchParams(lines.map((line) => ["q", written(line)])).toString();
  const reply = await fetcher(url, { method: "POST", headers: { "content-type": "application/x-www-form-urlencoded;charset=UTF-8" }, body });
  if (!reply.ok) return null;
  const rows: unknown = JSON.parse(reply.text);
  if (!Array.isArray(rows) || rows.length !== lines.length) return null;
  // Asked from a language of its own, a row is the line alone.
  return rows.map((row: unknown) => (Array.isArray(row) ? [String(row[0] ?? "").trim(), String(row[1] ?? "")] : [String(row).trim(), source]));
}

/**
 * Google Translate, as Chrome's dictionary asks it, with no account: up to [GOOGLE_LINES] lines at once,
 * each its own row back. Rows other than the lines asked leave the rest to MyMemory.
 */
async function google(lines: string[], target: string, fetcher: Fetcher, onFound: (line: string, translation: string) => void): Promise<boolean> {
  for (let start = 0; start < lines.length; start += GOOGLE_LINES) {
    const batch = lines.slice(start, start + GOOGLE_LINES);
    const rows = await googleRows(batch, AUTO, target, fetcher);
    if (rows === null) return false;
    const letters = batch.map((line) => line.normalize("NFC"));
    // English around a few words in the song's own language is taken for English, and those words come
    // back as they were: "Nơi ấy em chờ (I'm in love)". Asked from the song's language, they're
    // translated too. Only lines with letters English doesn't write, so "Buy you Dom Pérignon" stays English.
    const counts = new Map<string, number>();
    for (const [, language] of rows) counts.set(language, (counts.get(language) ?? 0) + 1);
    const language = [...counts].reduce((best, next) => (next[1] > best[1] ? next : best))[0];
    const isEnglish = (at: number) => rows[at]?.[1] === ENGLISH;
    const mixed = language === ENGLISH || language === target ? [] : batch.flatMap((_, at) => (isEnglish(at) && [...(letters[at] ?? "")].some((letter) => (letter.codePointAt(0) ?? 0) > LATIN_1 && /\p{L}/u.test(letter)) ? [at] : []));
    // Pidgin and English around a Yoruba word in a song mostly in English are taken for English too.
    const yoruba = batch.flatMap((_, at) => (!mixed.includes(at) && isEnglish(at) && target !== YORUBA && yorubaLetters.test(letters[at] ?? "") ? [at] : []));
    const found = rows.map(([text]) => text);
    for (const [asked, from] of [[mixed, language], [yoruba, YORUBA]] as const) {
      if (asked.length === 0) continue;
      const again = await googleRows(asked.map((at) => batch[at] ?? ""), from, target, fetcher);
      if (again === null) return false;
      asked.forEach((at, index) => { found[at] = again[index]?.[0] ?? ""; });
    }
    // Google at times answers a line with nothing, and asked again, translates it. Still nothing, it's left for next time.
    const blank = found.flatMap((text, at) => (text.trim() === "" ? [at] : []));
    if (blank.length > 0) {
      const again = await googleRows(blank.map((at) => batch[at] ?? ""), AUTO, target, fetcher);
      if (again !== null) blank.forEach((at, index) => { found[at] = again[index]?.[0] ?? ""; });
    }
    batch.forEach((line, at) => {
      const text = found[at] ?? "";
      if (text.trim() !== "") onFound(line, text);
    });
  }
  return true;
}

function bytes(text: string): number {
  return new TextEncoder().encode(text).length;
}

/**
 * MyMemory takes up to [MYMEMORY_BYTES] at a time and keeps lines apart, so lines go in batches, one per
 * row. A batch that comes back with other rows than it went with is asked line by line.
 */
async function myMemory(lines: string[], target: string, fetcher: Fetcher, onFound: (line: string, translation: string) => void): Promise<boolean> {
  const batches: string[][] = [[]];
  for (const line of lines) {
    const batch = batches.at(-1) as string[];
    if (batch.length > 0 && bytes([...batch, line].join("\n")) > MYMEMORY_BYTES) batches.push([line]);
    else batch.push(line);
  }
  for (const batch of batches) {
    const rows = await myMemoryRows(batch.map(written).join("\n"), target, fetcher);
    if (rows === null) return false;
    if (rows.length === batch.length) {
      batch.forEach((line, at) => onFound(line, rows[at] ?? ""));
      continue;
    }
    for (const line of batch) {
      const one = await myMemoryRows(written(line), target, fetcher);
      if (one === null) return false;
      onFound(line, one.join(" "));
    }
  }
  return true;
}

async function myMemoryRows(text: string, target: string, fetcher: Fetcher): Promise<string[] | null> {
  const reply = await fetcher(`${MYMEMORY_URL}?${new URLSearchParams({ q: text, langpair: `Autodetect|${target}` })}`);
  const answer = JSON.parse(reply.text) as { responseDetails?: unknown; responseStatus?: unknown; quotaFinished?: unknown; responseData?: { translatedText?: unknown } };
  // Words already in [target] are refused rather than given back, so they're given back here.
  if (String(answer.responseDetails ?? "").toUpperCase().includes(SAME_LANGUAGE)) return text.split("\n");
  // Out of the day's translations, it says so with a status other than 200, and "translates" into that notice.
  if (Number(answer.responseStatus) !== 200 || answer.quotaFinished === true) return null;
  const translatedText = answer.responseData?.translatedText;
  if (typeof translatedText !== "string") return null;
  return translatedText.split("\n").map((row) => decodeEntities(withoutTags(row)).trim());
}

/** [html] with its tags taken out, again until none is left, as taking one out can close up another: `<<b>b>`. */
function withoutTags(html: string): string {
  let text = html;
  for (let before = ""; before !== text; ) {
    before = text;
    text = text.replace(/<[^<>]*>/g, "");
  }
  return text;
}
