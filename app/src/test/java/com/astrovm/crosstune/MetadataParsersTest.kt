package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Base64

/** Runs under Robolectric for the real org.json implementation. */
@RunWith(RobolectricTestRunner::class)
class MetadataParsersTest {

    @Test
    fun thePlayerKeepsTheLineWhileTheCreditCanBeReadSeparately() {
        val title = "A painted sky turns green"
        val song = MusicMetadata("Paper Moss (From River Hill - New Shores) Extended", "Sky Choir, Reed Vale & Luna Grove")
        val artist = "${song.title} - ${song.artist}"
        assertEquals(MusicMetadata(title, artist), MetadataParsers.sessionSong(title, artist))
        assertEquals(song, MetadataParsers.creditedSong(artist))
    }

    /** Korean labels put the song in quotes right before the word for its video, on a channel that isn't the artist's. */
    @Test
    fun aSongInQuotesBeforeItsVideosWordIsNamedByThem() {
        for ((title, song, artist) in listOf(
            Triple("BTS (방탄소년단) 'Dynamite' Official MV", "Dynamite", "BTS"),
            Triple("ILLIT (아일릿) ‘Magnetic’ Official MV", "Magnetic", "ILLIT"),
            Triple("BLACKPINK - '뚜두뚜두 (DDU-DU DDU-DU)' M/V", "뚜두뚜두 (DDU-DU DDU-DU)", "BLACKPINK"),
            Triple("Stray Kids \"神메뉴(God's Menu)\" M/V", "神메뉴(God's Menu)", "Stray Kids"),
            Triple("NewJeans (뉴진스)“Ditto” official mv (side A) [4K]", "Ditto", "NewJeans"),
            Triple("Guns N' Roses – 'Don't Cry'  MV ", "Don't Cry", "Guns N' Roses"),
            // What says which recording it is stays the song's.
            Triple("Band - 'Song' Official MV (Live)", "Song (Live)", "Band"),
            Triple("Band - 'Song' M/V [4K] (Instrumental) ", "Song (Instrumental)", "Band"),
            Triple("Band - 'Song' MV (Performance ver.)", "Song", "Band"),
            Triple("Band - 'Song' MV (Slowed + Reverb)", "Song (Slowed + Reverb)", "Band"),
            Triple("Band - 'Song' MV (Chinese ver.)", "Song (Chinese ver.)", "Band"),
            Triple("Band - 'Song' Official MV [ENG.Version] [4K]", "Song [ENG.Version]", "Band"),
            // Languages alone are of its subtitles, and another version isn't of a language.
            Triple("Band - 'Song' Official MV (ENG/CHN)", "Song", "Band"),
            Triple("Band - 'Song' MV (Drama ver.) [ENG]", "Song", "Band"),
            Triple("Band - ' ' MV (Live)", "' ' MV (Live)", "Band"),
            Triple("'Song' MV", "Song", "Label"),
            // Some end with their channel's handle.
            Triple("ITZY “LOCO” M/V @ITZY", "LOCO", "ITZY"),
            Triple("ITZY \"달라달라(DALLA DALLA)\" M/V (side A)  @ITZY ", "달라달라(DALLA DALLA)", "ITZY"),
            // The artist goes by their name in Latin letters alone, when there is one.
            Triple("aespa 에스파 'Supernova' MV", "Supernova", "aespa"),
            Triple("지코 (ZICO) '아무노래' MV", "아무노래", "ZICO"),
            Triple("Band (밴드 the Band) 'Song' MV", "Song", "Band"),
            Triple("밴드 (Band 밴드) 'Song' MV", "Song", "밴드 (Band 밴드)"),
            // The first letter and the last of each alphabet, and what comes after it.
            Triple("A 가 'Song' MV", "Song", "A"),
            Triple("Z 힣 'Song' MV", "Song", "Z"),
            Triple("a (가) 'Song' MV", "Song", "a"),
            Triple("z (힣) 'Song' MV", "Song", "z"),
            Triple("Band \uD7A4 'Song' MV", "Song", "Band \uD7A4"),
            Triple("밴드 [ 'Song' MV", "Song", "밴드 ["),
            Triple("밴드 { 'Song' MV", "Song", "밴드 {"),
            Triple("(G)I-DLE ((여자)아이들) 'TOMBOY' MV", "TOMBOY", "(G)I-DLE"),
            Triple("(여자)아이들 'TOMBOY' MV", "TOMBOY", "(여자)아이들"),
            Triple("아이유 'Palette' MV", "Palette", "아이유"),
            Triple("B1A4(비원에이포) 'Solo Day' M/V", "Solo Day", "B1A4"),
            // A name's number is in both of its names.
            Triple("NCT 127 엔시티 127 'Sticker' MV", "Sticker", "NCT 127"),
            Triple("엔시티 127 NCT 127 'Sticker' MV", "Sticker", "NCT 127"),
            Triple("엔시티 127 (NCT 127) 'Sticker' MV", "Sticker", "NCT 127"),
            Triple("엔시티 127 NCT 'Sticker' MV", "Sticker", "127 NCT"),
            Triple("127 NCT 127 엔시티 'Sticker' MV", "Sticker", "127 NCT 127"),
            Triple("Band \uD835\uDFD9 밴드 \uD835\uDFD9 'Star' MV", "Star", "Band \uD835\uDFD9"),
            Triple("A 가 and B 나 and C 'Song' MV", "Song", "A and B and C"),
            Triple("이달의 소녀 [LOONA] 'Star' MV", "Star", "LOONA"),
            Triple("(A) x (B) 'Star' MV", "Star", "(A) x (B)"),
            Triple("Band (밴드) and (그룹) Group 'Star' MV", "Star", "Band and Group"),
            Triple("박진영(J.Y. Park) \"WET\" M/V", "WET", "J.Y. Park"),
            // Two who sing together are both named, also when only one has a name in Latin letters.
            Triple("유리 X 서현 'Secret' MV", "Secret", "유리 X 서현"),
            Triple("Band x 밴드 'Star' MV", "Star", "Band x 밴드"),
            Triple("밴드 × Band 'Star' MV", "Star", "밴드 × Band"),
            Triple("Band & 밴드 'Star' MV", "Star", "Band & 밴드"),
            Triple("Band X Group 그룹 'Star' MV", "Star", "Band X Group"),
            // The X is the name's own, in brackets or said in Hangul too.
            Triple("MONSTA X (몬스타엑스) ‘Love Killa’ MV", "Love Killa", "MONSTA X"),
            Triple("MONSTA X 몬스타엑스 'GAMBLER' MV", "GAMBLER", "MONSTA X"),
            Triple("몬스타엑스 MONSTA X 'GAMBLER' MV", "GAMBLER", "MONSTA X"),
            Triple("X Band (엑스밴드) 'Star' MV", "Star", "X Band"),
            Triple("엑스 밴드 X Band 'Star' MV", "Star", "X Band"),
            Triple("Gang X 갱엑스 'Star' MV", "Star", "Gang X"),
            Triple("Hype x 하이프엑스 'Star' MV", "Star", "Hype x"),
            Triple("X 엑스 'Star' MV", "Star", "X"),
            Triple("Black X (블랙엑스) 'Star' MV", "Star", "Black X"),
            Triple("Monster X 몬스터엑스 'Star' MV", "Star", "Monster X"),
            Triple("엑스재팬 X JAPAN 'Star' MV", "Star", "X JAPAN"),
            Triple("엑스클래스 X Class 'Star' MV", "Star", "X Class"),
            Triple("Nana X 나나엑스 'Star' MV", "Star", "Nana X"),
            Triple("TOMORROW X TOGETHER 투모로우바이투게더 'Star' MV", "Star", "TOMORROW X TOGETHER"),
            // It isn't where the name in Hangul is of the other who sings.
            Triple("Crush X 몬스타엑스 'Star' MV", "Star", "Crush X 몬스타엑스"),
            Triple("Mars X 몬스타엑스 'Star' MV", "Star", "Mars X 몬스타엑스"),
            Triple("엑스디너리 히어로즈 X Dreamer 'Star' MV", "Star", "엑스디너리 히어로즈 X Dreamer"),
            Triple("Band X 엑스 'Star' MV", "Star", "Band X 엑스"),
            Triple("Crush X 태연 X Dean 'Star' MV", "Star", "Crush X 태연 X Dean"),
            Triple("Crush & MONSTA X 몬스타엑스 X Dean 'Star' MV", "Star", "Crush & MONSTA X X Dean"),
            Triple("Crush X 태연 TAEYEON 'Star' MV", "Star", "Crush X TAEYEON"),
            Triple("Masta Wu X 몬스타엑스 'Star' MV", "Star", "Masta Wu X 몬스타엑스"),
            Triple("Mist X 몬스타엑스 'Star' MV", "Star", "Mist X 몬스타엑스"),
            Triple("BoA X 빅스 'Star' MV", "Star", "BoA X 빅스"),
            Triple("빅스 X BoA 'Star' MV", "Star", "빅스 X BoA"),
            Triple("IU X 아이유엑스 'Star' MV", "Star", "IU X 아이유엑스"),
            Triple("Monsta Boo X 몬스타엑스 'Star' MV", "Star", "Monsta Boo X 몬스타엑스"),
            Triple("MONSTA & 몬스타엑스 'Star' MV", "Star", "MONSTA & 몬스타엑스"),
            Triple("IU X 엑스 'Star' MV", "Star", "IU X 엑스"),
            Triple("MONSTA X Monsta Ks 'Star' MV", "Star", "MONSTA X Monsta Ks"),
            Triple("몬스타엑스 X Dean 'Star' MV", "Star", "몬스타엑스 X Dean"),
            Triple("Band X 엔시티 127 'Star' MV", "Star", "Band X 엔시티 127"),
            Triple("Crush X 태연, Dean 'Star' MV", "Star", "Crush X 태연, Dean"),
            Triple("Crush 크러쉬, Dean 딘 feat. 태연 'Star' MV", "Star", "Crush, Dean feat. 태연"),
            Triple("Dean X 유리, 서현 'Star' MV", "Star", "Dean X 유리, 서현"),
            Triple("Crush + 태연 'Star' MV", "Star", "Crush + 태연"),
            Triple("Crush / 태연 'Star' MV", "Star", "Crush / 태연"),
            Triple("Crush with 태연 'Star' MV", "Star", "Crush with 태연"),
            Triple("Band (A × 밴드, B) 'Star' MV", "Star", "Band"),
            Triple("Band (A+) 밴드 'Star' MV", "Star", "Band (A+)"),
            Triple("SUPER JUNIOR-D&E 슈퍼주니어-D&E 'Star' MV", "Star", "SUPER JUNIOR-D&E"),
            Triple("EXO-SC 세훈&찬열 'Star' MV", "Star", "EXO-SC"),
            Triple("Crush 크러쉬, 태연 'Star' MV", "Star", "Crush, 태연"),
            Triple("BoA, MONSTA X 보아, 몬스타엑스 'Star' MV", "Star", "BoA, MONSTA X"),
            Triple("갓세븐 & 엑스재팬 GOT7 & X JAPAN 'Star' MV", "Star", "GOT7 & X JAPAN"),
            Triple("화사 X X JAPAN 'Star' MV", "Star", "화사 X X JAPAN"),
            Triple("로꼬 X 투모로우바이투게더 (Loco X TOMORROW X TOGETHER) 'Star' MV", "Star", "Loco X TOMORROW X TOGETHER"),
            Triple("로꼬 & 화사 X TAEYEON & Crush & BoA 'Star' MV", "Star", "로꼬 & 화사 X TAEYEON & Crush & BoA"),
            Triple("TAEYEON & Crush & BoA X 로꼬 & 화사 'Star' MV", "Star", "TAEYEON & Crush & BoA X 로꼬 & 화사"),
            Triple("&TEAM (앤팀), 비아이 (B.I) 'Star' MV", "Star", "&TEAM, B.I"),
            Triple("장기하와 얼굴들 (Kiha & The Faces), Loco 로꼬 'Star' MV", "Star", "Kiha & The Faces, Loco"),
            Triple("로꼬(Loco)&마마무+(MAMAMOO+) 'Star' MV", "Star", "Loco & MAMAMOO+"),
            Triple("Loco(로꼬),Hwasa(화사) 'Star' MV", "Star", "Loco, Hwasa"),
            Triple("(여자)아이들 (G)I-DLE 'Star' MV", "Star", "(G)I-DLE"),
            Triple("밴드 (2)NE1 'Star' MV", "Star", "(2)NE1"),
            Triple("[Karaoke] 혁오 'Star' MV", "Star [Karaoke]", "혁오"),
            Triple("[Live] 라비 (RAVI) 'Star' MV", "Star [Live]", "RAVI"),
            Triple("[Cover] aespa 'Star' MV", "Star [Cover]", "aespa"),
            Triple("화사 (Acoustic) 'Star' MV", "Star (Acoustic)", "화사"),
            Triple("스테이씨 (Acoustic) 'Star' MV", "Star (Acoustic)", "스테이씨"),
            Triple("NCT (인스트) 'Star' MV", "Star (인스트)", "NCT"),
            Triple("케플러 [Cover] 'Star' MV", "Star [Cover]", "케플러"),
            Triple("엔시티 (Inst.) 'Star' MV", "Star (Inst.)", "엔시티"),
            Triple("Crush X Dean 딘 X 태연 'Star' MV", "Star", "Crush X Dean X 태연"),
            Triple("화사 X 로꼬 (Loco) X AKMU 'Star' MV", "Star", "화사 X Loco X AKMU"),
            Triple("BoA, B.I 보아, 비아이 'Star' MV", "Star", "BoA, B.I"),
            Triple("엑스 X 'Star' MV", "Star", "X"),
            Triple("Crush X 꽃잠프로젝트 Ggotjam Project X 태연 'Star' MV", "Star", "Crush X Ggotjam Project X 태연"),
            Triple("갓세븐 & 조이 (GOT7 & JOY) 'Star' MV", "Star", "GOT7 & JOY"),
            Triple("뉴진스,(여자)아이들 (NewJeans,(G)I-DLE) 'Star' MV", "Star", "NewJeans,(G)I-DLE"),
            Triple("Loco&(여자)아이들 (Loco&(G)I-DLE) 'Star' MV", "Star", "Loco&(G)I-DLE"),
            Triple("(G)I-DLE&(여자)친구 'Star' MV", "Star", "(G)I-DLE & (여자)친구"),
            Triple("Band& 'Star' MV", "Star", "Band&"),
            Triple("태연 & 보아 (BoA) & B.I 'Star' MV", "Star", "태연 & BoA & B.I"),
            Triple("태연 & 보아 BoA & B.I 'Star' MV", "Star", "태연 & BoA & B.I"),
            Triple("태연 & 비(RAIN) & BoA 'Star' MV", "Star", "태연 & RAIN & BoA"),
            Triple("이달의 소녀 X 린(LOONA X LYn) 'Star' MV", "Star", "LOONA X LYn"),
            Triple("태연 & 현아&던 (HyunA&DAWN) & B.I 'Star' MV", "Star", "태연 & HyunA&DAWN & B.I"),
            Triple("아이유 X 이달의 소녀 (IU X LOONA) 'Star' MV", "Star", "IU X LOONA"),
            Triple("갓세븐, 방탄소년단 GOT7, BTS 'Star' MV", "Star", "GOT7, BTS"),
            Triple("화사 X 비 Rain X Gummy 'Star' MV", "Star", "화사 X Rain X Gummy"),
            Triple("태연 & 앤팀 (&TEAM) & BoA 'Star' MV", "Star", "태연 & &TEAM & BoA"),
            Triple("크러쉬, 태연 Crush, TAEYEON (SNSD) 'Star' MV", "Star", "Crush, TAEYEON (SNSD)"),
            Triple("(여자)아이들, 뉴진스 (G)I-DLE, NewJeans 'Star' MV", "Star", "(G)I-DLE, NewJeans"),
            Triple("태연 & 비(RAIN)&BoA 'Star' MV", "Star", "태연 & RAIN & BoA"),
            Triple("린 X 태연 X 이달의 소녀 LOONA 'Star' MV", "Star", "린 X 태연 X LOONA"),
            Triple("Loco & Hwasa & BoA & 태연 'Star' MV", "Star", "Loco & Hwasa & BoA & 태연"),
            Triple("Crush X Coogie 쿠기 X 태연 'Star' MV", "Star", "Crush X Coogie X 태연"),
            Triple("선미 & 헤이즈 (Heize) & ZICO 'Star' MV", "Star", "선미 & Heize & ZICO"),
            Triple("에이치오티, 티 H.O.T., T 'Star' MV", "Star", "H.O.T., T"),
            Triple("Loco&(여자)아이들 X Dean&[Alexandros] 'Star' MV", "Star", "Loco & (여자)아이들 X Dean&[Alexandros]"),
            Triple("뉴진스&(여자)아이들 (NewJeans&(G)I-DLE) 'Star' MV", "Star", "NewJeans&(G)I-DLE"),
            Triple("보이넥스트도어 & 키 (KEY) & GRAY 'Star' MV", "Star", "보이넥스트도어 & KEY & GRAY"),
            Triple("Crush X TAEYEON 태연 (소녀시대) X 화사 'Star' MV", "Star", "Crush X TAEYEON X 화사"),
            Triple("[Live] LİVE 'Star' MV", "Star [Live]", "LİVE"),
            Triple("[STATION] Acoustic Collabo (어쿠스틱 콜라보) 'Star' MV", "Star", "Acoustic Collabo"),
            Triple("갓세븐, 이하이, 코요태 GOT7, Lee Hi, Koyote 'Star' MV", "Star", "GOT7, Lee Hi, Koyote"),
            Triple("GOT7, Lee Hi, Koyote 갓세븐, 이하이, 코요태 'Star' MV", "Star", "GOT7, Lee Hi, Koyote"),
            Triple("보아, 비아이 (BoA, B.I) 'Star' MV", "Star", "BoA, B.I"),
            Triple("십센치&MONSTA X 'Star' MV", "Star", "십센치 & MONSTA X"),
            Triple("로꼬&GRAY (Loco&GRAY) 'Star' MV", "Star", "Loco&GRAY"),
            Triple("DEAN&태연 (DEAN&TAEYEON) 'Star' MV", "Star", "DEAN&TAEYEON"),
            Triple("현아&NCT 127&위아이 'Star' MV", "Star", "현아 & NCT 127 & 위아이"),
            Triple("Crush X BTS (방탄소년단) X 태연 'Star' MV", "Star", "Crush X BTS X 태연"),
            Triple("[Guitar ver.] QWER (큐더블유이알) 'Star' MV", "Star [Guitar ver.]", "QWER"),
            Triple("MAMAMOO & SPEED (마마무 & Speed) 'Star' MV", "Star", "MAMAMOO & SPEED"),
            Triple("(& Live) 크러쉬 'Star' MV", "Star (& Live)", "크러쉬"),
            Triple("Loco&(여자)아이들 'Star' MV", "Star", "Loco & (여자)아이들"),
            Triple("MAMAMOO+(마마무+) 'Star' MV", "Star", "MAMAMOO+"),
            Triple("Acoustic Collabo&DAY6 (어쿠스틱 콜라보&DAY6) 'Star' MV", "Star", "Acoustic Collabo&DAY6"),
            Triple("Crush&태연 'Star' MV", "Star", "Crush & 태연"),
            Triple("아이들 (G)𝐈-DLE 'Star' MV", "Star", "(G)𝐈-DLE"),
            Triple("지코 (ZICO)(Block B) 'Star' MV", "Star", "ZICO (Block B)"),
            Triple("Acoustic Collabo X (G)I-DLE (어쿠스틱 콜라보 X (여자)아이들) 'Star' MV", "Star", "Acoustic Collabo X (G)I-DLE"),
            Triple("STAYC, Acoustic Collabo (어쿠스틱 콜라보) 'Star' MV", "Star", "STAYC, Acoustic Collabo"),
            Triple("Acoustic Collabo & DAY6 (어쿠스틱 콜라보 & 데이식스) 'Star' MV", "Star", "Acoustic Collabo & DAY6"),
            Triple("투모로우바이투게더, 스피드 (TOMORROW X TOGETHER, SPEED) 'Star' MV", "Star", "TOMORROW X TOGETHER, SPEED"),
            Triple("스피드, 투모로우바이투게더 (SPEED, TOMORROW X TOGETHER) 'Star' MV", "Star", "SPEED, TOMORROW X TOGETHER"),
            Triple("현아&던 (HyunA&DAWN) 'Star' MV", "Star", "HyunA&DAWN"),
            Triple("마마무+ (MAMAMOO+) 'Star' MV", "Star", "MAMAMOO+"),
            Triple("앤팀 &TEAM 'Star' MV", "Star", "&TEAM"),
            Triple("로꼬, 화사 (Loco, Hwasa) 'Star' MV", "Star", "Loco, Hwasa"),
            Triple("Loco & Hwasa 로꼬 & 화사 'Star' MV", "Star", "Loco & Hwasa"),
            Triple("화사 X 로꼬 (Loco) 'Star' MV", "Star", "화사 X Loco"),
            Triple("TAEYEON 태연 X 멜로망스 MeloMance X Dean 'Star' MV", "Star", "TAEYEON X MeloMance X Dean"),
            Triple("NCT 127, MONSTA X (엔시티 127, 몬스타엑스) 'Star' MV", "Star", "NCT 127, MONSTA X"),
            Triple("GOT7 갓세븐 & X JAPAN 'Star' MV", "Star", "GOT7 & X JAPAN"),
            Triple("몬스타엑스, 블락비 (MONSTA X, Block B) 'Star' MV", "Star", "MONSTA X, Block B"),
            Triple("BLACKPINK X (여자)아이들 'Star' MV", "Star", "BLACKPINK X (여자)아이들"),
            Triple("태연 (소녀 시대) & Crush 'Star' MV", "Star", "태연 (소녀 시대) & Crush"),
            Triple("(밴드)Band 'Star' MV", "Star", "Band"),
            Triple("(A) × 밴드 (B) 'Star' MV", "Star", "(A) × B"),
            Triple("엑스 & Band 'Star' MV", "Star", "엑스 & Band"),
            Triple("Band × 엑스 'Star' MV", "Star", "Band × 엑스"),
            // The series it's of is no part of the name.
            Triple("[STATION] aespa 에스파 'Dreams Come True' MV", "Dreams Come True", "aespa"),
            Triple("[Karaoke] Band (밴드) 'Star' MV", "Star [Karaoke]", "Band"),
            Triple("[Sped Up] 아이유 'Palette' MV", "Palette [Sped Up]", "아이유"),
            Triple("(Live) 밴드 Band 'Star' MV", "Star (Live)", "Band"),
            Triple("[노래방] Band 'Star' MV", "Star [노래방]", "Band"),
            Triple("[STATION] [Live] Band - 'Star' MV [Nightcore]", "Star [Live] [Nightcore]", "Band"),
            Triple("[Karaoke] - 'Star' MV", "Star", "Karaoke"),
            Triple("[Live]Band 'Star' MV", "Star [Live]", "Band"),
            Triple("태연 [Live] 'Star' MV", "Star [Live]", "태연"),
            Triple("Band (밴드) (노래방) X Dean 'Star' MV", "Star (노래방)", "Band X Dean"),
            Triple("[STATION][Karaoke] Band 'Star' MV", "Star [Karaoke]", "Band"),
            Triple("[STATION] [Alexandros] X aespa 'Star' MV", "Star", "[Alexandros] X aespa"),
            Triple("[Alexandros] & aespa 'Star' MV", "Star", "[Alexandros] & aespa"),
            Triple("[Alexandros] × aespa 'Star' MV", "Star", "[Alexandros] × aespa"),
            Triple("[STATION] &TEAM 앤팀 'Star' MV", "Star", "&TEAM"),
            Triple("(밴드) 'Star' MV", "Star", "밴드"),
            Triple("어쿠스틱 콜라보(Acoustic Collabo) 'Star' MV", "Star", "Acoustic Collabo"),
            Triple("Acoustic Collabo (어쿠스틱 콜라보) 'Star' MV", "Star", "Acoustic Collabo"),
            Triple("(SPEED) 스피드 'Star' MV", "Star", "SPEED"),
            Triple("스피드 (SPEED) 'Star' MV", "Star", "SPEED"),
            Triple("Dean X 스피드 (SPEED) 'Star' MV", "Star", "Dean X SPEED"),
            Triple("(SPEED) 스피드 X 태연 'Star' MV", "Star", "SPEED X 태연"),
            Triple("aespa (인스트) 'Star' MV", "Star (인스트)", "aespa"),
            Triple("태연 (Live Clip) 'Star' MV", "Star (Live Clip)", "태연"),
            Triple("태연 (English ver.) 'Star' MV", "Star (English ver.)", "태연"),
            Triple("[STATION] [Live in Seoul] Band 'Star' MV", "Star [Live in Seoul]", "Band"),
            Triple("태연 (노래방) (Sped Up) 'Star' MV", "Star (노래방) (Sped Up)", "태연"),
            Triple("(Karaoke) [Band] 'Star' MV", "Star (Karaoke)", "Band"),
            Triple("[STATION] Band 'Star' MV", "Star", "Band"),
            Triple("[Short Ver.] Band 'Star' MV", "Star", "Band"),
            Triple("[STATION X 0] 태연 (TAEYEON) X 멜로망스 'Page 0' MV", "Page 0", "TAEYEON X 멜로망스"),
            Triple("[Band] 'Star' MV", "Star", "Band"),
            Triple("[A]lpha 'Star' MV", "Star", "[A]lpha"),
            Triple("(The) Band 'Star' MV", "Star", "(The) Band"),
        )) assertEquals(title, MusicMetadata(song, artist), MetadataParsers.youtubeVideo(title, "Label"))
        for (title in listOf(
            "Band 'Song' Official MV Teaser",
            "Band 'Song' Dance Practice",
            "Band 'Song'",
            "Band 'Song MV",
            "Band Song' MV",
            "Band' Song' MV",
            "The 'In' Crowd MV",
            "Band ' ' MV",
            "Band 'Song” MV",
            "Band 'Song' (side A)",
            "MV",
            "Official MV",
            "Band 'Song' M/V Band",
            "Band 'Song' M/V x@Band",
            "@Band",
        )) assertEquals(title, MusicMetadata(title, "Label"), MetadataParsers.youtubeVideo(title, "Label"))
    }

