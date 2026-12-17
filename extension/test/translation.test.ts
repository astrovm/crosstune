import assert from "node:assert/strict";
import { test } from "node:test";
import { GOOGLE_URL, MYMEMORY_URL, linesToSend, sungIn, translate, translationTarget, untoldChinese, untranslatedTag, wordsToDetect, type Detected, type Kept } from "../src/translation.ts";
import { fixture, internet } from "./support.ts";

const KOREAN = ["사랑해요 너를", "맞잖아, crime signs", "오늘 밤은 너와 함께", "I love you"];
const myMemory = (translatedText: string) => JSON.stringify({ responseData: { translatedText }, responseStatus: 200 });
/** The lines Google was asked, from the form it was sent. */
const askedLines = (body: string | undefined) => new URLSearchParams(body).getAll("q");

test("the browser's language picks what the words go into, as the app's does", () => {
  assert.equal(translationTarget("es-419"), "es-AR");
  assert.equal(translationTarget("es-ES"), "es-ES");
  assert.equal(translationTarget("es"), "es-AR");
  assert.equal(translationTarget("en"), "en-US");
  assert.equal(translationTarget("en-GB"), "en-GB");
  assert.equal(translationTarget("pt_PT"), "pt-PT");
  assert.equal(translationTarget("pt"), "pt-BR");
  assert.equal(translationTarget("zh-HK"), "zh-TW");
  assert.equal(translationTarget("zh-Hant-TW"), "zh-TW");
  assert.equal(translationTarget("zh-CN"), "zh-CN");
  assert.equal(translationTarget("in"), "id");
  // Old codes, as a browser can still name its language, are the ones a song's language is told by.
  assert.equal(translationTarget("iw"), "he");
  assert.equal(translationTarget("iw-IL"), "he");
  assert.equal(translationTarget("no"), "nb");
  assert.equal(untranslatedTag(translationTarget("no-NO")), sungIn({ isReliable: true, languages: [{ language: "no", percentage: 100 }] }, ["Jeg elsker deg"]));
  assert.equal(translationTarget("de-AT"), "de");
  // One the app doesn't translate into still has its own.
  assert.equal(translationTarget("sv-SE"), "sv");
});

test("a song is in the language the browser is sure of, Chinese by how it's written", () => {
  assert.equal(sungIn({ isReliable: true, languages: [{ language: "es", percentage: 97 }] }, ["Hola"]), "es");
  assert.equal(sungIn({ isReliable: true, languages: [{ language: "pt-PT", percentage: 90 }] }, ["Olá"]), "pt");
  assert.equal(sungIn({ isReliable: false, languages: [{ language: "es", percentage: 97 }] }, ["Hola"]), null);
  assert.equal(sungIn({ isReliable: true, languages: [{ language: "es", percentage: 60 }, { language: "en", percentage: 40 }] }, ["Hola"]), null);
  assert.equal(sungIn({ isReliable: true, languages: [] }, []), null);
  assert.equal(sungIn({ isReliable: true, languages: [{ language: "zh", percentage: 99 }] }, ["我們這樣說"]), "zh-TW");
  assert.equal(sungIn({ isReliable: true, languages: [{ language: "zh", percentage: 99 }] }, ["我们这样说"]), "zh-CN");
  assert.equal(sungIn({ isReliable: true, languages: [{ language: "zh-Hant", percentage: 99 }] }, ["的"]), "zh-TW");
  assert.equal(sungIn({ isReliable: true, languages: [{ language: "zh-CN", percentage: 99 }] }, ["的"]), "zh-CN");
  assert.equal(untranslatedTag("es-AR"), "es");
  assert.equal(untranslatedTag("zh-TW"), "zh-TW");
  assert.equal(untranslatedTag("ko"), "ko");
});

