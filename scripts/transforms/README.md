# Transforms

Android writes other scripts in Latin letters with ICU's transforms: pinyin for Chinese, and letters for Greek, Arabic, Thai and the rest. The shared core does the same with its own code, `core/src/transform.rs`, by the same rules. `Tables.java` takes those rules out of ICU as it has compiled them and writes them to `core/data/transforms.txt`.

To write the file again, with [ICU4J](https://github.com/unicode-org/icu/releases) and Java 25:

```sh
java -cp icu4j-76.1.jar scripts/transforms/Tables.java core/data/transforms.txt
```

Use the version of ICU that the Android tests run on, 76.1, so both write the same. After an update of it, run the command with the new one and then the tests: `CoreAnswersTest` says what Android now writes otherwise.

`core/data/thai-words.txt` is ICU's `thaidict.txt`, from `icu4c/source/data/brkitr/dictionaries` in the same release, with the words sorted. Thai is written without spaces, and `core/src/thai.rs` finds its words by that list, as ICU does.

## The file

- `set` is a set of letters, numbered from 0 in the order they come. Rules name it as `@7;`.
- `pass` starts a list of rules. Each is what has to be before, what's written, what has to be after, and how it's written, with a tab between them. `[a-z]` is one of a few letters, `{x}?`, `{x}*` and `{x}+` are parts that may be there or repeat, `(x)` is a part the output says again as `$1`, and `\301;` is a letter by its number. A `|` in the output is where the next rule is looked for.
- `transform` is what's done for a script, a step on each line. `only` keeps the steps up to its `end` to some letters. `nfd` and the like are Unicode's normal forms, `words` puts a space between Thai's words, and `rules` runs a pass.
