#!/usr/bin/env python3
"""Collect real data to replay the YouTube Music matcher on (replay.py), read-only.

For each artist in ARTISTS, Apple's US store gives songs with Latin names, as a link from
another service would. Apple's JP, KR and TW stores give possible translations by the same
artist and length. Only an identical track ID can answer a lookup. For each song, YouTube Music's song and
video search and Deezer's search are asked as the app asks them. Every answer is kept in
OUT/raw, so replay.py can serve it again without the network.

    python3 scripts/matchcheck/collect.py OUT [--per-artist N] [--native-artist]

With --native-artist, search by the US title and a native-store artist, to exercise names written
otherwise. Songs without another artist name are skipped.

Run it from a home connection. YouTube Music gives a datacenter IP, as a cloud machine has, no song
rows: its song search answers "No results" to every query. So when the first searches all come back
with an empty songs shelf, it stops and says so.

Nothing is sent but searches by an artist's or a song's name.
"""
import argparse
import hashlib
import json
import os
import sys
import time
import urllib.parse
import urllib.request

ARTISTS = [
    # Japanese
    "Yoko Takahashi", "Miki Matsubara", "Mariya Takeuchi", "Anri", "Tatsuro Yamashita", "Taeko Ohnuki",
    "Hikaru Utada", "LiSA", "Aimer", "YOASOBI", "Kenshi Yonezu", "RADWIMPS", "Spitz", "The Blue Hearts",
    "Yumi Matsutoya", "Momoe Yamaguchi", "Akina Nakamori", "Seiko Matsuda", "Megumi Hayashibara",
    "Mr.Children", "Southern All Stars", "Masaki Suda", "Eve", "ASIAN KUNG-FU GENERATION", "Kalafina",
    "ClariS", "Junko Yagami", "Hiromi Iwasaki", "Kenji Ozawa", "Hiroshi Sato", "Eiichi Ohtaki",
    "Yellow Magic Orchestra", "Tomoko Aran", "Toshiki Kadomatsu", "Yasuha", "Kiyotaka Sugiyama",
    # Korean
    "Kim Kwang Seok", "Lee Moon Sae", "Sanulrim", "Cho Yong Pil", "Akdong Musician", "10cm",
    "Busker Busker", "Kim Hyun Chul", "Yoo Jae Ha", "Shin Seung Hun", "Lee Sun Hee",
    # Chinese
    "Teresa Teng", "Faye Wong", "Leslie Cheung", "Beyond", "Jacky Cheung", "Eason Chan", "Jay Chou",
    "Anita Mui", "Sally Yeh",
    # Other scripts
    "Kino", "Alla Pugacheva", "Fairuz", "Bird Thongchai", "Haris Alexiou", "Ofra Haza",
]

YTM_SEARCH = "https://music.youtube.com/youtubei/v1/search?prettyPrint=false"
YTM_SONGS = "EgWKAQIIAWoKEAoQAxAEEAkQBQ=="
YTM_VIDEOS = "EgWKAQIQAWoKEAoQAxAEEAkQBQ=="
YTM_CLIENT = {"clientName": "WEB_REMIX", "clientVersion": "1.20240101.01.00", "hl": "en"}
STORES = ["JP", "KR", "TW"]
# Song searches answered with an empty songs shelf, and none with a row, before it stops: from a datacenter IP every one is.
EMPTY_SHELVES_TO_STOP = 5


def fetch(out, url, body=None, pause=0.0):
    """The answer to url, kept in out/raw by what was asked, so it's asked only once."""
    key = hashlib.sha256((url + json.dumps(body, sort_keys=True)).encode()).hexdigest()[:24]
    path = os.path.join(out, "raw", key + ".json")
    if os.path.exists(path):
        with open(path, encoding="utf-8") as kept:
            return json.load(kept)
    data = None if body is None else json.dumps(body).encode()
    request = urllib.request.Request(url, data=data, headers={"Content-Type": "application/json", "User-Agent": "Mozilla/5.0"})
    for attempt in range(4):
        try:
            with urllib.request.urlopen(request, timeout=30) as response:
                answer = json.load(response)
            break
        except Exception as error:  # any failure is retried, then reported
            print(f"  retry {attempt + 1} {url[:80]}: {error}", file=sys.stderr)
            time.sleep(10 * (attempt + 1))
    else:
        return None
    with open(path, "w", encoding="utf-8") as kept:
        json.dump(answer, kept, ensure_ascii=False)
    time.sleep(pause)
    return answer


def apple_search(out, term, store):
    query = urllib.parse.urlencode({"term": term, "entity": "song", "limit": 50, "country": store})
    return (fetch(out, "https://itunes.apple.com/search?" + query, pause=3.5) or {}).get("results", [])


def ytm_body(query, params, language="en"):
    return {"context": {"client": YTM_CLIENT | {"hl": language}}, "query": query, "params": params}


def ytm(out, query, params, language="en"):
    return fetch(out, YTM_SEARCH, ytm_body(query, params, language), pause=0.5)


def song_rows(answer):
    """How many song rows a YouTube Music search answer holds: none for "No results"."""
    if isinstance(answer, dict):
        return ("musicResponsiveListItemRenderer" in answer) + sum(song_rows(value) for value in answer.values())
    if isinstance(answer, list):
        return sum(song_rows(value) for value in answer)
    return 0


