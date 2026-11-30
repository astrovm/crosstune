# Issue #1333: TIDAL search answers 401 to the shared token

TIDAL matching works again in the app and the extension. TIDAL's search still answers 401 to the shared web token, but its ISRC and barcode lookups still answer 200. Deezer's public search gives those codes, so the fix finds TIDAL matches through them.

- Branch with the fix: `fix/tidal-search`
- Head of the fix: `be099c02a55999e217d2bef8710855db6626103c`
- This report is on `scratch/tidal-search-report`, which is based on that head.

## 1. Status of each issue item

1. **Measure which TIDAL routes still answer without a user:** done. 18 requests were tested with the web token that is already in the repo. The ISRC lookup and the barcode lookup answer 200. Every search route answers 401, 400 or 404.
2. **Use a working route in the app and the extension:** done.
   a. Songs: Deezer's track search gives the ISRC. `tidal /v1/tracks?isrc=` then gives the copies on TIDAL. The match is the most popular copy with the same name, artist and length.
   b. Albums: Deezer's album search gives the album, and `deezer album/ID` gives its barcode. `tidal /v1/albums?upc=` then gives the album on TIDAL.
   c. Artists: Deezer gives one of the artist's songs. The match is the credited artist on that song's TIDAL copy, if the name matches.
3. **Tests on a fake that answers as the real route does:** done. The fixtures are real answers from 2026-11-30, trimmed. They are in `extension/test/fixtures/` and `app/src/test/resources/tidal/`. The tests fail on `origin/main` and pass on the branch.
4. **Keep the search page as the fallback:** done. If Deezer or TIDAL has no match, the TIDAL search URL opens, as before.
5. **Privacy text:** updated, because Deezer now gets the title and artist for TIDAL links, and TIDAL gets an ISRC or a barcode.
   a. README's Privacy section is updated.
   b. `privacy_body` is updated in all 16 `site/strings/` files. Spanish uses voseo. The `docs/` pages are rebuilt.
   c. The store text did not change. Its last paragraph already says that the title and artist go to the services that find a song, and it links the privacy page.

## 2. Measurements

All of these were measured on 2026-11-30 from a cloud machine, with the shared web token in the `x-tidal-token` header and `countryCode=US`. The token value is not written here. It is the one already in the repo.

### TIDAL routes

| # | Request | Status |
|---|---|---|
| 1 | `api.tidal.com/v1/search/tracks?query=Africa%20Toto&limit=10` | 401, subStatus 6007 |
| 2 | `api.tidal.com/v1/search?types=TRACKS` | 401 |
| 3 | `api.tidal.com/v1/search/top-hits` | 401 |
| 4 | `api.tidal.com/v1/search/artists` | 401 |
| 5 | `api.tidal.com/v1/tracks?isrc=USSM19801941` | **200**, 41 items (with `limit=100`, the most popular is Toto IV, id 539204, popularity 91) |
| 6 | `api.tidal.com/v1/tracks/byIsrc/USSM19801941` | 404 |
| 7 | `api.tidal.com/v1/tracks?filter[isrc]=…` | 400 |
| 8 | `api.tidal.com/v1/tracks/1566` | 200 |
| 9 | `api.tidal.com/v1/albums?upc=074643772822` | **200**, Toto IV, id 539203 (the 13-digit form also works) |
| 10 | `api.tidal.com/v1/albums?barcodeId=…` | 500 |
| 11 | `api.tidal.com/v1/albums/byBarcodeId/…` | 404 |
| 12 | `api.tidal.com/v1/pages/search` | 404 |
| 13 | `api.tidal.com/v2/search` | 400, "Token is missing" |
| 14 | `api.tidal.com/v1/artists/5907/albums` and `/toptracks` | 200 |
| 15 | `listen.tidal.com/v1/search` and `/v2/search` | 301 |
| 16 | `openapi.tidal.com/v2/searchResults` | 401, needs an `Authorization` header |
| 17 | `tidal.com/search` | 403 |
| 18 | `tidal.com/browse/search` | 301 |