test("Hebrew and Norwegian, told by their old codes, are the reader's own as the browser writes its language", () => {
  // What Chrome 150 answered for a Hebrew and a Norwegian line, while its own language was "he" and "nb".
  assert.equal(sungIn({ isReliable: true, languages: [{ language: "iw", percentage: 100 }] }, ["אני אוהב אותך"]), untranslatedTag(translationTarget("he")));
  assert.equal(sungIn({ isReliable: true, languages: [{ language: "no", percentage: 100 }] }, ["Jeg elsker deg"]), untranslatedTag(translationTarget("nb")));
  // Filipino it tells as "fil", as its own language is written too.
  assert.equal(sungIn({ isReliable: true, languages: [{ language: "fil", percentage: 100 }] }, ["Mahal kita"]), untranslatedTag(translationTarget("fil")));
});

test("Chinese with no character the two write apart is the reader's own Chinese, and simplified for anyone else", () => {
  const chinese: Detected = { isReliable: true, languages: [{ language: "zh", percentage: 99 }] };
  // "I miss you" is written the same in both.
  assert.equal(sungIn(chinese, ["我想你"]), "zh-CN");
  assert.equal(sungIn(chinese, ["我想你"], untoldChinese("zh-TW")), "zh-TW");
  assert.equal(sungIn(chinese, ["我想你"], untoldChinese("zh-CN")), "zh-CN");
  assert.equal(sungIn(chinese, ["我想你"], untoldChinese("es-AR")), "zh-CN");
  // As many of each tells nothing either; one more does, whatever it's taken for otherwise.
  assert.equal(sungIn(chinese, ["们們"], untoldChinese("zh-TW")), "zh-TW");
  assert.equal(sungIn(chinese, ["们們们"], untoldChinese("zh-TW")), "zh-CN");
  assert.equal(sungIn(chinese, ["我們"], untoldChinese("zh-CN")), "zh-TW");
});

test("a Chinese line that reads the same in both is written as its song is, and stays with a reader of that Chinese", async () => {
  const chinese: Detected = { isReliable: true, languages: [{ language: "zh", percentage: 99 }] };
  const tell = async () => chinese;
  // A song in traditional characters: its line "I miss you" has none that tell, and isn't sent for a reader in Taiwan.
  const traditional = ["我們這樣說", "我想你"];
  assert.deepEqual(await linesToSend(traditional, "zh-TW", tell), []);
  // A reader of simplified is sent both, as the song is in the other Chinese.
  assert.deepEqual(await linesToSend(traditional, "zh-CN", tell), traditional);
  // In a song in simplified, the same line goes with the rest for the reader in Taiwan.
  assert.deepEqual(await linesToSend(["我们这样说", "我想你"], "zh-TW", tell), ["我们这样说", "我想你"]);
  // Which is why: "Are you happy" is written apart in the two, 你快樂嗎, with characters too rare to be told by.
  assert.deepEqual(await linesToSend(["我们这样说", "你快乐吗"], "zh-TW", tell), ["我们这样说", "你快乐吗"]);
  // A song with none that tell reads the same to either, and is sent for neither; anyone else has it translated.
  assert.deepEqual(await linesToSend(["我想你", "你好"], "zh-TW", tell), []);
  assert.deepEqual(await linesToSend(["我想你", "你好"], "zh-CN", tell), []);
  assert.deepEqual(await linesToSend(["我想你", "你好"], "en-US", tell), ["我想你", "你好"]);
});