    /** "Stereo" and "mono" are an edition's words, and a song's too: "Stereo Love" by whoever is before the dash. */
    @Test
    fun aSongNamedForItsSoundIsNoEdition() {
        for ((title, song, artist) in listOf(
            Triple("Band & Guest - Stereo Love (Official Music Video)", "Stereo Love", "Band & Guest"),
            Triple("Band - Stereo Hearts (feat. Guest)", "Stereo Hearts (feat. Guest)", "Band"),
            Triple("Band - Stereo Hearts ft. Guest", "Stereo Hearts ft. Guest", "Band"),
            Triple("Band - Mono No Aware", "Mono No Aware", "Band"),
            Triple("Band - Stereo Love - Radio Edit", "Stereo Love - Radio Edit", "Band"),
            Triple("Band - Remastered - Song", "Remastered - Song", "Band"),
            Triple("Band - Live Forever Remastered", "Live Forever Remastered", "Band"),
            Triple("Band - Long Live Remastered", "Long Live Remastered", "Band"),
            Triple("Band - アイドル Stereo", "アイドル Stereo", "Band"),
        )) assertEquals(title, MusicMetadata(song, artist), MetadataParsers.youtubeVideo(title, "Label"))
        // On the artist's own channel it's their song named so, and an edition of another on anyone's.
        assertEquals(MusicMetadata("Stereo", "Pavement"), MetadataParsers.youtubeVideo("Pavement - Stereo (Official Video)", "Pavement"))
        assertEquals(MusicMetadata("Mono", "Courtney Love"), MetadataParsers.youtubeVideo("Courtney Love - Mono", "Courtney Love"))
        for (title in listOf(
            "Song - 2009 Stereo Mix", "Song - Mono", "Song - Mono (Film OST)", "Song - Mono ft. Guest", "Song - Digital Stereo Remaster Deluxe",
            "Song - Remastered Tonight", "Song - En Vivo Remasterizado 2020", "Song - Live Remastered", "Song ft. Guest - Live - Mono",
            "Song - Long Version Remastered", "Song - Remastered 2011 - Radio Edit"
        )) assertEquals(title, MusicMetadata(title, "Band"), MetadataParsers.youtubeVideo(title, "Band"))
    }

    @Test
    fun aDashInsideARecordingNoteDoesNotNameTheArtist() {
        for (title in listOf("Song （Live - 2011）", "Song ［Take – 2］", "Song 〔Acoustic — 2008〕", "Song 【Live- 2011】", "Song (Live- 2011)")) {
            assertEquals(title, MusicMetadata(title, "Band"), MetadataParsers.youtubeVideo(title, "Band"))
            assertNull(title, MetadataParsers.musicVideo(title, "Band"))
        }
        for (credit in listOf("Band 【Mail - New】", "Band 【Mix [Acoustic - 2010] – May】")) {
            assertEquals(MusicMetadata("Song", credit), MetadataParsers.musicVideo("$credit - Song", "Label"))
        }
        assertEquals(MusicMetadata("Song 【Live- 2020】", "Band"), MetadataParsers.youtubeVideo("Band- Song 【Live- 2020】", "Label"))
        assertEquals(MusicMetadata("【HD】Song", "Band"), MetadataParsers.youtubeVideo("Band - 【HD】Song", "Label"))
        assertEquals(MusicMetadata("Band- Song- Again", "Label"), MetadataParsers.youtubeVideo("Band- Song- Again", "Label"))
        assertEquals(MusicMetadata("Artist- Song", "Band"), MetadataParsers.youtubeVideo("Artist- Song", "Band - Topic"))
    }

    @Test
    fun trackLinksKeepAlbumNamesAndDistinguishInstrumentalAlbums() {
        for ((album, instrumental) in listOf("Fixture Album" to null, "Fixture Album (Instrumentals)" to "Fixture Album (Instrumentals)")) {
            val apple = json("""{"results":[{"trackName":"Song","artistName":"Artist","collectionName":"$album"}]}""")
            val deezer = json("""{"title":"Song","artist":{"name":"Artist"},"album":{"title":"$album"}}""")
            for (song in listOf(MetadataParsers.appleMusic(apple, ItemType.TRACK), MetadataParsers.deezer(deezer, ItemType.TRACK))) {
                assertEquals(album, song?.album)
                assertEquals(instrumental, song?.instrumentalAlbum)
            }
            assertNull(MetadataParsers.deezer(deezer, ItemType.ALBUM)?.album)
        }
        val missing = json("""{"title":"Song","album":{"title":null}}""")
        assertNull(MetadataParsers.deezer(missing, ItemType.TRACK)?.album)
    }

    @Test
    fun aRecordingAfterAGuestNamesNoArtist() {
        for (title in listOf("Song feat. A - Live", "Song 𝐟𝐭. A - Remix")) {
            assertEquals(MusicMetadata(title, "Band"), MetadataParsers.youtubeVideo(title, "Band"))
            assertEquals(MusicMetadata(title, "Band"), MetadataParsers.youtubeVideo("Band - $title", "Label"))
        }
    }

    @Test
    fun spotifyNamesTheAlbumBetweenTheArtistAndSong() {
        fun read(description: String, type: ItemType = ItemType.TRACK) =
            MetadataParsers.spotify(FakeSpotify.trackPage("Song", description), type)?.album
        assertEquals("Hits (Instrumental)", read("Artist · Hits (Instrumental) · Song · 2026"))
        assertEquals("Hits & More", read("Artist · Hits &amp; More · Song · 2026"))
        assertNull(read("Artist · Song · 2026"))
        assertNull(read("Artist ·  · Song · 2026"))
        assertNull(read("Artist · Album · 2026 · 14 songs"))
        assertNull(read("Artist · Hits · Music video · 2026"))
        assertNull(read("Artist · Hits · Song · 2026", ItemType.ALBUM))
    }

    @Test
    fun readsTagsInAnyAttributeOrderAndQuoteStyle() {
        val html = """
            <meta content='Carly Rae Jepsen · Cut To The Feeling · Song · 2017' property='og:description'>
            <META CONTENT="Cut To The Feeling" PROPERTY="og:title" />
        """
        assertEquals(MusicMetadata("Cut To The Feeling", "Carly Rae Jepsen", album = "Cut To The Feeling"), MetadataParsers.spotify(html, ItemType.TRACK))
    }

    @Test
    fun firstTagWinsAndIncompleteTagsAreSkipped() {
        val html = """
            <meta name="viewport" content="width=device-width">
            <meta property="og:title">
            <meta property="og:title" content="First">
            <meta property="og:title" content="Second">
        """
        assertEquals(MusicMetadata("First", ""), MetadataParsers.spotify(html, ItemType.TRACK))
    }

    @Test
    fun aSpotifySongSaysHowLongItIsButAnAlbumDoesnt() {
        val html = """
            <meta property="og:title" content="Bizarre Love Triangle">
            <meta property="og:description" content="New Order · Brotherhood · Song · 1986">
            <meta name="music:duration" content="261">
        """
        assertEquals(MusicMetadata("Bizarre Love Triangle", "New Order", lengthMs = 261_000, album = "Brotherhood"), MetadataParsers.spotify(html, ItemType.TRACK))
        assertNull(MetadataParsers.spotify(html, ItemType.ALBUM)?.lengthMs)
    }

    @Test
    fun missingOrBlankTitleIsNotATrack() {
        assertNull(MetadataParsers.spotify("<html></html>", ItemType.TRACK))
        assertNull(MetadataParsers.spotify("""<meta property="og:title" content="  ">""", ItemType.TRACK))
    }

    @Test
    fun decodesNamedDecimalAndHexEntities() {
        assertEquals(
            "Rock & Roll <AC/DC> \"live\" it's Beyoncé 🎵 x",
            MetadataParsers.decodeEntities("Rock &amp; Roll &lt;AC&#47;DC&gt; &quot;live&quot; it&apos;s Beyonc&#xE9; &#x1F3B5;&nbsp;x")
        )
    }

    @Test
    fun leavesUnknownOrInvalidEntitiesUntouched() {
        assertEquals(
            "&bogus; &#1114112; &#99999999999;",
            MetadataParsers.decodeEntities("&bogus; &#1114112; &#99999999999;")
        )
    }

    /** Some pages write a letter as the two numbers UTF-16 has of it. Half of one alone is no letter. */
    @Test
    fun aLetterCanBeWrittenAsTwoNumbers() {
        assertEquals("🎵 \uFFFD \uFFFDx", MetadataParsers.decodeEntities("&#55356;&#xDFB5; &#55356; &#xDFB5;x"))
    }

    @Test
    fun albumTitleDropsTheAlbumByArtistSuffix() {
        val html = """
            <meta property="og:title" content="After Hours - Deluxe - Album by The Weeknd | Spotify">
            <meta property="og:description" content="The Weeknd · album · 2020 · 14 songs">
        """
        assertEquals(
            MusicMetadata("After Hours - Deluxe", "The Weeknd", ItemType.ALBUM, releaseType = "album"),
            MetadataParsers.spotify(html, ItemType.ALBUM)
        )
        // Tracks keep their full title even when it looks like the album pattern.
        assertEquals(
            "After Hours - Deluxe - Album by The Weeknd",
            MetadataParsers.spotify(html, ItemType.TRACK)?.title
        )
        // Spotify's album pages now say "Listen to" first.
        val listen = """
            <meta property="og:title" content="Listen to Discovery - Album by Daft Punk | Spotify">
            <meta property="og:description" content="Daft Punk · album · 2001 · 14 songs">
        """
        assertEquals(MusicMetadata("Discovery", "Daft Punk", ItemType.ALBUM, trackCount = null, releaseType = "album"), MetadataParsers.spotify(listen, ItemType.ALBUM))
        // One called that is still called that.
        val called = """<meta property="og:title" content="Listen to Listen to the Music - Single by The Doobie Brothers | Spotify"><meta property="og:description" content="The Doobie Brothers · single">"""
        assertEquals("Listen to the Music", MetadataParsers.spotify(called, ItemType.ALBUM)?.title)
        val plain = """<meta property="og:title" content="Starboy"><meta property="og:description" content="The Weeknd · album">"""
        assertEquals("Starboy", MetadataParsers.spotify(plain, ItemType.ALBUM)?.title)
    }