### Deezer (public API, no token)

19. `search/track` results include `isrc`. Rick Astley's "Never Gonna Give You Up" gives GBARL9300135. TIDAL has 8 copies of it, and the most popular is 491206012.
20. `album/302127` includes `upc` 724384960650. TIDAL gives album 1550545 for it.
21. `search/album` results do not include `upc`, so each album needs one more Deezer request.
22. `artist/ID/top` results do not include `isrc`, so artists are found through `search/track`.

### Live tries of the extension's `scripts/try.mjs`, on main and on the branch

Run with `COUNTRY=US` against the real services.

| Link | `origin/main` | `fix/tidal-search` |
|---|---|---|
| Spotify track (Rick Astley) | leave | track/491206012 |
| Deezer track 1079668 | leave | track/539204 |
| Deezer album 302127 | leave | album/1550545 |
| Deezer artist 215 | leave | artist/76 |
| Spotify artist (Rick Astley) | not run | artist/1798 (3 of 3; one earlier run gave "leave", probably a network error) |
| Apple song (Rick Astley) | not run | track/491206012 |
| Deezer track 3135556 | not run | track/1550549 |

"leave" means no match: the link stays where it is.

### Tests

23. Extension on main's code with the new tests: 5 tests fail (unplanned requests) and 170 pass. On the branch, 175 pass, the typecheck passes, and `npm run package` passes.
24. App `ExactMatcherTest` on main's code with the new tests: 4 tests fail. On the branch, `ExactMatcherTest`, `ServiceApisTest` and `LinkResolverTest` pass, 308 tests in all.
25. More app tests on the branch, 895 in all, pass:
    a. `MainActivityTest`: 353
    b. `MainViewModelTest`: 245
    c. `UiStateTest`: 7
    d. `MatcherCasesTest`: 53
    e. `DestinationStoreTest`: 11
    f. `PracticeTriesTest`: 1
    g. `LinkInterceptionTest`: 28
    h. `PracticeCardsTest`: 156
    i. `PlayQueueTest`: 41
26. Kover shows that every changed line and branch is covered. `:app:detekt` and `:app:lintDebug` pass.
27. The site checks pass: language 9/9 and media 8/8.

### Inferred, not measured

28. The app should give the same TIDAL links as the extension, because it uses the same logic and the same fixtures. The app was not run against the live services or on a phone.
29. TIDAL can close the ISRC and barcode routes the same way it closed search. Nothing checks them on a schedule.

## 3. What was not done, and why

30. **No PR and no comments.** `gh` is not signed in here, and the brief gives these to the parent agent.
31. **No phone or emulator check.** The cloud machine has none. Only the Robolectric tests and the extension's live tries cover the change.
32. **No full `:app:ci` and no PIT.** The brief excludes them. CI runs on the PR.
33. **No scheduled check against the real services.** This is item 2 of the issue's "To decide" section. It needs a decision on where it runs and who reads its results. A draft issue is in section 5.
34. **Remaining limits of the fix:**
    a. Matching now depends on Deezer. A song that Deezer does not have opens TIDAL's search.
    b. An artist is found through one of their songs, and the TIDAL artist must have the same name.

## 4. Draft PR

**Title:** `fix(matcher): find TIDAL songs, albums and artists by ISRC and barcode`

**Body:**

````markdown
Closes #1333

TIDAL's search now answers 401 to the shared web token, so Crosstune and the extension could not find any song, album or artist there. TIDAL's ISRC and barcode lookups still answer with the same token. Deezer's public search gives those codes, so this PR finds TIDAL matches through them.

## Changes

