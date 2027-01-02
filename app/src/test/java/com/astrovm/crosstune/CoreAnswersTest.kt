package com.astrovm.crosstune

import java.io.File
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Holds the app to what the shared core in `core/` reads in the titles, credits and links the other tests name. Its own test,
 * `core/src/recorded.rs`, reads the same files, so neither changes alone: a change to how one is read goes in both, and in
 * the file, which a failing run writes as the app now reads it to `app/build/core-answers/`. A new text needs only a line
 * with it.
 */
@RunWith(RobolectricTestRunner::class)
class CoreAnswersTest {
    @Test
    fun `the app reads each title as the shared core does`() = compare("names", ::answers)

    @Test
    fun `the app reads each link as the shared core does`() = compare("links", ::links)

    @Test
    fun `the app reads each service's answer as the shared core does`() = compare("pages", ::pages)

    @Test
    fun `the app reads each text as the shared core's lookups are told`() = compare("readings") { text, _ ->
        val japanese = Readings.of(listOf(text), Script.JAPANESE).single()
        val pinyin = Readings.of(listOf(text), Script.CHINESE).single().romanized
        (listOf(escaped(text)) + listOf(japanese.typed, japanese.romanized, pinyin).map { cell(it, text) }).joinToString("\t")
    }

    @Test
    fun `the app writes each script in Latin letters as the shared core does`() = compare("latin") { text, _ ->
        fun said(script: Script) = cell(Readings.of(listOf(text), script).single().romanized.ifEmpty { null }, text)
        // How Japanese is read is in files of its own.
        val script = Readings.displayScriptOf(listOf(text)).takeIf { it != Script.JAPANESE }
        val own = script?.takeIf { it != Script.KOREAN }?.let(::said) ?: "-"
        listOf(escaped(text), script?.name?.lowercase() ?: "-", said(Script.KOREAN), own).joinToString("\t")
    }

    @Test
    fun `the app reads Japanese as the shared core does`() {
        compare("japanese") { text, _ -> japanese(text) }
        TestUniDic.reading { compare("japanese-unidic") { text, _ -> japanese(text) } }
    }

    private fun japanese(text: String): String {
        val read = Readings.of(listOf(text), Script.JAPANESE).single()
        val parts = read.parts.map { part -> part.text + part.reading?.let { "\u001e$it" }.orEmpty() }
        return listOf(escaped(text), list(parts), cell(read.romanized, text), cell(read.typed, text)).joinToString("\t")
    }

    @Test
    fun `the app names each reader's language as the shared core does`() = compare("languages") { tag, _ ->
        val target = Translator.languageOf(Locale.forLanguageTag(tag))
        "$tag\t$target\t${AppLanguage.untranslatedTag(target)}"
    }

    @Test
    fun `the app reads each sheet of words as the shared core does`() = compare("sheets", ::sheets)

    /** Reads each text of a file with the one after it, and holds what's read to what the file keeps. */
    private fun compare(name: String, answers: (String, String) -> String) {
        val recorded = GZIPInputStream(File("../core/tests/answers/$name.tsv.gz").inputStream()).bufferedReader().use { it.readText() }
        val lines = recorded.removeSuffix("\n").split("\n")
        val texts = lines.drop(1).map { unescaped(it.substringBefore("\t")) }
        val read = texts.indices.toList().parallelStream().map { answers(texts[it], texts[(it + 1) % texts.size]) }.toList()
        if (read != lines.drop(1)) {
            val now = File("build/core-answers/$name.tsv.gz").apply { parentFile?.mkdirs() }
            GZIPOutputStream(now.outputStream()).bufferedWriter().use { file ->
                (listOf(lines.first()) + read).forEach { file.write(it + "\n") }
            }
        }
        val columns = lines.first().split("\t")
        val differ = read.zip(lines.drop(1)).flatMap { (app, core) ->
            columns.zip(app.split("\t").zip(core.split("\t"))).filter { (_, said) -> said.first != said.second }
                .map { (column, said) -> "$column of ${core.substringBefore("\t")}: the app reads ${said.first}, the core ${said.second}" }
        }
        assertEquals("", differ.take(20).joinToString("\n"))
        assertEquals(lines.drop(1), read)
    }