    @Test
    fun artistsAndPlaylistsIgnoreTheirFreeTextDescription() {
        val html = """<meta property="og:title" content="Today&#8217;s Top Hits"><meta property="og:description" content="The hottest 50 · Cover: ADÉLA">"""
        assertEquals(
            MusicMetadata("Today\u2019s Top Hits", "", ItemType.PLAYLIST),
            MetadataParsers.spotify(html, ItemType.PLAYLIST)
        )
        assertEquals("", MetadataParsers.spotify(html, ItemType.ARTIST)?.artist)
    }

    private fun json(text: String) = JSONObject(text)

    @Test
    fun youtubeTitlesAreSplitAndCleanedOfVideoNoise() {
        assertEquals(
            MusicMetadata("Blinding Lights", "The Weeknd"),
            MetadataParsers.youtube(json("""{"title":"The Weeknd - Blinding Lights (Official Video) [4K]","author_name":"TheWeekndVEVO"}"""))
        )
        assertEquals(
            MusicMetadata("Blinding Lights", "The Weeknd"),
            MetadataParsers.youtube(json("""{"title":"Blinding Lights","author_name":"The Weeknd - Topic"}"""))
        )
        // Without "Artist - Title", the channel name (minus "VEVO") is the best artist available.
        assertEquals(
            MusicMetadata("Blinding Lights (Remix)", "TheWeeknd"),
            MetadataParsers.youtube(json("""{"title":"Blinding Lights (Remix) (Lyrics)","author_name":"TheWeekndVEVO"}"""))
        )
        assertNull(MetadataParsers.youtube(json("""{"title":"(Official Video)"}""")))
    }

    @Test
    fun aLinkedVideosSongKeepsItsTake() {
        val takes = listOf(
            "(8D AUDIO)" to " (8D)", "[Slowed + Reverb Lyrics]" to " (Slowed + Reverb)", "(Official Live Video)" to " (Live)",
            "(Official Live Music Video)" to " (Live)", "(Official Video - Live in Paris, 2011)" to " (Live in Paris 2011)",
            "(Live at Wembley [HD])" to " (Live at Wembley)", "(Karaoke with Lyrics)" to " (Karaoke)", "(Karaoke con Letra) [4K]" to " (Karaoke)",
            "(Official Video) (Acoustic HD) (Lyrics)" to " (Acoustic)", "(라이브 뮤직비디오)" to " (라이브)", "(Live) (Official Video)" to " (Live)",
            // What says the video alone goes, and so does what its picture is.
            "(Official Video)" to "", "[Lyrics + English Audio]" to "", "(Dance Practice Video)" to "", "(Short Official Video)" to "",
            // Nothing in the tag is of the video, so it stays as written.
            "(Live, Paris)" to " (Live, Paris)"
        )
        for ((tags, take) in takes) {
            val title = "Band - Song $tags"
            val song = MusicMetadata("Song$take", "Band")
            assertEquals(title, song, MetadataParsers.youtube(JSONObject().put("title", title).put("author_name", "Label")))
            assertEquals(title, song, MetadataParsers.youtubeMusicVideo(musicVideo(""""title":${runs(title)},"longBylineText":${runs("Label")}""", "UGC"), "v1"))
        }
        assertEquals(MusicMetadata("Song (8D)", "Band"), MetadataParsers.youtubeMusicVideo(musicVideo(""""title":${runs("Song (8D Audio)")},"longBylineText":${runs("Band")}""", "OMV"), "v1"))
        assertEquals(MusicMetadata("Song", "(Live) Band"), MetadataParsers.youtube(json("""{"title":"(Live Video) Band - Song","author_name":"Label"}""")))
        // What a player names is kept under the song, as before.
        assertEquals(MusicMetadata("Song", "Band"), MetadataParsers.youtubeVideo("Band - Song (8D AUDIO)", "Label"))
    }

    @Test
    fun aSpotifyPageTitleIsReadAsItsSongInEachLanguage() {
        // As Spotify titles a song's page in each language it has, with a music video and without (#590).
        val rick = MusicMetadata("Never Gonna Give You Up", "Rick Astley")
        for (title in listOf(
            "Never Gonna Give You Up - Song, Lyrics, and Music Video by Rick Astley | Spotify",
            "Never Gonna Give You Up\u00a0– Song, Lyrics und Musikvideo von Rick Astley\u00a0| Spotify",
            "Never Gonna Give You Up: canción, letra y vídeo musical de Rick Astley | Spotify",
            "Never Gonna Give You Up - Canción, letra y video musical de Rick Astley | Spotify",
            "Never Gonna Give You Up – Titre, paroles et vidéo de Rick Astley | Spotify",
            "Never Gonna Give You Up - Lagu, Lirik, dan Video Musik oleh Rick Astley | Spotify",
            "Never Gonna Give You Up - brano, testo e video musicale di Rick Astley | Spotify",
            "Never Gonna Give You Up - Rick Astleyの曲、歌詞、ミュージックビデオ | Spotify",
            "Never Gonna Give You Up - Rick Astley의 곡, 가사 및 뮤직비디오 | Spotify",
            "Never Gonna Give You Up – música, letra e videoclipe de Rick Astley | Spotify",
            "Never Gonna Give You Up: música, letra e videoclipe de Rick Astley | Spotify",
            "Never Gonna Give You Up - Şarkı, Şarkı Sözleri ve Müzik Videosu: Rick Astley | Spotify",
            "Never Gonna Give You Up – Bài hát, lời bài hát và video nhạc của Rick Astley | Spotify",
            "Never Gonna Give You Up - เพลง เนื้อเพลง และมิวสิกวิดีโอจาก Rick Astley | Spotify",
            "\"Never Gonna Give You Up\" - أغنية وكلمات وفيديو موسيقي من إبداعات Rick Astley | Spotify"
        )) assertEquals(title, rick, MetadataParsers.musicVideo(title, "open.spotify.com"))
        val queen = MusicMetadata("Bohemian Rhapsody - Remastered 2011", "Queen")
        for (title in listOf(
            "Bohemian Rhapsody - Remastered 2011 - song and lyrics by Queen | Spotify",
            "Bohemian Rhapsody - Remastered 2011\u00a0– Musik und Lyrics von Queen | Spotify",
            "Bohemian Rhapsody - Remastered 2011 - letra y música de Queen | Spotify",
            "Bohemian Rhapsody - Remastered 2011 - música y letra de Queen | Spotify",
            "Bohemian Rhapsody - Remastered 2011\u00a0- titre et paroles par Queen\u00a0| Spotify",
            "Bohemian Rhapsody - Remastered 2011 - lagu dan lirik oleh Queen | Spotify",
            "Bohemian Rhapsody - Remastered 2011 - musica e testo di Queen | Spotify",
            "Bohemian Rhapsody - Remastered 2011 ‑ 曲・歌詞：Queen | Spotify",
            "Bohemian Rhapsody - Remastered 2011 - Queen의 곡 및 가사 | Spotify",
            "Bohemian Rhapsody - Remastered 2011 – música e letra de Queen | Spotify",
            "Bohemian Rhapsody - Remastered 2011: música e letra de Queen | Spotify",
            "Bohemian Rhapsody - Remastered 2011 - müzik ve şarkı sözleri: Queen | Spotify",
            "Bohemian Rhapsody - Remastered 2011 - nhạc và lời của Queen | Spotify",
            "Bohemian Rhapsody - Remastered 2011 - เพลงและเนื้อเพลงจาก Queen | Spotify",
            "\"Bohemian Rhapsody - Remastered 2011\" - موسيقى وكلمات Queen | Spotify"
        )) assertEquals(title, queen, MetadataParsers.musicVideo(title, "open.spotify.com"))
        // The page auto report #15 had.
        assertEquals(MusicMetadata("new trick", "ROSÉ"), MetadataParsers.musicVideo("new trick – música, letra e videoclipe de ROSÉ | Spotify", "open.spotify.com"))
        // A player that cut the title at its dash has the song as the artist and only the description as the title (Report 15).
        assertEquals(MusicMetadata("Fake Tune", "Fake Singer"), MetadataParsers.musicVideo("música, letra e videoclipe de Fake Singer | Spotify", "Fake Tune"))
        assertEquals(MusicMetadata("Fake Tune", "Fake Singer"), MetadataParsers.musicVideo("Song, Lyrics, and Music Video by Fake Singer\u00a0| Spotify", "Fake Tune"))
        assertEquals(MusicMetadata("Fake Tune", "Fake Singer"), MetadataParsers.playerSong("música, letra e videoclipe de Fake Singer | Spotify", "Fake Tune"))
        // Worded in a way not known, the song is still read, by no artist rather than a wrong one.
        assertEquals(MusicMetadata("new trick", ""), MetadataParsers.musicVideo("new trick – Lied und Text von ROSÉ | Spotify", "open.spotify.com"))
        // With nothing before its colon, it's all the song, rather than none.
        assertEquals(MusicMetadata(": Lied und Text von ROSÉ", ""), MetadataParsers.musicVideo(": Lied und Text von ROSÉ | Spotify", "open.spotify.com"))
    }

    @Test
    fun aPlayerWithAThinTagStillNamesWhatItPlays() {
        // A title alone plays, by no artist rather than an invented one (#780).
        for (artist in listOf("", "  ", "<unknown>", "Unknown Artist", "unknown")) assertEquals(artist, MusicMetadata("Fake Song", ""), MetadataParsers.playerSong("Fake Song", artist))
        // The artist is read from the title when it holds one, the file's extension left off.
        assertEquals(MusicMetadata("Fake Song", "Fake Artist"), MetadataParsers.playerSong("Fake Artist - Fake Song.mp3", ""))
        assertEquals(MusicMetadata("Fake Song", "Fake Artist"), MetadataParsers.playerSong("Fake Artist - Fake Song.FLAC", "Unknown Artist"))
        // A song named in marks alone is still the song.
        assertEquals(MusicMetadata("!!!", "Fake Artist"), MetadataParsers.playerSong("Fake Artist - !!!", ""))
        // A placeholder named in the title is no artist either.
        assertEquals(MusicMetadata("Fake Song", ""), MetadataParsers.playerSong("Unknown Artist - Fake Song.ogg", ""))
        // No title, no song.
        assertNull(MetadataParsers.playerSong("", "Fake Artist"))
        assertNull(MetadataParsers.playerSong("  ", ""))
    }

    @Test
    fun aPlayerThatNamesItsSongInTheArtistNamesItThere() {
        // A note alone for a title, the song and its singers in the artist (Reports 128 and 135).
        val filmSong = "Fake Song (From \"Fake Film - The Story\") [Telugu]"
        val singers = "Fake Singer, Other Singer & Third Singer"
        for (note in listOf("♪", "♪♪", " ♪ ", "🎵", "...", "★")) {
            assertEquals(note, MusicMetadata(filmSong, singers), MetadataParsers.sessionSong(note, "$filmSong - $singers"))
            assertEquals(note, MusicMetadata(filmSong, singers), MetadataParsers.playerSong(note, "$filmSong - $singers"))
        }
        assertEquals(MusicMetadata("FAKE TUNE", "FAKE BAND"), MetadataParsers.sessionSong("♪", "FAKE TUNE – FAKE BAND"))
        // A title with a letter or a digit names the song, whatever the artist is called.
        for (title in listOf("Fake Song", "1", "♪ A", "\uD840\uDC00", "٣")) {
            assertEquals(title, MusicMetadata(title.trim(), "Fake Song - Fake Singer"), MetadataParsers.sessionSong(title, "Fake Song - Fake Singer"))
        }
        // An artist with no dash, or nothing on one side of it, is the artist.
        for (artist in listOf("Fake Singer", "Fake-Singer", "- Fake Singer", "Fake Singer -", "  - Fake Singer", "Fake (Song - Mix) Singer")) {
            assertEquals(artist, MusicMetadata("♪", artist), MetadataParsers.sessionSong("♪", artist))
        }
        // A blank title is still no song.
        assertNull(MetadataParsers.sessionSong(" ", "Fake Song - Fake Singer"))
        // A channel's or a station's name has a dash of its own: a title of marks there is the song's own name.
        for (artist in listOf("Fake Singer - Topic", "Fake Song - Fake Singer - Topic", "Fake FM - Hits 24/7", "Fake Radio - 24/7 Music")) {
            assertEquals(artist, MusicMetadata("!!!!!!!", artist), MetadataParsers.playerSong("!!!!!!!", artist))
        }
        assertEquals(MusicMetadata("♪", "Fake FM - Hits 24/7"), MetadataParsers.sessionSong("♪", "Fake FM - Hits 24/7"))
    }

    @Test
    fun aPlayersTrailingSeparatorIsNotPartOfTheSong() {
        for (dash in listOf("-", "–", "—")) for (space in listOf(" ", "\t", "\u00a0")) {
            for (end in listOf("", " ", "\t", "\n")) {
                val title = "Fake Song$space$dash$end"
                assertEquals(title, MusicMetadata("Fake Song", "Fake Artist"), MetadataParsers.playerSong(title, "Fake Artist"))
            }
            assertEquals(MusicMetadata("Fake Song", "Fake Artist"), MetadataParsers.playerSong("Fake Song$space$dash $dash", "Fake Artist"))
        }
        for (title in listOf("Fake-Song", "Fake Song-", "Fake Song–", "Fake Song—", "Fake Song - Live", "Fake Song – Remastered", "Fake Song — Explicit", "Fake Song HD")) {
            assertEquals(title, MusicMetadata(title, "Fake Artist"), MetadataParsers.playerSong(title, "Fake Artist"))
        }
        assertNull(MetadataParsers.playerSong(" - ", "Fake Artist"))
        // Earlier title fixes can expose the same empty last field.
        assertEquals(MusicMetadata("Fake Song", "Fake Artist"), MetadataParsers.playerSong("Fake Artist『Fake Song - 』", "Unknown"))
        assertEquals(MusicMetadata("Fake Song", "Fake Artist"), MetadataParsers.playerSong("「\u202f」Fake Song -", "Fake Artist"))
    }

    @Test
    fun onlyAVideoThatSaysItsMusicIsASong() {
        assertNull(MetadataParsers.musicVideo("A New Approach To An Ancient Linux Terminal Problem", "Brodie Robertson"))
        assertNull(MetadataParsers.musicVideo("My Morning Routine (4K)", "Someone"))
        assertEquals(MusicMetadata("Song", "Band"), MetadataParsers.musicVideo("Band - Song", "Label"))
        assertEquals(MusicMetadata("Song", "Band"), MetadataParsers.musicVideo("Song (Official Video)", "Band"))
        assertEquals(MusicMetadata("Song", "Band"), MetadataParsers.musicVideo("Song", "Band - Topic"))
        assertEquals(MusicMetadata("Song", "Band"), MetadataParsers.musicVideo("Song", "BandVEVO"))
        assertEquals(MusicMetadata("曲名", "アーティスト"), MetadataParsers.musicVideo("アーティスト「曲名」", "Label"))
        assertEquals(MusicMetadata("Song - Remastered 2011", "Band"), MetadataParsers.musicVideo("Song - Remastered 2011", "Band"))
        assertEquals(MusicMetadata("Song (feat. A)", "Band"), MetadataParsers.musicVideo("Song (feat. A)", "Band"))
        assertNull(MetadataParsers.musicVideo("(Official Video)", "Band"))
        // A line break after the song's brackets, or in later ones, still leaves the song in the first.
        assertEquals(MusicMetadata("アイドル", "YOASOBI"), MetadataParsers.musicVideo("YOASOBI「アイドル」\nTV size", "Label"))
        assertEquals(MusicMetadata("アイドル", "YOASOBI"), MetadataParsers.musicVideo("YOASOBI「アイドル」「Idol\nEnglish」", "Label"))
        // Before them, a line break ends what can be the artist: this is a vlog's title, not a song's.
        assertNull(MetadataParsers.musicVideo("Vlog\nYOASOBI「アイドル」", "Label"))
        // A tag may hold one of its own.
        assertEquals(MusicMetadata("Song", "Band"), MetadataParsers.musicVideo("Song (Official Video (Remastered))", "Band"))
        assertEquals(MusicMetadata("Song", "Band"), MetadataParsers.musicVideo("Song [Lyrics (English)]", "Band"))
        // An app writing "Artist - Song" with no artist leaves no one before the dash.
        assertNull(MetadataParsers.musicVideo(" - Day 3 in Tokyo", "Someone"))
    }

    @Test
    fun musicOnTheArtistsOwnChannelAndLocalizedTagsAreRecognized() {
        assertEquals(MusicMetadata("Song", "Band"), MetadataParsers.musicVideo("Band - Song", "Band"))
        assertEquals(MusicMetadata("Song", "Band"), MetadataParsers.musicVideo("Song - Band", "Band"))
        for (tag in listOf("Video Oficial", "Letra", "Offizielles Video", "公式", "官方", "歌詞", "가사", "كليب رسمي")) {
            assertEquals(tag, MusicMetadata("Song", "Band"), MetadataParsers.musicVideo("Song ($tag)", "Band"))
        }
        assertEquals(MusicMetadata("Song", "Band"), MetadataParsers.musicVideo("Song Video Oficial", "Band"))
        for (tag in listOf("HD", "Full HD", "4K", "HQ", "Video", "Subtitulado", "Sub Español")) {
            assertNull(MetadataParsers.musicVideo("Morning Routine ($tag)", "Someone"))
        }
    }