1. Extension: `apis.ts` drops `tidalSearch` and adds `deezer()`, `deezerSearch()`, `tidalTracksByIsrc()` and `tidalAlbumsByUpc()`. They send the same token and a country code.
2. Extension: `matcher.ts` finds TIDAL matches in three ways:
   a. Songs: Deezer's track search gives at most 3 different ISRCs. TIDAL gives the copies of each one. The most popular copy with the same name, artist and length (within 8 s) is the match.
   b. Albums: Deezer's album search gives at most 3 albums. Deezer gives the barcode of each one, and TIDAL gives the album for that barcode.
   c. Artists: Deezer gives one of the artist's songs with an ISRC. The match is the credited TIDAL artist with the same name.
3. Extension: `asLongFirst()` is split out of `asLongAs()` and reused.
4. Extension: 5 tests replace the old TIDAL search test. Their fixtures are real answers from 2026-11-30, trimmed. `tidal-search-tracks.json` is deleted.
5. Extension: the version goes from 0.4.0 to 0.4.1.
6. App: `ServiceApis.kt` drops `tidalSearch` and adds `tidalTracksByIsrc()` and `tidalAlbumsByUpc()`.
7. App: `ExactMatcher.kt` has the same song, album and artist logic as the extension. `searchDeezer` now calls a new `deezer()`, which throws when Deezer answers with an error.
8. App: TIDAL is added to `partlyKnown`, because a match now depends on Deezer having the song.
9. App: new tests in `ExactMatcherTest` and `ServiceApisTest` use the same real fixtures. Existing TIDAL tests now get their matches by ISRC.
10. README: the supported links section says how TIDAL matches are found. The Privacy section says that, for TIDAL, the title and artist go to Deezer's search, and TIDAL gets the ISRC or the barcode.
11. Site: `privacy_body` in all 16 languages says the same, and the "updated" date is November 30, 2026. `docs/` is rebuilt.

## Before and after

Measured on 2026-11-30, with the shared token and `countryCode=US`:

| Request | Status |
|---|---|
| `/v1/search/tracks`, `/v1/search`, `/v1/search/top-hits`, `/v1/search/artists` | 401 |
| `openapi.tidal.com/v2/searchResults` | 401 |
| `/v1/tracks?isrc=USSM19801941` | 200 |
| `/v1/albums?upc=074643772822` | 200 |

Extension `scripts/try.mjs`, live:

| Link | Before | After |
|---|---|---|
| Spotify track (Rick Astley) | leave | track/491206012 |
| Deezer track 1079668 | leave | track/539204 |
| Deezer album 302127 | leave | album/1550545 |
| Deezer artist 215 | leave | artist/76 |
| Spotify artist (Rick Astley) | not run | artist/1798 |

Tests:

1. Extension: 5 new tests fail on main and pass here. All 175 pass.
2. App: 4 tests in `ExactMatcherTest` fail on main and pass here. 1,203 focused tests pass. `:app:detekt` and `:app:lintDebug` pass. Kover covers every changed line.

## Not fixed

1. Nothing checks TIDAL's ISRC and barcode routes against the real service on a schedule. If TIDAL closes them, matching breaks again without a warning. See the new issue.
2. A song that Deezer does not have opens TIDAL's search, as it did before this PR.
3. This was not checked on a phone.

## Done when

