import assert from "node:assert/strict";
import { test } from "node:test";
import { cyrillicInLatin, isKorean, latinLine, romaja, scriptOf } from "../src/readings.ts";

// The cases are the app's own, from ReadingsTest.kt, so both write a song's words alike.

test("Korean is written as it's sung", () => {
  assert.equal(latinLine("사랑해 한국", "korean"), "saranghae hanguk");
  const said: Record<string, string> = {
    꽃밭: "kkotbat", 강아지: "gangaji",
    // A vowel takes the sound before it.
    있을까요: "isseulkkayo", 찾아: "chaja", 다섯이: "daseosi", 없이: "eopsi", 밟아: "balba",
    // ㄷ and ㅌ soften before i.
    굳이: "guji", 같이: "gachi", 붙여: "buchyeo", 닫혀: "dachyeo",
    // ㅎ goes quiet, or makes the sound next to it harder.
    좋아: "joa", 많이: "mani", 싫어: "sireo", 이렇게: "ireoke", 좋다: "jota", 좋지: "jochi", 좋습니다: "josseumnida",
    축하: "chuka", 입학: "ipak", 깨끗해: "kkaekkeutae", 밝혀: "balkyeo", 맞혀: "machyeo", 전화: "jeonhwa",
    놓는: "nonneun", 않는: "anneun", 싫니: "silli", 좋며: "jomyeo",
    // Through the nose before n and m.
    국물: "gungmul", 있는: "inneun", 합니다: "hamnida", 끝나: "kkeunna", 읽는: "ingneun", 없는: "eomneun",
    // ㄴ and ㄹ.
    신라: "silla", 설날: "seollal", 몰라: "molla", 심리: "simni", 종로: "jongno", 독립: "dongnip", 협력: "hyeomnyeok",
    // Two consonants closing a syllable sound as one.
    닭: "dak", 맑게: "malge", 삶: "sam", 읊다: "eupda", 여덟: "yeodeol", 값: "gap", 앉다: "anda", 넋: "neok", 많다: "manta",
  };
  assert.deepEqual(Object.fromEntries(Object.keys(said).map((word) => [word, romaja(word)])), said);
  // Only within a word.
  assert.equal(romaja("옷 안, 1년"), "ot an, illyeon");
  // ㄹ before ㄹ, and alone.
  assert.deepEqual(["달라", "라라", "달"].map(romaja), ["dalla", "rara", "dal"]);
});

test("Korean numbers in digits are said as what they count is", () => {
  const said: Record<string, string> = {
    // Korean's own numbers count hours, years of age, people and things.
    "12시": "yeoldusi", "1시": "hansi", "2시": "dusi", "24시간": "seumullesigan", "20살": "seumusal", "16살": "yeollyeoseotsal", "6살": "yeoseotsal",
    "99살": "aheunahopsal", "2개": "dugae",
    // Those from Chinese count all else, and anything past 99.
    "1년": "illyeon", "6년": "yungnyeon", "7월의": "chirworui", "11월": "sibirwol", "6월": "yuwol", "10월": "siwol", "3개월": "samgaewol",
    "0부터": "yeongbuteo", "0시": "yeongsi", "100까지": "baekkkaji", "176에": "baekchilsimnyuge", "100살": "baeksal", "1000번": "cheonbeon",
    "2024년": "icheonisipsanyeon", "10000원": "manwon", "100000000원": "ireogwon", "지난1년은": "jinanillyeoneun",
    // Only digits a word in Hangul goes on from.
    "11:11 속에": "11:11 soge", "MP3를": "MP3reul", "3.5배": "3.5bae", "1,000원": "1,000won", "007가": "007ga", "2 살": "2 sal",
  };
  assert.deepEqual(Object.fromEntries(Object.keys(said).map((words) => [words, romaja(words)])), said);
  // Past what a double counts exactly, 2^53 + 1, said as it's written in Hangul.
  assert.equal(romaja("9007199254740993원"), romaja("구천칠조천구백구십이억오천사백칠십사만구백구십삼원"));
});

