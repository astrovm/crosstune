import contextlib
import hashlib
import io
import json
import os
import sys
import tempfile
import unittest
from unittest.mock import call, patch

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import collect
import replay

# Lemon, as Apple's US store names it, and Japan's; with rows YouTube Music gave for "Lemon 米津玄師" (issue #1103).
LEMON = {"id": 1, "title": "Lemon", "artist": "Kenshi Yonezu",
         "native": [{"store": "JP", "trackId": 1, "title": "Lemon", "artist": "米津玄師", "album": "Lemon - Single"}]}
SONG = {"id": "3NNhrqHZqlI", "name": "Lemon", "details": ["Kenshi Yonezu", "Lemon", "4:17"]}
OWN_VIDEO = {"id": "SX_ViT4Ra7k", "name": "Lemon", "details": ["Kenshi Yonezu", "1B views", "4:35"]}
LYRICS_VIDEO = {"id": "Kl5G4bAwpOg", "name": "Lemon - 米津玄師｜歌詞あり", "details": ["J -KARAOKE", "3.7M views", "4:20"]}


class RightIdsTest(unittest.TestCase):
    def test_fan_videos_of_bay_city_match_the_measured_album_recording_only(self):
        # The single is inside the 45-second video window, as are a cover and an edit.
        album = {"id": 74904069, "artist": "Junko Yagami", "title": "Bay City", "album": "Full Moon", "lengthMs": 281200, "native": []}

        def upload(key, seconds):
            return {"id": key, "name": "Junko Yagami - Bay City", "details": ["Channel", "20K views"], "lengthMs": seconds * 1000}

        heard = [upload("HNfnjWbO4ds", 275), upload("eZwanyo4FH0", 275), upload("r7a2yhj1ISc", 282)]
        other = [upload("N48aTRxBspc", 251), upload("cduAOp259J4", 250), upload("kybvFQMnAb8", 278), upload("vP76Cp1apF8", 250)]
        self.assertEqual([v["id"] for v in heard], replay.right_ids(album, [], heard + other))
        self.assertEqual([], replay.right_ids(album, [], other))
        # A different Apple track and a new upload still go through the ordinary checks.
        single = dict(album, id=260770646, album="Bay City", lengthMs=250373)
        self.assertEqual(["N48aTRxBspc", "cduAOp259J4"], replay.right_ids(single, [], other[:2]))
        self.assertEqual(["another"], replay.right_ids(album, [], [upload("another", 281)]))

    def test_the_original_recording_and_two_later_releases_can_all_fit_the_length(self):
        # The Apple preview matches the 3:47 recording. Both shorter rows play the same other recording.
        song = {"id": 351093762, "artist": "Lee Sun Hee", "title": "Girl's Attempt", "lengthMs": 226855,
                "native": [{"store": "JP", "trackId": 351093762, "artist": "イ・ソニ", "title": "乙女の祈り"}]}
        original = {"id": "bkvbqmto70g", "name": "소녀의 기도", "details": ["이선희", "이선희 골든", "3:47"], "lengthMs": 227000}
        others = [
            {"id": "SsAFS8_5-2E", "name": "A girl's prayer (소녀의 기도)", "details": ["Lee Sun Hee", "Destiny", "3:45"], "lengthMs": 225000},
            {"id": "Y8GaG8VS1mY", "name": "A girl's pray (소녀의 기도)", "details": ["Lee Sun Hee", "Love", "3:44"], "lengthMs": 224000},
        ]
        self.assertEqual(["bkvbqmto70g"], replay.right_ids(song, others + [original], []))
        self.assertEqual([], replay.right_ids(song, others, []))
        self.assertEqual([], replay.right_ids(dict(song, id=7), [original], []))
        self.assertEqual([], replay.right_ids(song, [dict(original, id="another")], []))

    def test_an_article_on_a_known_band_needs_no_confirming_row(self):
        self.assertEqual("The AC/DC", replay.whole_credit("The AC/DC", []))
        self.assertEqual(set(), replay.credited("!!!"))
        self.assertEqual(set(), replay.credited("!!!", "Jade/Tree"))

    def test_only_the_whole_band_owns_its_video_when_a_guest_is_named_on_one_side(self):
        # An unknown band only becomes one name when the result confirms it.
        band = "Jade/Tree"
        with_guest = "Jade/Tree feat. Guest"
        video = {"id": "video", "name": "Song", "details": ["Tree", "1K views", "3:00"]}
        for source, credit in ((with_guest, band), (band, with_guest)):
            with self.subTest(source=source):
                song = {"title": "Song", "artist": source, "native": []}
                row = {"id": "row", "name": "Song", "details": [credit, "Album", "3:00"]}
                self.assertEqual(["row"], replay.right_ids(song, [row], [video]))
                own = dict(video, details=[band, "1K views", "3:00"])
                self.assertEqual(["row", "video"], replay.right_ids(song, [row], [own]))

    def test_wide_and_narrow_credits_match_whole_and_as_a_list(self):
        song = {"title": "Song", "artist": "ＡＣ／ＤＣ", "native": []}
        row = {"id": "row", "name": "Song", "details": ["AC/DC", "Studio", "4:00"]}
        self.assertEqual(["row"], replay.right_ids(song, [row], []))
        self.assertEqual(["row"], replay.right_ids(dict(song, id=7, artist="Other", native=[dict(song, store="JP", trackId=7)]), [row], []))
        self.assertEqual(["row"], replay.right_ids(dict(song, artist="Ａ／Ｂ"), [dict(row, details=["B", "Studio", "4:00"])], []))

    def test_an_album_can_name_the_rows_recording_even_when_the_title_does_not(self):
        song = {"title": "Song", "artist": "Artist", "album": "Studio", "native": []}
        studio = {"id": "studio", "name": "Song", "details": ["Artist", "Studio", "4:00"]}
        live = dict(studio, id="live", details=["Artist", "Live at Budokan", "4:00"])
        karaoke = dict(studio, id="karaoke", details=["Artist", "Karaoke Classics", "4:00"])
        mixed = dict(studio, id="mixed", details=["Artist", "Live at Budokan (Karaoke)", "4:00"])
        rows = [studio, live, karaoke, mixed]
        self.assertEqual(["studio"], replay.right_ids(song, rows, []))
        self.assertEqual(["live"], replay.right_ids(dict(song, album="Live at Budokan"), rows, []))
        self.assertEqual(["karaoke"], replay.right_ids(dict(song, album="Karaoke Classics"), rows, []))
        self.assertEqual([], replay.right_ids(song, [karaoke], [dict(karaoke, details=["Artist", "10K views", "4:00"])]))

    def test_an_album_says_a_take_only_as_the_matcher_reads_one(self):
        # A live word in an album's name is a note only as ExactMatcher reads one: "Live at", a tag, after a colon.
        song = {"title": "Song", "artist": "Artist", "album": "Greatest Hits", "native": []}
        row = {"id": "row", "name": "Song", "details": ["Artist", "", "4:00"]}
        for album, right in [("Live Like Comets (Original Motion Picture Soundtrack)", ["row"]), ("Vivo", ["row"]), ("Directo", ["row"]),
                             ("En Vivo", []), ("Live", []), ("ライブ", []), ("现场", ["row"]), ("Acoustic Hits", ["row"]),
                             ("Live at Budokan", []), ("Hits (Live)", []), ("Hits: En Vivo", []), ("Hits (Remix)", []),
                             ("ライブ・ベスト (ライブ)", []), ("Karaoke Hits", [])]:
            self.assertEqual(right, replay.right_ids(song, [dict(row, details=["Artist", album, "4:00"])], []), album)
        self.assertEqual({"live"}, replay.album_takes("Live in Tokyo", "Song"))
        self.assertEqual(set(), replay.album_takes("Live Forever", "Song"))
        # PR #1590: an unplugged concert album is live, tagged or untagged, unless another tag says another take.
        for album in ("Quiet Rooms (MTV Unplugged)", "Quiet Rooms (Unplugged)", "MTV Unplugged", "Band: MTV Unplugged in New York",
                      "Unplugged in Tokyo", "Quiet Rooms （ＭＴＶ　Ｕｎｐｌｕｇｇｅｄ）"):
            self.assertEqual({"live"}, replay.album_takes(album, "Song", "Band"), album)
        self.assertEqual({"unplugged", "remix"}, replay.album_takes("Quiet Rooms (MTV Unplugged) [Remix]", "Song", "Band"))
        self.assertEqual({"unplugged"}, replay.album_takes("Quiet Rooms (Unplugged Version)", "Song", "Band"))
        self.assertEqual(set(), replay.album_takes("Unplugged Hearts", "Song", "Band"))
        self.assertEqual(set(), replay.album_takes("Unplugged", "Song", "Unplugged"))

    def test_an_album_named_only_a_live_word_is_live_but_for_its_own_single(self):
        # Main's live labels alone name a live album; "Vivo", "Directo" or "现场" alone is a name, as in Takes.namesOnlyLive.
        for album in ("Live", "Live Ver.", "En Vivo", "Ao Vivo", "ライブ", "ライヴ", "现场版", "라이브", "라이브버전"):
            self.assertEqual({"live"}, replay.album_takes(album, "Song"), album)
        for album in ("Vivo", "Directo", "En Directo", "现场", "演唱会", "ライブ版", "Live Forever"):
            self.assertEqual(set(), replay.album_takes(album, "Song"), album)
        # The app doesn't fold width there: a wide "ＬＩＶＥ" album is no live label, nor "(ＬＩＶＥ)" a live tag.
        self.assertEqual(set(), replay.album_takes("ＬＩＶＥ", "Song"))
        self.assertEqual(set(), replay.album_takes("Hits (ＬＩＶＥ)", "Song"))
        # A single named after its song, "Live" on "Live", is no live album, in wide letters too.
        for title in ("Live", "ＬＩＶＥ", "Live (feat. Guest)", "Live™", "Live ℠"):
            self.assertEqual(set(), replay.album_takes("Live", title), title)
        # The row's own album is the single's, where the link names a compilation: right only as a single.
        single = {"title": "Live", "artist": "Artist", "album": "Grandes Exitos", "native": []}
        own = {"id": "own", "name": "Live", "details": ["Artist", "Live", "4:00"]}
        self.assertEqual(["own"], replay.right_ids(single, [own], []))
        self.assertEqual([], replay.right_ids(dict(single, title="Song"), [dict(own, name="Song")], []))

    def test_a_name_is_read_narrow_as_the_app_reads_it(self):
        # SongNames.narrowName: a sign is a space, a letter written another way is the letter, and wide letters are narrow.
        for text, read in [("Live™", "live"), ("Live ℠", "live"), ("ⓘLive", "ilive"), ("ＬＩＶＥ", "live"), ("Live", "live")]:
            self.assertEqual(read, replay.normalized(replay.narrow_name(text)), text)

    def test_a_letter_in_brackets_is_a_sign_as_in_the_app(self):
        # Java calls the letters in a circle or a square alphabetic, and a letter in brackets ("⒜", "🄐", "🄪", "🄫", "🄬") a sign,
        # so the app reads "Live🄬" as the album "Live" and the judge must too.
        for code in [*range(0x249C, 0x24B6), *range(0x1F110, 0x1F12D)]:
            self.assertTrue(replay.is_sign(chr(code)), hex(code))
        for code in [0x24B6, 0x24D8, 0x24E9, 0x1F130, 0x1F149, 0x1F150, 0x1F169, 0x1F170, 0x1F189]:
            self.assertFalse(replay.is_sign(chr(code)), hex(code))
        self.assertEqual(set(), replay.album_takes("Live", "Live🄬"))
        self.assertEqual(set(), replay.album_takes("Live", "Live⒜"))
        # Between the ranges sit signs the app reads as spaces too: "🅊" (SQUARED HV) to "🅏" and "🅪" (RAISED MC SIGN) to "🅬".
        for code in [*range(0x1F14A, 0x1F150), *range(0x1F16A, 0x1F16D)]:
            self.assertTrue(replay.is_sign(chr(code)), hex(code))
        self.assertEqual(set(), replay.album_takes("Live", "Live🅊"))

    def test_without_edition_tag_cuts_as_the_app_cuts(self):
        # SongNames.withoutEditionTag's guests, written out or in brackets, its "(M/V)" and its edition tags.
        for title, cut in [("Live ft. Guest (2019 Remaster)", "Live"), ("Live feat. Guest - Remastered", "Live"), ("Live (M/V)", "Live"),
                           ("Live M/V (Mono)", "Live"), ("Hits (feat. Guest) (Live)", "Hits (Live)"), ("6 ft. Under", "6 ft. Under"),
                           ("Hits (Live Remaster)", "Hits (Live Remaster)"), ("(2019 Remaster)", "(2019 Remaster)")]:
            self.assertEqual(cut, replay.without_edition_tag(title), title)

    def test_a_live_note_in_guillemets_is_closed(self):
        # Takes.liveAtEnd reads what's between the last « and the » after it, so "Song «Vivo" says nothing.
        self.assertTrue(replay.says_live("Song «Vivo»"))
        self.assertFalse(replay.says_live("Song «Vivo"))
        self.assertTrue(replay.says_live("Song: Vivo"))

    def test_the_links_album_is_read_without_its_edition_tag_as_the_app_reads_it(self):
        # ExactMatcher.liveRelease reads the link's album as it is and without a trailing edition tag, as SongNames.withoutEditionTag
        # cuts one: a remaster, mono, stereo or "Album Version". "Deluxe Edition" is no such tag, so it stays.
        for album in ("Live (2019 Remaster)", "En Vivo - Remastered 2012", "Live (Album Version)", "Live [Mono]", "Live (feat. Guest) (Stereo)",
                      "Live ft. Guest (2019 Remaster)", "Live feat. Guest - Remastered", "Live (M/V)", "Live M/V", "Live featuring Guest"):
            self.assertEqual({"live"}, replay.album_takes(album, "Song", release=True), album)
            self.assertEqual(set(), replay.album_takes(album, "Song"), album)
        # A guest after a number is a measure, "6 ft. Under", so it stays.
        for album in ("Live (Deluxe Edition)", "Live (Live Remaster)", "Live (Expanded Edition)", "Live 6 ft. Under (2019 Remaster)"):
            self.assertEqual(set(), replay.album_takes(album, "Song", release=True), album)
        # A row on the live album "Live" is the song of a link whose album is "Live (2019 Remaster)", and not of "Live (Deluxe Edition)".
        row = {"id": "row", "name": "Song", "details": ["Artist", "Live", "4:00"]}
        song = {"title": "Song", "artist": "Artist", "native": []}
        self.assertEqual(["row"], replay.right_ids(dict(song, album="Live (2019 Remaster)"), [row], []))
        self.assertEqual([], replay.right_ids(dict(song, album="Live (Deluxe Edition)"), [row], []))

    def test_an_unmarked_compilation_does_not_prove_the_tracks_take(self):
        song = {"title": "Song", "artist": "Artist", "album": "Cover Collection", "native": []}
        row = {"id": "same", "name": "Song", "details": ["Artist", "Greatest Hits", "4:00"]}
        self.assertEqual(["same"], replay.right_ids(song, [row], []))

    def test_artist_alias_capture_rejects_ambiguity_and_search_hints(self):
        one = {"artists": [{"id": "artist-1", "name": "米津玄師", "aliases": [{"name": "Kenshi Yonezu", "type": "Artist name"},
                                                          {"name": "Other", "type": "Search hint"}]}]}
        self.assertEqual(["Kenshi Yonezu", "米津玄師"], replay.checked_artist_aliases("米津玄師", one))
        self.assertEqual([], replay.checked_artist_aliases("米津玄師", {"artists": one["artists"] * 2}))

    def test_a_longer_medley_with_an_extra_song_is_not_the_three_song_recording(self):
        song = {"title": "After 5 Crash / Tokyo Tower / Hatsukoi", "artist": "Toshiki Kadomatsu", "native": []}
        short = {"id": "short", "name": "After 5 Crash / Tokyo Tower / 初恋 - After 5 Crash / Tokyo Tower / Hatsukoi",
                 "details": ["Toshiki Kadomatsu", "After 5 Crash / Tokyo Tower / Hatsukoi", "6:44"]}
        long = {"id": "long", "name": "After 5 Crash / Tokyo Tower / 初恋 / I'll Do My Best - After 5 Crash / Tokyo Tower / Hatsukoi / I'll Do My Best",
                "details": ["Toshiki Kadomatsu", "Inherit The Life II", "10:06"]}
        self.assertEqual(["short"], replay.right_ids(song, [short, long], []))
        long_song = dict(song, title="After 5 Crash / Tokyo Tower / Hatsukoi / I'll Do My Best")
        self.assertEqual(["long"], replay.right_ids(long_song, [short, long], []))

    def test_a_result_far_from_the_recordings_length_is_not_it(self):
        song = {"title": "Long Hope Philia", "artist": "Masaki Suda", "native": [], "lengthMs": 296_000}
        edit = {"id": "edit", "name": "Long Hope Philia", "details": ["Masaki Suda", "Long Hope Philia (TV Size)", "1:35"], "lengthMs": 95_000}
        full = {"id": "full", "name": "Long Hope Philia", "details": ["Masaki Suda", "Long Hope Philia", "4:58"], "lengthMs": 298_000}
        late = dict(full, id="late", lengthMs=305_000)
        self.assertEqual(["full"], replay.right_ids(song, [edit, full, late], []))
        # A video may open with more, but not a minute more; one that says no length may be it.
        video = {"id": "video", "name": "Long Hope Philia", "details": ["Masaki Suda", "1M views", "5:40"], "lengthMs": 340_000}
        long_video = dict(video, id="long", lengthMs=342_000)
        untimed = dict(video, id="untimed", lengthMs=None)
        self.assertEqual(["untimed", "video"], replay.right_ids(song, [], [video, long_video, untimed]))
        # A song collected without its length is judged by its name, as before.
        self.assertEqual(["edit", "full", "late"], replay.right_ids(dict(song, lengthMs=None), [edit, full, late], []))

    def test_the_checked_fairuz_alias_names_only_her_rows(self):
        song = {"title": "Kifak Inta", "artist": "Fairouz", "native": []}
        own = {"id": "own", "name": "Kifak Inta", "details": ["Fairuz", "Kifak Inta", "3:32"]}
        other = {"id": "other", "name": "Kifak Inta", "details": ["Other", "Kifak Inta", "3:32"]}
        self.assertEqual(["own"], replay.right_ids(song, [own, other], []))
        self.assertEqual(["own"], replay.right_ids(song, [], [own]))
        guest = dict(own, details=["Other feat. Fairuz", "Kifak Inta", "3:32"])
        self.assertEqual(["own"], replay.right_ids(song, [guest, other], []))

    def test_editions_and_native_names_do_not_cross_artists(self):
        us = [
            {"trackName": "Lisa", "artistId": 1, "trackTimeMillis": 200_000},
            {"trackName": "Lisa", "artistId": 2, "trackTimeMillis": 272_707},
            {"trackName": "Lisa", "artistId": 1, "trackTimeMillis": 201_000},
            {"trackName": "Lisa", "artistId": 2, "trackTimeMillis": 200_000},
        ]
        self.assertEqual([200_000, 201_000], collect.edition_lengths(us, us[0]))
        self.assertNotEqual(collect.recording_key(us[0]), collect.recording_key(us[1]))
        self.assertNotEqual(collect.recording_key(us[0]), collect.recording_key(us[2]))
        self.assertNotEqual(collect.recording_key(us[0]), collect.recording_key(us[3]))

    def test_only_the_requested_track_can_supply_a_regional_title_credit_or_version(self):
        native = {"store": "JP", "trackId": 7, "title": "本物の歌", "artist": "歌手", "album": "ヒット"}
        other = dict(native, trackId=8, title="偽の歌", artist="別人")
        song = {"id": 7, "title": "Song", "artist": "Singer", "lengthMs": 180_000, "native": [
            other, native, dict(other, store="KR", title="Song (Live)"), dict(other, store="TW", title="古い歌", trackId=None),
        ]}
        right = {"id": "right", "name": "本物の歌", "details": ["歌手", "Hits", "3:00"], "lengthMs": 180_000}
        rows = [right, dict(right, id="title", name="偽の歌"), dict(right, id="old", name="古い歌"),
                dict(right, id="credit", name="Song", details=["別人", "Hits", "3:00"]),
                dict(right, id="version", name="Song (Live)")]
        self.assertEqual(["right"], replay.right_ids(song, rows, []))
        self.assertEqual(["right"], replay.right_ids(song, [], rows))
        self.assertEqual(["right"], replay.right_ids(dict(song, native=list(reversed(song["native"]))), rows, []))
        self.assertEqual(["right"], replay.right_ids(dict(song, native=[native, dict(other, trackId=7)]), rows, []))
        korean = dict(native, store="KR", title="진짜 노래", artist="가수")
        second = dict(right, id="second", name="진짜 노래", details=["가수", "Hits", "3:00"])
        self.assertEqual(["right", "second"], replay.right_ids(dict(song, native=[native, korean]), [right, second], []))
        self.assertEqual([], replay.right_ids(dict(song, id=None), rows, []))
        legacy = {"title": "Song", "artist": "Singer", "native": [{"store": "JP", "title": "本物の歌", "artist": "歌手"}]}
        self.assertEqual([], replay.right_ids(legacy, [right], []))

    def test_a_matching_half_of_a_bilingual_title_cannot_hide_another_part(self):
        song = {"id": 7, "title": "Song", "artist": "Singer", "native": []}
        row = {"id": "right", "name": "本物の歌 - Song", "details": ["Singer", "Hits", "3:00"]}
        for title in ("偽の歌 Pt.2 - Song", "Song — Part 2", "Song (Pt. 2)", "別の歌 Ｐａｒｔ２ – Song"):
            other = dict(row, id="wrong", name=title)
            self.assertEqual(["right"], replay.right_ids(song, [other, row], []), title)
            self.assertEqual([], replay.right_ids(song, [], [other]), title)
        part = dict(song, title="Song (Part 2)")
        alias = {"trackId": 7, "store": "JP", "title": "歌", "artist": "Singer"}
        self.assertEqual([], replay.right_ids(dict(part, native=[alias]), [dict(row, name="歌")], []))
        self.assertEqual(["right"], replay.right_ids(part, [dict(row, name="歌 Pt.2 - Song (Part 2)")], []))
        self.assertEqual([], replay.right_ids(part, [dict(row, name="Song (Part 1)")], []))
        self.assertEqual([], replay.right_ids(part, [row], []))
        self.assertEqual(["right"], replay.right_ids(song, [dict(row, name="Apartment 2 - Song")], []))
        named = dict(song, native=[{"store": "JP", "trackId": 7, "title": "歌 Pt.2", "artist": "歌手"}])
        self.assertEqual(["right"], replay.right_ids(named, [dict(row, name="歌 Pt.2 - Song")], []))
        conflicting = dict(named, title="Song Pt.1")
        self.assertEqual([], replay.right_ids(conflicting, [dict(row, name="歌 Pt.2")], []))

    def test_a_shared_guest_does_not_identify_the_lead_singer(self):
        song = {"title": "Song", "artist": "Alpha featuring Bea", "native": []}
        row = {"id": "right", "name": "Song", "details": ["Alpha, Bea", "Hits", "3:00"]}
        other = dict(row, id="wrong", details=["Beta feat. Bea", "Hits", "3:00"])
        self.assertEqual(["right"], replay.right_ids(song, [other, row], []))
        self.assertEqual([], replay.right_ids(song, [other], []))
        translated = dict(row, details=["別名 feat. Bea", "Hits", "3:00"])
        self.assertEqual(["right"], replay.right_ids(song, [translated], []))
        lead = dict(row, details=["Alpha", "Hits", "3:00"])
        self.assertEqual(["right"], replay.right_ids(song, [lead], []))

    def test_only_the_songs_own_album_can_give_a_plain_track_its_part(self):
        song = {"title": "Song (Part 2)", "artist": "Singer", "native": []}
        row = {"id": "right", "name": "Song", "details": ["Singer", "Song (Part 2)", "3:00"]}
        self.assertEqual(["right"], replay.right_ids(song, [row], []))
        self.assertEqual(["right"], replay.right_ids(song, [dict(row, details=["Singer", "Song (Part 2)"])], []))
        self.assertEqual([], replay.right_ids(song, [], [row]))
        self.assertEqual([], replay.right_ids(song, [dict(row, name="Song (Part 1)")], []))
        self.assertEqual([], replay.right_ids(song, [dict(row, name="歌 - Song")], []))
        for album in ("Hits 2", "Hits (Part 2)", "Song (Part 1)", "Song (Part 2) Extra"):
            self.assertEqual([], replay.right_ids(song, [dict(row, details=["Singer", album])], []), album)
        self.assertEqual([], replay.right_ids(song, [dict(row, details=["Singer"])], []))

    def test_a_fans_lyrics_video_is_wrong_where_the_song_is_there(self):
        self.assertEqual(["3NNhrqHZqlI", "SX_ViT4Ra7k"], replay.right_ids(LEMON, [SONG], [OWN_VIDEO, LYRICS_VIDEO]))

    def test_a_fans_lyrics_video_is_wrong_where_the_artists_video_is_there(self):
        self.assertEqual(["SX_ViT4Ra7k"], replay.right_ids(LEMON, [], [OWN_VIDEO, LYRICS_VIDEO]))

    def test_a_video_naming_the_artist_is_right_where_nothing_of_theirs_is(self):
        self.assertEqual(["Kl5G4bAwpOg"], replay.right_ids(LEMON, [], [LYRICS_VIDEO]))

    def test_the_artists_channel_counts_with_what_youtube_adds_to_its_name(self):
        for channel in ("Kenshi Yonezu - Topic", "KenshiYonezuVEVO", "Kenshi Yonezu Official"):
            video = dict(OWN_VIDEO, details=[channel, "1B views", "4:35"])
            self.assertEqual(["SX_ViT4Ra7k"], replay.right_ids(LEMON, [], [video, LYRICS_VIDEO]), channel)

    def test_a_channel_only_starting_with_the_artists_name_is_someone_elses(self):
        video = dict(LYRICS_VIDEO, details=["Kenshi Yonezu Fan Club", "3.7M views", "4:20"], name="Lemon - Kenshi Yonezu")
        self.assertEqual(["3NNhrqHZqlI"], replay.right_ids(LEMON, [SONG], [video]))

    def test_the_band_counts_without_its_article(self):
        song = {"title": "Song", "artist": "The Band", "native": []}
        video = {"id": "own00000000", "name": "Song", "details": ["Band VEVO", "1M views", "3:00"]}
        self.assertEqual(["own00000000"], replay.right_ids(song, [], [video]))

    def test_a_video_must_name_the_whole_band(self):
        song = {"title": "Song", "artist": "The AC/DC", "native": []}
        video = {"id": "video", "name": "Song - DC", "details": ["Fan", "1M views", "3:00"]}
        self.assertEqual([], replay.right_ids(song, [], [video]))
        self.assertEqual(["video"], replay.right_ids(song, [], [dict(video, name="Song - AC/DC")]))

    def test_an_alias_is_not_a_second_channel_when_the_credit_is_known_whole(self):
        song = {"title": "Song", "artist": "Fairouz", "native": []}
        track = {"id": "track", "name": "Song", "details": ["Fairouz", "Album", "3:00"]}
        video = {"id": "video", "name": "Song", "details": ["Fairuz", "1M views", "3:00"]}
        self.assertEqual(["track"], replay.right_ids(song, [track], [video]))
        self.assertEqual(["video"], replay.right_ids(song, [], [video]))

    def test_a_channel_is_one_artist_or_the_whole_credit_never_a_credit_naming_one(self):
        for channel, own in (("Band A & Band B", True), ("Band B - Topic", True), ("Band A & Someone", False), ("Someone x Band A", False)):
            self.assertEqual(own, replay.own_channel(channel, ["Band A & Band B"]), channel)

    def test_a_sign_splits_a_credit_with_or_without_spaces(self):
        # Issue #1474, as SongNames.artistNames: real credits write two artists as "Ann/Bea".
        self.assertEqual({"ann", "bea", "annbea"}, replay.credited("Ann/Bea"))
        self.assertEqual({"lena", "linus", "lenalinus"}, replay.credited("Lena&Linus"))
        self.assertEqual({"a", "b", "ab"}, replay.credited("A / B"))

    def test_a_known_band_anywhere_in_a_credit_never_credits_one_piece(self):
        for band, part in (("AC/DC", "DC"), ("Simon & Garfunkel", "Simon")):
            for artist in (f"{band} [with Guest]", f"Fake Duo feat. {band}", f"Guest & {band}", f"{band} / Guest", f"Guest (feat. {band})"):
                with self.subTest(artist=artist):
                    song = {"title": "Song", "artist": artist, "native": []}
                    row = {"id": "row", "name": "Song", "details": [part, "Album", "3:00"]}
                    self.assertEqual([], replay.right_ids(song, [row], []))
                    self.assertEqual(["row"], replay.right_ids(song, [dict(row, details=[band, "Album", "3:00"])], []))
        for whole in (None, "AC/DC"):
            for credit in ("AC/DC [with Guest]", "AC/DC 【with Guest】", "AC/DC 〔with Guest〕"):
                self.assertEqual({"acdc", "guest", "acdcwithguest"}, replay.credited(credit, whole), (credit, whole))
        self.assertEqual(["AC/DC", "Simon & Garfunkel"], replay.artist_names("AC/DC & Simon & Garfunkel"))
        self.assertEqual({"x", "y", "xy"}, replay.credited("X/Y"))
        for artist in ("ＡＣ／ＤＣ ｆｅａｔ． Guest", "ＡＣ／ＤＣ（feat. Guest）"):
            with self.subTest(artist=artist):
                song = {"title": "Song", "artist": artist, "native": []}
                self.assertEqual([], replay.right_ids(song, [{"id": "row", "name": "Song", "details": ["DC", "Album", "3:00"]}], []))
                self.assertEqual("AC/DC", replay.whole_credit(artist, []))

    def test_a_result_credited_to_all_of_the_artist_makes_it_one_name(self):
        # Issue #1474, as ExactMatcher.byWholeCredit: with a result by "AC/DC", one by "DC" is another's.
        def song(artist):
            return {"title": "Song", "artist": artist, "native": []}

        def result(row_id, credit):
            return {"id": row_id, "name": "Song", "details": [credit, "Album", "3:00"]}

        dc, acdc = result("dc000000000", "DC"), result("acdc0000000", "AC/DC")
        self.assertEqual(["acdc0000000"], replay.right_ids(song("AC/DC"), [dc, acdc], []))
        self.assertEqual(["simgar00000"], replay.right_ids(song("Simon & Garfunkel"), [result("simon000000", "Simon"), result("simgar00000", "Simon & Garfunkel")], []))
        # A known band stays together even when the only row naming all of it adds a guest.
        guest = result("guest000000", "AC/DC & Guest")
        self.assertEqual(["acdc0000000", "guest000000"], replay.right_ids(song("AC/DC"), [dc, acdc, guest], []))
        self.assertEqual(["guest000000"], replay.right_ids(song("AC/DC"), [dc, guest], []))
        # The band is known even without a result. Otherwise, keep trying both names.
        self.assertEqual([], replay.right_ids(song("AC/DC"), [dc], []))
        self.assertEqual([], replay.right_ids(song("ＡＣ／ＤＣ"), [dc], []))
        self.assertEqual([], replay.right_ids(song("Simon & Garfunkel"), [result("row", "Simon")], []))
        self.assertEqual(["mina0000000"], replay.right_ids(song("川村ミナ/青空バンド"), [result("mina0000000", "川村ミナ")], []))
        self.assertEqual(["sora0000000"], replay.right_ids(song("川村ミナ/青空バンド"), [result("sora0000000", "青空バンド")], []))
        self.assertEqual(["linus000000"], replay.right_ids(song("Lena&Linus"), [result("linus000000", "Linus")], []))
        # A channel by a part of it isn't theirs then, as the matcher's names read it.
        video = {"id": "video000000", "name": "Song", "details": ["DC", "1M views", "3:00"]}
        self.assertEqual(["acdc0000000"], replay.right_ids(song("AC/DC"), [dc, acdc], [video]))
        self.assertEqual({"acdc", "guest", "acdcguest"}, replay.credited("AC/DC & Guest", "AC/DC"))
        self.assertEqual({"simongarfunkel"}, replay.credited("Simon & Garfunkel", "Other"))
        # No artist, as an artist's own link has, says nothing of a credit.
        self.assertIsNone(replay.whole_credit("", [""]))
        self.assertEqual("AC/DC", replay.whole_credit("AC/DC", ["DC", "The AC/DC"]))

    def test_only_a_result_that_is_the_song_says_the_credit_is_one_name(self):
        # As ExactMatcher takes it: a result by "Ann/Bea" with nothing to play, of another version, or of another length,
        # isn't one the matcher would open, so it says nothing of the credit, and the one by "Ann" stays right.
        song = {"title": "Song", "artist": "Ann/Bea", "native": [], "lengthMs": 180_000}
        ann = {"id": "ann00000000", "name": "Song", "details": ["Ann", "Album", "3:00"], "lengthMs": 180_000}
        for duo in (
            {"id": None, "name": "Song", "details": ["Ann/Bea", "Album", "3:00"], "lengthMs": 180_000},
            {"id": "duo00000000", "name": "Song (Live)", "details": ["Ann/Bea", "Album", "3:00"], "lengthMs": 180_000},
            {"id": "duo00000000", "name": "Song", "details": ["Ann/Bea", "Album", "4:00"], "lengthMs": 240_000},
        ):
            self.assertEqual(["ann00000000"], replay.right_ids(song, [ann, duo], []), duo)
        # One that is the song does.
        duo = {"id": "duo00000000", "name": "Song", "details": ["Ann/Bea", "Album", "3:05"], "lengthMs": 185_000}
        self.assertEqual(["duo00000000"], replay.right_ids(song, [ann, duo], []))

    def test_only_a_result_named_as_the_links_own_title_says_the_credit_is_one_name(self):
        # As the matcher's first pass: a result named as a store names the song, "別", isn't one it reads as the song's
        # name, so it says nothing of the credit, and the "Ann" result the matcher opens stays right.
        song = {"id": 7, "title": "Song", "artist": "Ann/Bea", "native": [{"store": "JP", "trackId": 7, "title": "別", "artist": "Ann/Bea"}]}
        ann = {"id": "ann00000000", "name": "Song", "details": ["Ann", "Album", "3:00"]}
        other = {"id": "betsu000000", "name": "別", "details": ["Ann/Bea", "Album", "3:00"]}
        self.assertEqual(["ann00000000", "betsu000000"], replay.right_ids(song, [ann, other], []))

    def test_only_a_result_the_app_names_as_the_link_says_the_credit_is_one_name(self):
        # As SongNames.sameVersion: "Song (Extra)" isn't "Song" to the matcher, so it says nothing of the credit, and the
        # "Ann" result the matcher opens stays right. A remaster, a guest or the version the link names does say so.
        def result(row_id, name, credit, album="Album"):
            return {"id": row_id, "name": name, "details": [credit, album, "3:00"]}

        def song(title):
            return {"title": title, "artist": "Ann/Bea", "native": []}

        ann = result("ann00000000", "Song", "Ann")
        extra = result("extra000000", "Song (Extra)", "Ann/Bea")
        self.assertEqual(["ann00000000", "extra000000"], replay.right_ids(song("Song"), [ann, extra], []))
        for name in ("Song - 2009 Remaster", "Song (feat. Cy)", "SONG"):
            whole = result("whole000000", name, "Ann/Bea")
            self.assertEqual(["whole000000"], replay.right_ids(song("Song"), [ann, whole], []), name)
        live = result("annlive0000", "Song (Live)", "Ann")
        for name, album in (("Song (Live)", "Album"), ("Song", "Live at Home")):
            whole = result("whole000000", name, "Ann/Bea", album)
            self.assertEqual(["whole000000"], replay.right_ids(song("Song (Live)"), [live, whole], []), name)
        self.assertEqual(["annlive0000", "extra000000"], replay.right_ids(song("Song (Live)"), [live, extra], []))

    def test_a_name_is_the_links_song_as_songnames_sameversion_reads_it(self):
        # Each as SongNames.sameVersion answered it, run on these pairs in the app's own Kotlin: edition tags, guests and
        # video marks aside, the same name; a version the link names, in the row's name or its album's, in a to z and 0 to 9.
        # Only "(" and "[" open a tag, and "6 ft. Under" has no guest.
        pairs = [
            ("Song", "Song (Extra)", "", False),
            ("Song", "Song - 2009 Remaster", "", True),
            ("Song", "Song (feat. Cy)", "", True),
            ("Song", "Song feat. Cy", "", True),
            ("Song", "SONG", "", True),
            ("Song", "Song (Live; 2013 Remaster)", "", False),
            ("Song", "Song (Mono)", "", True),
            ("Song", "Song - Radio Edit", "", True),
            ("Song", "Song (Theme Song)", "", True),
            ("Song", "Song (OST)", "", True),
            ("Song", "Song - Original", "", True),
            ("Song (Live)", "Song (Live)", "", True),
            ("Song (Live)", "Song", "Live at Home", True),
            ("Song (Live)", "Song (Extra)", "", False),
            ("Song (Live)", "Other (Live)", "", False),
            ("(Remastered)", "(Remastered)", "", True),
            ("(Remastered)", "Remastered", "", True),
            ("♪", "★", "", False),
            ("♪", "♪", "", True),
            ("Song - Remastered", "Song", "", True),
            ("Song (Remastered 2011)", "Song", "", True),
            ("Song (Live)", "Song (Live) [2011 Remaster]", "", True),
            ("Canción", "Cancion", "", True),
            ("Song", "Song (Acoustic)", "", False),
            ("Song (Acoustic Version)", "Song (Acoustic)", "", False),
            ("Song", "Song [feat. Cy]", "", True),
            ("Song", "Song (Stereo Mix)", "", True),
            ("Song", "Song - Single Version", "", True),
            ("Song", "Song (Album Version)", "", True),
            ("Song", "Song （Remastered）", "", False),
            ("Song", "Song【Remastered】", "", False),
            ("Song", "Song （feat. Cy）", "", False),
            ("Song", "Song【OST】", "", False),
            ("Song 6", "Song 6 ft. Under", "", False),
            ("曲", "曲 (ライブ)", "ライブ", False),
            ("曲 (ライブ)", "曲", "ライブ", False),
            ("Song", "Song (M/V)", "", True),
            ("Song", "Song M/V", "", True),
            ("Song feat. Cy (Live)", "Song (Live)", "", True),
            ("Song (Live)", "Song feat. Cy (Live)", "", True),
            ("Song", "Song (feat. Cy) - 2009 Remaster", "", True),
            ("Song", "Song - 2009 Remaster (feat. Cy)", "", True),
            ("Song", "Song – Remastered 2009", "", True),
            ("Song", "Song — Remastered 2009", "", False),
            ("Song", "Song (M/V) (feat. Cy)", "", True),
            ("Song", "Song [M/V]", "", True),
            ("Song", "Song m/v", "", True),
            ("Song", "Song M/Video", "", False),
            ("Song", "SongM/V", "", False),
            ("Song", "Song (Remastered) (Live)", "", False),
            ("Song (Live)", "Song (Live) (Remastered)", "", True),
            ("Song", "Song (2009 Remaster) - Live", "", False),
            ("Song", "Song ft. Cy & Dee", "", True),
            ("Song", "Song featuring Cy", "", True),
            ("Song", "Song (ft Cy)", "", True),
            ("Song", "Song (featuring Cy)", "", True),
            ("Song", "Song feat Cy", "", True),
            ("Song", "Song (Feat. Cy) [Live]", "", False),
            ("Song (Live)", "Song (Feat. Cy) [Live]", "", True),
            ("Song 2", "Song 2 feat. Cy", "", False),
            ("Song", "Song - Mono", "", True),
            ("Song", "Song (Mono Version)", "", True),
            ("Song", "Song (Stereo)", "", True),
            ("Song", "Song (Short Version)", "", True),
            ("Song", "Song (Short Edit)", "", True),
            ("Song", "Song (Radio Mix)", "", True),
            ("Song", "Song (Original Mix)", "", True),
            ("Song", "Song (Original)", "", True),
            ("Song", "Song (電影《我》主題曲)", "", True),
            ("Song", "Song - Theme Song", "", True),
            ("Song", "Song (Remasterizado)", "", True),
            ("Song", "Song (Remasterizada 2020)", "", True),
            ("Song (Remix)", "Song", "The Remix Album", True),
            ("Song (Remix)", "Song (Remix)", "", True),
            ("Song (Club Remix)", "Song (Remix)", "Club", True),
            ("Song (Club Remix)", "Song (Remix)", "", False),
            ("Song - Live", "Song (Live)", "", True),
            ("Song (Live at Home)", "Song (Live)", "At Home", True),
            ("Song (Live at Home)", "Song (Live)", "", False),
            ("Song (Ver. 2)", "Song (Version 2)", "", False),
            ("曲 (Live)", "曲", "Live", True),
            ("曲", "曲 (Live)", "", False),
            ("Ça", "Ca (Live)", "", False),
            ("Song", "Song (Remastered) (feat. Cy)", "", True),
            ("(feat. Cy)", "(feat. Cy)", "", True),
            ("(feat. Cy)", "", "", False),
            ("Song", "Song (Instrumental; Remastered)", "", False),
            ("Song", "Song (Remastered; Acoustic)", "", False),
            ("Song", "Song (Demo Remaster)", "", False),
            ("Song", "Song (Remastered)    ", "", False),
            ("  Song", "Song", "", True),
            ("Song (feat. Cy)", "Song", "", True),
            ("Song (Live) (feat. Cy)", "Song (Live)", "", True),
            ("Song (Live) feat. Cy", "Song (Live)", "", True),
            ("Song", "Song (Remastered", "", True),
            ("Song", "Song Remastered)", "", False),
            ("Song", "Song - Original - Remastered", "", True),
            ("A - B", "A - B (Remastered)", "", True),
            ("A - B", "A", "", False),
            ("Song", "Song - 6 ft. Under", "", False),
            ("Song", "Song ft.Cy", "", False),
            ("Song", "Song [Remastered 2009] [feat. Cy]", "", True),
        ]
        for title, name, album, same in pairs:
            self.assertEqual(same, replay.same_version(title, name, album), (title, name, album))

    def test_a_credit_is_without_its_guests_as_songnames_withoutguests_reads_it(self):
        # Each as SongNames.withoutGuests answered it in the app's own Kotlin: a guest anywhere, in "(" or "[" or written out
        # up to the next tag; a credit of a guest alone leaves nothing, including wide brackets.
        credits = [
            ("(feat. Guest)", ""),
            ("Band (feat. Guest) & Other", "Band & Other"),
            ("Band （feat. Guest）", "Band"),
            ("Band feat. Guest (Live)", "Band (Live)"),
            ("Band feat. Guest", "Band"),
            ("Band ft. Guest", "Band"),
            ("Band featuring Guest", "Band"),
            ("112 feat. Guest", "112"),
            ("feat. Guest", "feat. Guest"),
            ("Band Feat. Guest", "Band"),
            ("AC/DC (feat. Guest)", "AC/DC"),
            ("Band [feat. Guest]", "Band"),
            ("Band (ft. A) (ft. B)", "Band"),
            ("Band feat. A feat. B", "Band"),
            ("Band ft Guest", "Band"),
            ("Band featuring", "Band featuring"),
            ("Band (featuring Guest", "Band (featuring Guest"),
            ("Band feat.Guest", "Band feat.Guest"),
            ("A & B feat. C, D", "A & B"),
            ("Band (feat. Guest) (Live)", "Band (Live)"),
            ("Band feat. Guest) x", "Band feat. Guest) x"),
            ("Band   feat.   Guest", "Band"),
        ]
        for credit, lead in credits:
            self.assertEqual(lead, replay.without_guests(credit), credit)

    def test_a_guests_song_credited_to_its_lead_alone_stays_the_leads(self):
        # As ExactMatcher.wholeCredit: the credit before its guests is the one name, so a "Band feat. Guest" row leaves a
        # "Band" row the song's, and an "AC/DC feat. Guest" row still rules out a "DC" one.
        def result(row_id, credit):
            return {"id": row_id, "name": "Song", "details": [credit, "Album", "3:00"]}

        band, full = result("band0000000", "Band"), result("full0000000", "Band feat. Guest")
        self.assertEqual(["band0000000", "full0000000"], replay.right_ids({"title": "Song", "artist": "Band Feat. Guest", "native": []}, [band, full], []))
        dc, acdc = result("dc000000000", "DC"), result("acdc0000000", "AC/DC (feat. Guest)")
        self.assertEqual(["acdc0000000"], replay.right_ids({"title": "Song", "artist": "AC/DC feat. Guest", "native": []}, [dc, acdc], []))
        self.assertEqual("AC/DC", replay.whole_credit("AC/DC ft. Guest", ["AC/DC featuring Guest"]))

    def test_a_duet_credited_to_the_lead_in_another_script_stays_right(self):
        # As ExactMatcher.byWholeCredit: "リード" may be "Lead" written another way, so it isn't ruled out as a part of the
        # credit, though "Lead" alone says the lead is one name; "Other", in the same script, is.
        def result(row_id, credit):
            return {"id": row_id, "name": "Song", "details": [credit, "Album", "3:00"]}

        song = {"title": "Song", "artist": "Lead Feat. Guest", "native": []}
        duet, lead, other = result("duet0000000", "リード feat. Guest"), result("lead0000000", "Lead"), result("other000000", "Other feat. Guest")
        self.assertEqual(["duet0000000", "lead0000000"], replay.right_ids(song, [duet, lead, other], []))
        self.assertEqual({"KATAKANA"}, replay.scripts({"リード"}))
        self.assertEqual({"LATIN"}, replay.scripts({"112", "ｌｅａｄ"}))
        self.assertEqual({"CJK", "HIRAGANA"}, replay.scripts({"米津", "よねづ"}))
        self.assertTrue(replay.leads_in_one_script(set(), {"lead"}))

    def test_a_whole_name_is_read_as_the_rule_compares_names(self):
        # As SongNames.artists(credit, whole): accents, case and spaces aside, and only on a name's bounds.
        self.assertEqual({"acdc", "guest", "acdcguest"}, replay.credited("AC/DC & Guest", "ÁC/DC"))
        self.assertEqual({"acdc", "guest", "acdcguest"}, replay.credited("AC / DC & Guest", "AC/DC"))
        self.assertEqual({"acdc", "guest", "acdcguest"}, replay.credited("The AC/DC & Guest", "AC/DC"))
        self.assertEqual({"guest", "acdc", "guesttheacdc"}, replay.credited("Guest, The AC/DC", "AC/DC"))
        self.assertEqual(replay.credited("MAC/DC & Guest"), replay.credited("MAC/DC & Guest", "AC/DC"))
        self.assertEqual(replay.credited("AC/DCX & Guest"), replay.credited("AC/DCX & Guest", "AC/DC"))
        self.assertEqual({"zionylennox", "q", "zionylennoxq"}, replay.credited("Zion y Lennox & Q", "Zion y Lennox"))

    def test_a_credit_is_read_narrow_as_songnames_reads_it(self):
        # As SongNames.narrowName: a wide "／" and "＆" are separators, wide letters are letters, and a sign is a space.
        acdc_and_guest = {"acdc", "guest", "acdcguest"}
        self.assertEqual(acdc_and_guest, replay.credited("ＡＣ／ＤＣ ＆ Guest", "AC/DC"))
        self.assertEqual(acdc_and_guest, replay.credited("AC／DC & Guest", "AC/DC"))
        self.assertEqual(acdc_and_guest, replay.credited("AC/DC & Guest", "ＡＣ／ＤＣ"))
        self.assertEqual(replay.credited("Ａ ＆ Ｂ"), replay.credited("Ａ ＆ Ｂ", "AC/DC"))
        self.assertEqual({"a", "b", "ab"}, replay.credited("Ａ ＆ Ｂ"))
        self.assertEqual({"name"}, replay.credited("Name™"))
        self.assertEqual({"ute"}, replay.credited("℃-ute"))
        self.assertEqual({"i"}, replay.credited("ⓘ"))
        self.assertEqual(replay.whole_name("AC/DC"), replay.whole_name("ＡＣ／ＤＣ"))

    def test_a_channel_is_named_as_the_app_normalizes_names(self):
        # SongNames.normalize drops accents but keeps fullwidth letters apart, as NFD does.
        for channel, own in (("YOASOBI", True), ("Yoasobi - Topic", True), ("ＹＯＡＳＯＢＩ", False)):
            self.assertEqual(own, replay.own_channel(channel, ["YOASOBI"]), channel)
        self.assertTrue(replay.own_channel("Beyoncé", ["Beyonce"]))

    def test_a_credit_is_split_as_the_app_splits_it(self):
        # SongNames.artists: a separator that starts a name is part of it, "featuring" and "FTISLAND" are whole words,
        # and a wide credit reads as the plain one.
        self.assertEqual({"xjapan"}, replay.credited("X JAPAN"))
        self.assertEqual({"ftisland"}, replay.credited("FTISLAND"))
        self.assertEqual({"fakeband", "corvo", "fakebandfeaturingcorvo"}, replay.credited("Fake Band featuring Corvo"))
        self.assertEqual({"fakeband", "corvo", "fakebandfeatcorvo"}, replay.credited("Ｆａｋｅ Ｂａｎｄ ｆｅａｔ． Corvo"))
        self.assertFalse(replay.own_channel("JAPAN", ["X JAPAN"]))
        self.assertTrue(replay.own_channel("Fake Band - Topic", ["Ｆａｋｅ Ｂａｎｄ ｆｅａｔ． Corvo"]))

    def test_a_credit_with_no_name_before_a_guest_or_only_separators_reads_as_the_app_reads_it(self):
        self.assertEqual({"corvo", "featcorvo"}, replay.credited("feat. Corvo"))
        self.assertEqual(set(), replay.credited("&"))
        self.assertEqual({"band", "guest", "bandguest"}, replay.credited("Band & Guest"))
        self.assertEqual({"band"}, replay.credited("Band &"))
        # A separator with a mark on it is no separator.
        self.assertEqual({"bandguest"}, replay.credited("Band &\u0301 Guest"))
        # A guest's marker that starts a credit says a guest, dotted or not, as the app reads it; an "x" there is a name's.
        self.assertEqual({"corvo", "featcorvo"}, replay.credited("feat Corvo"))
        self.assertEqual({"corvo", "featuringcorvo"}, replay.credited("featuring Corvo"))
        self.assertEqual({"island", "ftisland"}, replay.credited("FT Island"))

    def test_a_separator_is_one_only_between_characters_as_the_app_sees_them(self):
        # The app's answers (NarrowText.breaksAt, Java's grapheme clusters): nothing joins a separator after it, a mark,
        # a joiner, a variation selector, a tag or a skin tone, nor before it, an Arabic number sign.
        whole = ["Band &\u200d Guest", "Band &\u200c Guest", "Band &\u093e Guest", "Band &\ufe0f Guest", "Band &\U000e0061 Guest",
                 "Band x\U0001f3fd Guest", "Band\u0600& Guest", "Band \u0600& Guest", "Band\u0605 & Guest", "Band & \u0301Guest"]
        for credit in whole:
            self.assertEqual({"bandguest" if "x" not in credit else "bandxguest"}, replay.credited(credit), ascii(credit))
        # A joiner joins the character before it, not the one after it, and a Hangul vowel after "&" is a letter of its own.
        self.assertEqual({"band", "guest", "bandguest"}, replay.credited("Band\u200d& Guest"))
        self.assertEqual({"band", "\u1160guest", "band\u1160guest"}, replay.credited("Band &\u1160 Guest"))
        self.assertEqual({"guest"}, replay.credited("\u0600& Guest"))
        self.assertEqual({"band"}, replay.credited("Band &\U0001f3fb"))
        # A sign is a space, as "™" in "Band™".
        self.assertEqual({"band", "guest", "bandguest"}, replay.credited("Band™ & Guest"))