- [ ] CI passes (`:app:ci` and the extension's checks).
- [ ] On a phone, a Spotify song link opens on TIDAL as the right track.
- [ ] On a phone, a Deezer album link opens on TIDAL as the right album.
- [ ] The extension 0.4.1 is released.
````

## 5. Draft comments

### On Issue #1333

```markdown
TIDAL's search answers 401 (subStatus 6007) to the shared token on every route I tested, on api.tidal.com and on openapi.tidal.com. With the same token, `/v1/tracks?isrc=` and `/v1/albums?upc=` still answer 200.

Deezer's public search gives a song's ISRC and an album's barcode, so the fix finds TIDAL matches through those codes. Artists are found through one of their songs. If Deezer has no match, TIDAL's search page opens, as before. The full list of requests and their status is in the PR.

The privacy text now says that, for TIDAL, the title and artist go to Deezer's search, and TIDAL gets only the ISRC or the barcode.

A scheduled check against the real services is still open. It is in a new issue.
```

### New issue (draft)

```markdown
Title: Check the real music services on a schedule

TIDAL closed its search to the shared token (#1333), and nothing told us until users saw it. The ISRC and barcode routes that replace it can close the same way.

Proposal: a scheduled workflow runs the extension's `scripts/try.mjs` on a few fixed links for each service. It opens an issue when a link that matched before no longer matches.

To decide:
1. Where it runs and how often.
2. Which country it runs from, since catalogues differ.
3. Who gets the failures.
```

## 6. Branch of the fix

35. **Branch:** `fix/tidal-search`
36. **Head:** `be099c02a55999e217d2bef8710855db6626103c`
37. **Commits:**
    a. `1dea2a0b` fix(extension): find songs, albums and artists on TIDAL by ISRC and barcode
    b. `1fecd43e` chore(extension): release 0.4.1 with TIDAL matching back
    c. `09dfdd75` docs(privacy): say TIDAL is found through Deezer's search, by ISRC and barcode
    d. `be099c02` fix(matcher): find songs, albums and artists on TIDAL by ISRC and barcode

## 7. Review fixes

An agent review of PR #1361 found 8 items. This section gives the result of each, with the measurements. All live measurements were made on 2026-11-30 from this cloud machine, with public links and no account. Each fix is in the app and in the extension, with one commit per item, on `fix/tidal-search`.

### Result of each finding

38. **Finding 1, one bad candidate stopped the lookup:** fixed in `f2207823`, with a fixture in `14a4046d`.
    a. A Deezer error on one album page, or a TIDAL error on one ISRC or barcode, now skips that candidate. The next candidate is tried.
    b. Deezer code 4 (quota) and code 700 (busy) still fail the whole lookup, as on `main`.
    c. Deezer code 800 ("no data") means the item is gone. That candidate is skipped and is not a failure.
    d. Any other error counts as a failure for that candidate. If no candidate is found after a failure, the lookup gives no answer (`Failed` in the app, `leave` in the extension), not "missing", because the failed one may have been the match.
    e. Deezer's real error codes, measured live:
       - A deleted album (`album/9`): `{"type":"DataException","message":"no data","code":800}`. Fixture: `deezer-album-gone.json`.
       - A bad request (`search/track?q=`): `{"type":"ParameterException","message":"empty parameter","code":500}`. Fixture: `deezer-bad-request.json`.
       - An unknown path (`search/foo`): `{"type":"InvalidQueryException",...,"code":600}`. Not kept as a fixture: the app never asks such a path.
       - Code 4 could not be caused on purpose. Its value comes from Deezer's documentation and from `main`, which already treats it as busy.
    f. Tests: `oneTidalCodeThatFailsIsPassedOverForTheNext` (app) and "one TIDAL code that fails is passed over for the next, and none found then is no answer" (extension). Both failed before the fix and pass after.
39. **Finding 2, cost:** fixed in `7e1d0562`.
    a. The candidates are now looked up at the same time. The first candidate in order of preference that matches wins, not the first to answer.
    b. Tests hold the likeliest candidate's answer until the next one is asked. They check that both are asked at once and that the likeliest still wins. Both tests failed on the old sequential code and pass now.
    c. Live times are in "Measurements" below.
40. **Finding 3, an artist was not found:** fixed in `1635d458`.
    a. When no song in Deezer's top 10 for the name is by the artist, the lookup now uses Deezer's artist search. It takes the first artist with that name, then that artist's most played song (`artist/ID/top?limit=1`), then that song's page for its ISRC (`track/ID`). Deezer's top-songs list gives no ISRC, so the song's page is needed. TIDAL is then asked by that ISRC, as before.
    b. Found now, and checked by their albums on TIDAL: Can (TIDAL artist 3544811), Yello (71663554), Ride (3580102), shame (8554178), Lamb (211).
    c. The reviewer's case, Love (Arthur Lee's band), is still not found. Love is not on Deezer: "Forever Changes" and "Alone Again Or" by Love give no result, and Deezer's artist search shows only other artists named Love, at position 46 or lower of 100. TIDAL's search opens, as before. See the draft issue below.
    d. Tests use Deezer's and TIDAL's real answers for Can: `anArtistNoneOfWhoseSongsDeezerFindsByTheNameIsFoundByTheirOwnMostPlayed` (app) and "an artist none of whose songs Deezer finds by the name is found by their own most played" (extension). Both failed before the fix and pass after.
