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

## 9. Second review

A second review read the review fixes at `14a4046d`. It gave 4 items. I checked each against the code and live answers before I changed code. The fixes are on `fix/tidal-search`, one commit per item, in the app and the extension.

### Result of each item

74. **Item 1, the artist fallback can open another artist with the same name: confirmed and fixed in `2e6748e5`.**
    a. The code took the first artist of the name from Deezer's artist search (`firstOrNull` in the app, `.find` in the extension). Deezer does not order that search by fans.
    b. The reviewer's live case did not repeat today. Deezer's song search for "Low" now lists two songs by the band Low (artist 4377), so the first path finds the band, and TIDAL artist 19151 opens from both links. Deezer's artist search now lists the band first, and the other Lows at places 3, 7 and 9. Deezer's order changes over time, so the bug stays real.
    c. The bug is shown with Low's real answers of 2026-11-30, trimmed as the reviewer saw them: Low's own two songs taken out of the song search, and the other Low (15067435, 66 fans) moved first in the artist search. With them, the old code opened TIDAL artist 40977172, another Low, in the app and in the extension.
    d. The link's own Deezer artist ID is there before the lookup. In the app, `uiState.link` and a Recent card's `entry.link` are a `MusicLink` with a numeric ID (`MusicLinks.deezer` requires one). A short link is read as its final link first. In the extension, `decideFor` has `link.id`, also numeric (`links.ts`), and `followShortLink` reads short links first.
    e. The fix, app: `ExactMatcher.lookup` takes the opened link. A Deezer link is kept in `MusicMetadata.url`, so its answer is kept apart from the name's. `artistIsrc` asks `artist/ID/top?limit=1`, then `track/ID` for the ISRC, then TIDAL, with no search by the name. `MainViewModel` passes the link for a pasted link and for a Recent card.
    f. The fix, extension: `Metadata.deezerId` carries a Deezer link's ID from `decideFor` to `artistIsrc`, which does the same as the app.
    g. A link with only the name: Deezer's artist search must list exactly one artist of the name. Two or more give no ISRC, so TIDAL's search opens.
    h. The first path, the first Deezer song by an artist of the name, did not change.
75. **Item 1h, tests: each fails before the fix, measured.** The before runs used the old matcher with only the new `link` parameter added, so the tests compile.
    a. `anArtistNamedLikeOthersOnDeezerIsSearchedForOnTidal` (app) and "an artist named like others on Deezer is searched for on TIDAL" (extension): the Low fixtures from a name only, and from a Spotify link, give TIDAL's search, with no `/top` and no TIDAL request. Before: `expected:<Missing> but was:<Found(url=https://tidal.com/browse/artist/40977172)>`. The extension failed the same way.
    b. `aDeezerArtistLinkFindsItsOwnArtistOnTidalThoughAnotherOfTheNameIsListedFirst` (app) and its extension twin: Deezer's link to 4377 opens TIDAL 19151. The requests are only `artist/4377/top`, `track/1928552717` and TIDAL (the extension also reads `artist/4377` for the link). Before: `expected:<Found(url=https://tidal.com/browse/artist/19151)> but was:<Found(url=https://tidal.com/browse/artist/40977172)>`.
    c. `theOnlyArtistOfTheNameOnDeezerIsFoundOnTidal` (app) and its extension twin: the artist search with the other Lows taken out opens 19151. It passes before and after, as it should: it guards that one artist of the name still opens.
    d. The Can tests changed with the rule. Can's real artist search lists two of the name ("CAN" 2344 and "Can" 10671621), so a name now gives TIDAL's search. One CAN in the search still opens 3544811. Deezer's own link to 2344 opens 3544811 with no search. Before, the two-Can case failed: `expected null, but was:<https://tidal.com/browse/artist/3544811>`.
    e. `MainActivityTest.aDeezerArtistLinkOpensItsOwnArtistOnTidal` and `aRecentDeezerArtistOpensItsOwnArtistOnTidal`: a pasted Deezer link and a Recent card's Open, through the real view model. With `uiState.link` replaced by `null`, the first fails (`listen.tidal.com/search?q=Low`). With `entry.link` replaced by `null`, the second fails the same way.
    f. A first version of the card test called `showHistoryEntry`. That does not reach the Recent lookup (`urlForHistory`), so its mutant survived. The test now taps the card's **Open**, as the user does.
