import contextlib
import io
import json
import os
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import collect

# What YouTube Music's song search answers a datacenter IP: a "No results" message and no songs shelf.
NO_RESULTS = {"contents": {"tabbedSearchResultsRenderer": {"tabs": [{"tabRenderer": {"content": {"sectionListRenderer": {"contents": [
    {"itemSectionRenderer": {"contents": [{"messageRenderer": {"text": {"runs": [{"text": "No results"}]}}}]}}
]}}}}]}}}


def shelf(*names):
    """A songs shelf with a row for each of [names], as YouTube Music answers a home connection."""
    rows = [{"musicResponsiveListItemRenderer": {"playlistItemData": {"videoId": f"song{at:07d}"}, "flexColumns": [
        {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": name}]}}}
    ]}} for at, name in enumerate(names)]
    return {"contents": {"tabbedSearchResultsRenderer": {"tabs": [{"tabRenderer": {"content": {"sectionListRenderer": {"contents": [
        {"musicShelfRenderer": {"contents": rows}}
    ]}}}}]}}}


class Services:
    """Made-up answers by URL, with no network: Apple has one song by each artist, named in Japanese in Japan's store."""

    def __init__(self, songs_shelf):
        self.songs_shelf = songs_shelf
        self.song_searches = 0

    def fetch(self, _out, url, body=None, pause=0.0):
        del pause
        if url.startswith("https://itunes.apple.com/search"):
            artist = url.split("term=")[1].split("&")[0].replace("+", " ")
            store = url.split("country=")[1].split("&")[0]
            name = "偽の歌" if store == "JP" else "Fake Song"
            song = {"kind": "song", "trackId": len(artist), "artistId": len(artist), "artistName": artist,
                    "trackName": name, "collectionName": "Fake Album", "trackTimeMillis": 90_000}
            if store == "JP":
                other = dict(song, trackId=8)
                del other["collectionName"]
                return {"results": [other, song]}
            return {"results": [song]}
        if url == collect.YTM_SEARCH:
            if body["params"] != collect.YTM_SONGS:
                return NO_RESULTS
            self.song_searches += 1
            return self.songs_shelf(self.song_searches)
        return {"data": []}


class CollectTest(unittest.TestCase):
    def collect(self, artists, songs_shelf):
        services = Services(songs_shelf)
        with tempfile.TemporaryDirectory() as out, patch.object(collect, "ARTISTS", artists), \
                patch.object(collect, "fetch", services.fetch), patch.object(sys, "argv", ["collect.py", out]), \
                contextlib.redirect_stderr(io.StringIO()):
            try:
                collect.main()
            except SystemExit as stop:
                return services.song_searches, str(stop.code), os.path.exists(os.path.join(out, "songs.json"))
            return services.song_searches, None, os.path.exists(os.path.join(out, "songs.json"))

    def test_the_same_artist_and_duration_do_not_give_a_regional_track_the_us_id(self):
        services = Services(lambda _: shelf("偽の歌"))
        with tempfile.TemporaryDirectory() as out, patch.object(collect, "ARTISTS", ["Band"]), \
                patch.object(collect, "fetch", services.fetch), patch.object(sys, "argv", ["collect.py", out]), \
                contextlib.redirect_stderr(io.StringIO()):
            collect.main()
            with open(os.path.join(out, "songs.json"), encoding="utf-8") as kept:
                [song] = json.load(kept)
        self.assertEqual(4, song["id"])
        other = {"store": "JP", "trackId": 8, "title": "偽の歌", "artist": "Band", "album": ""}
        self.assertEqual([other, dict(other, trackId=4, album="Fake Album")], song["native"])

    def test_rows_are_counted_in_a_songs_shelf_only(self):
        self.assertEqual(0, collect.song_rows(NO_RESULTS))
        self.assertEqual(0, collect.song_rows(None))
        self.assertEqual(2, collect.song_rows(shelf("偽の歌", "別の歌")))

    def test_it_stops_when_the_first_song_searches_all_get_an_empty_shelf(self):
        artists = [f"Fake Band {at}" for at in range(collect.EMPTY_SHELVES_TO_STOP + 3)]
        searched, stopped, kept = self.collect(artists, lambda _searched: NO_RESULTS)
        self.assertEqual(collect.EMPTY_SHELVES_TO_STOP, searched)
        self.assertIn(f"no song rows for any of the {collect.EMPTY_SHELVES_TO_STOP} songs searched", stopped)
        self.assertIn("home connection", stopped)
        self.assertFalse(kept)

    def test_it_stops_at_the_end_when_fewer_searches_all_get_an_empty_shelf(self):
        searched, stopped, kept = self.collect(["Fake Band", "Other Band"], lambda _searched: NO_RESULTS)
        self.assertEqual(2, searched)
        self.assertIn("no song rows for any of the 2 songs searched", stopped)
        self.assertFalse(kept)

    def test_a_failed_song_search_is_not_counted_as_an_empty_shelf(self):
        artists = [f"Fake Band {at}" for at in range(collect.EMPTY_SHELVES_TO_STOP + 3)]
        # The first searches fail (no answer after the retries), so only the 3 after them say the shelf is empty.
        failed = collect.EMPTY_SHELVES_TO_STOP
        searched, stopped, kept = self.collect(artists, lambda searched: None if searched <= failed else NO_RESULTS)
        self.assertEqual(len(artists), searched)
        self.assertIn("no song rows for any of the 3 songs searched", stopped)
        self.assertFalse(kept)
        # Searches that all fail say nothing about the shelf, so it goes on.
        searched, stopped, kept = self.collect(artists, lambda _searched: None)
        self.assertEqual(len(artists), searched)
        self.assertIsNone(stopped)
        self.assertTrue(kept)

    def test_one_shelf_with_a_row_is_enough_to_go_on(self):
        artists = [f"Fake Band {at}" for at in range(collect.EMPTY_SHELVES_TO_STOP + 3)]
        searched, stopped, kept = self.collect(artists, lambda searched: shelf("偽の歌") if searched == 2 else NO_RESULTS)
        self.assertEqual(len(artists), searched)
        self.assertIsNone(stopped)
        self.assertTrue(kept)


if __name__ == "__main__":
    unittest.main()