    @Test
    fun stackedVideoSuffixesLeaveOnlyTheSong() {
        val random = kotlin.random.Random(216)
        val suffixes = listOf("Official Video", "Official Audio", "Video Oficial", "HD", "4K", "(Lyrics)", "[HQ]", "- Lyrics")
        repeat(100) {
            val title = "Band - River Road " + List(random.nextInt(1, 6)) { suffixes.random(random) }.joinToString(" ")
            assertEquals(title, MusicMetadata("River Road", "Band"), MetadataParsers.youtubeVideo(title, "Band"))
        }
        assertEquals(MusicMetadata("Music Video Killed the Radio Star", "Band"), MetadataParsers.youtubeVideo("Band - Music Video Killed the Radio Star HD", "Band"))
    }

    @Test
    fun aVideoTagThatHoldsATagGoesWhole() {
        for (title in listOf("Artist - Song (Official Video [4K])", "Artist - Song (Official Video (Remastered))", "Artist - Song [Lyrics (English)]", "Artist - Song ([Lyrics])")) {
            assertEquals(title, MusicMetadata("Song", "Artist"), MetadataParsers.youtubeVideo(title, "Channel"))
        }
        // Its words are read as words, as main read them with no brackets in it: one says it's a video, and it goes whole.
        assertEquals(MusicMetadata("Song", "Artist"), MetadataParsers.youtubeVideo("Artist - Song (Live at Wembley [HD])", "Channel"))
        assertEquals(MusicMetadata("Song", "Artist"), MetadataParsers.youtubeVideo("Artist - Song (x[[4K]2 y])", "Channel"))
        assertEquals(MusicMetadata("Song (Live (2020))", "Artist"), MetadataParsers.youtubeVideo("Artist - Song (Live (2020))", "Channel"))
        // A bracket that never closes, or one too many, is read from the first one to the first close, as it always was.
        for (title in listOf("Artist - Song (Lyrics()", "Artist - Song ((Lyrics)", "Artist - Song (Official Video :( )")) {
            assertEquals(title, MusicMetadata("Song", "Artist"), MetadataParsers.youtubeVideo(title, "Channel"))
        }
        assertEquals(MusicMetadata("Song", "Band"), MetadataParsers.musicVideo("Song (Lyrics()", "Band"))
    }

    @Test
    fun anUploadsDashTypedRightAfterTheArtistStillSplitsItFromTheSong() {
        // A fan's upload, its dash against the artist and "Lyrics" with nothing before it.
        assertEquals(MusicMetadata("Night Train Home", "Fake Singer"), MetadataParsers.youtubeVideo("Fake Singer- Night Train Home Lyrics", "uploader2001"))
        assertEquals(MusicMetadata("Night Train Home", "Fake Singer"), MetadataParsers.youtubeVideo("Fake Singer– Night Train Home", "uploader2001"))
        // A dash inside a name has no space after it, and a spaced one comes first.
        assertEquals(MusicMetadata("Night Train Home", "Jay-Fake"), MetadataParsers.youtubeVideo("Jay-Fake - Night Train Home", "uploader2001"))
        assertEquals(MusicMetadata("Jay-Fake Night Train", "uploader2001"), MetadataParsers.youtubeVideo("Jay-Fake Night Train", "uploader2001"))
        // Two such dashes say nothing of which is the artist's.
        assertEquals(MusicMetadata("One- Two- Three", "uploader2001"), MetadataParsers.youtubeVideo("One- Two- Three", "uploader2001"))
        // A song named "Lyrics" alone keeps its name.
        assertEquals(MusicMetadata("Lyrics", "Fake Singer"), MetadataParsers.youtubeVideo("Lyrics", "Fake Singer"))
    }

    @Test
    fun malformedVideoMetadataNeverCrashesTheLookup() {
        val random = kotlin.random.Random(221)
        val alphabet = "abcXYZ0123 -|/[]()「」『』\"'\n\t\u0000ñé日本가사رسمي"
        val titles = List(500) { List(random.nextInt(256)) { alphabet.random(random) }.joinToString("") } +
            listOf("[".repeat(500), ") ( - ".repeat(100), "Song " + "HD ".repeat(100))
        for (title in titles) {
            MetadataParsers.youtubeVideo(title, "Channel")
            MetadataParsers.musicVideo(title, "Channel")
        }
    }

    @Test
    fun aJapaneseSongByTwoNamesIsOneSongByTheChannel() {
        // As YouTube Music has an official video: the katakana says the English name.
        assertEquals(MusicMetadata("プラスティック・ラブ - Plastic Love", "Mariya Takeuchi"), MetadataParsers.youtubeVideo("プラスティック・ラブ - Plastic Love", "Mariya Takeuchi"))
        assertEquals(MusicMetadata("Plastic Love - プラスティック・ラブ", "Mariya Takeuchi"), MetadataParsers.youtubeVideo("Plastic Love - プラスティック・ラブ", "Mariya Takeuchi"))
        // A short name too, said with two sounds, as YouTube Music titles YOASOBI's video.
        assertEquals(MusicMetadata("アイドル - Idol", "YOASOBI"), MetadataParsers.youtubeVideo("アイドル - Idol", "YOASOBI"))
        assertEquals(MusicMetadata("ラブ - Love", "Artist"), MetadataParsers.youtubeVideo("ラブ - Love", "Artist"))
        // One sound says too little: an artist in katakana before it is still the artist.
        assertEquals(MusicMetadata("Yo", "ヨ"), MetadataParsers.youtubeVideo("ヨ - Yo", "Uploader"))
        // An artist in Japanese before an English song is still the artist: the two don't sound alike.
        assertEquals(MusicMetadata("First Love", "宇多田ヒカル"), MetadataParsers.youtubeVideo("宇多田ヒカル - First Love", "Uploader"))
        assertEquals(MusicMetadata("新宝島", "サカナクション"), MetadataParsers.youtubeVideo("サカナクション - 新宝島", "Uploader"))
        assertEquals(MusicMetadata("Bohemian Rhapsody", "Queen"), MetadataParsers.youtubeVideo("Queen - Bohemian Rhapsody [Lyrics English - Español Subtitulado]", "Luis Mihajlow"))
    }

    @Test
    fun aSongSaidAgainInJapaneseAfterItIsTheFirst() {
        assertEquals(
            MusicMetadata("Plastic Love", "Mariya Takeuchi"),
            MetadataParsers.youtubeVideo("Mariya Takeuchi - Plastic Love  竹内 まりや - プラスティックラブ 1984", "SOULCITYWALK")
        )
        assertEquals(MusicMetadata("Mayonaka no Door", "Miki Matsubara"), MetadataParsers.youtubeVideo("Miki Matsubara - Mayonaka no Door 松原みき - 真夜中のドア", "Uploader"))
        // Not that: a song whose name goes on after a dash, or nothing in Japanese after it.
        assertEquals(MusicMetadata("Song 日本 - Remix", "Band"), MetadataParsers.youtubeVideo("Band - Song 日本 - Remix", "Uploader"))
        assertEquals(MusicMetadata("Song - 日本", "Band"), MetadataParsers.youtubeVideo("Band - Song - 日本", "Uploader"))
        assertEquals(MusicMetadata("日本 - 真夜中", "Band"), MetadataParsers.youtubeVideo("Band - 日本 - 真夜中", "Uploader"))
        assertEquals(MusicMetadata("Song 日本 Live - 真夜中", "Band"), MetadataParsers.youtubeVideo("Band - Song 日本 Live - 真夜中", "Uploader"))
        assertEquals(MusicMetadata("1984 日本 - 真夜中", "Band"), MetadataParsers.youtubeVideo("Band - 1984 日本 - 真夜中", "Uploader"))
    }

    @Test
    fun aDashInsideBracketsDoesNotSplitTheTitle() {
        assertEquals(
            MusicMetadata("NOFX [Reggae & Ska - 2014 Mixtape]", "YoDubMixes Prod"),
            MetadataParsers.youtubeVideo("NOFX [Reggae & Ska - 2014 Mixtape]", "YoDubMixes Prod")
        )
        // Brackets inside brackets too.
        assertEquals(
            MusicMetadata("NOFX [Reggae (Live) - 2014 Mixtape]", "YoDubMixes Prod"),
            MetadataParsers.youtubeVideo("NOFX [Reggae (Live) - 2014 Mixtape]", "YoDubMixes Prod")
        )
        assertEquals(MusicMetadata("Song", "Band"), MetadataParsers.youtubeVideo("Band - Song", "Chan"))
        // Written with an en or em dash, as NewPipe names a video, it's the same.
        assertEquals(MusicMetadata("Bohemian Rhapsody", "Queen"), MetadataParsers.musicVideo("Queen – Bohemian Rhapsody (Official Video Remastered)", "Queen Official"))
        assertEquals(MusicMetadata("Song", "Band"), MetadataParsers.youtubeVideo("Band — Song", "Chan"))
        assertEquals(MusicMetadata("Band–Song", "Chan"), MetadataParsers.youtubeVideo("Band–Song", "Chan"))
        assertEquals(MusicMetadata("Song", "Band ) [Mix - Series]"), MetadataParsers.youtubeVideo("Band ) [Mix - Series] - Song", "Chan"))
        // Matched wide brackets hide dashes too, while unclosed or mismatched wide brackets do not swallow a later separator.
        assertEquals(MusicMetadata("Song", "Band 【Mix - Series】"), MetadataParsers.youtubeVideo("Band 【Mix - Series】 - Song", "Chan"))
        assertEquals(MusicMetadata("Song", "Band :-( Live"), MetadataParsers.youtubeVideo("Band :-( Live- Song", "Chan"))
        assertEquals(MusicMetadata("Song", "Band （Live"), MetadataParsers.youtubeVideo("Band （Live - Song", "Chan"))
        assertEquals(MusicMetadata("】 - Song", "Band （Live"), MetadataParsers.youtubeVideo("Band （Live - 】 - Song", "Chan"))
        // Unclosed ASCII brackets still keep spaced dashes inside them, while glued dashes only look at matched brackets.
        assertEquals(MusicMetadata("Band (Live - Song", "Chan"), MetadataParsers.youtubeVideo("Band (Live - Song", "Chan"))
        assertEquals(MusicMetadata("Song", "Band (Live"), MetadataParsers.youtubeVideo("Band (Live- Song", "Chan"))
    }

    @Test
    fun weirdRealVideoTitlesAreCleaned() {
        fun song(title: String, channel: String) = MetadataParsers.youtubeVideo(title, channel)?.let { it.title to it.artist }
        assertEquals("Outerspace" to "Nightcore", song("Nightcore - Outerspace - (Lyrics)", "Syrex"))
        assertEquals("Reyes de la noche" to "Guasones", song("Guasones - Reyes de la noche (video oficial) HD", "Guasones Oficial"))
        assertEquals("MONEY ON THE DASH" to "Elley Duhe", song("Elley Duhe - MONEY ON THE DASH | Animated Video", "MrMoMMusic"))
        assertEquals("The Strokes :: Dine N'Dash" to "Luis", song("The Strokes :: Dine N'Dash // Sub Español - Lyrics |HD|", "Luis"))
        assertEquals("Friends Will Be Friends Will Be Friends... - Queen Remastered 2011" to "Gold", song("07 - Friends Will Be Friends Will Be Friends... - Queen Remastered 2011", "Gold"))
        assertEquals("余波 (Vinyl Exclusive Bonus Track)" to "2814", song("2814 - 余波 (Vinyl Exclusive Bonus Track)", "Vapor Memory"))
        assertEquals("What's Up" to "4 Non Blondes", song("4 Non Blondes - What's Up (Official Music Video)", "4 Non Blondes"))
        // A multi-part label upload names the song before the dash, not the artist; a single bar still splits as Artist - Song.
        val labelUpload = "Fake Song - Fake Film | First Actor, Second Actor| Fake Composer, Fake Singer"
        assertEquals(labelUpload to "Fake Channel", song(labelUpload, "Fake Channel"))
        assertEquals("Fake Song | Live Session" to "Fake Band", song("Fake Band - Fake Song | Live Session", "Fake Channel"))
    }

    @Test
    fun argentineRockTitlesAreCleaned() {
        fun song(title: String, channel: String) = MetadataParsers.youtubeVideo(title, channel)?.let { it.title to it.artist }
        assertEquals("Días de verano" to "Amaral", song("Amaral - Días de verano (Videoclip Oficial)", "Warner"))
        assertEquals("Y Qué" to "Babasónicos", song("Babasónicos - Y Qué (Letra)", "ces3tx"))
        assertEquals("Una Nueva Noche Fría" to "Callejeros", song("Callejeros - Una Nueva Noche Fría (Video Oficial)", "Pelo"))
        assertEquals("Luz" to "Ciro y Los Persas", song("Luz - Ciro y los Persas - Video Oficial", "Ciro y Los Persas"))
        assertEquals("Actua" to "Owin y Jack", song("Owin y Jack - Actua - Video Clip Oficial", "Cumbia"))
        assertEquals("Una señal (Otro día en el planeta Tierra)" to "Intoxicados", song("Intoxicados - 06 Una señal (Otro día en el planeta Tierra)", "PopArt"))
        assertEquals("Corsario Negro" to "Los Natas", song("Los Natas - \"Corsario Negro\"", "Small Stone"))
        assertEquals("99 Luftballons" to "Nena", song("Nena - 99 Luftballons", "Nena"))
        assertEquals("Ala Delta" to "Divididos", song("Divididos - Ala Delta", "DIVIDIDOS"))
    }

    @Test
    fun japaneseVideoTitlesNameTheSongInBrackets() {
        assertEquals(MusicMetadata("曲名", "アーティスト"), MetadataParsers.youtubeVideo("アーティスト「曲名」 Official Music Video", "アーティスト"))
        assertEquals(MusicMetadata("Song", "Band"), MetadataParsers.youtubeVideo("Band『Song』MV", "BandOfficial"))
        // Brackets alone leave the artist to the channel.
        assertEquals(MusicMetadata("曲名", "アーティスト"), MetadataParsers.youtubeVideo("「曲名」", "アーティスト - Topic"))
        // A dash before only an edition's tag is part of the song's name, on any channel.
        assertEquals(MusicMetadata("Song - Remastered 2011", "Band"), MetadataParsers.youtubeVideo("Song - Remastered 2011", "Band"))
        assertEquals(MusicMetadata("Song - Remastered 2011", "Band"), MetadataParsers.youtubeVideo("Band - Song - Remastered 2011", "Label"))
        // So is one after an em dash, or in full-width brackets, and the artist's dash, or em dash, still names them (Issue #1575).
        assertEquals(MusicMetadata("Song — Remastered 2011", "Band"), MetadataParsers.youtubeVideo("Song — Remastered 2011", "Band"))
        assertEquals(MusicMetadata("Song — Remastered 2011", "Band"), MetadataParsers.youtubeVideo("Band — Song — Remastered 2011", "Label"))
        assertEquals(MusicMetadata("Song（2011 Remaster）", "Band"), MetadataParsers.youtubeVideo("Band - Song（2011 Remaster）", "Label"))
        assertEquals(MusicMetadata("Song (2011 Remaster)", "Band"), MetadataParsers.youtubeVideo("Band — Song (2011 Remaster)", "Label"))
        // A spaced en dash is the artist's dash too, as a hyphen is.
        assertEquals(MusicMetadata("Song – Remastered 2011", "Band"), MetadataParsers.youtubeVideo("Band – Song – Remastered 2011", "Label"))
        assertEquals(MusicMetadata("Song – Remastered 2011", "Band"), MetadataParsers.youtubeVideo("Song – Remastered 2011", "Band"))
        // The tag is read past what a full-width bracket says of the video, as past "[4K]", though the bracket stays.
        assertEquals(MusicMetadata("Song - Remastered 2011", "Band"), MetadataParsers.youtubeVideo("Song - Remastered 2011 [4K]", "Band"))
        assertEquals(MusicMetadata("Song - Remastered 2011 【4K】", "Band"), MetadataParsers.youtubeVideo("Song - Remastered 2011 【4K】", "Band"))
        assertEquals(
            MusicMetadata("Song - Remastered 2011 （Official Video）", "Band"),
            MetadataParsers.youtubeVideo("Song - Remastered 2011 （Official Video）", "Band"),
        )
        // Only what says it's a video: "【Live】" is no such tag, so the dash before it names the artist.
        assertEquals(MusicMetadata("Live 【Remix】", "Song"), MetadataParsers.youtubeVideo("Song - Live 【Remix】", "Band"))
        // What a title says of the video without brackets is left off too.
        assertEquals(MusicMetadata("Song", "Band"), MetadataParsers.youtubeVideo("Band - Song Official Music Video", "BandVEVO"))
        assertEquals(MusicMetadata("Song", "Band"), MetadataParsers.youtubeVideo("Band - Song | Official Audio", "Label"))
        assertEquals(MusicMetadata("Song", "Band"), MetadataParsers.youtubeVideo("Band - Song - Lyric Video", "Label"))
        // But not a song named so in the middle.
        assertEquals(MusicMetadata("Music Video Killed the Radio Star", "Band"), MetadataParsers.youtubeVideo("Band - Music Video Killed the Radio Star", "Label"))
    }