76. **Item 1f, the name rule from a Spotify link: 4 of the 5 artists found earlier now open TIDAL's search.** Can, Yello, Ride and Lamb do. shame is still found. As asked, I did not pick another rule. Deezer's artist search today (limit 10), with each artist of the name:

    | Name | Of the name | Places, IDs and fans |
    |---|---|---|
    | Can | 2 | #1 2344 (32,305), #9 10671621 (61) |
    | Yello | 3 | #0 3353 (46,509), #6 99005492 (20), #7 72290522 (26) |
    | Ride | 3 | #1 1303 (25,243), #3 14054081 (22), #4 107311472 (19) |
    | Lamb | 3 | #0 246 (38,199), #3 381878991 (44), #7 6774319 (52) |
    | shame | 1 | #0 11263136 (18,524) |

    In all 5, the right artist has at least 500 times the fans of every other artist of the name. That is a fact for a later decision, not a rule I applied.
77. **Item 1g, the first path: no case found where it opens another artist of the same name, measured live.** For each name, the songs in Deezer's song search (limit 10) by an artist of that name:

    | Name | Songs by an artist of the name | Their Deezer artist IDs | Right artist |
    |---|---|---|---|
    | Low | 2 | 4377 | yes |
    | Queen | 10 | 412 | yes |
    | Free | 1 | 7525 | yes |
    | Live | 1 | 168 | yes |
    | Train | 7 | 685 | yes |
    | Bush | 7 | 1551 | yes |
    | Can, Yello, Ride, shame, Lamb | 0 | none | the fallback runs |

    Train and Bush have 3 and 4 artists of the name in the artist search, but their songs in the song search are all by the right one. The path is open to the same problem when a namesake's song ranks first. I did not change it, as asked.
78. **Item 2, no extension test told Deezer's code 800 from other errors: confirmed and fixed in `e6281a5c`.**
    a. New test: "an album Deezer no longer has is passed over, and none left is none there". Both albums in Deezer's search answer code 800 (the real answer for a deleted album). TIDAL's search opens, not `leave`, and TIDAL is not asked.
    b. With `noData` always `false` in `extension/src/apis.ts`: only this test fails (182 pass, 1 fails). Without the change, all 183 pass.
    c. The app's `anAlbumDeezerNoLongerHasIsPassedOverAndNoneLeftIsMissing`, with `tried`'s code 800 check negated: `expected:<Missing> but was:<Failed>`, as in item 64.
79. **Item 3, the comments said a Deezer error means "busy": confirmed and fixed in `3629a842`.** In `ExactMatcher.deezer`, `DeezerError`, `Apis.deezer` and the extension's `DeezerError`, the comments now say:
    a. A search's error fails the lookup.
    b. For one of a few albums or songs (`firstFound`), 4 and 700 fail the lookup, 800 is none for that one, and any other, as a bad request (500), passes that one over.
    c. No test can fail for a comment, so this commit has none.
80. **Item 4, the PR body links Issues #1368 and #1369: already done.** I did not edit the PR body.

### Measurements