def no_song_rows(searched):
    """Why it stops, when YouTube Music gave no song row to any of the [searched] song searches."""
    return (f"YouTube Music gave no song rows for any of the {searched} songs searched. It gives none to a datacenter IP, "
            "as a cloud machine has. Collect from a home connection, into a new OUT folder: OUT/raw keeps these empty answers.")


def deezer(out, query):
    """Deezer's track search, asked as the app asks it: "title artist", ten results."""
    asked = urllib.parse.urlencode({"q": query, "limit": 10})
    answer = fetch(out, "https://api.deezer.com/search/track?" + asked, pause=0.3)
    return None if answer is None or "error" in answer else answer.get("data", [])


def deezer_artists(out, artist):
    asked = urllib.parse.urlencode({"q": artist, "limit": 10})
    answer = fetch(out, "https://api.deezer.com/search/artist?" + asked, pause=0.3)
    return None if answer is None or "error" in answer else answer.get("data", [])


def latin(text):
    return all(ord(c) < 0x250 or not c.isalpha() for c in text)


def recording_key(song):
    return song.get("artistId"), song.get("trackTimeMillis")


def edition_lengths(songs, song):
    return sorted({other["trackTimeMillis"] for other in songs if other["trackName"] == song["trackName"] and other.get("artistId") == song.get("artistId") and other.get("trackTimeMillis")})


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("out")
    parser.add_argument("--per-artist", type=int, default=4)
    parser.add_argument("--native-artist", action="store_true", help="search with the artist's native name")
    args = parser.parse_args()
    os.makedirs(os.path.join(args.out, "raw"), exist_ok=True)
    songs = []
    searched = shelved = 0
    for artist in ARTISTS:
        us = [r for r in apple_search(args.out, artist, "US") if r.get("kind") == "song"]
        native = {}
        for store in STORES:
            for r in apple_search(args.out, artist, store):
                if r.get("kind") == "song" and r.get("artistId") and r.get("trackTimeMillis") and not latin(r.get("trackName", "")):
                    native.setdefault(recording_key(r), []).append({"store": store, "trackId": r.get("trackId"), "title": r["trackName"], "artist": r["artistName"], "album": r.get("collectionName", "")})
        picked = []
        for r in us:
            key = recording_key(r)
            if not r.get("artistId") or not latin(r["trackName"]) or key not in native:
                continue
            # The app removes some edition tags before it searches. Keep plain titles here so the
            # captured query can be checked against the app's own searchQuery in MatchReplayTest.
            if args.native_artist and (any(mark in r["trackName"] for mark in "([") or " - " in r["trackName"]):
                continue
            if args.native_artist and not any(n["artist"] and not latin(n["artist"]) and n["artist"] != r["artistName"] for n in native[key]):
                continue
            if any(p["title"] == r["trackName"] and p["artistId"] == r["artistId"] for p in picked):
                continue
            picked.append({
                "id": r["trackId"], "title": r["trackName"], "artist": r["artistName"], "album": r.get("collectionName", ""),
                "artistId": r["artistId"], "lengthMs": r["trackTimeMillis"], "native": native[key],
                "editionsMs": edition_lengths(us, r),
            })
            if len(picked) >= args.per_artist:
                break
        print(f"{artist}: {len(us)} in US, {len(native)} native lengths, {len(picked)} picked", file=sys.stderr)
        for song in picked:
            native_artist = next((n["artist"] for n in song["native"] if n["artist"] and not latin(n["artist"]) and n["artist"] != song["artist"]), None)
            if args.native_artist and not native_artist:
                continue
            song["askedArtist"] = native_artist if args.native_artist else song["artist"]
            artists = deezer_artists(args.out, song["askedArtist"])
            song["deezerArtistsAnswered"] = artists is not None
            song["deezerArtists"] = [{"id": a.get("id"), "name": a.get("name")} for a in (artists or [])]
            query = f"{song['title']} {song['askedArtist']}"
            songs_answer = ytm(args.out, query, YTM_SONGS)
            if songs_answer is not None:
                searched += 1
                shelved += song_rows(songs_answer) > 0
                if not shelved and searched >= EMPTY_SHELVES_TO_STOP:
                    sys.exit(no_song_rows(searched))
            videos_answer = ytm(args.out, query, YTM_VIDEOS)
            song["ytmSongs"] = songs_answer is not None and "contents" in songs_answer
            song["ytmVideos"] = videos_answer is not None and "contents" in videos_answer
            found = deezer(args.out, query)
            song["deezerAnswered"] = found is not None
            song["deezer"] = [{"title": d.get("title"), "title_short": d.get("title_short"), "title_version": d.get("title_version"), "artist": d.get("artist", {}), "album": d.get("album", {}), "duration": d.get("duration")} for d in (found or [])]
            song["query"] = query
            songs.append(song)
    if searched and not shelved:
        sys.exit(no_song_rows(searched))
    with open(os.path.join(args.out, "songs.json"), "w", encoding="utf-8") as kept:
        json.dump(songs, kept, ensure_ascii=False, indent=1)
    print(f"{len(songs)} songs", file=sys.stderr)


if __name__ == "__main__":
    main()