    @Test
    fun appleMusicLookupResultsForEachType() {
        val lookup = json(
            """{"results":[{"trackName":"Cut To The Feeling","collectionName":"Cut To The Feeling - Single","artistName":"Carly Rae Jepsen"}]}"""
        )
        assertEquals(MusicMetadata("Cut To The Feeling", "Carly Rae Jepsen", album = "Cut To The Feeling - Single"), MetadataParsers.appleMusic(lookup, ItemType.TRACK))
        val timed = json("""{"results":[{"trackName":"Cut To The Feeling","artistName":"Carly Rae Jepsen","trackTimeMillis":207959}]}""")
        assertEquals(207_959L, MetadataParsers.appleMusic(timed, ItemType.TRACK)?.lengthMs)
        assertEquals(
            MusicMetadata("Cut To The Feeling", "Carly Rae Jepsen", ItemType.ALBUM, releaseType = "single"),
            MetadataParsers.appleMusic(lookup, ItemType.ALBUM)
        )
        assertEquals(
            "Dedicated",
            MetadataParsers.appleMusic(json("""{"results":[{"collectionName":"Dedicated - EP","artistName":"C"}]}"""), ItemType.ALBUM)?.title
        )
        assertEquals(MusicMetadata("Carly Rae Jepsen", "", ItemType.ARTIST), MetadataParsers.appleMusic(lookup, ItemType.ARTIST))
        assertNull(MetadataParsers.appleMusic(json("""{"results":[]}"""), ItemType.TRACK))
        assertNull(MetadataParsers.appleMusic(json("""{"results":[{"artistName":"A"}]}"""), ItemType.TRACK))
        val blank = json("""{"results":[{"collectionName":" - EP","artistName":" "}]}""")
        assertNull(MetadataParsers.appleMusic(blank, ItemType.ALBUM))
        assertNull(MetadataParsers.appleMusic(blank, ItemType.ARTIST))
    }

    @Test
    fun appleTrackLookupsAndAlbumRowsShareTheRecordingButUseDifferentLinksAndCovers() {
        val track = """{"wrapperType":"track","trackName":"One","artistName":"Band","collectionName":"Original",
            "trackTimeMillis":"1234","trackViewUrl":"song","artworkUrl100":"img/100x100bb.jpg"}"""
        val song = MusicMetadata("One", "Band", lengthMs = 1234, album = "Original")
        val lookup = json("""{"results":[$track]}""")
        assertEquals(song.copy(artworkUrl = "img/600x600bb.jpg"), MetadataParsers.appleMusic(lookup, ItemType.TRACK))
        val album = json("""{"results":[{"collectionName":"Hits"},$track]}""")
        assertEquals(listOf(song.copy(url = "song")), MetadataParsers.appleMusic(album, ItemType.ALBUM)?.tracks)
    }

    @Test
    fun applePlaylistsUseThePageTitle() {
        assertEquals(
            MusicMetadata("Today\u2019s Hits", "", ItemType.PLAYLIST),
            MetadataParsers.applePlaylist("""<meta property="og:title" content="Today&#8217;s Hits on Apple Music">""")
        )
        assertNull(MetadataParsers.applePlaylist("<html></html>"))
    }

    @Test
    fun deezerObjectsAndErrors() {
        val track = json("""{"title":"Blinding Lights","artist":{"name":"The Weeknd"}}""")
        assertEquals(MusicMetadata("Blinding Lights", "The Weeknd"), MetadataParsers.deezer(track, ItemType.TRACK))
        // A song says how long it is, in seconds; an album's length isn't a song's.
        assertEquals(200_000L, MetadataParsers.deezer(json("""{"title":"Blinding Lights","duration":200,"artist":{"name":"The Weeknd"}}"""), ItemType.TRACK)?.lengthMs)
        assertNull(MetadataParsers.deezer(json("""{"title":"After Hours","duration":3360,"artist":{"name":"The Weeknd"}}"""), ItemType.ALBUM)?.lengthMs)
        assertEquals(
            MusicMetadata("The Weeknd", "", ItemType.ARTIST),
            MetadataParsers.deezer(json("""{"name":"The Weeknd"}"""), ItemType.ARTIST)
        )
        assertEquals(
            MusicMetadata("Top Worldwide", "", ItemType.PLAYLIST),
            MetadataParsers.deezer(json("""{"title":"Top Worldwide","creator":{"name":"Deezer"}}"""), ItemType.PLAYLIST)
        )
        assertEquals("", MetadataParsers.deezer(json("""{"title":"No Artist"}"""), ItemType.ALBUM)?.artist)
        assertNull(MetadataParsers.deezer(json("""{"error":{"type":"DataException"}}"""), ItemType.TRACK))
        assertNull(MetadataParsers.deezer(json("""{}"""), ItemType.TRACK))
    }

    @Test
    fun deezerLinksAndRowsReadTheSameRecordingInSeconds() {
        val track = json("""{"title":"One","artist":{"name":"Band"},"id":"42","album":{"title":"Original"},
            "isrc":" US0000000001 ","explicit_lyrics":false,"upc":"123"}""")
        for ((seconds, ms) in listOf("1" to 1000L, 32.5 to 32_000L, 0 to null, -1 to null, "bad" to null, JSONObject.NULL to null)) {
            track.put("duration", seconds)
            val album = json("""{"title":"Hits","explicit_lyrics":true,"isrc":"ignored","duration":30,"tracks":{"data":[$track]}}""")
            val song = MusicMetadata("One", "Band", lengthMs = ms, album = "Original", explicit = false, isrc = "US0000000001")
            assertEquals(song, MetadataParsers.deezer(track, ItemType.TRACK))
            val row = song.copy(url = "https://www.deezer.com/track/42")
            assertEquals(MusicMetadata("Hits", "", ItemType.ALBUM, tracks = listOf(row), explicit = true), MetadataParsers.deezer(album, ItemType.ALBUM))
        }
    }

    @Test
    fun deezerDoesNotCoerceEditionFlagsOrRecordingCodes() {
        val track = """{"title":"One","explicit_lyrics":"true","isrc":123,"link":" ","id":0}"""
        val song = MusicMetadata("One", "")
        assertEquals(song, MetadataParsers.deezer(json(track), ItemType.TRACK))
        val playlist = json("""{"title":"Mix","explicit_lyrics":true,"isrc":"ignored","upc":"ignored","tracks":{"data":[$track]}}""")
        assertEquals(MusicMetadata("Mix", "", ItemType.PLAYLIST, tracks = listOf(song)), MetadataParsers.deezer(playlist, ItemType.PLAYLIST))
    }

    @Test
    fun deezerSaysASongsVersionInBracketsAsOtherServicesDo() {
        fun title(song: String) = MetadataParsers.deezer(json(song), ItemType.TRACK)?.title
        // Deezer joins them with a space, which reads as one name.
        assertEquals(
            "Matador (Remasterizado 2008)",
            title("""{"title":"Matador Remasterizado 2008","title_short":"Matador","title_version":"Remasterizado 2008","artist":{"name":"Los Fabulosos Cadillacs"}}""")
        )
        // Already in brackets, or with no version, it's left as it is.
        assertEquals(
            "Piel Morena (30th Anniversary/ Remasterizado 2025)",
            title("""{"title":"Piel Morena (30th Anniversary/ Remasterizado 2025)","title_short":"Piel Morena","title_version":"(30th Anniversary/ Remasterizado 2025)"}""")
        )
        assertEquals(
            "Dime Cuánto - Remasterizado",
            title("""{"title":"Dime Cuánto - Remasterizado","title_short":"Dime Cuánto - Remasterizado","title_version":""}""")
        )
        // A version that isn't what the name ends with isn't moved.
        assertEquals("Song Live", title("""{"title":"Song Live","title_short":"Song","title_version":"Remastered"}"""))
        // An album's songs too.
        val album = MetadataParsers.deezer(
            json("""{"title":"Vasos Vacíos","tracks":{"data":[{"title":"Matador Remasterizado 2008","title_short":"Matador","title_version":"Remasterizado 2008"}]}}"""),
            ItemType.ALBUM
        )
        assertEquals(listOf("Matador (Remasterizado 2008)"), album?.tracks?.map { it.title })
        assertEquals("Vasos Vacíos", album?.tracks?.single()?.album)
    }

    @Test
    fun tidalPagesUseTheirTitleTag() {
        assertEquals(
            MusicMetadata("Blinding Lights", "The Weeknd"),
            MetadataParsers.tidal("<title>Blinding Lights by The Weeknd on TIDAL</title>", ItemType.TRACK)
        )
        assertEquals(
            MusicMetadata("The Weeknd", "", ItemType.ARTIST),
            MetadataParsers.tidal("<TITLE lang='en'>The Weeknd on TIDAL</TITLE>", ItemType.ARTIST)
        )
        assertNull(MetadataParsers.tidal("<title> on TIDAL</title>", ItemType.TRACK))
        assertNull(MetadataParsers.tidal("<html></html>", ItemType.TRACK))
    }

    @Test
    fun soundCloudOEmbedForTracksSetsAndArtists() {
        assertEquals(
            MusicMetadata("Blinding Lights", "The Weeknd"),
            MetadataParsers.soundCloud(json("""{"title":"Blinding Lights by The Weeknd","author_name":"The Weeknd"}"""), ItemType.TRACK)
        )
        assertEquals(
            MusicMetadata("Mix", "DJ", ItemType.PLAYLIST),
            MetadataParsers.soundCloud(json("""{"title":"Mix","author_name":"DJ"}"""), ItemType.PLAYLIST)
        )
        assertEquals(
            MusicMetadata("The Weeknd", "", ItemType.ARTIST),
            MetadataParsers.soundCloud(json("""{"title":"The Weeknd","author_name":"The Weeknd"}"""), ItemType.ARTIST)
        )
        assertEquals(
            "Fallback",
            MetadataParsers.soundCloud(json("""{"title":"Fallback"}"""), ItemType.ARTIST)?.title
        )
        assertNull(MetadataParsers.soundCloud(json("""{"author_name":"X"}"""), ItemType.TRACK))
        // By no one, a title that ends in "by" keeps it.
        assertEquals(MusicMetadata("Song by", ""), MetadataParsers.soundCloud(json("""{"title":"Song by "}"""), ItemType.TRACK))
    }

    @Test
    fun bandcampPagesSplitNameAndArtist() {
        assertEquals(
            MusicMetadata("Blinding Lights", "The Weeknd"),
            MetadataParsers.bandcamp("""<meta property="og:title" content="Blinding Lights, by The Weeknd">""", ItemType.TRACK)
        )
        assertEquals(
            MusicMetadata("Untitled", "", ItemType.ALBUM),
            MetadataParsers.bandcamp("""<meta property="og:title" content="Untitled">""", ItemType.ALBUM)
        )
        // A name that's only the credit is kept whole, not left blank.
        assertEquals(MusicMetadata(", by Band", ""), MetadataParsers.bandcamp("""<meta property="og:title" content=", by Band">""", ItemType.TRACK))
        assertNull(MetadataParsers.bandcamp("<html></html>", ItemType.TRACK))
    }

    @Test
    fun picksUpArtworkFromEveryService() {
        val image = """<meta property="og:image" content="https://img.example/cover.jpg">"""
        assertEquals(
            "https://img.example/cover.jpg",
            MetadataParsers.spotify("""<meta property="og:title" content="Song">$image""", ItemType.TRACK)?.artworkUrl
        )
        assertEquals(
            "https://img.example/cover.jpg",
            MetadataParsers.applePlaylist("""<meta property="og:title" content="Mix on Apple Music">$image""")?.artworkUrl
        )
        assertEquals(
            "https://img.example/cover.jpg",
            MetadataParsers.tidal("<title>Song by Artist on TIDAL</title>$image", ItemType.TRACK)?.artworkUrl
        )
        assertEquals(
            "https://img.example/cover.jpg",
            MetadataParsers.bandcamp("""<meta property="og:title" content="Record, by Band">$image""", ItemType.ALBUM)?.artworkUrl
        )
        // YouTube's default thumbnail is letterboxed, so the unpadded frame is used instead.
        assertEquals(
            "https://i.ytimg.com/vi/qizghQs4K6E/mqdefault.jpg",
            MetadataParsers.youtube(
                JSONObject("""{"title":"Gee","author_name":"Girls' Generation - Topic","thumbnail_url":"https://i.ytimg.com/vi/qizghQs4K6E/hqdefault.jpg"}""")
            )?.artworkUrl
        )
        assertEquals(
            "https://is1-ssl.mzstatic.com/image/thumb/Music/x.jpg/600x600bb.jpg",
            MetadataParsers.appleMusic(
                JSONObject("""{"results":[{"trackName":"Song","artistName":"Artist","artworkUrl100":"https://is1-ssl.mzstatic.com/image/thumb/Music/x.jpg/100x100bb.jpg"}]}"""),
                ItemType.TRACK
            )?.artworkUrl
        )
        assertEquals(
            "https://cdn-images.dzcdn.net/images/cover/a/500x500.jpg",
            MetadataParsers.deezer(
                JSONObject("""{"title":"Song","artist":{"name":"Artist"},"album":{"cover_big":"https://cdn-images.dzcdn.net/images/cover/a/500x500.jpg"}}"""),
                ItemType.TRACK
            )?.artworkUrl
        )
        assertEquals(
            "https://cdn-images.dzcdn.net/images/artist/b/500x500.jpg",
            MetadataParsers.deezer(
                JSONObject("""{"name":"Artist","picture_big":"https://cdn-images.dzcdn.net/images/artist/b/500x500.jpg"}"""),
                ItemType.ARTIST
            )?.artworkUrl
        )
        assertEquals(
            "https://i1.sndcdn.com/artworks-x-t500x500.jpg",
            MetadataParsers.soundCloud(
                JSONObject("""{"title":"Song by Artist","author_name":"Artist","thumbnail_url":"https://i1.sndcdn.com/artworks-x-t500x500.jpg"}"""),
                ItemType.TRACK
            )?.artworkUrl
        )
    }

    @Test
    fun artworkIsOptional() {
        assertNull(MetadataParsers.spotify("""<meta property="og:title" content="Song">""", ItemType.TRACK)?.artworkUrl)
        assertNull(MetadataParsers.youtube(JSONObject("""{"title":"Song","author_name":"Artist"}"""))?.artworkUrl)
        assertNull(MetadataParsers.deezer(JSONObject("""{"title":"Song","artist":{"name":"Artist"}}"""), ItemType.TRACK)?.artworkUrl)
        // iTunes has no artist pictures.
        assertNull(
            MetadataParsers.appleMusic(
                JSONObject("""{"results":[{"artistName":"Artist","artworkUrl100":"https://x/100x100bb.jpg"}]}"""),
                ItemType.ARTIST
            )?.artworkUrl
        )
    }

    @Test
    fun youtubeTopicTitlesKeepTheirDash() {
        assertEquals(
            MusicMetadata("Bohemian Rhapsody - Remastered 2011", "Queen"),
            MetadataParsers.youtube(json("""{"title":"Bohemian Rhapsody - Remastered 2011","author_name":"Queen - Topic"}"""))
        )
    }

    @Test
    fun tidalArtistsAndPlaylistsAreNotSplitOnBy() {
        assertEquals(
            MusicMetadata("Death by Stereo", "", ItemType.ARTIST),
            MetadataParsers.tidal("<title>Death by Stereo on TIDAL</title>", ItemType.ARTIST)
        )
        assertEquals(
            MusicMetadata("Chill by Someone", "", ItemType.PLAYLIST),
            MetadataParsers.tidal("<title>Chill by Someone on TIDAL</title>", ItemType.PLAYLIST)
        )
    }

    @Test
    fun anAlbumSaysWhichKindOfReleaseItIsWhereItsServiceDoes() {
        // Deezer names it, Apple puts it after a single's or an EP's name, and Spotify's page says it second.
        fun deezer(recordType: String) = MetadataParsers.deezer(json("""{"title":"DAMN.","record_type":"$recordType"}"""), ItemType.ALBUM)?.releaseType
        assertEquals(listOf("album", "single", "ep", "compile", null), listOf("album", "single", "ep", "compile", "mixtape").map(::deezer))
        assertNull(MetadataParsers.deezer(json("""{"title":"DNA.","record_type":"single"}"""), ItemType.TRACK)?.releaseType)
        fun apple(name: String) = MetadataParsers.appleMusic(json("""{"results":[{"collectionName":"$name","artistName":"B"}]}"""), ItemType.ALBUM)
        assertEquals(listOf("A" to "album", "A" to "single", "A" to "ep"), listOf("A", "A - Single", "A - EP").map { name -> apple(name).let { it?.title to it?.releaseType } })
        val page = requireNotNull(javaClass.getResource("/tidal/spotify-album-damn.html")).readText()
        assertEquals("album", MetadataParsers.spotify(page, ItemType.ALBUM)?.releaseType)
        assertEquals("compile", MetadataParsers.spotify(page.replace(" · Album · ", " · Compilation · "), ItemType.ALBUM)?.releaseType)
        assertNull(MetadataParsers.spotify(page.replace(" · Album · ", " · Álbum · "), ItemType.ALBUM)?.releaseType)
        assertNull(MetadataParsers.spotify(page, ItemType.PLAYLIST)?.releaseType)
    }

    @Test
    fun aSpotifyAlbumsPageSaysHowManySongsItHas() {
        // What Spotify's page for DAMN.'s clean edition answered on 2026-12-06, trimmed: its data lists 1 of its songs and
        // says it has 14, as no music:song_count does.
        val damn = requireNotNull(javaClass.getResource("/tidal/spotify-album-damn-clean.html")).readText()
        assertEquals(14, MetadataParsers.spotifyAlbumSongs(damn))
        // A music:song_count, where a page has one, comes first.
        assertEquals(15, MetadataParsers.spotifyAlbumSongs(damn.replace("</head>", """<meta name="music:song_count" content="15"></head>""")))
        assertEquals(15, MetadataParsers.spotifyAlbumSongs("""<meta name="music:song_count" content="15">"""))
        // Only an album's own total says it; one of none, data that isn't JSON or isn't base64, or no data, says nothing.
        fun stated(data: String) = MetadataParsers.spotifyAlbumSongs("""<script id="initialState" type="text/plain">$data</script>""")
        fun encoded(json: String) = Base64.getEncoder().encodeToString(json.toByteArray())
        assertEquals(1, stated(encoded("""{"entities":{"items":{"spotify:album:1":{"tracksV2":{"totalCount":1}}}}}""")))
        assertNull(stated(encoded("""{"entities":{"items":{"spotify:album:1":{"tracksV2":{"totalCount":0}}}}}""")))
        assertNull(stated(encoded("""{"entities":{"items":{"spotify:playlist:1":{"tracksV2":{"totalCount":14}}}}}""")))
        assertNull(stated(encoded("""{"session":{}}""")))
        assertNull(stated(encoded("not JSON")))
        assertNull(stated("not base64!"))
        assertNull(MetadataParsers.spotifyAlbumSongs("""<meta property="og:title" content="DAMN.">"""))
    }