81. **Live, before and after, with `TRACE=1 node scripts/try.mjs LINK tidal`.** Before is `f86f56b1`, after is `3629a842`. The requests are those of the lookup, plus the extension's read of a Deezer link (`artist/ID`). A 403 from Deezer was retried, up to 4 times.

    | Link | Before: TIDAL | Req | ms | After: TIDAL | Req | ms |
    |---|---|---|---|---|---|---|
    | Deezer Low 4377 | artist/19151 | 3 | 1072 | artist/19151 | 4 | 1102 |
    | Spotify Low | artist/19151 | 2 | 2975 | artist/19151 | 2 | 1446 |
    | Deezer Can 2344 | artist/3544811 | 6 | 1409 | artist/3544811 | 4 | 998 |
    | Spotify Can | artist/3544811 | 5 | 1494 | search `CAN` | 2 | 930 |
    | Deezer Yello 3353 | artist/71663554 | 6 | 1565 | artist/71663554 | 4 | 1006 |
    | Spotify Yello | artist/71663554 | 5 | 1492 | search `Yello` | 2 | 1109 |
    | Deezer Ride 1303 | artist/3580102 | 6 | 1466 | artist/3580102 | 4 | 996 |
    | Spotify Ride | artist/3580102 | 5 | 3922 | search `Ride` | 2 | 1228 |
    | Deezer shame 11263136 | artist/8554178 | 6 | 1256 | artist/8554178 | 4 | 895 |
    | Spotify shame | artist/8554178 | 5 | 1522 | artist/8554178 | 5 | 1573 |
    | Deezer Lamb 246 | artist/211 | 6 | 1398 | artist/211 | 4 | 953 |
    | Spotify Lamb | artist/211 | 5 | 2292 | search `Lamb` | 2 | 929 |
    | Deezer Queen 412 | artist/8992 | 3 | 662 | artist/8992 | 4 | 927 |
    | Spotify Queen | artist/8992 | 2 | 594 | artist/8992 | 2 | 701 |
    | Deezer Free 7525 | artist/24196566 | 3 | 784 | artist/24196566 | 4 | 893 |
    | Spotify Free | artist/24196566 | 2 | 892 | artist/24196566 | 2 | 1478 |
    | Deezer Live 168 | artist/3425 | 3 | 875 | artist/3425 | 4 | 1035 |
    | Spotify Live | artist/3425 | 2 | 866 | artist/3425 | 2 | 542 |
    | Deezer Train 685 | artist/1186 | 3 | 689 | artist/1186 | 4 | 944 |
    | Spotify Train | artist/1186 | 2 | 648 | artist/1186 | 2 | 767 |
    | Deezer Bush 1551 | artist/14945 | 3 | 821 | artist/14945 | 4 | 944 |
    | Spotify Bush | artist/14945 | 2 | 916 | artist/14945 | 2 | 674 |

    a. Every Deezer link opens the same TIDAL artist as before, now always in 4 requests: the link, its top song, the song's ISRC, and TIDAL.
    b. The times are single runs on a shared network. The Spotify page alone took up to 2.6 s in some runs, so a difference under about 1 s says little.
82. **Each TIDAL artist found, checked by its oldest albums on TIDAL, measured:**
    a. Low 19151: I Could Live In Hope (1994), Long Division (1995).
    b. Can 3544811: Monster Movie (1969), Soundtracks (1970), Tago Mago (1971).
    c. Yello 71663554: Solid Pleasure (1980), Claro Que Si (1981).
    d. Ride 3580102: Smile (1990), Going Blank Again (1992).
    e. shame 8554178: Songs of Praise (2018).
    f. Lamb 211: Lamb (1996), Fear Of Fours (1999).
    g. Queen 8992: 77 albums, Hot Space (1982), The Works (1984).
    h. Free 24196566: Tons Of Sobs (1968), Free (1969).
    i. Live 3425: Mental Jewelry (1991), Throwing Copper (1994).
    j. Train 1186: Train (1998), Drops Of Jupiter (2001).
    k. Bush 14945: Sixteen Stone (1994), Razorblade Suitcase (1996).
83. **Checks before the push, measured:**
    a. `ExactMatcherTest` 294, `ServiceApisTest` 7, `LinkResolverTest` 17, `MatcherCasesTest` 53 and the 2 new `MainActivityTest` tests: all pass.
    b. `:app:detekt`: no findings. `:app:lintDebug`, run alone: 0 errors, and none of its 71 warnings is in a changed file.
    c. Kover, from the same test run: all 12 changed app lines with code are covered (9 in `ExactMatcher.kt`, 3 in `MainViewModel.kt`).
    d. Extension: `npm test` 183 pass, `npm run typecheck` passes, `npm run package` builds the Chrome, Firefox and source zips.
    e. No `!!`, `@Suppress` or `ts-ignore` was added.
84. **Privacy: no change.** No new kind of request leaves the phone or the browser. A Deezer link's artist ID already went to Deezer when the link was read. The new `artist/ID/top` and `track/ID` requests were already part of the fallback, and a Deezer link now sends no name search. README's Privacy section, the `privacy_body` texts and `extension/store/README.md` stay as they are, and `docs/` needs no rebuild.
85. **Docs:** README's line on TIDAL now says that an artist whose name another Deezer artist shares opens TIDAL's search, unless the link comes from Deezer. The site cards and the store text did not change.

### What could not be done

86. **The reviewer's live case did not repeat.** Deezer now lists the band Low's songs and the band itself first, so the bug is shown only with the trimmed fixtures (item 75).
87. **The app was not measured live.** `scripts/try.mjs` runs the extension's code. The app's behavior is checked by the tests with the same real answers.
88. **4 of the 5 artists found earlier from a Spotify link are now TIDAL's search (item 76).** Picking another rule, such as the most fans, is your decision.

