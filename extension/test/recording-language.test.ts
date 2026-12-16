import assert from "node:assert/strict";
import { test } from "node:test";
import { bareTitle } from "../src/names.ts";

// Node runs this file in its own process, so the language names are first cached with a German default.
test("a language's English name and its own name identify a version in a German browser", (t) => {
  t.mock.method(Intl, "DisplayNames", class extends Intl.DisplayNames {
    constructor(locales: string | string[] | undefined, options: Intl.DisplayNamesOptions) {
      super(locales === undefined || locales.length === 0 ? ["de"] : locales, options);
    }
  });

  assert.equal(bareTitle("Love—Spanish Version"), "Love");
  assert.equal(bareTitle("Love—Español Version"), "Love");
  assert.equal(bareTitle("Love—Spanisch Version"), "Love—Spanisch Version");
  assert.equal(bareTitle("Love——SpanishVersion2 (Live)"), "Love");
  assert.equal(bareTitle("Love——SpanischVersion2 (Live)"), "Love——SpanischVersion2");
});