    @Test
    fun anAlbumSaysWhichEditionItIsWhereItsServiceDoes() {
        // What Deezer, Apple and Spotify answered for DAMN. on 2026-12-06, trimmed (Issue #1368).
        val deezerClean = MetadataParsers.deezer(json(tidalFixture("deezer-album-damn-clean")), ItemType.ALBUM)
        assertEquals(false to "602557608724", deezerClean?.explicit to deezerClean?.upc)
        val deezerExplicit = MetadataParsers.deezer(json(tidalFixture("deezer-album-damn-explicit")), ItemType.ALBUM)
        assertEquals(true to "602557608717", deezerExplicit?.explicit to deezerExplicit?.upc)
        // A barcode is read without the spaces around it, and one that's blank, or an edition not said as true or false, is none.
        val unsaid = MetadataParsers.deezer(json("""{"title":"DAMN.","upc":" 602557608724\n","explicit_lyrics":"no"}"""), ItemType.ALBUM)
        assertEquals(null to "602557608724", unsaid?.explicit to unsaid?.upc)
        assertNull(MetadataParsers.deezer(json("""{"title":"DAMN.","upc":" "}"""), ItemType.ALBUM)?.upc)
        // A barcode given as a number isn't read, as the extension doesn't: it would have lost its leading zeros.
        assertNull(MetadataParsers.deezer(json("""{"title":"DAMN.","upc":602557608724}"""), ItemType.ALBUM)?.upc)
        // Only an album's: a song is found by its own code.
        val song = MetadataParsers.deezer(json("""{"title":"DNA.","explicit_lyrics":true,"upc":"602557608717"}"""), ItemType.TRACK)
        assertEquals(true to null, song?.explicit to song?.upc)
        val cleanTrack = MetadataParsers.deezer(json("""{"title":"DNA.","explicit_lyrics":false,"isrc":" US0000000001 "}"""), ItemType.TRACK)
        assertEquals(false to "US0000000001", cleanTrack?.explicit to cleanTrack?.isrc)
        assertNull(MetadataParsers.deezer(json("""{"title":"DNA.","isrc":" "}"""), ItemType.TRACK)?.isrc)

        assertEquals(false, MetadataParsers.appleMusic(json(tidalFixture("itunes-lookup-album-damn-clean")), ItemType.ALBUM)?.explicit)
        assertEquals(true, MetadataParsers.appleMusic(json(tidalFixture("itunes-lookup-album-damn-explicit")), ItemType.ALBUM)?.explicit)
        fun apple(explicitness: String) =
            MetadataParsers.appleMusic(json("""{"results":[{"collectionName":"A","artistName":"B","collectionExplicitness":"$explicitness"}]}"""), ItemType.ALBUM)?.explicit
        assertEquals(false, apple("notExplicit"))
        assertNull(apple("unknown"))
        assertNull(MetadataParsers.appleMusic(json(tidalFixture("itunes-lookup-album-damn-explicit")), ItemType.TRACK)?.explicit)

        val embed = requireNotNull(javaClass.getResource("/tidal/spotify-embed-album-damn.html")).readText()
        assertEquals(true, MetadataParsers.spotifyEmbedExplicit(embed, null))
        val cleanSong = "\"isExplicit\": false"
        val clean = requireNotNull(javaClass.getResource("/tidal/spotify-embed-album-damn-clean.html")).readText()
        // That none is explicit says it's clean only when the page lists as many as the album page says it has: 14 of
        // DAMN.'s 14. Fewer may leave out an explicit one; more, or no count to go by, says nothing of what's left out.
        assertEquals(false, MetadataParsers.spotifyEmbedExplicit(clean, 14))
        assertNull(MetadataParsers.spotifyEmbedExplicit(clean, 15))
        assertNull(MetadataParsers.spotifyEmbedExplicit(clean, 13))
        assertNull(MetadataParsers.spotifyEmbedExplicit(clean, null))
        assertEquals(true, MetadataParsers.spotifyEmbedExplicit(embed, 15))
        // One explicit song makes the album explicit, wherever it is; Spotify's word on the album itself, which comes first, counts for nothing.
        val lastSong = clean.lastIndexOf(cleanSong)
        assertEquals(true, MetadataParsers.spotifyEmbedExplicit(clean.replaceRange(lastSong, lastSong + cleanSong.length, "\"isExplicit\": true"), null))
        assertEquals(false, MetadataParsers.spotifyEmbedExplicit(clean.replaceFirst(cleanSong, "\"isExplicit\": true"), 14))
        assertNull(MetadataParsers.spotifyEmbedExplicit("""<script id="__NEXT_DATA__" type="application/json">{"props":{}}</script>""", 14))
        assertNull(MetadataParsers.spotifyEmbedExplicit("<html></html>", 14))
        // And only when each song says so. It lists 100 at most, so with no count, one explicit among 100 still says it.
        val trackList = Regex("\"trackList\": \\[.*\\]", RegexOption.DOT_MATCHES_ALL)
        fun listing(count: Int?, vararg songs: String) =
            MetadataParsers.spotifyEmbedExplicit(clean.replace(trackList, "\"trackList\": [${songs.joinToString(",")}]"), count)
        val cleanOne = """{"title":"DNA.","isExplicit":false}"""
        assertNull(listing(2, cleanOne, """{"title":"DNA."}"""))
        assertNull(listing(1, "null"))
        assertNull(listing(1, """{"title":"DNA.","isExplicit":"true"}"""))
        assertNull(listing(null))
        // A page that says none and lists none says nothing of an edition: clean needs a song that says it.
        assertNull(listing(0))
        assertEquals(true, listing(null, cleanOne, """{"title":"DNA.","isExplicit":"true"}""", """{"title":"DNA.","isExplicit":true}"""))
        assertEquals(false, listing(1, cleanOne))
        assertNull(listing(null, cleanOne))
        assertNull(listing(1, cleanOne, cleanOne))
        assertEquals(false, listing(100, *Array(100) { cleanOne }))
        assertNull(listing(579, *Array(100) { cleanOne }))
        assertEquals(true, listing(null, *Array(99) { cleanOne }, """{"title":"DNA.","isExplicit":true}"""))
    }

    @Test
    fun deezerErrorCodesMapToAppErrors() {
        fun error(code: Int) = MetadataParsers.deezerError(json("""{"error":{"code":$code}}"""))
        assertEquals(AppError.RATE_LIMITED, error(4))
        assertEquals(AppError.SERVICE_UNAVAILABLE, error(700))
        assertEquals(AppError.NOT_FOUND, error(800))
        assertEquals(AppError.METADATA_UNAVAILABLE, error(300))
        assertNull(MetadataParsers.deezerError(json("""{"title":"Song"}""")))
    }

    @Test
    fun playlistsListTheirSongsWhereTheServiceShowsThem() {
        val nextData = """{"props":{"pageProps":{"state":{"data":{"entity":{"trackList":[
            {"title":"First","subtitle":"Artist A, Artist B"},{"title":""},{"title":"Second","subtitle":"Artist C"},"skip"]}}}}}}"""
        assertEquals(
            listOf(MusicMetadata("First", "Artist A, Artist B"), MusicMetadata("Second", "Artist C")),
            MetadataParsers.spotifyEmbedTracks("""<script id="__NEXT_DATA__" type="application/json">$nextData</script>""")
        )
        // The page's own security policy can add to the tag.
        assertEquals(2, MetadataParsers.spotifyEmbedTracks("""<script id="__NEXT_DATA__" type="application/json" nonce="a1" crossorigin="anonymous">$nextData</script>""").size)
        assertEquals(emptyList<MusicMetadata>(), MetadataParsers.spotifyEmbedTracks("<html></html>"))
        assertEquals(
            emptyList<MusicMetadata>(),
            MetadataParsers.spotifyEmbedTracks("""<script id="__NEXT_DATA__" type="application/json">{"props":{}}</script>""")
        )

        // Apple Music: songs anywhere in the page data, but not the playlist itself or untitled ones.
        val pageData = """{"data":[{"contentDescriptor":{"kind":"playlist"},"title":"Hits","sections":[{"items":[
            {"title":"Uno","artistName":"Artist","contentDescriptor":{"kind":"song"}},
            {"title":"","contentDescriptor":{"kind":"song"}},
            {"title":"Dos","artistName":"Other","contentDescriptor":{"kind":"song"}},1]}]}]}"""
        val html = """<meta property="og:title" content="Hits on Apple Music"><script type="application/json" id="serialized-server-data">$pageData</script>"""
        assertEquals(listOf(MusicMetadata("Uno", "Artist"), MusicMetadata("Dos", "Other")), checkNotNull(MetadataParsers.applePlaylist(html)) { "Expected MetadataParsers.applePlaylist(html) to be non-null" }.tracks)
        val broken = """<meta property="og:title" content="Hits on Apple Music"><script type="application/json" id="serialized-server-data">{nope</script>"""
        assertEquals(emptyList<MusicMetadata>(), checkNotNull(MetadataParsers.applePlaylist(broken)) { "Expected MetadataParsers.applePlaylist(broken) to be non-null" }.tracks)

        val deezer = json("""{"title":"Top","tracks":{"data":[{"title":"Boston","artist":{"name":"Stella"}},{"title":""},{"title":"Solo"},"x"]}}""")
        assertEquals(listOf(MusicMetadata("Boston", "Stella"), MusicMetadata("Solo", "")), checkNotNull(MetadataParsers.deezer(deezer, ItemType.PLAYLIST)) { "Expected MetadataParsers.deezer(deezer, ItemType.PLAYLIST) to be non-null" }.tracks)
        // Albums list theirs the same way.
        assertEquals(listOf(MusicMetadata("Boston", "Stella", album = "Top"), MusicMetadata("Solo", "", album = "Top")), checkNotNull(MetadataParsers.deezer(deezer, ItemType.ALBUM)) { "Expected MetadataParsers.deezer(deezer, ItemType.ALBUM) to be non-null" }.tracks)
    }

    @Test
    fun albumsListTheirSongsOnAppleMusicAndBandcamp() {
        val lookup = json("""{"results":[
            {"wrapperType":"collection","collectionName":"After Hours","artistName":"The Weeknd"},
            {"wrapperType":"track","trackName":"Alone Again","artistName":"The Weeknd"},
            {"wrapperType":"track","trackName":""},
            {"wrapperType":"artist","artistName":"Not a song"}]}""")
        assertEquals(listOf(MusicMetadata("Alone Again", "The Weeknd", album = "After Hours")), checkNotNull(MetadataParsers.appleMusic(lookup, ItemType.ALBUM)) { "Expected MetadataParsers.appleMusic(lookup, ItemType.ALBUM) to be non-null" }.tracks)

        val album = """{"name":"Volume Alpha","byArtist":{"name":"C418"},"track":{"itemListElement":[{"item":{"name":"Key"}},{"item":{"name":""}},{}]}}"""
        fun page(data: String) = """<meta property="og:title" content="Volume Alpha, by C418"><script type="application/ld+json" id="tralbum-jsonld">$data</script>"""
        assertEquals(listOf(MusicMetadata("Key", "C418")), checkNotNull(MetadataParsers.bandcamp(page(album), ItemType.ALBUM)) { "Expected MetadataParsers.bandcamp(page(album), ItemType.ALBUM) to be non-null" }.tracks)
        assertEquals(emptyList<MusicMetadata>(), checkNotNull(MetadataParsers.bandcamp(page("{nope"), ItemType.ALBUM)) { "Expected MetadataParsers.bandcamp(page(\"{nope\"), ItemType.ALBUM) to be non-null" }.tracks)
        assertEquals(emptyList<MusicMetadata>(), checkNotNull(MetadataParsers.bandcamp(page("""{"name":"x"}"""), ItemType.ALBUM)) { "Expected MetadataParsers.bandcamp(page(\"\"\"{\"name\":\"x\"}\"\"\"), ItemType.ALBUM) to be non-null" }.tracks)
        assertEquals(emptyList<MusicMetadata>(), checkNotNull(MetadataParsers.bandcamp("""<meta property="og:title" content="Volume Alpha, by C418">""", ItemType.ALBUM)) { "Expected MetadataParsers.bandcamp(\"\"\"<meta property=\"og:title\" content=\"Volume Alpha, by C418\">\"\"\", ItemTy... to be non-null" }.tracks)
        // A single song's page doesn't list songs.
        assertEquals(emptyList<MusicMetadata>(), checkNotNull(MetadataParsers.bandcamp(page(album), ItemType.TRACK)) { "Expected MetadataParsers.bandcamp(page(album), ItemType.TRACK) to be non-null" }.tracks)
    }

    @Test
    fun youtubePlaylistsReadTheirVideosAsSongs() {
        fun lockup(title: String, channel: String, type: String = "LOCKUP_CONTENT_TYPE_VIDEO") =
            """{"lockupViewModel":{"contentType":"$type","metadata":{"lockupMetadataViewModel":{"title":{"content":"$title"},
            "metadata":{"contentMetadataViewModel":{"metadataRows":[{"metadataParts":[{"text":{"content":"$channel"}}]}]}}}}}}"""
        val data = """{"contents":[${lockup("Artist - Song (Official Video)", "ArtistVEVO")},${lockup("Other Song", "Band - Topic")},
            ${lockup("A mix", "Someone", "LOCKUP_CONTENT_TYPE_PLAYLIST")},${lockup("", "Nobody")},2]}"""
        val html = """<meta property="og:title" content="Road Trip"><meta property="og:image" content="https://i.ytimg.com/x.jpg">
            <script>var ytInitialData = $data;</script>"""
        assertEquals(
            MusicMetadata("Road Trip", "", ItemType.PLAYLIST, "https://i.ytimg.com/x.jpg", listOf(MusicMetadata("Song", "Artist"), MusicMetadata("Other Song", "Band"))),
            MetadataParsers.youtubePlaylist(html)
        )
        assertEquals(emptyList<MusicMetadata>(), checkNotNull(MetadataParsers.youtubePlaylist("""<meta property="og:title" content="X"><script>var ytInitialData = {nope;</script>""")) { "Expected MetadataParsers.youtubePlaylist(\"\"\"<meta property=\"og:title\" content=\"X\"><script>var ytInitialDat... to be non-null" }.tracks)
        assertEquals(emptyList<MusicMetadata>(), checkNotNull(MetadataParsers.youtubePlaylist("""<meta property="og:title" content="X">""")) { "Expected MetadataParsers.youtubePlaylist(\"\"\"<meta property=\"og:title\" content=\"X\">\"\"\") to be non-null" }.tracks)
        assertNull(MetadataParsers.youtubePlaylist("<html></html>"))
    }

    @Test
    fun audiomackOEmbedGivesTheNameArtistAndCover() {
        assertEquals(
            MusicMetadata("Last Last", "Burna Boy", ItemType.TRACK, "https://i.audiomack.com/x.webp"),
            MetadataParsers.audiomack(json("""{"title":"Last Last","author_name":"Burna Boy","thumbnail_url":"https://i.audiomack.com/x.webp"}"""), ItemType.TRACK)
        )
        // A playlist's author is whoever made it, not an artist.
        assertEquals(MusicMetadata("Mix", "", ItemType.PLAYLIST), MetadataParsers.audiomack(json("""{"title":"Mix","author_name":"Someone"}"""), ItemType.PLAYLIST))
        assertNull(MetadataParsers.audiomack(json("""{"title":""}"""), ItemType.TRACK))
    }