### Branch after the second review

89. **Branch:** `fix/tidal-search`
90. **Head:** `3629a842e2cfd589c8186b69513ec43bc78ac9c6`
91. **New commits:**
    a. `2e6748e5` fix(matcher): open a Deezer artist link's own artist on TIDAL and search a name two artists share
    b. `e6281a5c` test(extension): open TIDAL's search when every album Deezer lists is gone
    c. `3629a842` docs(matcher): say what each of Deezer's error codes does to a lookup

## 10. Most fans

Your decision on item 88: from a name only, Deezer's artist of that name with the most fans is taken when it has at least 100 times the fans of every other artist of the name. The change is on `fix/tidal-search`, in the app and the extension, with the mutant left by CI's mutation testing on `3629a842`.

### Result of each item

92. **The rule: done in `2ee21329`, app and extension.**
    a. App: `ExactMatcher.likeliestArtist`, used by `artistIsrc`. Extension: `likeliestArtist` in `extension/src/matcher.ts`, used by `artistIsrc`.
    b. One artist of the name: that artist, as before. Its fans are not read.
    c. Two or more: they are ranked by `nb_fan`. The first is taken only if it has more fans than the second and at least 100 times as many. Else no ISRC, so TIDAL's search opens, as before.
    d. If any artist of the name has no `nb_fan`, or one that is not a number, no artist is taken, so TIDAL's search opens.
    e. "More fans than the second" makes 0 against 0 a search, not a pick.
    f. A Deezer artist link still uses its own ID, with no search by the name. Its tests did not change and still pass.
    g. The 100 is one named constant in each code base: `FANS_AHEAD` in `ExactMatcher`'s companion and in `matcher.ts`. Its comment names the measurements of 2026-11-30.
    h. The code's comment and README's TIDAL line say that a link to a far less known artist of the same name now opens the famous one.
93. **`nb_fan` is in Deezer's artist search answer, measured live.** I asked `search/artist?q=NAME` (limit 10) for the 11 names on 2026-11-30. All 110 artists had `nb_fan` as a whole number. Both code bases read that same answer: the app through `searchDeezer`, the extension through `apis.deezerSearch`, and neither drops fields. The tests use the real trimmed answers and pass through both.
94. **The fans today, measured live, each artist of the name:**

    | Name | Of the name | Right artist (fans) | Others (fans) | Times the next |
    |---|---|---|---|---|
    | Low | 4 | 4377 (22,813) | 15067435 (66), 413552201 (2), 373235161 (1) | 345 |
    | Can | 2 | 2344 (32,305) | 10671621 (61) | 529 |
    | Yello | 3 | 3353 (46,509) | 72290522 (26), 99005492 (20) | 1,788 |
    | Ride | 3 | 1303 (25,244) | 14054081 (22), 107311472 (19) | 1,147 |
    | Lamb | 3 | 246 (38,199) | 6774319 (52), 381878991 (44) | 734 |
    | shame | 1 | 11263136 (18,524) | none | |
    | Queen | 1 | 412 (12,891,492) | none | |
    | Free | 1 | 7525 (52,078) | none | |
    | Live | 1 | 168 (87,629) | none | |
    | Train | 3 | 685 (1,024,180) | 14370749 (25), 285618621 (6) | 40,967 |
    | Bush | 4 | 1551 (218,130) | 328834751 (113), 11656353 (26), 150278862 (2) | 1,930 |

    a. Low is 345 times its namesake, not 500. Your message said at least 500 times in all 6 names. 345 is still above 100, so the rule picks the band.
    b. The smallest margin is Low's, at 3.5 times the rule's 100.
    c. Queen, Free, Live, Train and Bush are found by the first path (a song by the name), so the rule does not run for them today. Train and Bush would pass it too.
