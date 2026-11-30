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