41. **Finding 4, a clean album opens the explicit edition:** not fixed. A draft issue is below.
    a. Deezer says which edition is explicit. `search/album` rows have `explicit_lyrics`. `album/ID` has `explicit_lyrics` and `explicit_content_lyrics`. For DAMN., album 39949511 is explicit and 39941941 is clean.
    b. TIDAL says it too. `albums?upc=` gives `explicit`: 72694579 is `true` (UPC 602557608717) and 72694621 is `false` (UPC 602557608724).
    c. The link's own album does not say it. `MusicMetadata` in the app and `Metadata` in the extension have no explicit flag. The app's `linkExplicitness` is for songs only, through Apple's editions. So the brief's condition is not met, and the code did not change.
42. **Finding 5, store privacy text:** fixed in `ad40d31f`. `extension/store/README.md` now says, in the host permissions and in the data usage text, that TIDAL is found through Deezer's search, and that TIDAL gets the song's ISRC or the album's barcode.
43. **Finding 6, trim:** fixed in `5b2fdc58`. The app now trims the ISRC and the barcode, as the extension does. Measured: TIDAL gives 8 copies for `GBARL9300135` and 0 for the same code with spaces around it. The app's test gives the codes with spaces. It failed before the fix (`expected:<[X1]> but was:<[ X1 ]>`) and passes after.
44. **Finding 7, comments:** fixed in `ce8affb6`.
    a. `ServiceApis.kt` and `apis.ts`: the ISRC lookup takes "the first 100" copies, not "all of them".
    b. `findArtistOnTidal` in both: "the first artist of that name credited on TIDAL's copies of it, most played first".
    c. README: "What Deezer doesn't have, or TIDAL doesn't have under Deezer's code, opens TIDAL's search."
45. **Finding 8, missing tests:** fixed in `2c924705` for the extension. The app's tests already had these cases.
    a. A blank ISRC or UPC is skipped, and a code with spaces is trimmed.
    b. TIDAL copies credited to someone else are passed over.
    c. A song, album or artist that is not found opens TIDAL's search.
    d. An error in the middle of the loop is the finding 1 test.
    e. Each case was checked by changing the code: no trim of the ISRC, no trim of the barcode, no skip of a blank barcode, and no check of the credited name. The new test failed for each change.

### Measurements

46. **Finding 2, worst album case, live, measured:** the extension's `decide()` for the Deezer album link of DAMN. (`https://www.deezer.com/album/39941941`) to TIDAL, with the request trace of `scripts/try.mjs`. TIDAL's answers were emptied so that every candidate is tried, which is the worst case. Five runs each. The time is from the first Deezer search to the end of the last request.

    | Candidates | Before (ms) | Median before | After (ms) | Median after | Requests |
    |---|---|---|---|---|---|
    | 2 | 837, 770, 900, 892, 748 | 837 | 756, 588, 511, 657, 581 | 588 | 5 |
    | 3 (third: real album 58993682) | 992, 1068, 920, 997, 909 | 992 | 725, 574, 945, 628, 519 | 628 | 7 |

