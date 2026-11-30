# TIDAL last call: report for 70eaa997

This report covers commit `70eaa997` on `fix/tidal-search` (PR #1361). Its parent is `57e203cd2`.

## 1. What changed and why

### The bug

1. At `c69cc9012`, once one TIDAL code found a copy, the other codes had half the lookup's time from that find. That time did not look at the lookup's own limit.
2. The lookup's clock starts before Deezer's search. So the cut-off could fall after the lookup's limit. The limit then fired first, and the found copy was lost.
3. Example: in a 5 s lookup, code 1 finds a copy at 2.6 s and code 2 hangs. The cut-off would be at 5.1 s, so the answer at 5.0 s was `Failed`.
4. The hand mutant "no last call" (section 3, items 25 and 28) is the code at `c69cc9012`. It fails the new tests in the app and in the extension, which confirms the bug in both.

### The rule now (app and extension)

5. Once a code has found a copy, the others are cut off at the earlier of 2 times:
   a. half the lookup's time after the first find;
   b. the lookup's last call, which is a tenth of the lookup's time before its own limit (4.5 s into a 5 s lookup, 13.5 s into a 15 s one).
6. A first find after the last call cuts the others off at once.
7. Until a code finds a copy, nothing changed: only the lookup's own limit cuts the codes off.

### App (`ExactMatcher.kt`)

8. `findSongOnTidal` takes `lastCall = lookupTime.markNow() + (timeoutMs - timeoutMs / LAST_CALL_PARTS).milliseconds` as its first line, before Deezer's search.
9. `copiesUnder(codes, lastCall, find)` waits `minOf((timeoutMs / 2).milliseconds, -lastCall.elapsedNow())` after the first find. A negative wait returns at once.
10. New constant: `LAST_CALL_PARTS = 10`, beside `TIDAL_CODES`.
11. The KDoc of `findSongOnTidal` and `copiesUnder` now names the last call.

### Extension (`extension/src/matcher.ts`)

12. `lookFor` passes its `timeoutMs` through `lookUp` and `findOnTidal` to `findSongOnTidal`. This fixes the nit where the grace used `LOOKUP_TIMEOUT_MS`.
13. `findSongOnTidal` takes `lastCall = Date.now() + timeoutMs - timeoutMs / LAST_CALL_PARTS` as its first line.
14. `copiesUnder(codes, timeoutMs, lastCall, find)` sets the cut-off timer to `Math.min(timeoutMs / 2, lastCall - Date.now())`.
15. New constant: `LAST_CALL_PARTS = 10`. The KDocs were updated as in the app.

### How the time left reaches `copiesUnder`, and why

16. I chose to mark the start in `findSongOnTidal` itself, not to pass the start down from `lookUp` and not to use a coroutine context element.
17. Reason 1: `lookUp` is named in `config/detekt/baseline.xml` (`CyclomaticComplexMethod`). Passing a start or a deadline down, or setting a context element, would change `lookUp`, and you asked for no change to a function named there.
18. Reason 2: `findSongOnTidal`'s start is the start of the lookup's try. In `lookUp`, the try takes `lookupTime.markNow()`, opens `withTimeoutOrNull(timeoutMs)`, and calls `answeredOr`, `findOn` and `findOnTidal`. None of these suspends or does I/O before `findSongOnTidal` runs. So the 2 marks are the same instant within microseconds. The KDoc says so.
19. Reason 3: each try of `lookUp` calls `findOn` again, so each try gets its own start by construction. This is rule 3 of the task.
20. Tests can still set the times. `findSongOnTidal` uses the injectable `lookupTime`, the same clock `lookUp` uses. The TIDAL tests run on the real `TimeSource.Monotonic` with a short `timeoutMs`. The only `ExactMatcherTest` test that injects `lookupTime` (a `TestTimeSource`) is `localizationOnlyUsesTheTimeLeftAfterTheFirstSearches`, which does not look up TIDAL.
21. In the extension, `lookFor` starts its timer and calls `lookUp` with no await between them, so `findSongOnTidal`'s `Date.now()` is the timer's start. The extension does not retry.
22. The cost: if someone later adds slow work before `findSongOnTidal` in a try, its last call would come late. The KDoc names the condition.

## 2. Tests and their times

### App (`ExactMatcherTest.kt`)

The times are from the `ExactMatcherTest` XML of the full run (section 4, item 33).

23. New and changed tests:
    a. `aCopyFoundAfterHalfTheLookupsTimeOpensBeforeItsLimitThoughAnotherTidalCodeHangs` (new, the reviewer's case). A 3_000 ms lookup. Code 1 finds a copy at 1_800 ms (60%), and code 2 hangs. The copy opens (`track/1`) before 2_950 ms; the last call is at 2_700 ms. Time: 2.711 s.
    b. `aCopyFirstFoundAfterTheLookupsLastCallOpensAtOnceThoughAnotherTidalCodeHangs` (new). A 2_000 ms lookup. Code 1 finds a copy at 1_900 ms (95%, past the last call at 1_800 ms), and code 2 hangs. The copy opens before 2_000 ms. Time: 1.913 s.
    c. `aSongWhoseOnlyTidalCodeAnswersLateIsFoundWithinTheLookupsOwnTime` (changed, problem 3). The only code now answers at 2_700 ms of a 4_000 ms lookup, so the test fails under the old fixed 2.5 s limit (section 3, item 30). The name stays true. Time: 2.712 s.
    d. `theLikeliestTidalCodeAnsweringAfterHalfTheLookupsTimeIsWaitedForWhileTheOthersFindNothing` (renamed from `theLikeliestTidalCodeAnsweringLateIsWaitedForWhileTheOthersFindNothing`). The body is the same: 1_200 ms of a 2_000 ms lookup. Time: 1.211 s.
    e. New helper: `foundBesideAHangingCode(timeoutMs, foundAfterMs)` gives the match and the time it took. Tests a and b use it.
24. Unchanged TIDAL tests, for reference:
    a. `aTidalCodeThatHangsIsPassedOverForTheCopyTheOthersFound`: 1.012 s.
    b. `aTidalCodeThatHangsWithNoneFoundUnderTheOthersIsNoAnswer`: 5.896 s. It runs first in the class, so this time includes Robolectric startup; run alone at `c69cc9012`, it took 3.97 s, and a fast test alone took 3.43 s.
25. Every new or changed app test runs in under 3 s of its own time. The slowest are items 23a (2.711 s) and 23c (2.712 s).

### Extension (`extension/test/destination.test.ts`)

These tests run on the mocked clock. The helper `clocked` now mocks `Date` as well as `setTimeout`, because the last call reads `Date.now()`. `onClock` uses `clocked`. The times are real wall time from `node --test`.

26. New tests:
    a. "a copy found after half the lookup's time opens before its limit, though another TIDAL code hangs" (the reviewer's case). The default 5_000 ms lookup. Code 1 finds a copy at 3_000 ms, and code 2 hangs. `track/1` opens, decided at 4_500 ms or later and before 5_000 ms on the mocked clock. Time: 2.5 ms.
    b. "a copy first found after the lookup's last call opens at once, though another TIDAL code hangs". Code 1 finds a copy at 4_750 ms (95%), and code 2 hangs. `track/1` opens before 4_800 ms on the mocked clock. Time: 2.5 ms.
    c. "a lookup given its own time gives TIDAL's codes half of that time, not half the usual time" (problem 2). `lookFor("tidal", ..., new Apis(fetch, "US"), 2_000)` is called directly. Code 1 finds a less played copy at once. Code 2 finds a more played copy at 1_500 ms, past half of 2_000 ms but within half of 5_000 ms. The answer is `track/1`. Time: 1.3 ms.
27. Unchanged: the extension's late-answer twins answer at 3_000 ms of 5_000 ms, so they already fail under a fixed 2.5 s limit.

## 3. Hand mutants

I applied each mutant as an exact text change, ran the tests, and restored the file after the run.

Each app run was `:app:testDebugUnitTest --tests '*ExactMatcherTest'` (310 tests) and took 46 to 47 s. Each extension run was `npm test` (198 tests) and took about 1 s.

### App

28. **1. No last call** (the code at `c69cc9012`). `delay(minOf((timeoutMs / 2).milliseconds, -lastCall.elapsedNow()))` was changed to `delay(timeoutMs / 2)`. 2 failures:
    a. `aCopyFoundAfterHalfTheLookupsTimeOpensBeforeItsLimitThoughAnotherTidalCodeHangs` (3.01 s): `java.lang.AssertionError: expected:<Found(url=https://tidal.com/browse/track/1, lasting=true)> but was:<Failed>`
    b. `aCopyFirstFoundAfterTheLookupsLastCallOpensAtOnceThoughAnotherTidalCodeHangs` (2.022 s): `java.lang.AssertionError: expected:<Found(url=https://tidal.com/browse/track/1, lasting=true)> but was:<Failed>`
29. **2. The last call at the lookup's deadline itself.** `(timeoutMs - timeoutMs / LAST_CALL_PARTS).milliseconds` was changed to `timeoutMs.milliseconds`. 2 failures:
    a. `aCopyFoundAfterHalfTheLookupsTimeOpensBeforeItsLimitThoughAnotherTidalCodeHangs` (3.011 s): `java.lang.AssertionError: expected:<Found(url=https://tidal.com/browse/track/1, lasting=true)> but was:<Failed>`
    b. `aCopyFirstFoundAfterTheLookupsLastCallOpensAtOnceThoughAnotherTidalCodeHangs` (2.021 s): `java.lang.AssertionError: expected:<Found(url=https://tidal.com/browse/track/1, lasting=true)> but was:<Failed>`
30. **The old fixed 2.5 s limit per code** (a check of problem 3). Each ask became `withTimeoutOrNull(2_500) { tried { find(code) } } ?: Result.failure(InterruptedIOException(...))`, and the shared cut-off line was removed. 3 failures:
    a. `aSongWhoseOnlyTidalCodeAnswersLateIsFoundWithinTheLookupsOwnTime` (2.514 s): `java.lang.AssertionError: expected:<Found(url=https://tidal.com/browse/track/1, lasting=true)> but was:<Failed>`
    b. `aCopyFirstFoundAfterTheLookupsLastCallOpensAtOnceThoughAnotherTidalCodeHangs` (2.019 s): `java.lang.AssertionError: expected:<Found(url=https://tidal.com/browse/track/1, lasting=true)> but was:<Failed>`
    c. `aTidalCodeThatHangsIsPassedOverForTheCopyTheOthersFound` (2.011 s): `java.lang.AssertionError: expected:<Found(url=https://tidal.com/browse/track/1, lasting=true)> but was:<Failed>`
31. **3. The first try's deadline used for a retry.** Not run, because the code cannot express it.
    a. A TIDAL lookup never retries. `lookUp(..., retrying = true)` has 1 caller, `matchForQueue`. That caller sends every target except YouTube Music and YouTube to `match()`, which calls `lookUp` with no retry.
    b. Each try calls `findOn`, so `findSongOnTidal` takes a new start on each try anyway.
    c. To use the first try's deadline, the code would need new state, such as a field that keeps the first mark. No path makes TIDAL take a second try, so no test could tell that mutant from the right code through a retry.

### Extension

32. **1. No last call.** `Math.min(timeoutMs / 2, lastCall - Date.now())` was changed to `timeoutMs / 2`. 2 failures:
    a. "a copy found after half the lookup's time opens before its limit, though another TIDAL code hangs": actual `kind: 'leave'`, expected `kind: 'go'`, `how: 'exact'`, `url: 'https://tidal.com/browse/track/1'`.
    b. "a copy first found after the lookup's last call opens at once, though another TIDAL code hangs": the same error.
33. **2. The last call at the lookup's deadline itself.** `Date.now() + timeoutMs - timeoutMs / LAST_CALL_PARTS` was changed to `Date.now() + timeoutMs`. The same 2 failures, with the same error (actual `kind: 'leave'`).
34. **4a. The grace from `LOOKUP_TIMEOUT_MS`.** `Math.min(timeoutMs / 2, ...)` was changed to `Math.min(LOOKUP_TIMEOUT_MS / 2, ...)`. 1 failure:
    a. "a lookup given its own time gives TIDAL's codes half of that time, not half the usual time": actual `url: 'https://tidal.com/browse/track/2'`, expected `url: 'https://tidal.com/browse/track/1'`.
35. **4b. The grace and the last call both from `LOOKUP_TIMEOUT_MS`.** 1 failure: the same test as item 34, with the same error.
36. **3.** Not run in the extension. It has no retry.

## 4. Runs and counts

All runs were at the code of `70eaa997`, before the commit. Each mutant run was on a mutant of that code.

37. App, `ExactMatcherTest` alone: 310 tests, 0 failures, 95 s for the whole Gradle run (it compiled the changes first).
38. App, in one Gradle run (109 s): `:app:testDebugUnitTest` for 5 classes, `:app:detekt` and `:app:koverXmlReportDebug`.
    a. `ExactMatcherTest`: 310 tests, 0 failures, 39.3 s.
    b. `MatcherCasesTest`: 53 tests, 0 failures, 43.0 s.
    c. `MainViewModelTest`: 245 tests, 0 failures, 12.6 s.
    d. `ServiceApisTest`: 7 tests, 0 failures, 5.6 s.
    e. `LinkResolverTest`: 17 tests, 0 failures, 0.2 s.
    f. Total: 632 tests, 0 failures.
39. detekt: 0 findings.
40. Kover, compared with `5037901f1`:
    a. `ExactMatcher.kt` has 61 changed lines, and 21 of them are code.
    b. Missed lines: 0. Partly covered lines: 0.
    c. Missed branches: 0.
    d. Both sides of the `minOf` in `copiesUnder` are taken. Half the lookup's time is the smaller in `aTidalCodeThatHangsIsPassedOverForTheCopyTheOthersFound` (item 24a). The last call is the smaller in items 23a and 23b.
41. Extension, `npm test`: 198 tests, 0 failures, 0.64 s wall time.
42. Extension, `npm run typecheck` (`tsc --noEmit`): no errors.
43. The diff adds no `!!`, `@Suppress`, `as any` or `ts-ignore`.
44. The changed app hunks are only in `findSongOnTidal`, `copiesUnder`, the imports and the companion constants. No function named in `config/detekt/baseline.xml` changed.
45. Hand mutant runs: 3 app runs and 4 extension runs. Every mutant failed at least 1 test.
46. Before the push, `curl -s https://api.github.com/repos/astrovm/crosstune/pulls/1361 | jq -r .state` gave `open`, and the remote head was `57e203cd2`. The push was a fast-forward: `57e203cd..70eaa997`.

## 5. What I could not do, and what is inferred

47. Mutant 3 (the first try's deadline for a retry) cannot be expressed: TIDAL never retries. See item 31.
48. Inferred, not measured: the claim that `lookUp`'s mark and `findSongOnTidal`'s mark are the same instant comes from reading the code path (item 18). I did not time the 2 marks.
49. Not run: CI on `70eaa997`. Pushing to the branch starts it.
50. Not run: the full `:app:ci` task. I ran the 5 test classes, detekt and Kover that you named.
51. Prettier reports `extension/src/matcher.ts` at `57e203cd2` as unformatted too. The repo has no Prettier config or check, so I did not format the file.
