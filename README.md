# Open findings of the weekly mutation run, per source file

Scratch data for PR #1315. Not part of the app. This branch is deleted when PR #1315 is done.

Each `ledger/NAME.tsv` lists the mutants of `app/src/main/java/com/astrovm/crosstune/NAME.kt` that no test was shown to catch at commit 2f5b9ae6c of branch `t3/fix-missed-mutants`. Columns, separated by tabs:

1. The source file.
2. The line at 2f5b9ae6c. A line can be off by a few lines: the weekly run saw an older commit. Trust the method, the mutator and the description more than the line.
3. PIT's description of the mutant, then `[class=... method=... mutator=... index=... block=...]`.

A row is a claim to check, not a fact. A mutant can be caught already.