47. **Finding 2, at the reviewer's latency, inferred:** with the reviewer's per-request times on mr (Deezer 0.7 s, TIDAL 0.35 s), 3 candidates take about 3.85 s before and about 1.75 s after. This is computed from those times, not measured.
48. **Finding 3, live, measured:** the extension's `lookFor("tidal", ...)` for an artist name.

    | Artist | Before: result, requests, ms | After: result, requests, ms |
    |---|---|---|
    | Can | search, 1 | artist/3544811, 5 |
    | Yello | search, 1 | artist/71663554, 5 |
    | Ride | search, 1 | artist/3580102, 5 |
    | shame | search, 1 | artist/8554178, 5 |
    | Lamb | search, 1 | artist/211, 5 |
    | Love | search, 1 | search, 2, 643 |
    | Queen (control) | found, 2, 659 | found, 2, 446 |

    a. "search" means the lookup found nothing and TIDAL's search page opens. Before the fix, each "search" took 250 to 460 ms. After the fix, each of the 5 artists found took 1141 to 1405 ms.
    b. The 5 requests after the fix are: Deezer track search, Deezer artist search, the artist's top song, that song's page, and TIDAL by ISRC. They run one after the other, because each needs the one before.
    c. An artist that a song by the name already finds keeps its 2 requests.
49. **Finding 3, at the reviewer's latency, inferred:** 4 Deezer requests at 0.7 s and 1 TIDAL request at 0.35 s is about 3.15 s. This is under the matcher's 5 s limit. If the fallback times out, the result is TIDAL's search, as before the fix.
50. **Checks run before the push:**
    a. App: `ExactMatcherTest` (287), `ServiceApisTest` (7), `LinkResolverTest` (17) and `MatcherCasesTest` (53) pass. `:app:detekt` reports 0 code smells. `:app:lintDebug`, run on its own, passes.
    b. Kover, on the lines changed since `be099c02` in `ExactMatcher.kt` and `ServiceApis.kt`: no line is missed. Two lines miss one branch each (a Deezer top-songs answer with no `data` key, and a Deezer error with no code). The gate is line coverage, so it holds.
    c. Extension: `npm test` (179 pass), `npm run typecheck` and `npm run package` pass.
    d. Gradle ran with JDK 25 and Maven Central through Google's mirror, from an init script in the scratch folder, because Maven Central answered this machine's Gradle with 429. The project's build files did not change.

### What could not be done

51. No phone check. This machine has no device.
52. Deezer's quota error (code 4) could not be caused on purpose, so its fixture is written by hand.
53. Love cannot be found through Deezer, because Deezer does not have the band.
54. In this sandbox, Akamai sometimes answered 403 to Node's fetch on `api.deezer.com`. The measurement scripts sent a browser user agent and retried, and runs with a 403 were left out. `scripts/try.mjs` did not change for this, because the browser extension sends a browser user agent.
55. No PR comment and no issue were opened, because `gh` is not signed in here.

### Draft issues

```markdown
Title: A clean album link can open the explicit edition on TIDAL

A link to the clean edition of an album (for example Kendrick Lamar's DAMN., Deezer album 39941941) can open the explicit edition on TIDAL, and the other way round. This was so before PR #1361, too.

Measured on 2026-11-30:
1. Deezer says which edition is explicit: `explicit_lyrics` on search rows, and `explicit_lyrics` and `explicit_content_lyrics` on `album/ID`.
2. TIDAL says it: `explicit` on `albums?upc=` (72694579 true, 72694621 false).
3. The link's own album does not: `MusicMetadata` (app) and `Metadata` (extension) carry no explicit flag. The app's `linkExplicitness` covers songs only.

Possible fix:
1. Read the edition from the link where the service gives it, and carry it in the metadata.
2. For a Deezer album link, look up its own barcode on TIDAL directly, which gives the same edition with no search.
3. Prefer the candidate whose `explicit_lyrics` matches.
```

```markdown
Title: Artists that Deezer doesn't have open TIDAL's search

TIDAL artists are found through Deezer (PR #1361). An artist that Deezer does not have, such as Love (Arthur Lee's band, "Forever Changes"), cannot be found that way, so TIDAL's search opens. Measured on 2026-11-30: Deezer finds no song or album by that Love, and its artist search lists only other artists named Love.

A fix needs another public source of an ISRC for the artist, such as MusicBrainz recordings, and a check that it is the same artist.
```

### Branch after the review fixes