test("a line the browser is sure is in the reader's language isn't sent; one it can't tell is", async () => {
  // A Spanish song with an English chorus, for a reader in Latin America: as Chrome told each line.
  const told: Record<string, Detected | null> = {
    "Quiero que bailes conmigo esta noche bajo las estrellas": { isReliable: true, languages: [{ language: "es", percentage: 100 }] },
    "Bailando en la playa toda la noche": { isReliable: false, languages: [{ language: "es", percentage: 100 }] },
    "Te quiero tanto, mi amor": { isReliable: false, languages: [{ language: "eo", percentage: 100 }] },
    "Baby I love you": { isReliable: false, languages: [{ language: "en", percentage: 100 }] },
    "Dance with me tonight under the stars, my love": { isReliable: true, languages: [{ language: "en", percentage: 100 }] },
    "Bésame": null,
  };
  const lines = [...Object.keys(told), "", "Quiero que bailes conmigo esta noche bajo las estrellas", "1, 2, 3"];
  const asked: string[] = [];
  const sent = await linesToSend(lines, translationTarget("es-419"), async (line) => { asked.push(line); return told[line] ?? null; });
  assert.deepEqual(sent, ["Bailando en la playa toda la noche", "Te quiero tanto, mi amor", "Baby I love you", "Dance with me tonight under the stars, my love", "Bésame"]);
  // Each line asked about once, and only those with words.
  assert.deepEqual(asked, Object.keys(told));
  // For an English reader, the Spanish lines go and the English one it's sure of stays.
  assert.ok(!(await linesToSend(lines, "en-US", async (line) => told[line] ?? null)).includes("Dance with me tonight under the stars, my love"));
});

test("only lines with letters are read for their language, and only so many", () => {
  assert.equal(wordsToDetect(["Hola", "", "1, 2, 3", "amigo"]), "Hola\namigo");
  assert.equal(wordsToDetect(["a".repeat(3_000)]).length, 1_000);
});

test("Google translates the lines at once; one already in that language shows nothing under it", async () => {
  const net = internet([[GOOGLE_URL, fixture("google-translate-auto.json")]]);
  const lines = [...KOREAN, "", "사랑해요 너를"];
  // A recorded answer, into Argentine Spanish: the English line is "Te amo" too, which reads differently.
  assert.deepEqual(await translate(lines, "es-AR", net.fetch), ["Te amo", "Así es, señales de crimen.", "esta noche contigo", "Te amo", null, "Te amo"]);
  assert.equal(net.asked.length, 1, "a line sung twice and a blank one aren't asked");
  assert.match(net.asked[0] ?? "", /sl=auto&tl=es-AR/);
});

test("a line that comes back as it was isn't shown under itself", async () => {
  const net = internet([[GOOGLE_URL, '[["Hello","en"],["Hola amigo","en"]]']]);
  assert.deepEqual(await translate(["Hello", "Hi friend"], "en-US", net.fetch), [null, "Hola amigo"]);
});

test("what's translated is kept, so a song read again asks nothing", async () => {
  const kept: Kept = new Map();
  const first = internet([[GOOGLE_URL, fixture("google-translate-auto.json")]]);
  await translate(KOREAN, "es-AR", first.fetch, kept);
  const again = internet([]);
  assert.deepEqual(await translate(KOREAN, "es-AR", again.fetch, kept), ["Te amo", "Así es, señales de crimen.", "esta noche contigo", "Te amo"]);
  assert.deepEqual(again.asked, []);
});

test("spoken Korean goes out written, so it isn't read as other words", async () => {
  let sent: string[] = [];
  const net = internet([[GOOGLE_URL, (_url, init) => { sent = askedLines(init?.body); return '[["No matter how I look","ko"]]'; }]]);
  assert.deepEqual(await translate(["암만 봐도"], "en-US", net.fetch), ["No matter how I look"]);
  assert.deepEqual(sent, ["아무리 봐도"]);
});

test("English around the song's own language is asked again from that language", async () => {
  const lines = ["Nơi ấy em chờ (I'm in love)", "Anh ơi", "Em ơi", "Buy you Dom Pérignon", "Mãi mãi"];
  const sentFrom: string[] = [];
  const net = internet([
    [GOOGLE_URL, (url, init) => {
      const from = new URL(url).searchParams.get("sl") ?? "";
      sentFrom.push(from);
      if (from === "vi") return JSON.stringify(askedLines(init?.body).map(() => "Allí te espero (estoy enamorado)"));
      return '[["Nơi ấy em chờ (I\'m in love)","en"],["Che","vi"],["Ey","vi"],["Te compro Dom Pérignon","en"],["Para siempre","vi"]]';
    }],
  ]);
  assert.deepEqual(await translate(lines, "es-AR", net.fetch), ["Allí te espero (estoy enamorado)", "Che", "Ey", "Te compro Dom Pérignon", "Para siempre"]);
  assert.deepEqual(sentFrom, ["auto", "vi"], "only the line with letters English doesn't write is asked again");
});