95. **Tests, app and extension: each new or changed case fails before the change, measured.** The before runs use the matcher of `3629a842` with the new tests.
    a. Can from a name, the full artist search (2344 with 32,304 fans in the fixture, 10671621 with 61): opens 3544811, asks `artist/2344/top` and nothing of 10671621. Before, app: `expected:<https://tidal.com/browse/artist/3544811> but was:<null>`. The extension gave TIDAL's search for `Can`.
    b. Yello, 3 of the name: opens 71663554 by ISRC DEUM70500258, from the real answers. New fixtures: `deezer-search-track-yello`, `deezer-search-artist-yello`, `deezer-artist-top-yello`, `deezer-track-yello` and `tidal-tracks-isrc-yello`, in both test folders. Before: the app got `null`, the extension TIDAL's search.
    c. The reviewer's Low order (the namesake 15067435 listed first), from the name and from the Spotify link: opens the band's 19151, asks `artist/4377/top` and nothing of 15067435. The app test is now `anArtistNamedLikeOthersOnDeezerIsTheOneWithFarTheMostFans`. Before: `expected:<Found(url=https://tidal.com/browse/artist/19151)> but was:<Missing>`.
    d. A made-up pair, "The Quiet Harbor", with the artist with more fans listed second: 10,000 against 100 opens TIDAL artist 100. 9,999 against 100, 9,900 against 100 (99 times), 0 against 0, a `null` count, a count that is not a number ("many") and no count at all each give TIDAL's search, with no `/top` and no TIDAL request. Before, 10,000 against 100 gave the search: `expected:<https://tidal.com/browse/artist/100> but was:<null>`.
    e. Unchanged and still passing: one artist of the name opens (with no `nb_fan`, as in the one-CAN case), and a Deezer link opens its own artist.
    f. Before, 4 app tests and 4 extension tests failed. Each extension test gave TIDAL's search where it expected the artist. After, all pass.
96. **Hand mutants of the rule, all killed, measured.**
    a. App: `most > next &&` removed, `>=` made `>`, `size < 2` made `< 1`, and the missing count made `0` instead of no artist. Each fails at least one new test.
    b. Extension: the same 4, plus the sort removed and `FANS_AHEAD` made 99. Each fails at least one new test.
97. **The mutant CI left, `ExactMatcher.kt:191`, the call to `LookupCache::save` in `lookup`: older than this PR, now killed in `eca87d9b`.**
    a. The call is not the new path for a Deezer link's answer. `main` has the same `.also { cache?.save() }` on the same line, added in `ecd40205`. This PR only changed the line's parameters, so the mutant is new to CI's run but not to the code.
    b. What keeps a Deezer link's answer apart from the name's is the cache key, which includes `MusicMetadata.url`. `save` writes the cache to disk for the next launch.
    c. New test `aDeezerLinksOwnArtistIsKeptForTheLinkAloneAcrossLaunches`: a lookup of Deezer's link to Low 4377 finds TIDAL 19151 and is saved to a cache file. A new matcher on the same file, offline, gives the same answer from the link with no request. The name "Low" without the link is not given that answer: it is looked up, so it asks, and offline it fails.
    d. With `cache?.save()` removed: `expected:<Found(url=https://tidal.com/browse/artist/19151, lasting=true)> but was:<Failed>`. With it: passes.

### Measurements

98. **Live, before and after, with `TRACE=1 node scripts/try.mjs LINK tidal`, the 11 Spotify artist links.** Before is section 9's after, at `3629a842`. After is this change. A 403 from Deezer was retried: shame, Lamb and Free needed a second try. The requests are those of the lookup. Each run also read the Spotify page first.

    | Link | Before: TIDAL | Req | ms | After: TIDAL | Req | ms | After: lookup requests |
    |---|---|---|---|---|---|---|---|
    | Spotify Low | artist/19151 | 2 | 1446 | artist/19151 | 2 | 987 | search/track; v1/tracks |
    | Spotify Can | search `CAN` | 2 | 930 | artist/3544811 | 5 | 2194 | search/track; search/artist; artist/2344/top; track/75457546; v1/tracks |
    | Spotify Yello | search `Yello` | 2 | 1109 | artist/71663554 | 5 | 1484 | search/track; search/artist; artist/3353/top; track/131741644; v1/tracks |
    | Spotify Ride | search `Ride` | 2 | 1228 | artist/3580102 | 5 | 1855 | search/track; search/artist; artist/1303/top; track/106804906; v1/tracks |
    | Spotify shame | artist/8554178 | 5 | 1573 | artist/8554178 | 5 | 1609 | search/track; search/artist; artist/11263136/top; track/440367652; v1/tracks |
    | Spotify Lamb | search `Lamb` | 2 | 929 | artist/211 | 5 | 1364 | search/track; search/artist; artist/246/top; track/1761412417; v1/tracks |
    | Spotify Queen | artist/8992 | 2 | 701 | artist/8992 | 2 | 657 | search/track; v1/tracks |
    | Spotify Free | artist/24196566 | 2 | 1478 | artist/24196566 | 2 | 1047 | search/track; v1/tracks |
    | Spotify Live | artist/3425 | 2 | 542 | artist/3425 | 2 | 619 | search/track; v1/tracks |
    | Spotify Train | artist/1186 | 2 | 767 | artist/1186 | 2 | 708 | search/track; v1/tracks |
    | Spotify Bush | artist/14945 | 2 | 674 | artist/14945 | 2 | 942 | search/track; v1/tracks |

    a. Can, Yello, Ride and Lamb open their TIDAL artist again, in 5 requests, as before the second review. Low, shame, Queen, Free, Live, Train and Bush open the same artist as before, in the same requests.
    b. The times are single runs on a shared network. The Spotify page alone took up to 1.1 s here, so a difference under about 1 s says little.