    private fun answers(text: String, next: String): String {
        val alone = MetadataParsers.youtubeVideo(text, "")
        val onChannel = MetadataParsers.youtubeVideo(text, "$next - Topic")
        val bare = SongNames.bareTitle(text)
        val lead = SongNames.leadArtist(text)
        val asked = listOf(
            SongNames.names(text, "", MusicMetadata(bare, "")),
            SongNames.names(text, "", MusicMetadata(bare, lead.orEmpty())),
            SongNames.names(text, lead.orEmpty(), MusicMetadata(alone?.title.orEmpty(), alone?.artist.orEmpty())),
            SongNames.names(text, next, MusicMetadata(next, text)),
            SongNames.wordsMatch(text, alone?.title.orEmpty()),
            SongNames.wordsMatch(text, bare),
            SongNames.same(text, bare),
            SongNames.sameArtist(text, lead.orEmpty()),
            SongNames.sameArtist(lead ?: next, text),
            SongNames.sameArtist(text, next),
            SongNames.compatibleArtists(text, SongNames.withoutGuests(text)),
            SongNames.soundsAlike(Readings.romaji(text), text)
        )
        return listOf(
            escaped(text),
            cell(SongNames.withoutEditionTag(text), text),
            cell(SongNames.withoutVideoTags(text), text),
            cell(SongNames.withoutGuests(text), text),
            cell(bare, text),
            cell(SongNames.normalize(text), text),
            list(SongNames.wordList(text)),
            list(SongNames.artists(text).sorted()),
            list(SongNames.artistNames(text)),
            cell(lead, text),
            cell(SongNames.firstArtist(text), text),
            cell(alone?.title, text),
            cell(alone?.artist, text),
            cell(onChannel?.title, text),
            cell(onChannel?.artist, text),
            cell(MetadataParsers.comparisonTitle(text), text),
            cell(MetadataParsers.withoutFileNumber(text), text),
            list(Takes.takesInTags(text, includeUnclearLive = false).map { it.name.lowercase().replace("_", "") }.sorted()),
            flag(MetadataParsers.noArtist(text)),
            cell(Readings.romaji(text), text),
            asked.joinToString("", transform = ::flag),
            cell(SongNames.asChinaWrites(text), text)
        ).plus(versions(text, next, bare, lead.orEmpty(), alone)).plus(players(text, next)).plus(takes(text, next)).plus(together(text, next))
            .plus(cell(SongNames.withoutFeaturing(text), text)).joinToString("\t")
    }

    /** Whether the text and the next one name the same, as titles, artists and credits. */
    private fun together(text: String, next: String): List<String> {
        val said = listOf(
            SongNames.same(text, next),
            SongNames.wordsMatch(text, next),
            SongNames.sameButSmallWords(text, next),
            SongNames.compatibleArtists(text, next),
            SongNames.sameVersion(text, next),
            SongNames.sameVersion(text, next, next),
            SongNames.wholeTitle(text, next),
            SongNames.wholeTitle(text, next, keepNotes = true),
            SongNames.saysAnotherVersion(text, next, "", includeLive = false),
            SongNames.releasesOfOneSong(MusicMetadata(text, ""), MusicMetadata(next, "")),
            SongNames.releasesOfOneSong(MusicMetadata("Song", text), MusicMetadata("Song (Live)", next)),
            SongNames.names(text, "", MusicMetadata(next, "")),
            SongNames.names(text, next, MusicMetadata(SongNames.bareTitle(text), next)),
            SongNames.names("$text - $next", "", MusicMetadata(next, text)),
            SongNames.soundsAlike(text, next),
            SongNames.leadInside(next, text),
            SongNames.sameVersion(text, next, text),
            SongNames.saysInstrumental(text, next),
            SongNames.names(text, "Other Band", MusicMetadata(SongNames.bareTitle(text), next)),
            SongNames.names(text, next, MusicMetadata(SongNames.bareTitle(text), "Other Band")),
            SongNames.names(text, next, MusicMetadata(SongNames.bareTitle(text), ""))
        )
        return listOf(said.joinToString("", transform = ::flag), cell(LabelTitles.initials(text, next), text))
    }