56. **Branch:** `fix/tidal-search`
57. **Head:** `14a4046d0d49579fc3edf92b1cf79df8d3b8bad0`
58. **Commits after `be099c02`:**
    a. `f2207823` fix(matcher): pass over one TIDAL candidate that fails, not the whole lookup
    b. `7e1d0562` perf(matcher): look up the TIDAL candidates at once
    c. `1635d458` fix(matcher): find a TIDAL artist through Deezer's artist search when no song by the name is theirs
    d. `ad40d31f` docs(extension): say in the store's privacy text that TIDAL is found through Deezer
    e. `5b2fdc58` fix(matcher): trim the ISRC and barcode Deezer gives before asking TIDAL
    f. `ce8affb6` docs(matcher): say what the TIDAL lookups do in their comments and README
    g. `2c924705` test(extension): cover TIDAL codes that are blank, spaced or credited to someone else
    h. `14a4046d` test(matcher): keep Deezer's real answer to a bad request as a fixture

## 8. Mutants

CI's mutation run on `14a4046d` caught 64 of 70 changes to the app's code. The 6 that survived are all in `app/src/main/java/com/astrovm/crosstune/ExactMatcher.kt`. Each now fails a new test in `ExactMatcherTest`. The new tests use made-up songs ("Paper Lanterns" and "Harbor Lights" by "The Quiet Harbor"). I applied each mutant by hand to the source at `14a4046d` and ran the new tests plus `oneTidalCodeThatFailsIsPassedOverForTheNext`. Without the mutants, all of them pass.

### Each mutant

59. **Line 545, `asLongFirst`: `<= SAME_LENGTH_MS` changed to `<`.**
    a. Test: `theDeezerSongAsLongAsTheLinkIsLookedUpOnTidalFirst`. Deezer gives two songs with the same name: an edit of 260 s first, then the song of 208 s. The link's length decides which TIDAL track opens. Exactly 208 s, or exactly `SAME_LENGTH_MS` shorter, gives the 208 s song (track 2). 1 ms more than that gives the order Deezer found (track 1).
    b. With the mutant: `expected:<Found(url=https://tidal.com/browse/track/2)> but was:<Found(url=https://tidal.com/browse/track/1)>`.
60. **Line 573, `DeezerError.code` getter replaced with 0.**
    a. Test: `anAlbumDeezerNoLongerHasIsPassedOverAndNoneLeftIsMissing`. Deezer's search gives two albums. Album 1's page answers code 800 ("no data", the real answer for a deleted album). Album 2 matches, so TIDAL album 8 opens. When album 2 also answers 800, the answer is `Missing`, so TIDAL's search opens.
    b. With the mutant: `expected:<Missing> but was:<Failed>`. `oneTidalCodeThatFailsIsPassedOverForTheNext` also fails: Deezer's busy answer (code 4) no longer stops the lookup.
61. **Line 676, `findSongOnTidal`: `optLong("duration") * 1000` changed to `/ 1000`.** This line picks among TIDAL's copies of one ISRC, not among Deezer's songs. The Deezer song order is line 674, and its mutants were already caught.
    a. Test: `theTidalCopyAsLongAsTheLinkWinsOverAMorePlayedEdit`. One ISRC is on TIDAL twice: a radio edit of 180 s played most, and the song of 208 s. A link of 208 s opens the 208 s copy (track 4). A link with no length opens the most played copy (track 3).
    b. With the mutant: `expected:<Found(url=https://tidal.com/browse/track/4)> but was:<Found(url=https://tidal.com/browse/track/3)>`.
62. **Line 676, the same length function returns 0.** The same test fails, with the same message as item 61b.
63. **Line 738, `firstFound`'s `finally`: `tries.forEach { it.cancel() }` removed.**
    a. Test: `theLikeliestCodeFoundAnswersWithoutWaitingForTheNext`. Deezer gives two ISRCs. TIDAL answers the first, a match, only once the second was asked. The second's request hangs for twice the lookup's limit. The match must open (track 1), and the second ISRC must have been asked.
    b. With the mutant: `expected:<Found(url=https://tidal.com/browse/track/1)> but was:<Failed>`. Without the cancel, `coroutineScope` waits for the hanging request. The lookup reaches its 5 s limit, and TIDAL's search opens instead of the match.
    c. The first try replaced the line with `Unit`. That did not compile (`Expression is unused`, under `-Werror`). The run above removed the line.