99. **Each TIDAL artist found, checked by its albums on TIDAL, measured again today:**
    a. Low 19151: 21 albums, I Could Live In Hope (1994), Long Division (1995).
    b. Can 3544811: 27 albums, Monster Movie (1969), Soundtracks (1970), Tago Mago (1971).
    c. Yello 71663554: 14 albums, Solid Pleasure (1980), Claro Que Si (1981).
    d. Ride 3580102: 12 albums, Smile (1990), Going Blank Again (1992).
    e. shame 8554178: 5 albums, Songs of Praise (2018).
    f. Lamb 211: 10 albums, Lamb (1996), Fear Of Fours (1999).
    g. Queen 8992: 77 albums, Hot Space (1982), The Works (1984), the oldest of the first 50 listed.
    h. Free 24196566: 21 albums, Tons Of Sobs (1968), Free (1969).
    i. Live 3425: 12 albums, Mental Jewelry (1991), Throwing Copper (1994).
    j. Train 1186: 19 albums, Train (1998), Drops Of Jupiter (2001).
    k. Bush 14945: 25 albums, Sixteen Stone (1994), Razorblade Suitcase (1996).
100. **Checks before the push, measured:**
    a. `ExactMatcherTest` 297, `ServiceApisTest` 7, `LinkResolverTest` 17, `MatcherCasesTest` 53 and the 2 `MainActivityTest` Deezer artist tests: all pass.
    b. `:app:detekt`: no findings. `:app:lintDebug`, run alone: 0 errors, and none of its 71 warnings is in a changed file.
    c. Kover, from the same test run: all 5 changed app lines with code in `ExactMatcher.kt` are covered. The other changed lines are comments.
    d. Extension: `npm test` 185 pass, `npm run typecheck` passes, `npm run package` builds the Chrome, Firefox and source zips.
    e. No `!!`, `@Suppress`, `ts-ignore` or `as any` was added.
101. **Privacy: no change.** The rule picks among the artists of the artist search the matcher already sends, and then asks the same `artist/ID/top`, `track/ID` and TIDAL requests as before. No new kind of request leaves the phone or the browser, and no new data goes in one. README's Privacy section, the `privacy_body` texts and `extension/store/README.md` stay as they are.
102. **Docs:** README's TIDAL line now says that when one artist of the name has at least 100 times the fans of each other one on Deezer, Crosstune opens that artist, so a link to a far less known artist of the same name opens the famous one. The site cards and the store text did not change.

### What could not be done

103. **The app was not measured live.** `scripts/try.mjs` runs the extension's code. The app's rule is checked by the tests with the same real answers.
104. **The rarer case is not measured.** I know of no real link to a far less known artist that shares a famous artist's name on both services. By the rule, such a link opens the famous artist (item 92h).
105. **CI's mutation testing was not run here.** The mutants were checked by hand (items 96 and 97). CI runs on the push.

### Branch after the most fans rule

106. **Branch:** `fix/tidal-search`
107. **Head:** `eca87d9b2c7e8e87299f4adf80fe912de6459bd2`
108. **New commits:**
    a. `2ee21329` fix(matcher): take the artist of a name with far the most fans on Deezer for TIDAL
    b. `eca87d9b` test(matcher): keep a Deezer link's own artist across launches