    @Test
    fun playlistSongsComeWithTheirCoversLinksAndTheTotal() {
        // Spotify: the embed's songs by link; the page's first ones with covers, in base64 data; and how many there are.
        val embed = """{"props":{"pageProps":{"state":{"data":{"entity":{"trackList":[{"title":"First","subtitle":"Band","uri":"spotify:track:one"},
            {"title":"Second","subtitle":"Band","uri":"spotify:episode:x"}]}}}}}}"""
        assertEquals(
            listOf(MusicMetadata("First", "Band", url = "https://open.spotify.com/track/one"), MusicMetadata("Second", "Band")),
            MetadataParsers.spotifyEmbedTracks("""<script id="__NEXT_DATA__" type="application/json">$embed</script>""")
        )
        val state = """{"entities":{"items":{"spotify:playlist:x":{"content":{"items":[
            {"itemV2":{"data":{"uri":"spotify:track:one","albumOfTrack":{"coverArt":{"sources":[{"width":64,"url":"small"},{"width":300,"url":"medium"},{"width":640,"url":"big"}]}}}}},
            {"itemV2":{"data":{"uri":"spotify:track:two"}}},{"itemV2":{"data":{"uri":"spotify:track:"}}},
            {"itemV2":{"data":{"uri":"spotify:track:three","albumOfTrack":{"coverArt":{"sources":[{"width":300,"url":""}]}}}}},
            {"itemV2":{"data":{"uri":"spotify:track:four","albumOfTrack":{"coverArt":{"sources":[{"width":300,"url":"first"},{"width":640,"url":"bigger"}]}}}}}]}},
            "spotify:user:x":{"name":"Someone"}}}}"""
        fun page(data: String) = """<script id="initialState" type="text/plain">${java.util.Base64.getEncoder().encodeToString(data.toByteArray())}</script>"""
        // The one nearest 300px, wherever it's listed.
        assertEquals(mapOf("https://open.spotify.com/track/one" to "medium", "https://open.spotify.com/track/four" to "first"), MetadataParsers.spotifyCovers(page(state)))
        assertEquals(emptyMap<String, String>(), MetadataParsers.spotifyCovers(page("{nope")))
        assertEquals(emptyMap<String, String>(), MetadataParsers.spotifyCovers(page("{}")))
        assertEquals(emptyMap<String, String>(), MetadataParsers.spotifyCovers("<html></html>"))
        val playlist = """<meta property="og:title" content="Road Trip"/><meta name="music:song_count" content="150"/>"""
        assertEquals(150, checkNotNull(MetadataParsers.spotify(playlist, ItemType.PLAYLIST)) { "Expected MetadataParsers.spotify(playlist, ItemType.PLAYLIST) to be non-null" }.trackCount)

        // Apple Music: each song's cover, at a size for a list.
        val pageData = """{"x":[{"title":"Uno","artistName":"Artist","contentDescriptor":{"kind":"song"},
            "artwork":{"dictionary":{"url":"https://is1-ssl.mzstatic.com/image/thumb/a.jpg/{w}x{h}bb.{f}"}}}]}"""
        assertEquals(
            listOf(MusicMetadata("Uno", "Artist", artworkUrl = "https://is1-ssl.mzstatic.com/image/thumb/a.jpg/300x300bb.jpg")),
            checkNotNull(MetadataParsers.applePlaylist("""<meta property="og:title" content="Hits"><script type="application/json" id="serialized-server-data">$pageData</script>""")) { "Expected MetadataParsers.applePlaylist(\"\"\"<meta property=\"og:title\" content=\"Hits\"><script type=\"applicati... to be non-null" }.tracks
        )

        // Deezer: each song's album cover, and how many there are past the ones listed.
        val deezer = json("""{"title":"Top","nb_tracks":500,"tracks":{"data":[{"title":"Boston","artist":{"name":"Stella"},"album":{"cover_medium":"https://cdn/boston.jpg"}}]}}""")
        assertEquals(
            MusicMetadata("Top", "", ItemType.PLAYLIST, tracks = listOf(MusicMetadata("Boston", "Stella", artworkUrl = "https://cdn/boston.jpg")), trackCount = 500),
            MetadataParsers.deezer(deezer, ItemType.PLAYLIST)
        )

        // YouTube: each video's frame and link.
        val lockup = """{"lockupViewModel":{"contentType":"LOCKUP_CONTENT_TYPE_VIDEO","contentId":"abcdefghijk","metadata":{"lockupMetadataViewModel":{"title":{"content":"Song"},
            "metadata":{"contentMetadataViewModel":{"metadataRows":[{"metadataParts":[{"text":{"content":"Band - Topic"}}]}]}}}}}}"""
        assertEquals(
            listOf(MusicMetadata("Song", "Band", artworkUrl = "https://i.ytimg.com/vi/abcdefghijk/mqdefault.jpg", url = "https://www.youtube.com/watch?v=abcdefghijk")),
            checkNotNull(MetadataParsers.youtubePlaylist("""<meta property="og:title" content="X"><script>var ytInitialData = {"a":[$lockup]};</script>""")) { "Expected MetadataParsers.youtubePlaylist(\"\"\"<meta property=\"og:title\" content=\"X\"><script>var ytInitialDat... to be non-null" }.tracks
        )
    }

    @Test
    fun titlesInOtherLanguagesAreCleaned() {
        fun song(title: String, channel: String) = MetadataParsers.youtubeVideo(title, channel)?.let { it.title to it.artist }
        assertEquals("Dancing Queen" to "Abba", song("Abba - Dancing Queen // Sub Español + Lyrics // Video Oficial", "BrunoTraductor"))
        assertEquals("Save Your Tears (Remix)" to "The Weeknd & Ariana Grande", song("The Weeknd & Ariana Grande - Save Your Tears (Remix) (Official Video) || Sub. Español + Lyrics", "tivs14"))
        assertEquals("Du Hast (Tú tienes)" to "Rammstein", song("Rammstein - Du Hast (Sub Esp) (Tú tienes)", "RammsteinHaifisch3"))
        assertEquals("La vie en rose" to "Edith Piaf", song("Edith Piaf - La vie en rose (Audio officiel)", "Edith Piaf Officiel"))
        assertEquals("Tempo perdido" to "Legião Urbana", song("Legião Urbana - Tempo perdido (Videoclipe)", "Brasilidades"))
        assertEquals("Water No Get Enemy" to "Fela Kuti", song("Fela Kuti - Water No Get Enemy (HQ)", "atomikn00b"))
        assertEquals("Simarik" to "Tarkan", song("Tarkan - Simarik (Official Music Video) HQ", "ExclusiveMusic2share"))
        assertEquals("Давай за..." to "ЛЮБЭ", song("ЛЮБЭ - Давай за... (клип)", "Matvey Music"))
        assertEquals("泡沫" to "G.E.M. 鄧紫棋", song("G.E.M. 鄧紫棋 - 泡沫 (官方MV)", "GEM"))
        assertEquals("봄날" to "BTS", song("BTS - 봄날 (가사)", "x"))
        // A real song name that merely looks like a tag stays.
        assertEquals("Sub" to "Band", song("Band - Sub", "x"))
    }

    private fun og(title: String?, description: String? = null) = buildString {
        title?.let { append("""<meta property="og:title" content="$it">""") }
        description?.let { append("""<meta property="og:description" content="$it">""") }
    }

    @Test
    fun spotifyPagesMissingPartsGiveWhatIsThere() {
        assertNull(MetadataParsers.spotify(og("   "), ItemType.TRACK))
        // No description, no artist.
        assertEquals(MusicMetadata("Song", ""), MetadataParsers.spotify(og("Song"), ItemType.TRACK))
        // "by" the album's artist is only dropped when the title also has the album's name after a dash.
        assertEquals("Name by Band", checkNotNull(MetadataParsers.spotify(og("Name by Band", "Band · album · 2020"), ItemType.ALBUM)) { "Expected MetadataParsers.spotify(og(\"Name by Band\", \"Band · album · 2020\"), ItemType.ALBUM) to be non-null" }.title)
        assertEquals("Name - Album by Other", checkNotNull(MetadataParsers.spotify(og("Name - Album by Other", "Band · album · 2020"), ItemType.ALBUM)) { "Expected MetadataParsers.spotify(og(\"Name - Album by Other\", \"Band · album · 2020\"), ItemType.ALBUM) to be non-null" }.title)
        assertEquals("Name", checkNotNull(MetadataParsers.spotify(og("Name - Album by Band", "Band · album · 2020"), ItemType.ALBUM)) { "Expected MetadataParsers.spotify(og(\"Name - Album by Band\", \"Band · album · 2020\"), ItemType.ALBUM) to be non-null" }.title)
        // A count too big to be one is no count.
        val huge = og("Album", "Band · album · 2020") + """<meta name="music:song_count" content="99999999999">"""
        assertNull(checkNotNull(MetadataParsers.spotify(huge, ItemType.ALBUM)) { "Expected MetadataParsers.spotify(huge, ItemType.ALBUM) to be non-null" }.trackCount)
        assertEquals(12, checkNotNull(MetadataParsers.spotify(og("Album", "Band · album · 2020") + """<meta name="music:song_count" content="12">""", ItemType.ALBUM)) { "Expected MetadataParsers.spotify(og(\"Album\", \"Band · album · 2020\") + \"\"\"<meta name=\"music:song_count\" con... to be non-null" }.trackCount)
    }

    @Test
    fun playlistCoversSkipWhatTheServiceLeftOut() {
        fun page(data: String) = """<script id="initialState" type="text/plain">${java.util.Base64.getEncoder().encodeToString(data.toByteArray())}</script>"""
        fun song(uri: String, album: String) = """{"itemV2":{"data":{"uri":"$uri"$album}}}"""
        fun art(sources: String) = ""","albumOfTrack":{"coverArt":{"sources":$sources}}"""
        val items = listOf(
            "5", "{}", """{"content":{}}""", """{"content":{"items":[5,{},{"itemV2":{}},
                ${song("spotify:track:none", "")},
                ${song("spotify:track:noart", ""","albumOfTrack":{}""")},
                ${song("spotify:track:nosources", ""","albumOfTrack":{"coverArt":{}}""")},
                ${song("spotify:track:nocovers", art("[]"))},
                ${song("spotify:track:blank", art("""[{"url":"","width":300}]"""))},
                ${song("spotify:track:ok", art("""[{"url":"https://img/640","width":640},{"url":"https://img/300","width":300}]"""))},
                ${song("spotify:album:notasong", art("""[{"url":"https://img/x","width":300}]"""))}]}}"""
        )
        val state = """{"entities":{"items":{${items.mapIndexed { index, item -> "\"i$index\":$item" }.joinToString(",")}}}}"""
        assertEquals(mapOf("https://open.spotify.com/track/ok" to "https://img/300"), MetadataParsers.spotifyCovers(page(state)))
        assertEquals(emptyMap<String, String>(), MetadataParsers.spotifyCovers(page("{}")))
        assertEquals(emptyMap<String, String>(), MetadataParsers.spotifyCovers(page("""{"entities":{}}""")))
        assertEquals(emptyMap<String, String>(), MetadataParsers.spotifyCovers("""<script id="initialState" type="text/plain">%%%</script>"""))
        assertEquals(emptyMap<String, String>(), MetadataParsers.spotifyCovers("<html></html>"))
    }

    private fun musicVideo(fields: String, type: String = "ATV") = json(
        """{"panel":{"playlistPanelVideoRenderer":{"videoId":"v1",$fields,"navigationEndpoint":{"musicVideoType":"MUSIC_VIDEO_TYPE_$type"}}}}"""
    )

    private fun runs(text: String) = """{"runs":[{"text":"$text"}]}"""

    @Test
    fun youTubeMusicVideosKeepWhatItSaysAndLeaveOutWhatItDoesnt() {
        fun named(fields: String, type: String = "ATV") = MetadataParsers.youtubeMusicVideo(musicVideo(fields, type), "v1")
        val song = """"title":${runs("Song")},"longBylineText":${runs("Band • Album")}"""
        assertNull(named(""""longBylineText":${runs("Band")}"""))
        assertNull(named(""""title":${runs("(Official Video)")},"longBylineText":${runs("Band")}""", "OMV"))
        // A song's length counts hours, minutes and seconds, and only those.
        assertEquals(3_723_000L, checkNotNull(named("""$song,"lengthText":${runs("1:02:03")}""")) { "Expected named(\"\"\"\$song,\"lengthText\":\${runs(\"1:02:03\")}\"\"\") to be non-null" }.lengthMs)
        assertEquals(262_000L, checkNotNull(named("""$song,"lengthText":${runs("4:22")}""")) { "Expected named(\"\"\"\$song,\"lengthText\":\${runs(\"4:22\")}\"\"\") to be non-null" }.lengthMs)
        assertNull(checkNotNull(named("""$song,"lengthText":${runs("4")}""")) { "Expected named(\"\"\"\$song,\"lengthText\":\${runs(\"4\")}\"\"\") to be non-null" }.lengthMs)
        assertNull(checkNotNull(named("""$song,"lengthText":${runs("1:2:3:4")}""")) { "Expected named(\"\"\"\$song,\"lengthText\":\${runs(\"1:2:3:4\")}\"\"\") to be non-null" }.lengthMs)
        assertNull(checkNotNull(named(song)) { "Expected named(song) to be non-null" }.lengthMs)
        // The cover is the last picture, if it has an address.
        assertNull(checkNotNull(named(song)) { "Expected named(song) to be non-null" }.artworkUrl)
        assertNull(checkNotNull(named("""$song,"thumbnail":{}""")) { "Expected named(\"\"\"\$song,\"thumbnail\":{}\"\"\") to be non-null" }.artworkUrl)
        assertNull(checkNotNull(named("""$song,"thumbnail":{"thumbnails":[]}""")) { "Expected named(\"\"\"\$song,\"thumbnail\":{\"thumbnails\":[]}\"\"\") to be non-null" }.artworkUrl)
        assertNull(checkNotNull(named("""$song,"thumbnail":{"thumbnails":[{"url":"https://a"},{}]}""")) { "Expected named(\"\"\"\$song,\"thumbnail\":{\"thumbnails\":[{\"url\":\"https://a\"},{}]}\"\"\") to be non-null" }.artworkUrl)
        assertEquals("https://b", checkNotNull(named("""$song,"thumbnail":{"thumbnails":[{"url":"https://a"},{"url":"https://b"}]}""")) { "Expected named(\"\"\"\$song,\"thumbnail\":{\"thumbnails\":[{\"url\":\"https://a\"},{\"url\":\"https://b\"}]}\"\"\") to be non-null" }.artworkUrl)
        // Someone's upload has no length to read.
        assertNull(checkNotNull(named("""$song,"lengthText":${runs("4:22")}""", "UGC")) { "Expected named(\"\"\"\$song,\"lengthText\":\${runs(\"4:22\")}\"\"\", \"UGC\") to be non-null" }.lengthMs)
    }

    @Test
    fun youTubeMusicPagesWithLessThanAnAlbumHasStillGetTheirName() {
        fun page(header: String, rest: String = "") = json("""{"header":{"musicDetailHeaderRenderer":$header}$rest}""")
        fun named(header: String, rest: String = "") = MetadataParsers.youtubeMusicPage(page(header, rest), ItemType.ALBUM)
        assertNull(named("{}"))
        val withTitle = """"title":${runs("Pocket Park")}"""
        assertEquals(MusicMetadata("Pocket Park", "", ItemType.ALBUM), named("{$withTitle}"))
        assertNull(checkNotNull(named("{$withTitle,\"thumbnail\":{\"thumbnails\":[]}}")) { "Expected named(\"{\$withTitle,\\\"thumbnail\\\":{\\\"thumbnails\\\":[]}}\") to be non-null" }.artworkUrl)
        assertNull(checkNotNull(named("{$withTitle,\"thumbnail\":{\"thumbnails\":[{}]}}")) { "Expected named(\"{\$withTitle,\\\"thumbnail\\\":{\\\"thumbnails\\\":[{}]}}\") to be non-null" }.artworkUrl)
        // Rows with no name for a song aren't songs.
        val row = { columns: String -> """{"musicResponsiveListItemRenderer":$columns}""" }
        val rows = listOf(
            row("{}"), row("""{"flexColumns":[]}"""), row("""{"flexColumns":[{}]}"""),
            row("""{"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":${runs(" ")}}}]}"""),
            row("""{"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{}}]}"""),
        )
        assertEquals(emptyList<MusicMetadata>(), checkNotNull(named("{$withTitle}", ""","contents":[${rows.joinToString(",")}]""")) { "Expected named(\"{\$withTitle}\", \"\"\",\"contents\":[\${rows.joinToString(\",\")}]\"\"\") to be non-null" }.tracks)
        // An artist's page is just the name.
        assertEquals(MusicMetadata("Band", "", ItemType.ARTIST), MetadataParsers.youtubeMusicPage(json("""{"a":[{"musicVisualHeaderRenderer":{"title":${runs("Band")}}}]}"""), ItemType.ARTIST))
        assertNull(MetadataParsers.youtubeMusicPage(json("""{"a":[{"musicVisualHeaderRenderer":{}}]}"""), ItemType.ARTIST))
    }

    @Test
    fun aSongNamedBothWaysIsBySomeoneOnlyWhenTheChannelSaysWhoOrNobodyDoes() {
        // With no channel to go by, the dash is the artist's.
        assertEquals(MusicMetadata("Ciro y los Persas", "Luz"), MetadataParsers.youtubeVideo("Luz - Ciro y los Persas", ""))
        // The channel is the right-hand name: the song is the left.
        assertEquals(MusicMetadata("Luz", "Ciro y los Persas"), MetadataParsers.youtubeVideo("Luz - Ciro y los Persas", "Ciro y los Persas"))
        // Both names are the channel's, so the dash is the artist's.
        assertEquals(MusicMetadata("Ciro y los Persas", "Ciro y los Persas"), MetadataParsers.youtubeVideo("Ciro y los Persas - Ciro y los Persas", "Ciro y los Persas"))
        // The channel is neither.
        assertEquals(MusicMetadata("Song", "Band"), MetadataParsers.youtubeVideo("Band - Song", "Somebody else"))
    }

    @Test
    fun aSongSaidAgainInJapaneseNeedsItsArtistToBeInJapaneseToo() {
        assertEquals("Plastic Love", MetadataParsers.beforeItInJapanese("Plastic Love 竹内まりや - プラスティック・ラブ 1984"))
        // In letters that are two of Kotlin's each, and in none.
        assertEquals("𝐋𝐨𝐯𝐞", MetadataParsers.beforeItInJapanese("𝐋𝐨𝐯𝐞 𠮷田 - 曲"))
        assertNull(MetadataParsers.beforeItInJapanese("1984 竹内まりや - プラスティック・ラブ"))
        // The second name isn't in Japanese, or the first one isn't all.
        assertNull(MetadataParsers.beforeItInJapanese("Plastic Love 竹内まりや - Plastic Love"))
        assertNull(MetadataParsers.beforeItInJapanese("Plastic Love 竹内まりや feat. Mari - プラスティック・ラブ"))
        assertNull(MetadataParsers.beforeItInJapanese("Plastic Love - プラスティック・ラブ"))
        // A dot apart from the names is no word of theirs.
        assertEquals("Plastic Love", MetadataParsers.beforeItInJapanese("Plastic Love 竹内 ・ まりや - プラスティック・ラブ"))
        assertNull(MetadataParsers.beforeItInJapanese("Plastic Love"))
    }

    private fun lockup(fields: String, type: String = "LOCKUP_CONTENT_TYPE_VIDEO") = """{"lockupViewModel":{"contentType":"$type",$fields}}"""