test("a recorded answer from a language of its own is the line alone", async () => {
  // Asked from Korean, Google answers each row as a string, not [translation, language].
  let asked = 0;
  const net = internet([[GOOGLE_URL, () => (++asked === 1 ? '[["맞잖아, crime signs","en"],["오늘","ko"],["밤","ko"]]' : fixture("google-translate-from-ko.json"))]]);
  assert.deepEqual(await translate(["맞잖아, crime signs", "오늘", "밤"], "es-AR", net.fetch), ["Así es, señales de crimen.", "오늘", "밤"].map((text, at) => (at === 0 ? text : null)));
});

test("a Yoruba word in English is asked again from Yoruba", async () => {
  const net = internet([
    [GOOGLE_URL, (url) => (new URL(url).searchParams.get("sl") === "yo" ? '["Sigue moviéndote, chica tranquila"]' : '[["Keep it moving, rọra baddie","en"],["Hello","en"]]')],
  ]);
  assert.deepEqual(await translate(["Keep it moving, rọra baddie", "Hello"], "es-AR", net.fetch), ["Sigue moviéndote, chica tranquila", null]);
});

test("a line Google leaves blank is asked again, and left out if still blank", async () => {
  let asked = 0;
  const net = internet([[GOOGLE_URL, () => (++asked === 1 ? '[["","ko"],["Hola","ko"],["","ko"]]' : '[["Te amo","ko"],["","ko"]]')]]);
  assert.deepEqual(await translate(["사랑해", "안녕", "음"], "es-AR", net.fetch), ["Te amo", "Hola", null]);
  assert.equal(asked, 2);
});

test("over 100 lines go to Google in batches", async () => {
  const lines = Array.from({ length: 150 }, (_, at) => `línea ${at}`);
  const sizes: number[] = [];
  const net = internet([[GOOGLE_URL, (_url, init) => { const asked = askedLines(init?.body); sizes.push(asked.length); return JSON.stringify(asked.map((line) => [`line ${line.slice(6)}`, "es"])); }]]);
  const translated = await translate(lines, "en-US", net.fetch);
  assert.deepEqual(sizes, [100, 50]);
  assert.equal(translated?.[149], "line 149");
});

test("Google turning it away leaves it to MyMemory, in batches under its limit", async () => {
  const lines = Array.from({ length: 30 }, (_, at) => `Quiero cantar contigo esta noche ${at}`);
  const sent: string[] = [];
  const net = internet([
    [GOOGLE_URL, { status: 429, text: "<html>Too many requests</html>" }],
    [MYMEMORY_URL, (url) => { const text = new URL(url).searchParams.get("q") ?? ""; sent.push(text); return myMemory(text.split("\n").map((line) => `I want to sing with you tonight ${line.split(" ").at(-1)} &amp; more`).join("\n")); }],
  ]);
  const translated = await translate(lines, "en-US", net.fetch);
  assert.equal(translated?.[0], "I want to sing with you tonight 0 & more");
  assert.equal(translated?.[29], "I want to sing with you tonight 29 & more");
  assert.ok(sent.length > 1, "more than one batch");
  for (const text of sent) assert.ok(new TextEncoder().encode(text).length <= 450, `${text.length} under the limit`);
  assert.match(net.asked.at(-1) ?? "", /langpair=Autodetect%7Cen-US/);
});

test("a MyMemory batch that comes back with other rows is asked line by line", async () => {
  const net = internet([
    [GOOGLE_URL, "unreachable"],
    [MYMEMORY_URL, (url) => (new URL(url).searchParams.get("q")?.includes("\n") ? myMemory("all at once") : myMemory(`one: ${new URL(url).searchParams.get("q")}`))],
  ]);
  assert.deepEqual(await translate(["uno", "dos"], "en-US", net.fetch), ["one: uno", "one: dos"]);
});