64. **Line 746, `tried`: the `DeezerError && code == DEEZER_NO_DATA` condition negated.** The same test as item 60 fails, with the same message. `oneTidalCodeThatFailsIsPassedOverForTheNext` also fails.

### Runs

65. **With each mutant, measured.** Each run is the 5 tests named above, one Gradle run per mutant:

    | Mutant | Tests that fail |
    |---|---|
    | 59, line 545 | 1: `theDeezerSongAsLongAsTheLinkIsLookedUpOnTidalFirst` |
    | 60, line 573 | 2: `anAlbumDeezerNoLongerHasIsPassedOverAndNoneLeftIsMissing`, `oneTidalCodeThatFailsIsPassedOverForTheNext` |
    | 61, line 676 `/ 1000` | 1: `theTidalCopyAsLongAsTheLinkWinsOverAMorePlayedEdit` |
    | 62, line 676 returns 0 | 1: `theTidalCopyAsLongAsTheLinkWinsOverAMorePlayedEdit` |
    | 63, line 738 | 1: `theLikeliestCodeFoundAnswersWithoutWaitingForTheNext` |
    | 64, line 746 | 2: `anAlbumDeezerNoLongerHasIsPassedOverAndNoneLeftIsMissing`, `oneTidalCodeThatFailsIsPassedOverForTheNext` |

66. **Without mutants, measured:** `ExactMatcherTest` (291) and `ServiceApisTest` (7) pass, and `:app:detekt` finds nothing. No mutant was found to be equivalent.

### The extension

67. **Same behavior, measured:** a scratch test, not committed, ran the extension's `lookFor` on the same four cases.
    a. The length bound, `<= SAME_LENGTH_MS`, gives the same tracks as the app.
    b. The TIDAL copy as long as the link wins over a more played edit.
    c. Code 800 on one album skips it, and 800 on every album is `missing`.
    d. The likeliest code found answers at once (0 ms) while the next request never answers.
68. **One difference, not a bug:** the extension does not cancel the request it no longer needs. JavaScript's `fetch` here gets no abort signal, so that request keeps running in the background. The extension does not wait for it, so the answer comes at once, as in the app. The extension's code did not change.

### CodeQL

69. **2 alerts, "Incomplete URL substring sanitization":** `extension/test/destination.test.ts` lines 192 and 311 on `14a4046d`. Both found TIDAL requests with `url.includes("api.tidal.com")`. Fixed in `f86f56b1`:
    a. A helper, `toTidal(url)`, checks `new URL(url).host === "api.tidal.com"`. Both assertions use it.
    b. Line 311 (now 316) also checks the path with `new URL(url).pathname.endsWith("/top")`.
    c. `npm test` (179 pass) and `npm run typecheck` pass.
70. **Each assertion still fails when what it guards breaks, measured.** Each check changed the extension's code by hand. Each also widened its test's fake answers for that run, because a request the fake does not expect fails earlier:
    a. The ISRC is not trimmed: the assertion on line 197 fails (TIDAL is asked for `" X1 "`).
    b. Another artist's top songs are asked when no artist has the name: the assertion on line 316 fails (path check).
    c. TIDAL is asked when no artist has the name: the assertion on line 316 fails (host check).

### Branch after the mutant tests

71. **Branch:** `fix/tidal-search`
72. **Head:** `f86f56b1f03e87126ab49ff5c2e011d61ac62e4b`
73. **New commits:**
    a. `fbbebce3` test(matcher): cover the TIDAL lookups' length order, Deezer's no data and the cancel
    b. `f86f56b1` test(extension): tell a request to TIDAL by its host, not by text in its URL