    /** What the names of a song say of its version, its cover and its stores. */
    private fun versions(text: String, next: String, bare: String, lead: String, alone: MusicMetadata?): List<String> {
        val cover = SongNames.coverOf(text)
        val said = listOf(
            SongNames.saysAnotherVersion(text, bare, ""),
            SongNames.saysAnotherVersion(text, next, lead),
            SongNames.saysAnotherVersion(text, bare, "", includeLive = false),
            SongNames.manySongs(MusicMetadata(text, "")),
            SongNames.manySongs(MusicMetadata(bare, next)),
            SongNames.sameButKanji(text, next),
            SongNames.sameVersion(text, bare),
            SongNames.sameVersion(bare, text),
            SongNames.sameVersion(text, bare, text),
            SongNames.sameVersion("$text (Remix)", "$bare Remix"),
            SongNames.saysInstrumental(text, ""),
            SongNames.saysInstrumental(text, lead),
            SongNames.saysInstrumental("$text (Instrumental)", next),
            SongNames.saysInstrumental("$text - Instrumental", lead),
            SongNames.sungAlong(text, ""),
            SongNames.sungAlong("", text),
            SongNames.albumOfInstrumentals(text),
            SongNames.couldMatchPart(text),
            SongNames.wholeTitle(text, bare),
            SongNames.wholeTitle(text, bare, keepNotes = true),
            SongNames.wholeTitle(text, alone?.title.orEmpty()),
            SongNames.sameButSmallWords(text, bare),
            SongNames.sameButSmallWords("$text de la", "$text the of"),
            SongNames.releasesOfOneSong(MusicMetadata(text, next), MusicMetadata(bare, "")),
            SongNames.leadInside(text, next)
        )
        return listOf(
            cell(cover?.title, text),
            cell(cover?.artist, text),
            list(SongNames.titleNames(text)),
            cell(SongNames.withGuests(bare, text), text),
            cell(SongNames.homeStore(text), text),
            list(SongNames.storesWriting(text).sorted()),
            said.joinToString("", transform = ::flag)
        )
    }

    /** What a player, a browser or a label's video says it plays by the text. */
    private fun players(text: String, next: String): List<String> {
        val parts = LabelTitles.parts(text)
        val songs = listOf(
            MetadataParsers.musicVideo(text, ""),
            MetadataParsers.musicVideo(text, next, byDash = false),
            MetadataParsers.playerSong(text, ""),
            MetadataParsers.playerSong(text, next),
            MetadataParsers.sessionSong(text, "<unknown>"),
            MetadataParsers.playerSong("♪", text),
            MetadataParsers.creditedSong(text)
        )
        val files = LabelTitles.videoFileNames(text)
        return songs.map { song -> cell(song?.let { "${it.title}\u001f${it.artist}\u001f${flag(it.unnamed)}" }, text) } + listOf(
            list(parts),
            cell(LabelTitles.withoutVideoNote(text), text),
            cell(files?.let { "${it.first}\u001f${it.second}" }, text),
            cell(LabelTitles.initials(text, text.substringBefore(" - ")), text),
            cell(LabelTitles.song(text), text),
            cell(LabelTitles.song(parts), text),
            listOf(Songless.namesNoSong(text, ""), Songless.namesNoSong(text, next), Songless.isCaption(next, text)).joinToString("", transform = ::flag)
        )
    }

    /** What the text says of a recording's take, as a title, an album or a link. */
    private fun takes(text: String, next: String): List<String> {
        fun named(takes: Collection<Takes.Take>) = list(takes.map { it.name.lowercase().replace("_", "") }.sorted())
        val said = listOf(
            Takes.saysLive(text),
            Takes.namesOnlyLive(text),
            Takes.saysLiveOnAlbum(text),
            Takes.liveAtEnd(text),
            Takes.saysAnotherVersionBesidesLive(text),
            Takes.saysAnotherVersionThanLive(text),
            Takes.namesUnpluggedShow(text, ""),
            Takes.namesUnpluggedShow("$next: $text", next),
            Takes.namesDisco(text),
            Takes.requestsDisco(text)
        )
        return listOf(
            named(listOfNotNull(Takes.saysAnotherTake(text))),
            named(Takes.takesInTags(text, listOf(text, next, "Live Crew"))),
            named(Takes.albumVersions(text)),
            named(Takes.looseTakes(text)),
            list(Takes.videoRecordingNotes(text).sorted()),
            cell(Takes.withoutDiscoNote(text), text),
            said.joinToString("", transform = ::flag)
        )
    }