    @Test
    fun youTubePlaylistPagesListTheirVideosWhateverPartsTheyLackAndIgnoreOtherLockups() {
        fun page(data: String?, title: String? = "Mix") = og(title) + (data?.let { """<script>var ytInitialData = $it;</script>""" } ?: "")
        fun title(text: String) = """"title":{"content":"$text"}"""
        fun metadata(inside: String) = """"metadata":{"lockupMetadataViewModel":{${title("Song")}$inside}}"""
        val lockups = listOf(
            // The channel is read from deep inside; any part of it missing leaves the video without one.
            lockup(metadata("")),
            lockup(metadata(""","metadata":{}""")),
            lockup(metadata(""","metadata":{"contentMetadataViewModel":{}}""")),
            lockup(metadata(""","metadata":{"contentMetadataViewModel":{"metadataRows":[]}}""")),
            lockup(metadata(""","metadata":{"contentMetadataViewModel":{"metadataRows":[{}]}}""")),
            lockup(metadata(""","metadata":{"contentMetadataViewModel":{"metadataRows":[{"metadataParts":[]}]}}""")),
            lockup(metadata(""","metadata":{"contentMetadataViewModel":{"metadataRows":[{"metadataParts":[{}]}]}}""")),
            lockup(metadata(""","metadata":{"contentMetadataViewModel":{"metadataRows":[{"metadataParts":[{"text":{}}]}]}}"""), "LOCKUP_CONTENT_TYPE_VIDEO"),
            // No title, no song; not a video, not looked into.
            lockup("\"metadata\":{}"), lockup("\"contentId\":\"x\""), lockup(metadata(""), "LOCKUP_CONTENT_TYPE_PLAYLIST")
        )
        val videos = checkNotNull(MetadataParsers.youtubePlaylist(page("""{"items":[${lockups.joinToString(",")},5]}"""))) { "Expected MetadataParsers.youtubePlaylist(page(\"\"\"{\"items\":[\${lockups.joinToString(\",\")},5]}\"\"\")) to be non-null" }.tracks
        assertEquals(List(8) { MusicMetadata("Song", "") }, videos)
        // With an id, a video has its picture and link.
        val withId = checkNotNull(MetadataParsers.youtubePlaylist(page("""{"items":[${lockup("\"contentId\":\"abc\"," + metadata(""))}]}"""))) { "Expected MetadataParsers.youtubePlaylist(page(\"\"\"{\"items\":[\${lockup(\"\\\"contentId\\\":\\\"abc\\\",\" + metadata(\"\"... to be non-null" }.tracks.single()
        assertEquals("https://www.youtube.com/watch?v=abc", withId.url)
        assertEquals("https://i.ytimg.com/vi/abc/mqdefault.jpg", withId.artworkUrl)
        // No title for the playlist, or nothing in its data to read, still gives what's there.
        assertNull(MetadataParsers.youtubePlaylist(page(null, title = null)))
        assertNull(MetadataParsers.youtubePlaylist(page(null, title = " ")))
        assertEquals(emptyList<MusicMetadata>(), checkNotNull(MetadataParsers.youtubePlaylist(page(null))) { "Expected MetadataParsers.youtubePlaylist(page(null)) to be non-null" }.tracks)
        assertEquals(emptyList<MusicMetadata>(), checkNotNull(MetadataParsers.youtubePlaylist(page("{"))) { "Expected MetadataParsers.youtubePlaylist(page(\"{\")) to be non-null" }.tracks)
    }

    @Test
    fun appleLookupsAndPlaylistsWithLessThanTheyShouldStillAnswerOrNot() {
        assertNull(MetadataParsers.appleMusic(json("{}"), ItemType.TRACK))
        assertNull(MetadataParsers.appleMusic(json("""{"results":[]}"""), ItemType.TRACK))
        // An album's songs are the track results after it; anything else there is left out.
        val track = "https://music.apple.com/us/song/456"
        val album = json("""{"results":[{"collectionName":"Album - EP","artistName":"Band"},5,{"wrapperType":"collection"},{"wrapperType":"track","trackName":""},
            {"wrapperType":"track","trackName":"One","artistName":"Band","trackViewUrl":"$track","trackTimeMillis":71461}]}""")
        assertEquals(listOf(MusicMetadata("One", "Band", url = track, lengthMs = 71_461, album = "Album - EP")), checkNotNull(MetadataParsers.appleMusic(album, ItemType.ALBUM)).tracks)
        // A playlist is named by its page.
        fun playlist(data: String?, title: String? = "Mix on Apple Music") =
            og(title) + (data?.let { """<script type="application/json" id="serialized-server-data">$it</script>""" } ?: "")
        assertNull(MetadataParsers.applePlaylist(playlist(null, title = null)))
        assertNull(MetadataParsers.applePlaylist(playlist(null, title = "   ")))
        assertEquals(emptyList<MusicMetadata>(), checkNotNull(MetadataParsers.applePlaylist(playlist(null))) { "Expected MetadataParsers.applePlaylist(playlist(null)) to be non-null" }.tracks)
        assertEquals(emptyList<MusicMetadata>(), checkNotNull(MetadataParsers.applePlaylist(playlist("{"))) { "Expected MetadataParsers.applePlaylist(playlist(\"{\")) to be non-null" }.tracks)
        fun song(title: String, artwork: String) = """{"title":"$title","artistName":"Band","contentDescriptor":{"kind":"song"}$artwork}"""
        val songs = checkNotNull(MetadataParsers.applePlaylist(
            playlist(
                """[${song("A", "")},${song("B", ""","artwork":{}""")},${song("C", ""","artwork":{"dictionary":{}}""")},${song("D", ""","artwork":{"dictionary":{"url":""}}""")},
                ${song("E", ""","artwork":{"dictionary":{"url":"https://img/{w}x{h}bb.{f}"}}""")},${song("", "")},{"title":"Not a song"},7]"""
            )
        )) { "Expected MetadataParsers.applePlaylist( playlist( \"\"\"[\${song(\"A\", \"\")},\${song(\"B\", \"\"\",\"artwork\":{}\"\"\")},\$... to be non-null" }.tracks
        assertEquals(listOf("A", "B", "C", "D", "E"), songs.map { it.title })
        assertEquals(listOf(null, null, null, null, "https://img/300x300bb.jpg"), songs.map { it.artworkUrl })
    }

    @Test
    fun aSpotifySongPageWithoutItsDescriptionLeavesTheKindToThePagesData() {
        val id = "3n3Ppam7vgaVa1iaRUc9Lp"
        val url = "https://open.spotify.com/track/$id"
        fun page(kind: String?, track: String = id) = FakeSpotify.trackPage("Mr. Brightside", null) + kind?.let {
            val state = """{"entities":{"items":{"spotify:track:$track":{"mediaType":"$it"}}}}"""
            """<script id="initialState" type="text/plain">${Base64.getEncoder().encodeToString(state.toByteArray())}</script>"""
        }.orEmpty()
        val song = MetadataParsers.spotifyTrack(page(null), id, url)
        assertEquals(MusicMetadata("Mr. Brightside", "", url = url), song?.song)
        assertNull(song?.video)
        assertNull(checkNotNull(MetadataParsers.spotifyTrack(page("AUDIO", "other"), id, url)).video)
        assertNull(checkNotNull(MetadataParsers.spotifyTrack(page("UNKNOWN"), id, url)).video)
        assertEquals(true, MetadataParsers.spotifyTrack(page("VIDEO"), id, url)?.video)
        assertEquals(false, MetadataParsers.spotifyTrack(page("AUDIO"), id, url)?.video)
    }

    @Test
    fun spotifyEmbedPagesWithoutTheirSongListGiveNone() {
        fun page(data: String) = """<script id="__NEXT_DATA__" type="application/json">$data</script>"""
        assertEquals(emptyList<MusicMetadata>(), MetadataParsers.spotifyEmbedTracks("<html></html>"))
        val path = listOf("props", "pageProps", "state", "data", "entity")
        for (depth in 0..path.size) {
            val partial = path.take(depth).foldRight("{}") { key, inner -> """{"$key":$inner}""" }
            assertEquals(partial, emptyList<MusicMetadata>(), MetadataParsers.spotifyEmbedTracks(page(partial)))
        }
        val tracks = """[5,{"title":""},{"title":"One","subtitle":"Band","uri":"spotify:track:1","duration":"1234"}]"""
        val entity = path.foldRight("""{"trackList":$tracks}""") { key, inner -> """{"$key":$inner}""" }
        assertEquals(listOf(MusicMetadata("One", "Band", url = "https://open.spotify.com/track/1", lengthMs = 1234)), MetadataParsers.spotifyEmbedTracks(page(entity)))
    }

    @Test
    fun deezerAnswersWithLessThanTheyShouldStillGiveTheirNameAndCover() {
        // Without a cover of its own, the album's.
        assertEquals("https://c/album", checkNotNull(MetadataParsers.deezer(json("""{"title":"Song","album":{"cover_big":"https://c/album"}}"""), ItemType.TRACK)) { "Expected MetadataParsers.deezer(json(\"\"\"{\"title\":\"Song\",\"album\":{\"cover_big\":\"https://c/album\"}}\"\"\"), Item... to be non-null" }.artworkUrl)
        assertNull(checkNotNull(MetadataParsers.deezer(json("""{"title":"Song","album":{}}"""), ItemType.TRACK)) { "Expected MetadataParsers.deezer(json(\"\"\"{\"title\":\"Song\",\"album\":{}}\"\"\"), ItemType.TRACK) to be non-null" }.artworkUrl)
        assertEquals("https://c/own", checkNotNull(MetadataParsers.deezer(json("""{"title":"Album","cover_big":"https://c/own","picture_big":"https://c/picture"}"""), ItemType.ALBUM)) { "Expected MetadataParsers.deezer(json(\"\"\"{\"title\":\"Album\",\"cover_big\":\"https://c/own\",\"picture_big\":\"https:... to be non-null" }.artworkUrl)
        assertEquals("https://c/picture", checkNotNull(MetadataParsers.deezer(json("""{"name":"Band","picture_big":"https://c/picture"}"""), ItemType.ARTIST)) { "Expected MetadataParsers.deezer(json(\"\"\"{\"name\":\"Band\",\"picture_big\":\"https://c/picture\"}\"\"\"), ItemType.AR... to be non-null" }.artworkUrl)
        // The list of songs may be missing, or empty of anything with a name.
        assertEquals(emptyList<MusicMetadata>(), checkNotNull(MetadataParsers.deezer(json("""{"title":"Mix","tracks":{}}"""), ItemType.PLAYLIST)) { "Expected MetadataParsers.deezer(json(\"\"\"{\"title\":\"Mix\",\"tracks\":{}}\"\"\"), ItemType.PLAYLIST) to be non-null" }.tracks)
        val tracks = """[5,{"title":""},{"title":"A","artist":{"name":"Band"},"album":{"cover_medium":"https://c/a"}},{"title":"B"},{"title":"C","album":{}},{"title":"D","album":{"cover_medium":""}}]"""
        val listed = checkNotNull(MetadataParsers.deezer(json("""{"title":"Mix","tracks":{"data":$tracks}}"""), ItemType.PLAYLIST)) { "Expected MetadataParsers.deezer(json(\"\"\"{\"title\":\"Mix\",\"tracks\":{\"data\":\$tracks}}\"\"\"), ItemType.PLAYLIST) to be non-null" }.tracks
        assertEquals(listOf("A", "B", "C", "D"), listed.map { it.title })
        assertEquals(listOf("Band", "", "", ""), listed.map { it.artist })
        assertEquals(listOf("https://c/a", null, null, null), listed.map { it.artworkUrl })
    }

    @Test
    fun applePlaylistsKeepTrackLinksAndTheLinkedAlbum() {
        val track = "https://music.apple.com/us/album/instrumentals/123?i=456"
        val data = """{"title":"One","artistName":"Band","duration":71461,"contentDescriptor":{"kind":"song","url":"$track"},
            "tertiaryLinks":[{"title":"Unrelated Link"},{"title":"Album (Instrumentals)","segue":{"destination":{"contentDescriptor":{"kind":"album"}}}}]}"""
        val page = og("Mix on Apple Music") + """<script type="application/json" id="serialized-server-data">$data</script>"""
        assertEquals(
            MusicMetadata("One", "Band", url = track, lengthMs = 71_461, album = "Album (Instrumentals)"),
            MetadataParsers.applePlaylist(page)?.tracks?.single()
        )
    }

    @Test
    fun deezerPlaylistRowsKeepEachEditionAndLeaveInvalidFlagsUnknown() {
        val tracks = """[
            {"title":"Song","explicit_lyrics":false},
            {"title":"Song","explicit_lyrics":true},
            {"title":"Other","explicit_lyrics":"no"},
            {"title":"Last"}
        ]"""
        val playlist = MetadataParsers.deezer(json("""{"title":"Mix","tracks":{"data":$tracks}}"""), ItemType.PLAYLIST)
        assertEquals(listOf(false, true, null, null), playlist?.tracks?.map { it.explicit })
    }

    @Test
    fun deezerPlaylistRowsKeepAnInstrumentalAlbumOnlyWhenItsNameSaysSo() {
        val tracks = """[{"title":"A","link":"https://www.deezer.com/track/456","album":{"title":"Album (Instrumentals)"}},{"title":"B","album":{"title":"Album"}},{"title":"C"}]"""
        val listed = checkNotNull(MetadataParsers.deezer(json("""{"title":"Mix","tracks":{"data":$tracks}}"""), ItemType.PLAYLIST)).tracks
        assertEquals(listOf("Album (Instrumentals)", null, null), listed.map { it.instrumentalAlbum })
        assertEquals("https://www.deezer.com/track/456", listed.first().url)
    }

    @Test
    fun tidalSoundCloudAndBandcampPagesLackingPartsGiveWhatIsThere() {
        assertNull(MetadataParsers.tidal("<html></html>", ItemType.TRACK))
        assertNull(MetadataParsers.tidal("<title>  on TIDAL</title>", ItemType.TRACK))
        // An author who isn't the one the title says is not split from it.
        assertEquals(MusicMetadata("Song by Somebody", "Band", ItemType.TRACK, "https://c/x"), MetadataParsers.soundCloud(json("""{"title":"Song by Somebody","author_name":"Band","thumbnail_url":"https://c/x"}"""), ItemType.TRACK))
        assertEquals(MusicMetadata("Song", "", ItemType.TRACK), MetadataParsers.soundCloud(json("""{"title":"Song"}"""), ItemType.TRACK))
        assertEquals(MusicMetadata("Song", "", ItemType.ARTIST), MetadataParsers.soundCloud(json("""{"title":"Song"}"""), ItemType.ARTIST))
        // Bandcamp
        assertNull(MetadataParsers.bandcamp("<html></html>", ItemType.ALBUM))
        assertNull(MetadataParsers.bandcamp(og(" "), ItemType.ALBUM))
        fun album(data: String?, image: String = "") = og("Volume Alpha, by C418") + image + (data?.let { """<script type="application/ld+json" id="x">$it</script>""" } ?: "")
        assertNull(checkNotNull(MetadataParsers.bandcamp(album(null, """<meta property="og:image" content=" ">"""), ItemType.ALBUM)) { "Expected MetadataParsers.bandcamp(album(null, \"\"\"<meta property=\"og:image\" content=\" \">\"\"\"), ItemType.ALBUM) to be non-null" }.artworkUrl)
        assertEquals(emptyList<MusicMetadata>(), checkNotNull(MetadataParsers.bandcamp(album(null), ItemType.ALBUM)) { "Expected MetadataParsers.bandcamp(album(null), ItemType.ALBUM) to be non-null" }.tracks)
        assertEquals(emptyList<MusicMetadata>(), checkNotNull(MetadataParsers.bandcamp(album("not json"), ItemType.ALBUM)) { "Expected MetadataParsers.bandcamp(album(\"not json\"), ItemType.ALBUM) to be non-null" }.tracks)
        assertEquals(emptyList<MusicMetadata>(), checkNotNull(MetadataParsers.bandcamp(album("""{"byArtist":{"name":"C418"}}"""), ItemType.ALBUM)) { "Expected MetadataParsers.bandcamp(album(\"\"\"{\"byArtist\":{\"name\":\"C418\"}}\"\"\"), ItemType.ALBUM) to be non-null" }.tracks)
        assertEquals(emptyList<MusicMetadata>(), checkNotNull(MetadataParsers.bandcamp(album("""{"track":{}}"""), ItemType.ALBUM)) { "Expected MetadataParsers.bandcamp(album(\"\"\"{\"track\":{}}\"\"\"), ItemType.ALBUM) to be non-null" }.tracks)
        val listed = checkNotNull(MetadataParsers.bandcamp(
            album("""{"track":{"itemListElement":[5,{},{"item":{}},{"item":{"name":""}},{"item":{"name":"Key"}}]}}"""), ItemType.ALBUM
        )) { "Expected MetadataParsers.bandcamp( album(\"\"\"{\"track\":{\"itemListElement\":[5,{},{\"item\":{}},{\"item\":{\"name\":... to be non-null" }.tracks
        assertEquals(listOf(MusicMetadata("Key", "")), listed)
    }

    @Test
    fun anAlbumNamesTheSongsThatFit() {
        // Each song's own two letters and the album's name are a sixteenth of what's kept of a list.
        val album = MusicMetadata("a".repeat(2 * 1024 * 1024 - 2), "Band", ItemType.ALBUM, tracks = List(17) { MusicMetadata("S", "B") })
        assertEquals(16, album.withItsNameOnSongs().tracks.size)
    }

    @Test
    fun withoutFileNumberStripsPaddedTrackDashOnlyWhenSpaced() {
        assertEquals("Song", MetadataParsers.withoutFileNumber("01 - Song"))
        assertEquals("Song", MetadataParsers.withoutFileNumber("01  -  Song"))
        assertEquals("-Song", MetadataParsers.withoutFileNumber("01 -Song"))
        assertEquals("-", MetadataParsers.withoutFileNumber("01 -"))
        assertEquals("A Song", MetadataParsers.withoutFileNumber("01 A Song"))
        assertEquals("- Song", MetadataParsers.withoutFileNumber("1. - Song"))
    }
}
