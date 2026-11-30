# TIDAL code timing: report for c69cc9012

This report covers commit `c69cc9012` on `fix/tidal-search` (PR #1361). The commit replaces the fixed 2.5 s limit per TIDAL code with a new rule:

1. All 3 likeliest codes are asked at once.
2. While no code has found a copy, only the whole lookup's time limit (`timeoutMs` in the app, `LOOKUP_TIMEOUT_MS` in the extension) cuts a code off.
3. Once one code finds a copy, the other codes get half the lookup's time. Then they are cancelled and count as failed.
4. The copies are then weighed by most played, then by length.
5. No copy found after a failure is `Match.Failed`. All codes answered with no copy is `Missing`.

The timing is in a new helper, `copiesUnder`, in the app (`ExactMatcher.kt`) and in the extension (`extension/src/matcher.ts`).

All test data in the new tests is made up: "Paper Lanterns", "Harbor Lights" and "The Quiet Harbor".

## 1. New and changed tests

### App (`app/src/test/java/com/astrovm/crosstune/ExactMatcherTest.kt`)

The 6 tests of the new rule use `quickMatcher(timeoutMs = 2_000)`, a matcher with a short time limit. They hold answers with `Thread.sleep` or a `CountDownLatch` in the fake's handler.

1. `aSongWhoseOnlyTidalCodeAnswersLateIsFoundWithinTheLookupsOwnTime` (new). The only code answers after 1_200 ms, which is more than half the 2_000 ms lookup. The song is found (`track/1`). This is the queue case at a short scale.
2. `theLikeliestTidalCodeAnsweringLateIsWaitedForWhileTheOthersFindNothing` (new). The likeliest code answers after 1_200 ms with the song. The 2 other codes find nothing at once. The song is found (`track/1`).
3. `theSongsOwnCopyFoundSoonAfterACompilationsOpensOverIt` (new). A compilation's copy (popularity 20) is found at once under the second code. The song's own copy (popularity 70) is found after 300 ms under the likeliest code. The song's own copy opens (`track/1`).
4. `tidalCodesAreLookedUpAtOnceAndAMorePlayedCopyFoundLaterWinsOverTheLikeliestCodesOwn` (new). It replaces `tidalCodesAreLookedUpAtOnceAndTheMostPlayedCopyWinsOverOneThatAnsweredSooner`, which also passed under the old first-found rule.
   a. The likeliest code waits until the second code is asked, then answers first with a less played copy (popularity 20).
   b. The second code answers 200 ms later with a more played copy (popularity 80).
   c. The more played copy wins (`track/2`). The test also checks that both codes were asked at once.
5. `aTidalCodeThatHangsIsPassedOverForTheCopyTheOthersFound` (rewritten, same name). The likeliest code finds a copy at once. The second code hangs. The found copy opens (`track/1`), and the test checks that at least 1_000 ms (half the lookup's time) passed first.
6. `aTidalCodeThatHangsWithNoneFoundUnderTheOthersIsNoAnswer` (rewritten, same name). The likeliest code finds nothing. The second code hangs. With a 1_000 ms lookup, the result is `Match.Failed`, not `Missing`.
7. `theTidalCodeOfDeezersSongAsLongAsTheLinkIsAskedThoughDeezerListsItAfterMoreThanAreAsked` (new, for the length-order mutants).
   a. Deezer lists 4 songs with this title, each with its own ISRC.
   b. The first 3 are 260 s long, and each has a more played TIDAL copy (popularity 90) of that length.
   c. Only the 4th is as long as the link (208 s). Only its code has a copy as long as the link (popularity 10).
   d. That copy opens (`track/4`). This shows that Deezer's length order still matters: it picks which 3 codes are asked.
8. `anAlbumWhoseTidalBarcodeLookupFailsWithNoneFoundForTheNextIsNoAnswer` (new, for the album mutant).
   a. Deezer lists 2 albums.
   b. TIDAL's barcode lookup for the first album throws `IOException("offline")`. This is not Deezer being busy.
   c. TIDAL has nothing for the second album's barcode.
   d. The result is `Match.Failed`, not `Missing`.
9. Removed: the helper `hangingSecondCode` and the old test that passed under the first-found rule (see test 4).
10. Helpers:
    a. `quickMatcher(timeoutMs)` makes a matcher with a short time limit.
    b. `tidalCodes(vararg codes, seconds)` makes Deezer's songs under the given codes, each `seconds` long, and gives TIDAL's answer for each code.
    c. `tidalCopy(id, popularity, seconds = 208)`, `NO_TIDAL_COPY` and `paperLanterns` give made-up TIDAL answers and a made-up song.

### Extension (`extension/test/destination.test.ts`)

The timing tests run on a mocked clock: `t.mock.timers.enable({ apis: ["setTimeout"] })`. The helper `onClock` moves the clock 10 ms at a time until the decision settles, and it returns the clock time of the decision. No test waits real seconds. The lookup is 5_000 ms, so half the lookup's time is 2_500 ms.

11. "a song whose only TIDAL code answers late is found within the lookup's own time" (new, twin of test 1). The only code answers after 3_000 ms. `track/1` opens.
12. "the likeliest TIDAL code answering late is waited for while the others find nothing" (new, twin of test 2). The likeliest code answers after 3_000 ms. The other 2 codes find nothing at once. `track/1` opens.
13. "the song's own copy found soon after a compilation's opens over it" (new, twin of test 3). The compilation's copy (popularity 20) is found at once. The song's own copy (popularity 70) is found after 1_000 ms. `track/1` opens.
14. "a more played copy found under a later TIDAL code wins over the likeliest code's own, found sooner" (new, twin of test 4). It replaces "TIDAL codes are looked up at once, and the most played copy wins over one that answered sooner". The likeliest code answers at once with popularity 20. The second code answers after 200 ms with popularity 80. `track/2` opens.
15. "a TIDAL code that hangs is passed over for the copy the others found, once half the lookup's time has passed" (new, twin of test 5). It replaces the old hang test, which took 5 s of real time. `track/1` opens. The test checks that the decision comes at 2_500 ms or later and before 5_000 ms on the mocked clock.
16. "a TIDAL code that hangs while the others find nothing is no answer" (new, twin of test 6). The decision is `{ kind: "leave" }`.
17. "the TIDAL code of Deezer's song as long as the link is asked, though Deezer lists it after more than are asked" (new, twin of test 7). The data is the same as test 7. `track/4` opens.
18. "an album whose TIDAL barcode lookup fails, with none found for the next, is no answer" (new, twin of test 8).
    a. TIDAL answers status 503 for the first album's barcode.
    b. TIDAL has nothing for the second album's barcode.
    c. The decision is `{ kind: "leave" }`.
19. Renamed: "a TIDAL lookup that fails as a bug, not as the network, is no answer passed over" is now "a TIDAL lookup that fails as a bug, not as the network, fails the whole lookup". The test body did not change.
20. Helpers:
    a. `paperLanterns(codes, seconds)` gives a made-up song with Deezer songs under the given codes. Each code has a TIDAL answer after a given time on the mocked clock, or never.
    b. `tidalCopy`, `NO_TIDAL_COPY`, `onClock` and `track(id)` help the tests above.
    c. In `extension/test/support.ts`, `spotifyAlbumEmbed(name, artist)` is new and shares `embedOf` with `spotifyEmbed`. A stray doc line above `spotifyEmbed` is gone.

## 2. Hand mutants

I applied each mutant as an exact text change, ran the tests, and restored the file after the run.

1. App runs were `:app:testDebugUnitTest --tests '*ExactMatcherTest'` (308 tests). Each run took 39 to 56 s.
2. Extension runs were `npm test` (195 tests). Each run took 1 to 3 s.

### App (`ExactMatcher.kt`)

21. **a. No grace.** The line `asks.values.forEach { it.cancel() }` was removed, so no code is ever cut off. 1 failure:
    a. `aTidalCodeThatHangsIsPassedOverForTheCopyTheOthersFound`: `java.lang.AssertionError: expected:<Found(url=https://tidal.com/browse/track/1, lasting=true)> but was:<Failed>`
22. **b. Zero grace.** `delay(timeoutMs / 2)` was changed to `delay(0)`. 5 failures:
    a. `tidalCodesAreLookedUpAtOnceAndAMorePlayedCopyFoundLaterWinsOverTheLikeliestCodesOwn`: `expected:<Found(url=https://tidal.com/browse/track/2, lasting=true)> but was:<Found(url=https://tidal.com/browse/track/1, lasting=true)>`
    b. `theSongsOwnCopyFoundSoonAfterACompilationsOpensOverIt`: `expected:<Found(url=https://tidal.com/browse/track/1, lasting=true)> but was:<Found(url=https://tidal.com/browse/track/2, lasting=true)>`
    c. `theTidalCodeOfDeezersSongAsLongAsTheLinkIsAskedThoughDeezerListsItAfterMoreThanAreAsked`: `expected:<Found(url=https://tidal.com/browse/track/4, lasting=true)> but was:<Found(url=https://tidal.com/browse/track/1, lasting=true)>`
    d. `aTidalCodeThatHangsIsPassedOverForTheCopyTheOthersFound`: `java.lang.AssertionError` (the check that at least half the lookup's time passed).
    e. `anEditNamedJustLikeTheSongOpensOnlyWhenNoneIsAsLong`: `org.junit.ComparisonFailure: expected:<...al.com/browse/track/[1]> but was:<...al.com/browse/track/[2]>`
23. **c. The old per-code limit, scaled.** This uses the corrected reading of mutant 1c. Each ask became `withTimeoutOrNull(timeoutMs / 2) { tried { find(code) } } ?: Result.failure(InterruptedIOException(...))`, counted from its own first ask, and the shared cut-off line was removed. 2 failures:
    a. `aSongWhoseOnlyTidalCodeAnswersLateIsFoundWithinTheLookupsOwnTime`: `expected:<Found(url=https://tidal.com/browse/track/1, lasting=true)> but was:<Failed>`
    b. `theLikeliestTidalCodeAnsweringLateIsWaitedForWhileTheOthersFindNothing`: `expected:<Found(url=https://tidal.com/browse/track/1, lasting=true)> but was:<Failed>`
24. **d. A cut-off code read as none found.** `Result.failure(InterruptedIOException(...))` for a cancelled ask was changed to `Result.success(null)`. 0 failures, 308 of 308 passed. This mutant is equivalent; see section 3.
25. **The old first-found rule** (a check of test 4, not one of the 4 asked mutants). `findSongOnTidal` was changed to take the first code, in order, whose copies give one as long as the link. 3 failures:
    a. `aSongOnACompilationUnderDeezersFirstCodeOpensTheMostPlayedCopyOnTidal`: `expected:<Found(url=https://tidal.com/browse/track/491206012, lasting=true)> but was:<Found(url=https://tidal.com/browse/track/10505928, lasting=true)>`
    b. `tidalCodesAreLookedUpAtOnceAndAMorePlayedCopyFoundLaterWinsOverTheLikeliestCodesOwn`: `expected:<Found(url=https://tidal.com/browse/track/2, lasting=true)> but was:<Found(url=https://tidal.com/browse/track/1, lasting=true)>`
    c. `aTidalCodeThatHangsIsPassedOverForTheCopyTheOthersFound`: `java.lang.AssertionError` (the elapsed-time check).
26. **Length order, multiplication replaced with division.** On line 693, `it.optLong("duration") * 1000` was changed to `/ 1000`. 1 failure:
    a. `theTidalCodeOfDeezersSongAsLongAsTheLinkIsAskedThoughDeezerListsItAfterMoreThanAreAsked`: `expected:<Found(url=https://tidal.com/browse/track/4, lasting=true)> but was:<Found(url=https://tidal.com/browse/track/1, lasting=true)>`
27. **Length order, returns 0L.** On line 693, the lambda was changed to return `0L`. 1 failure:
    a. `theTidalCodeOfDeezersSongAsLongAsTheLinkIsAskedThoughDeezerListsItAfterMoreThanAreAsked`: `expected:<Found(url=https://tidal.com/browse/track/4, lasting=true)> but was:<Found(url=https://tidal.com/browse/track/1, lasting=true)>`
28. **Album `firstFound`, negated conditional.** `failure = failure ?: error` was changed to `failure = if (failure == null) failure else error`. With this change, `failure` stays null. 1 failure:
    a. `anAlbumWhoseTidalBarcodeLookupFailsWithNoneFoundForTheNextIsNoAnswer`: `java.lang.AssertionError: expected:<Failed> but was:<Missing>`

### Extension (`extension/src/matcher.ts`)

29. **a. No grace.** The line `if (copies.length > 0) timer ??= setTimeout(cutOff, LOOKUP_TIMEOUT_MS / 2);` was removed. 1 failure:
    a. "a TIDAL code that hangs is passed over for the copy the others found, once half the lookup's time has passed": actual `kind: 'leave'`, expected `kind: 'go'`, `url: 'https://tidal.com/browse/track/1'`.
30. **b. Zero grace.** `setTimeout(cutOff, LOOKUP_TIMEOUT_MS / 2)` was changed to `setTimeout(cutOff, 0)`. 3 failures:
    a. "the song's own copy found soon after a compilation's opens over it": actual `url: 'https://tidal.com/browse/track/2'`, expected `track/1`.
    b. "a more played copy found under a later TIDAL code wins over the likeliest code's own, found sooner": actual `url: 'https://tidal.com/browse/track/1'`, expected `track/2`.
    c. "a TIDAL code that hangs is passed over for the copy the others found, once half the lookup's time has passed": `error: 'decided at 40 ms'`.
31. **c. The old per-code limit, scaled.** Each `find(code)` raced its own `setTimeout(..., LOOKUP_TIMEOUT_MS / 2)`, counted from its own first ask, and the shared cut-off line was removed. 2 failures:
    a. "a song whose only TIDAL code answers late is found within the lookup's own time": actual `kind: 'leave'`, expected `url: 'https://tidal.com/browse/track/1'`.
    b. "the likeliest TIDAL code answering late is waited for while the others find nothing": actual `kind: 'leave'`, expected `url: 'https://tidal.com/browse/track/1'`.
32. **d. A cut-off code read as none found.** `if (copies === "late") throw new Unreachable(...)` was changed to `if (copies === "late") return [];`. 0 failures, 195 of 195 passed. This mutant is equivalent; see section 3.
33. **The old first-found rule** (a check of test 14). `findSongOnTidal` was changed to use `firstFound` over the codes, each giving its copy as long as the link. 3 failures:
    a. "a song on a compilation under Deezer's first code opens the most played copy on TIDAL": actual `url: 'https://tidal.com/browse/track/10505928'`.
    b. "a more played copy found under a later TIDAL code wins over the likeliest code's own, found sooner": actual `url: 'https://tidal.com/browse/track/1'`, expected `track/2`.
    c. "a TIDAL code that hangs is passed over for the copy the others found, once half the lookup's time has passed": `error: 'decided at 30 ms'`.
34. **Length order, multiplication replaced with division.** `num(result["duration"]) * 1000` was changed to `/ 1000`. 1 failure:
    a. "the TIDAL code of Deezer's song as long as the link is asked, though Deezer lists it after more than are asked": actual `url: 'https://tidal.com/browse/track/1'`, expected `track/4`.
35. **Length order, returns 0.** The lambda was changed to return `0`. 1 failure:
    a. The same test as item 34, with the same error.
36. **Album `firstFound`, negated condition.** `if (!(error instanceof DeezerError && error.noData)) failure ??= error;` lost its `!`. 2 failures:
    a. "an album Deezer no longer has is passed over, and none left is none there": actual `kind: 'leave'`, expected TIDAL's search (an existing test).
    b. "an album whose TIDAL barcode lookup fails, with none found for the next, is no answer": actual `kind: 'go'` with `url: 'https://listen.tidal.com/search?q=Harbor%20Lights%20The%20Quiet%20Harbor'`, expected `kind: 'leave'`.
37. **Album `firstFound`, the exact twin of the app's mutant.** `failure ??= error` was changed to `failure = failure === undefined ? failure : error`. 1 failure:
    a. "an album whose TIDAL barcode lookup fails, with none found for the next, is no answer": actual `kind: 'go'` with the search URL, expected `kind: 'leave'`.
    b. Only the new test catches this mutant.

## 3. Why mutant d is equivalent

Mutant d reads a cut-off code as "none found" instead of "failed". It cannot change a result, in the app or in the extension:

38. A code is cut off only by the grace timer.
39. The grace timer starts only when a code returns a non-empty list of copies. In the app this is `firstFound.complete(Unit)` after `!it.getOrNull().isNullOrEmpty()`. In the extension it is `timer ??= setTimeout(...)` after `copies.length > 0`.
40. So when any code is cut off, `copies` (all codes' copies together) has at least 1 item.
41. A failure is read only when `copies` is empty: `if (copies.isEmpty()) ... throw` in the app, and `copies.length === 0 && failures.length > 0` in the extension. With at least 1 copy, failures are not read.
42. The result is then `asLongAs(metadata, mostPlayed(copies))`.
    a. `asLongAs` is `asLongFirst(...).firstOrNull()`.
    b. `asLongFirst` only reorders the list (copies as long as the link first). It removes nothing.
    c. So on a non-empty list it always returns a copy, and that copy does not depend on how the cut-off code was read.
43. The extension has one more check: a failure that is not `Unreachable` is thrown as a bug. A cut-off code is `Unreachable`, and "none found" is no failure at all, so this check gives the same result for both.
44. I tried to catch it with a test: a hanging code beside a found copy that is not as long as the link. It still gave `Found`, which confirms items 42a to 42c. I removed that test case.

## 4. Times of the new tests

### App

These times are from the `ExactMatcherTest` XML of the full run (section 5, item 48).

45. Test times:
    a. `aSongWhoseOnlyTidalCodeAnswersLateIsFoundWithinTheLookupsOwnTime`: 1.213 s
    b. `theLikeliestTidalCodeAnsweringLateIsWaitedForWhileTheOthersFindNothing`: 1.217 s
    c. `theSongsOwnCopyFoundSoonAfterACompilationsOpensOverIt`: 0.317 s
    d. `tidalCodesAreLookedUpAtOnceAndAMorePlayedCopyFoundLaterWinsOverTheLikeliestCodesOwn`: 0.215 s
    e. `aTidalCodeThatHangsIsPassedOverForTheCopyTheOthersFound`: 1.013 s
    f. `aTidalCodeThatHangsWithNoneFoundUnderTheOthersIsNoAnswer`: 5.686 s. This test ran first in the class, so its time includes Robolectric startup.
       1. Run alone, it took 3.965 s.
       2. `anAlbumWhoseTidalBarcodeLookupFailsWithNoneFoundForTheNextIsNoAnswer` alone took 3.433 s.
       3. Inferred, not measured: its own work is about its 1 s lookup limit.
    g. `theTidalCodeOfDeezersSongAsLongAsTheLinkIsAskedThoughDeezerListsItAfterMoreThanAreAsked`: 0.014 s
    h. `anAlbumWhoseTidalBarcodeLookupFailsWithNoneFoundForTheNextIsNoAnswer`: 0.019 s
    i. The slowest new test by its own work is item b (1.217 s). The slowest XML time is item f (5.686 s), because of startup.

### Extension

These times are real wall time from `node --test` (`duration_ms`). The waits in the tests are on the mocked clock.

46. Test times:
    a. "a song whose only TIDAL code answers late is found within the lookup's own time": 14.4 ms (the first test on the mocked clock)
    b. "the likeliest TIDAL code answering late is waited for while the others find nothing": 1.4 ms
    c. "the song's own copy found soon after a compilation's opens over it": 0.75 ms (measured in a separate run of the file)
    d. "a more played copy found under a later TIDAL code wins over the likeliest code's own, found sooner": 0.65 ms
    e. "a TIDAL code that hangs is passed over for the copy the others found, once half the lookup's time has passed": 3.0 ms
    f. "a TIDAL code that hangs while the others find nothing is no answer": 1.7 ms
    g. "the TIDAL code of Deezer's song as long as the link is asked, though Deezer lists it after more than are asked": 3.0 ms
    h. "an album whose TIDAL barcode lookup fails, with none found for the next, is no answer": 0.42 ms
    i. The slowest new extension test is item a, at 14.4 ms.

## 5. Runs and counts

All runs were at the code of `c69cc9012`, before the commit. Each mutant run was on a mutant of that code.

47. App, `ExactMatcherTest` alone: 308 tests, 0 failures, 44 s for the whole Gradle run.
48. App, in one Gradle run (108 s): `:app:testDebugUnitTest` for 5 classes, `:app:detekt` and `:app:koverXmlReportDebug`.
    a. `ExactMatcherTest`: 308 tests, 0 failures, 33.4 s.
    b. `MatcherCasesTest`: 53 tests, 0 failures, 46.9 s.
    c. `MainViewModelTest`: 245 tests, 0 failures, 13.1 s.
    d. `ServiceApisTest`: 7 tests, 0 failures, 5.8 s.
    e. `LinkResolverTest`: 17 tests, 0 failures, 0.2 s.
    f. Total: 630 tests, 0 failures.
49. detekt: 0 findings (the report has 0 lines).
50. Kover, compared with `5037901f1`:
    a. `ExactMatcher.kt` has 50 changed lines, and 20 of them are code.
    b. Missed lines: 0. Partly covered lines: 0.
    c. Missed branches: 0, so both branches of every changed condition run.
51. Extension, `npm test`: 195 tests, 0 failures, 0.66 s wall time.
52. Extension, `npm run typecheck` (`tsc --noEmit`): no errors.
53. The diff has no new `!!`, `@Suppress`, `as any` or `ts-ignore`.
54. Hand mutant runs:
    a. 8 app runs of `ExactMatcherTest`, each 308 tests: the 4 asked mutants, the old first-found rule, 2 length mutants and the album mutant.
    b. 9 extension runs of `npm test`, each 195 tests: the 4 asked mutants, the old first-found rule, 2 length mutants and 2 forms of the album mutant.
    c. Only mutant d passed, in the app and in the extension.
55. Not run: CI's Mutants job on `c69cc9012`. The 3 mutants that CI found at `53bd2d804` are caught in the hand runs above (items 26 to 28 and 34 to 37), not yet in CI.