class PrepareTest(unittest.TestCase):
    def test_a_comparison_can_prepare_after_an_interrupted_app_query_capture(self):
        with tempfile.TemporaryDirectory() as out:
            captured, app = "Lemon (Remastered) Kenshi Yonezu", "Lemon Kenshi Yonezu"
            song = dict(LEMON, id=1, album="Lemon", lengthMs=255_000, editionsMs=[], query=captured, deezerArtistsAnswered=True)
            os.mkdir(os.path.join(out, "raw"))

            def keep(url, body, answer):
                key = hashlib.sha256((url + json.dumps(body, sort_keys=True)).encode()).hexdigest()[:24]
                with open(os.path.join(out, "raw", key + ".json"), "w", encoding="utf-8") as saved:
                    json.dump(answer, saved)

            for name, data in (("songs.json", [song]), ("app-queries.json", {"0": {"captured": captured, "app": app}})):
                with open(os.path.join(out, name), "w", encoding="utf-8") as saved:
                    json.dump(data, saved)
            existing = collect.ytm_body(app, collect.YTM_SONGS)
            keep(collect.YTM_SEARCH, existing, {"contents": []})
            fetched = []

            def fetch(folder, url, body=None, pause=0):
                kept = replay.raw_path(folder, url, body)
                if kept:
                    return replay.read_json(kept)
                fetched.append((url, body))
                answer = {"contents": []} if url == collect.YTM_SEARCH else {"data": []}
                keep(url, body, answer)
                return answer

            with patch("replay.collect.fetch", side_effect=fetch), patch.object(sys, "argv", ["replay.py", "prepare", out, "--require-answers", "--resume-queries"]), contextlib.redirect_stderr(io.StringIO()):
                replay.main()
                self.assertEqual(5, len(fetched))
                self.assertNotIn((collect.YTM_SEARCH, existing), fetched)
                replay.main()
                self.assertEqual(5, len(fetched))
            self.assertEqual(app, replay.read_json(os.path.join(out, "replay.json"))[0]["query"])

    @patch("replay.collect.fetch", return_value={"contents": []})
    def test_captures_the_probes_exact_search_in_every_replay_variant(self, fetch):
        with tempfile.TemporaryDirectory() as out:
            queries = {"0": {"captured": "Song (2024 Remaster) Artist", "app": "Song Artist"}}
            with open(os.path.join(out, "app-queries.json"), "w", encoding="utf-8") as kept:
                json.dump(queries, kept)
            with patch("replay.collect.deezer", return_value=[]) as tracks, contextlib.redirect_stderr(io.StringIO()):
                replay.capture_queries(out)
            self.assertEqual([
                call(out, collect.YTM_SEARCH,
                     {"context": {"client": collect.YTM_CLIENT | {"hl": language}}, "query": "Song Artist", "params": params}, pause=0.5)
                for language, params in (("en", collect.YTM_SONGS), ("en", collect.YTM_VIDEOS),
                                         ("ja", collect.YTM_SONGS), ("ko", collect.YTM_SONGS), ("zh-TW", collect.YTM_SONGS))
            ], fetch.call_args_list)
            tracks.assert_called_once_with(out, "Song Artist")

    @patch("replay.collect.fetch", return_value={"error": {}})
    def test_a_failed_app_search_is_not_an_empty_answer(self, fetch):
        with tempfile.TemporaryDirectory() as out:
            with open(os.path.join(out, "app-queries.json"), "w", encoding="utf-8") as kept:
                json.dump({"3": {"captured": "Old", "app": "New"}}, kept)
            with self.assertRaisesRegex(ValueError, "YouTube Music did not answer app search at index 3"):
                replay.capture_queries(out)

    def test_prepares_corrected_answers_only_for_the_matching_index_and_original_query(self):
        with tempfile.TemporaryDirectory() as out:
            captured = "Lemon (Remastered) Kenshi Yonezu"
            app = "Lemon Kenshi Yonezu"
            song = dict(LEMON, id=1, album="Lemon", lengthMs=255_000, editionsMs=[], query=captured,
                        deezer=[{"title": "Old"}], deezerArtistsAnswered=True)
            with open(os.path.join(out, "songs.json"), "w", encoding="utf-8") as kept:
                json.dump([song, song], kept)
            with open(os.path.join(out, "app-queries.json"), "w", encoding="utf-8") as kept:
                json.dump({"1": {"captured": captured, "app": app}}, kept)
            with self.assertRaisesRegex(ValueError, "capture-queries"):
                replay.prepare(out)
            os.mkdir(os.path.join(out, "raw"))
            for language, params in (("en", collect.YTM_SONGS), ("en", collect.YTM_VIDEOS),
                                     ("ja", collect.YTM_SONGS), ("ko", collect.YTM_SONGS), ("zh-TW", collect.YTM_SONGS)):
                body = {"context": {"client": collect.YTM_CLIENT | {"hl": language}}, "query": app, "params": params}
                key = hashlib.sha256((collect.YTM_SEARCH + json.dumps(body, sort_keys=True)).encode()).hexdigest()[:24]
                with open(os.path.join(out, "raw", key + ".json"), "w", encoding="utf-8") as kept:
                    json.dump({"contents": []}, kept)
            tracks = [{"title": "New"}]
            with patch("replay.cached_deezer", return_value=tracks), contextlib.redirect_stderr(io.StringIO()):
                replay.prepare(out)
            original, corrected = replay.read_json(os.path.join(out, "replay.json"))
            self.assertEqual(captured, original["query"])
            self.assertIsNone(original["songs"])
            self.assertEqual(app, corrected["query"])
            self.assertEqual(captured, corrected["capturedQuery"])
            self.assertEqual([replay.deezer_row(tracks[0])], corrected["deezer"])
            for kind in ("songs", "videos", "songs-ja", "songs-ko", "songs-zh-TW"):
                self.assertTrue(os.path.isfile(os.path.join(out, corrected[kind])))
            with open(os.path.join(out, "songs.json"), "w", encoding="utf-8") as kept:
                json.dump([song, dict(song, query="Unrelated")], kept)
            with self.assertRaisesRegex(ValueError, "does not match index 1"):
                replay.prepare(out)

    def test_regional_tracks_keep_their_ids_and_an_old_capture_cannot_prove_a_match(self):
        with tempfile.TemporaryDirectory() as out:
            legacy = dict(LEMON["native"][0])
            del legacy["trackId"]
            native = [dict(legacy, trackId=8), dict(legacy, trackId=7, title="レモン"), dict(legacy, store="KR")]
            song = dict(LEMON, id=7, artistId=42, album="Lemon", lengthMs=255_000, editionsMs=[255_000, 260_000],
                        query="Lemon Kenshi Yonezu", native=native)
            with open(os.path.join(out, "songs.json"), "w", encoding="utf-8") as kept:
                json.dump([song], kept)
            with contextlib.redirect_stderr(io.StringIO()):
                replay.prepare(out)
            with open(os.path.join(out, "replay.json"), encoding="utf-8") as kept:
                [prepared] = json.load(kept)
            track = {"trackId": 8, "trackName": "Lemon", "artistName": "米津玄師", "collectionName": "Lemon - Single",
                     "trackTimeMillis": 255_000}
            self.assertEqual({"JP": [track, dict(track, trackId=7, trackName="レモン")]}, prepared["native"])
            self.assertEqual([7, None], [row.get("trackId") for row in prepared["us"]])

    def test_deezer_keeps_artist_names_from_raw_and_compact_captures(self):
        with tempfile.TemporaryDirectory() as out:
            raw = {"title": "Peace Sign", "title_short": "Peace Sign", "artist": {"id": 5289039, "name": "Kenshi Yonezu"}, "duration": 237}
            compact = {"title": "Lemon", "artist": "Kenshi Yonezu", "duration": 256}
            song = dict(LEMON, id=1, artistId=42, album="Lemon - Single", lengthMs=255_000, editionsMs=[], query="Lemon Kenshi Yonezu", deezer=[raw, compact])
            with open(os.path.join(out, "songs.json"), "w", encoding="utf-8") as kept:
                json.dump([song], kept)
            with contextlib.redirect_stderr(io.StringIO()):
                replay.prepare(out)
            with open(os.path.join(out, "replay.json"), encoding="utf-8") as kept:
                [prepared] = json.load(kept)
            self.assertEqual([raw, dict(compact, artist={"name": "Kenshi Yonezu"})], prepared["deezer"])
            self.assertEqual([{"trackId": 1, "trackName": "Lemon", "artistId": 42, "artistName": "Kenshi Yonezu",
                               "collectionName": "Lemon - Single", "trackTimeMillis": 255_000}], prepared["us"])

    @patch("replay.cached_deezer")
    @patch("replay.ytm_path")
    def test_latin_query_requires_the_captured_answers(self, ytm, deezer):
        song = dict(LEMON, askedArtist="米津玄師", query="Lemon 米津玄師")
        ytm.return_value = "kept.json"
        deezer.side_effect = [[{"title": "Lemon"}], [{"id": 1}]]
        [extra] = replay.latin_queries("/corpus", [song])
        self.assertEqual("Lemon Kenshi Yonezu", extra["query"])
        self.assertEqual("Kenshi Yonezu", extra["askedArtist"])
        self.assertEqual([{"title": "Lemon"}], extra["deezer"])
        self.assertEqual("米津玄師", song["askedArtist"])
        ytm.return_value = None
        self.assertEqual([], replay.latin_queries("/corpus", [song]))

    def test_the_answers_kept_are_named_where_in_the_folder_so_a_copy_of_it_finds_them(self):
        with tempfile.TemporaryDirectory() as out:
            song = dict(LEMON, id=1, album="Lemon - Single", lengthMs=255_000, editionsMs=[], query="Lemon 米津玄師", askedArtist="米津玄師", ytmSongs=True, ytmVideos=True, deezerAnswered=True, deezerArtistsAnswered=True)
            with open(os.path.join(out, "songs.json"), "w", encoding="utf-8") as kept:
                json.dump([song], kept)
            os.mkdir(os.path.join(out, "raw"))
            songs = replay.ytm_path(out, song["query"], replay.collect.YTM_SONGS)
            self.assertIsNone(songs)
            for params, language in ((replay.collect.YTM_SONGS, "en"), (replay.collect.YTM_VIDEOS, "en"), (replay.collect.YTM_SONGS, "ja")):
                body = {"context": {"client": replay.collect.YTM_CLIENT | {"hl": language}}, "query": song["query"], "params": params}
                key = hashlib.sha256((replay.collect.YTM_SEARCH + json.dumps(body, sort_keys=True)).encode()).hexdigest()[:24]
                with open(os.path.join(out, "raw", key + ".json"), "w", encoding="utf-8") as kept:
                    json.dump({}, kept)
            with contextlib.redirect_stderr(io.StringIO()):
                replay.prepare(out, require_answers=True)
            with open(os.path.join(out, "replay.json"), encoding="utf-8") as kept:
                [prepared] = json.load(kept)
            for name in ("songs", "videos", "songs-ja"):
                self.assertFalse(os.path.isabs(prepared[name]))
                self.assertTrue(prepared[name].startswith("raw" + os.sep))
                self.assertTrue(os.path.isfile(os.path.join(out, prepared[name])))
            self.assertEqual("米津玄師", prepared["artist"])
            self.assertEqual(255_000, prepared["lengthMs"])
            self.assertEqual("Lemon 米津玄師", prepared["query"])

    def test_answers_never_kept_are_none(self):
        with tempfile.TemporaryDirectory() as out:
            song = dict(LEMON, id=1, album="Lemon - Single", lengthMs=255_000, editionsMs=[], query="Lemon Kenshi Yonezu")
            with open(os.path.join(out, "songs.json"), "w", encoding="utf-8") as kept:
                json.dump([song], kept)
            with contextlib.redirect_stderr(io.StringIO()):
                replay.prepare(out)
            with open(os.path.join(out, "replay.json"), encoding="utf-8") as kept:
                [prepared] = json.load(kept)
            self.assertIsNone(prepared["songs"])
            self.assertIsNone(prepared["videos"])
            self.assertFalse(prepared["appleDown"])
            self.assertIsNone(prepared["sourceLengthMs"])
            with contextlib.redirect_stderr(io.StringIO()):
                replay.prepare(out, apple_down=True, source_length=True)
            with open(os.path.join(out, "replay.json"), encoding="utf-8") as kept:
                [prepared] = json.load(kept)
            self.assertTrue(prepared["appleDown"])
            self.assertEqual(255_000, prepared["sourceLengthMs"])

            with self.assertRaisesRegex(ValueError, "Missing YouTube Music or Deezer answer"):
                replay.prepare(out, require_answers=True)