test("Russian, Ukrainian and the rest read as they're said", () => {
  assert.equal(latinLine("Привет мир", "cyrillic"), "Privet mir");
  assert.equal(latinLine("Что же ты, парень, я жду тебя", "cyrillic"), "Chto zhe ty, paren, ya zhdu tebya");
  assert.equal(latinLine("Щука шьёт, ёж хочет чаю", "cyrillic"), "Shchuka shyot, yozh khochet chayu");
  assert.equal(latinLine("Їжак і єнот", "cyrillic"), "Yizhak i yenot");
  // Serbian's and Macedonian's own letters.
  assert.equal(cyrillicInLatin("Љубав, ђак, ћерка, џеп, Ѓорѓе, ќе, ѕвезда, Јелена, њега"), "Ljubav, dak, cerka, dzep, Gorge, ke, dzvezda, Jelena, njega");
  // What has no letters in it stays.
  assert.equal(latinLine("Мир, 12 ветер", "cyrillic"), "Mir, 12 veter");
  // A й written as и and its mark is still a y.
  assert.equal(cyrillicInLatin("мой"), "moy");
});

test("a line with letters left that only the app can write gets no Latin letters, nor a song with no other", () => {
  // Kazakh's қ, ү, і and Mongolian's ө, ү aren't in the map: the app writes them with Android's letters-to-Latin.
  assert.equal(latinLine("Мен сені сүйемін, Қазақстан", "cyrillic"), "");
  assert.equal(latinLine("Миний хайртай Монгол орон, өндөр уул", "cyrillic"), "");
  assert.equal(scriptOf(["Мен сені сүйемін, Қазақстан", "Қазақ елі"]), null);
  // A Mongolian line in Russian's letters alone is still written.
  assert.equal(latinLine("Би чамд хайртай", "cyrillic"), "Bi chamd khayrtay");
  assert.equal(scriptOf(["Миний хайртай Монгол орон, өндөр уул", "Би чамд хайртай"]), "cyrillic");
  // Korean's loose jamo, as in ㅋㅋ, aren't syllables the reading knows.
  assert.equal(romaja("좋아ㅋㅋ"), "joaㅋㅋ");
  assert.equal(latinLine("좋아ㅋㅋ", "korean"), "");
});

test("a line already in Latin letters isn't written out again", () => {
  assert.equal(latinLine("baby, I love you", "korean"), "");
  assert.equal(latinLine("Oh, baby", "cyrillic"), "");
  assert.equal(latinLine("", "korean"), "");
  assert.equal(latinLine("사랑해 baby", "korean"), "saranghae baby");
});

test("the script is Korean for any Hangul, and Cyrillic when most of the letters are", () => {
  assert.equal(scriptOf(["사랑해 baby"]), "korean");
  assert.equal(scriptOf(["Привет, мир", "baby"]), "cyrillic");
  // A Russian word in an English song doesn't make the song Russian.
  assert.equal(scriptOf(["I love you my dear", "спасибо"]), null);
  assert.equal(scriptOf(["Only English", "♪", ""]), null);
  assert.equal(scriptOf([]), null);
  // Japanese and Chinese need the app's dictionaries; Hanja among Hangul is still Korean.
  assert.equal(scriptOf(["愛してる"]), null);
  assert.equal(scriptOf(["我爱你"]), null);
  assert.equal(scriptOf(["사랑 愛"]), "korean");
  // Greek and the rest need Android's letters-to-Latin.
  assert.equal(scriptOf(["Αγάπη μου"]), null);
});

test("a Korean line is told from Japanese and Chinese ones, which break between characters", () => {
  assert.deepEqual(
    ["강물 따라 종이배야", "ㅋㅋ", "사랑해 baby", "夜明けまで歩いた", "一直唱到天亮", "한국 漢字", "君は 사랑", "Paper boats", ""].map(isKorean),
    [true, true, true, false, false, false, false, false, false],
  );
});