test("MyMemory's markup is taken out, even a tag hidden inside another, and its entities read", async () => {
  const net = internet([[GOOGLE_URL, "unreachable"], [MYMEMORY_URL, myMemory('<g id="1">I love</g> <<b>b>you</b> &lt;3')]]);
  assert.deepEqual(await translate(["te amo"], "en-US", net.fetch), ["I love you <3"]);
});

test("MyMemory refusing words already in the language gives them back as they were", async () => {
  const net = internet([
    [GOOGLE_URL, "[]"],
    [MYMEMORY_URL, { status: 403, text: '{"responseData":{"translatedText":"PLEASE SELECT TWO DISTINCT LANGUAGES"},"responseDetails":"PLEASE SELECT TWO DISTINCT LANGUAGES","responseStatus":"403"}' }],
  ]);
  assert.deepEqual(await translate(["Hello there"], "en-US", net.fetch), [null]);
});

test("both turning it away is a failure, not words without translation", async () => {
  // MyMemory's recorded answer once the day's translations are used up.
  const quota = internet([[GOOGLE_URL, "unreachable"], [MYMEMORY_URL, { status: 429, text: fixture("mymemory-quota.json") }]]);
  assert.equal(await translate(["Bonjour"], "en-US", quota.fetch), null);
  const odd = internet([[GOOGLE_URL, "not json"], [MYMEMORY_URL, '{"responseStatus":200,"responseData":{}}']]);
  assert.equal(await translate(["Bonjour"], "en-US", odd.fetch), null);
  const finished = internet([[GOOGLE_URL, "unreachable"], [MYMEMORY_URL, '{"responseStatus":200,"quotaFinished":true,"responseData":{"translatedText":"Hello"}}']]);
  assert.equal(await translate(["Bonjour"], "en-US", finished.fetch), null);
  const lineByLine = internet([[GOOGLE_URL, "unreachable"], [MYMEMORY_URL, (url) => (new URL(url).searchParams.get("q")?.includes("\n") ? myMemory("x") : "{}")]]);
  assert.equal(await translate(["uno", "dos"], "en-US", lineByLine.fetch), null);
});

test("nothing to translate asks no one", async () => {
  const net = internet([]);
  assert.deepEqual(await translate(["", "123", "♪"], "en-US", net.fetch), [null, null, null]);
  assert.deepEqual(net.asked, []);
});

test("Google asked again for the song's language failing leaves it to MyMemory", async () => {
  let asked = 0;
  const net = internet([
    [GOOGLE_URL, () => (++asked === 1 ? '[["Nơi ấy em chờ (I\'m in love)","en"],["Che","vi"],["Ey","vi"]]' : { status: 500 })],
    [MYMEMORY_URL, myMemory("Allí te espero\nChe\nEy")],
  ]);
  assert.deepEqual(await translate(["Nơi ấy em chờ (I'm in love)", "Anh ơi", "Em ơi"], "es-AR", net.fetch), ["Allí te espero", "Che", "Ey"]);
});

test("spoken Korean replacements respect both Hangul boundaries on every call", async () => {
  const sent: string[][] = [];
  const net = internet([[GOOGLE_URL, (_url, init) => {
    sent.push(askedLines(init?.body));
    return '[["Written","ko"]]';
  }]]);
  const line = "암만해도, 암만 암만! 글구 멀? 가암만 암만가 가글구 글구가 가멀 멀가 가암만해도 암만해도가";
  const expected = ["아무래도, 아무리 아무리! 그리고 뭘? 가암만 암만가 가글구 글구가 가멀 멀가 가암만해도 암만해도가"];
  await translate([line], "en-US", net.fetch);
  await translate([line], "en-US", net.fetch);
  assert.deepEqual(sent, [expected, expected]);
});