    /** What the text links to, and the links made for it. */
    private fun links(text: String, next: String): String {
        val read = MusicLinks.parse(text)
        val link = (read as? LinkInput.Link)?.link
        val other = when (read) {
            is LinkInput.ShortLink -> listOf("short", read.url)
            is LinkInput.ShazamTrack -> listOf("shazam", read.key)
            is LinkInput.RecognizedSong -> listOf("song", read.url, read.metadata.title, read.metadata.artist)
            else -> null
        }
        val onYouTube = listOf(MusicService.YOUTUBE_MUSIC, MusicService.YOUTUBE, MusicService.SPOTIFY)
            .map { link?.youtubeVideoOn(it) ?: link?.youtubePlaylistOn(it) ?: "-" }
        val byName = listOf(MusicMetadata(text, ""), MusicMetadata(text, next), MusicMetadata(text, next, lengthMs = 413_000))
        return listOf(
            escaped(text),
            cell(link?.let(::parts)?.joinToString("\u001f"), text),
            cell(other?.joinToString("\u001f"), text),
            cell(MusicLinks.serviceFor(text)?.name, text),
            cell(MusicLinks.linkFor(text)?.url, text),
            cell(MusicLinks.extractFirstUrl(text), text),
            cell(MusicLinks.fromPage(text)?.url, text),
            list(onYouTube),
            list(MusicService.entries.map { it.searchUrl(text) }),
            cell(searchQuery(MusicMetadata(text, next)), text),
            list(byName.map { MusicLinks.recognizedSong(it).url }),
            flag(MusicLinks.looksLikeALink(text))
        ).joinToString("\t")
    }

    private fun parts(link: MusicLink) =
        listOf(link.service?.name, link.type.name, link.id, link.url, link.region, link.frontendUrl, link.frontend?.name).map { it ?: "-" }

    /** What each service's reader makes of the text, as its page or its API's answer, whichever service it's from. */
    private fun pages(text: String, next: String): String {
        val json = answeredOr(null) { JSONTokener(text).nextValue() as? JSONObject }?.takeIf { text.trimStart().startsWith("{") }
        val id = text.substringAfter("\"videoId\"", "").substringAfter("\"").substringBefore("\"")
        fun page(vararg types: ItemType, read: (ItemType) -> MusicMetadata?) = list(types.map { song(answeredOr(null) { read(it) }) })
        fun answer(vararg types: ItemType, read: (JSONObject, ItemType) -> MusicMetadata?) = page(*types) { type -> json?.let { read(it, type) } }
        val spotify = MetadataParsers.spotifyTrack(text, "4cOdK2wGLETKBW3PvgPWqT", "url")
        val count = MetadataParsers.spotifyAlbumSongs(text)
        val spotifyList = answeredOr(null) { MetadataParsers.spotifyTrackList(text) }
        val explicit = listOf(count, spotifyList?.size).map { answeredOr(null) { MetadataParsers.spotifyEmbedExplicit(text, it) } }
        val album = MusicMetadata("Album", "Miles Davis", artworkUrl = "cover")
        val musicians = Presto.musicians(next.take(200)) + listOf("Miles Davis", "Johann Sebastian Bach", "Eddie van Halen", "Al Di Meola", "Jean-Pierre Rampal", "T. Swift")
        return listOf(
            escaped(text),
            page(*ItemType.entries.toTypedArray()) { MetadataParsers.spotify(text, it) },
            list(listOf(song(spotify?.song), "${spotify?.video}")),
            list(listOf("${spotifyList?.size}") + spotifyList.orEmpty().map(::song)),
            list((listOf(count) + explicit).map { "$it" }),
            list(MetadataParsers.spotifyCovers(text).map { "${it.key} ${it.value}" }.sorted()),
            answer(ItemType.TRACK) { json, _ -> MetadataParsers.youtube(json) },
            answer(ItemType.TRACK, ItemType.ALBUM, ItemType.ARTIST) { json, type ->
                if (type == ItemType.TRACK) MetadataParsers.youtubeMusicVideo(json, id) else MetadataParsers.youtubeMusicPage(json, type)
            },
            page(ItemType.PLAYLIST) { MetadataParsers.youtubePlaylist(text) },
            answer(ItemType.TRACK, ItemType.ALBUM, ItemType.ARTIST, read = MetadataParsers::appleMusic),
            page(ItemType.PLAYLIST) { MetadataParsers.applePlaylist(text) },
            answer(*ItemType.entries.toTypedArray(), read = MetadataParsers::deezer),
            cell(json?.let(MetadataParsers::deezerError)?.name, text),
            answer(ItemType.TRACK, ItemType.PLAYLIST, read = MetadataParsers::audiomack),
            page(ItemType.TRACK, ItemType.ARTIST) { MetadataParsers.tidal(text, it) },
            answer(ItemType.TRACK, ItemType.ARTIST, read = MetadataParsers::soundCloud),
            page(ItemType.TRACK, ItemType.ALBUM) { MetadataParsers.bandcamp(text, it) },
            list(listOf(json?.let(ServiceApis::tidalTrack), json?.let(ServiceApis::soundCloudTrack), json?.let { ServiceApis.audiomackTrack(it, "up", "cover") }).map(::song)),
            list((listOf(json?.let(Presto::album)) + json?.let { Presto.tracks(it, album) }.orEmpty()).map(::song)),
            list(musicians.map { song(Presto.song(text, listOf(it), next.take(20))) }),
            cell(MetadataParsers.decodeEntities(text), text)
        ).joinToString("\t")
    }