class RunTest(unittest.TestCase):
    @patch("replay.subprocess.run")
    def test_both_apple_states_are_requested_in_one_build(self, run):
        run.return_value.stdout = "/checkout\n"
        replay.run("/corpus", "head", both=True, require_proofs=True, probe=True)
        env = run.call_args_list[1].kwargs["env"]
        self.assertEqual("1", env["MATCHCHECK_BOTH"])
        self.assertEqual("head", env["MATCHCHECK_LABEL"])
        self.assertEqual("1", env["MATCHCHECK_REQUIRE_PROOFS"])
        self.assertEqual("1", env["MATCHCHECK_PROBE"])

    @patch("replay.collect.fetch")
    def test_candidate_searches_are_captured_by_store_and_term(self, fetch):
        fetch.return_value = {"results": [{"trackId": 17}]}
        with tempfile.TemporaryDirectory() as out:
            with open(os.path.join(out, "missing-proofs.json"), "w", encoding="utf-8") as missing:
                json.dump(["JP|ジェラス 八神純子"], missing)
            with open(os.path.join(out, "missing-aliases.json"), "w", encoding="utf-8") as missing:
                json.dump([], missing)
            with contextlib.redirect_stderr(io.StringIO()):
                replay.capture_proofs(out)
            with open(os.path.join(out, "candidate-proofs.json"), encoding="utf-8") as kept:
                self.assertEqual({"JP|ジェラス 八神純子": [{"trackId": 17}]}, json.load(kept))
            term = "%E3%82%B8%E3%82%A7%E3%83%A9%E3%82%B9%20%E5%85%AB%E7%A5%9E%E7%B4%94%E5%AD%90"
            fetch.assert_called_once_with(out, f"https://itunes.apple.com/search?term={term}&entity=song&limit=10&country=JP", pause=0.3)
            with contextlib.redirect_stderr(io.StringIO()):
                replay.capture_proofs(out)
            self.assertEqual(1, fetch.call_count)
            with open(os.path.join(out, "candidate-proofs.json"), "w", encoding="utf-8") as kept:
                json.dump({"JP|ジェラス 八神純子": {}}, kept)
            with contextlib.redirect_stderr(io.StringIO()):
                replay.capture_proofs(out)
            self.assertEqual(2, fetch.call_count)

    @patch("replay.collect.fetch")
    def test_a_regional_artist_lookup_is_captured_by_id(self, fetch):
        artist = {"artistId": 23, "artistName": "Artist"}
        fetch.return_value = {"results": [artist]}
        with tempfile.TemporaryDirectory() as out:
            for name, missing in [("proofs", ["artist:KR|23"]), ("aliases", [])]:
                with open(os.path.join(out, f"missing-{name}.json"), "w", encoding="utf-8") as kept:
                    json.dump(missing, kept)
            with contextlib.redirect_stderr(io.StringIO()):
                replay.capture_proofs(out)
            fetch.assert_called_once_with(out, "https://itunes.apple.com/lookup?id=23&country=KR", pause=0.3)
            self.assertEqual({"artist:KR|23": [artist]}, replay.read_json(os.path.join(out, "candidate-proofs.json")))

    @patch("replay.collect.fetch", return_value=None)
    def test_a_failed_candidate_search_is_not_saved_as_empty(self, fetch):
        with tempfile.TemporaryDirectory() as out:
            with open(os.path.join(out, "missing-proofs.json"), "w", encoding="utf-8") as missing:
                json.dump(["JP|song artist"], missing)
            with self.assertRaisesRegex(ValueError, "Apple did not answer"):
                replay.capture_proofs(out)
            self.assertFalse(os.path.exists(os.path.join(out, "candidate-proofs.json")))


if __name__ == "__main__":
    unittest.main()