    /** All that's known of a song, its list's songs after it. */
    private fun song(song: MusicMetadata?): String {
        if (song == null) return "-"
        val known = listOf(
            song.title, song.artist, song.type.name, song.artworkUrl, song.url, song.trackCount, song.lengthMs, song.album, song.explicit, song.isrc,
            song.upc, song.releaseType, song.instrumentalAlbum
        )
        return known.joinToString("\u001d") { it?.toString() ?: "-" } + song.tracks.joinToString("") { "\u001e${song(it)}" }
    }

    /**
     * What's read in a song's words as the places that have them send them, timed or not, or in the page that has them, and
     * what they become timed by themselves, two lines sung as one, and with the words after them.
     */
    private fun sheets(text: String, next: String): String {
        val timed = SyncedLyrics.parse(text)
        val byWord = SyncedLyrics.parseWordByWord(text)
        val other = SyncedLyrics.parse(next)
        val best = byWord.ifEmpty { timed }
        val lines = best.map { it.text }.ifEmpty { text.lines() }
        val pairs = lines.chunked(2).map { it.joinToString(" ") }
        val song = MusicMetadata(lines.first(), lines.getOrElse(1) { "" }, lengthMs = best.lastOrNull()?.timeMs, album = "${lines.last()} (Instrumentals)", url = text)
        fun cleaned(words: String, source: String, vararg copies: String): String = LyricsFinder.cleaned(
            LyricsFinder.Lyrics.Found(words, best, source = source), song, copies.map { LyricsFinder.Lyrics.Found(it) }
        ).let { list(listOf(it.words) + sheet(it.lines)) }
        fun capitals(words: String) = words.map(Char::uppercaseChar).joinToString("")
        fun sounds(lines: List<String>) = lines.map(BorrowedTimings::sound)
        val shouted = LyricsFinder.Lyrics.Found(capitals(lines.joinToString("\n")), best.map { line -> line.copy(text = capitals(line.text), words = line.words.map { it.copy(text = capitals(it.text)) }) })
        val spaceless = lines.mapIndexed { index, line -> if (index % 2 == 0) line.replace(" ", "") else line }.joinToString("\n")
        val points = best.zip(other).fold(emptyList<SyncPoint>()) { points, (line, heard) -> LyricsSync.with(points, SyncPoint(line.timeMs, heard.timeMs)) }
        val places = best.flatMap { line -> listOf(line.timeMs, line.endMs ?: line.timeMs, line.timeMs + 700) }
        val changes = SyncedLyrics.changes(best, byEar = false)
        val last = other.lastOrNull()?.timeMs
        val said = listOf(
            SyncedLyrics.rushed(best), TimingEvidence.usable(best, null), TimingEvidence.usable(best, last), inCapitals(text), needsSentenceCase(text),
            readAsGbk(text), RecordingKey.localFile(song), RecordingKey.localFile(MusicMetadata("", "", recordingId = "app:$text")),
            RecordingKey.sameAlbum(text, next), BorrowedTimings.agrees(best, other), BorrowedTimings.agrees(best, other, 1_500)
        )
        return listOf(
            escaped(text),
            list(sheet(timed)),
            list(sheet(byWord)),
            list(sheet(SyncedLyrics.withPauses(best))),
            said.joinToString("", transform = ::flag),
            cell(romanizedScript(text)?.name, text),
            cell(Readings.scriptOf(text.lines())?.name, text),
            cell(Readings.romaja(text), text),
            cell(text.lines().joinToString("\n", transform = Readings::asJapanWrites), text),
            cell(BorrowedTimings.sound(text), text),
            cell(text.lines().joinToString("\n", transform = ::mended), text),
            cell(text.lines().joinToString("\n") { inSentenceCase(it, hasDotlessI(text)) }, text),
            cell(caseEvidence(text), text),
            cell(LyricCase(listOf(text, next)).apply(text.map(Char::lowercaseChar).joinToString("")), text),
            cell(LyricSpacing(listOf(text, "$text\n", spaceless)).apply(spaceless), text),
            cleaned(lines.joinToString("\n"), "lrclib", next),
            cleaned(lines.joinToString("\n"), "netease"),
            LyricsFinder.cleaned(shouted, song, listOf(LyricsFinder.Lyrics.Found(text))).let { list(listOf(it.words) + sheet(it.lines)) },
            list(sheet(BorrowedTimings.retime(pairs, sounds(pairs), best, sounds(lines)).orEmpty())),
            list(sheet(BorrowedTimings.retime(lines, sounds(lines), other, sounds(other.map { it.text })).orEmpty())),
            list(sheet(BorrowedTimings.matchingLines(lines.flatMap { line -> line.split(", ") }, best).orEmpty())),
            cell(wordsFingerprint(best), text),
            list(points.map { "${it.lineMs} ${it.songMs}" }),
            list(sheet(LyricsSync.adjust(best, points))),
            list(sheet(LyricsSync.adjust(best, points, 1.02, last, best.lastOrNull()?.timeMs?.plus(9_000)))),
            list(changes.map { "$it" }),
            list(places.map { "${SyncedLyrics.indexAt(best, it, byEar = false)} ${SyncedLyrics.nextAfter(changes, it)} ${best.sumOf { line -> SyncedLyrics.wordsSungBy(line.words, it) }}" }),
            cell(RecordingKey.ofWords(song), text),
            cell(RecordingKey.youTubeId(song), text),
            cell(ChordFinder.unescape(text), text),
            cell(LyricsFinder.letrasOriginal(text), text),
            cell(LyricsFinder.withoutLetrasAds(text), text),
            cell(LyricsFinder.withoutGeniusNotWords(text), text),
            list(LyricsFinder.geniusBoxes(text).toList())
        ).joinToString("\t")
    }

    private fun sheet(lines: List<LyricLine>) = lines.map { line ->
        listOf(line.timeMs, line.endMs ?: "-", line.text, line.words.joinToString("|") { "${it.timeMs} ${it.text}" }).joinToString("|")
    }

    private fun flag(answer: Boolean) = if (answer) "1" else "0"

    private fun list(answers: List<String>) = answers.joinToString("\u001f", transform = ::escaped)

    /** One answer as the file writes it: "=" is the text itself, and `\-` is none. */
    private fun cell(answer: String?, text: String): String = when (answer) {
        null -> "\\-"
        text -> "="
        "=" -> "\\="
        else -> escaped(answer)
    }

    private fun escaped(text: String) = text.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r")

    private fun unescaped(written: String): String = buildString {
        var at = 0
        while (at < written.length) {
            if (written[at] != '\\') {
                append(written[at++])
                continue
            }
            append(when (val named = written[at + 1]) { 't' -> '\t' 'n' -> '\n' 'r' -> '\r' else -> named })
            at += 2
        }
    }
}
