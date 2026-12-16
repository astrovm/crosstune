// Coldplay's two Clocks singles on 2026-12-13. Apple's lookup by ID and by barcode gave
// the same collection for each. Deezer lists the three-song release before the two-song one.
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { Apis } from "../src/apis.ts";
import { appleMusic } from "../src/parsers.ts";
import { resolveMetadata } from "../src/resolver.ts";
import { lookFor } from "../src/matcher.ts";
import { sameVersion } from "../src/names.ts";
import { decide } from "../src/destination.ts";
import { fixture, internet } from "./support.ts";

const three = "726126509";
const two = "700050905";
const first = "724355209153";
const second = "724355207852";
const clocks = JSON.parse(fixture("clocks.json"));
const apple = "https://itunes.apple.com/lookup";
const deezer = "https://api.deezer.com";
const tidal = "https://api.tidal.com/v1/albums";
const services = ["deezer", "tidal"] as const;
type Target = typeof services[number];

function releases(routes: Parameters<typeof internet>[0] = []) {
  return internet([
    ...routes,
    [`${apple}?id=${three}&`, JSON.stringify(clocks[three])],
    [`${apple}?id=${two}&`, JSON.stringify(clocks[two])],
    [`${deezer}/search/album`, JSON.stringify(clocks.search)],
    [`${deezer}/album/303447`, JSON.stringify(clocks["303447"])],
    [`${deezer}/album/303446`, JSON.stringify(clocks["303446"])],
    [`${apple}?upc=${first}&country=us`, JSON.stringify(clocks[three])],
    [`${apple}?upc=${second}&country=us`, JSON.stringify(clocks[two])],
    [`${tidal}?upc=bad%26country%3Djp&`, JSON.stringify({ items: [] })],
    [`${tidal}?upc=${first}&`, JSON.stringify(clocks[first])],
    [`${tidal}?upc=${second}&`, JSON.stringify(clocks[second])],
  ]);
}

function open(target: Target, net: ReturnType<typeof releases>, id = two) {
  return decide(`https://music.apple.com/us/album/clocks-single/${id}`, target, { fetch: net.fetch, country: "AR" });
}

function found(target: Target, id: string) {
  const url = target === "deezer" ? `https://www.deezer.com/album/${id === three ? 303447 : 303446}`
    : `https://tidal.com/browse/album/${id === three ? 1442815 : 1442812}`;
  return { kind: "go", how: "exact", url };
}

for (const target of services) {
  for (const id of [three, two]) {
    test(`Apple's Clocks ${id} opens its own release on ${target}`, async () => {
      const net = releases();
      assert.deepEqual(await open(target, net, id), found(target, id));
    });
  }
}

const search = (data: object[]): [string, string] => [`${deezer}/search/album`, JSON.stringify({ data })];
const [a, b] = clocks.search.data;
const reverse = (net: ReturnType<typeof releases>) => net.asked.filter((url) => url.startsWith(`${apple}?upc=`));
const details = (net: ReturnType<typeof releases>) => net.asked.filter((url) => url.startsWith(`${deezer}/album/`));

test("Deezer picks the clean single before looking for a barcode tie", async () => {
  const album = { ...a, id: 303445, record_type: "album", link: "https://www.deezer.com/album/303445" };
  const explicit = { ...a, explicit_lyrics: true };
  for (const rows of [[album, explicit, b], [explicit, album, b], [b, explicit, album], [explicit, b], [{ ...a, explicit_lyrics: undefined }, b]]) {
    const net = releases([search(rows)]);
    assert.deepEqual(await open("deezer", net), found("deezer", two));
    assert.deepEqual(details(net), []);
    assert.deepEqual(reverse(net), []);
  }
  // The link still names a single when the only single has the other edition.
  const onlySingle = releases([search([album, explicit])]);
  assert.deepEqual(await open("deezer", onlySingle), found("deezer", three));
  assert.deepEqual(details(onlySingle), []);
});

test("a sign can be the album's entire title before an edition label", async () => {
  const source = { results: [{ ...clocks[two].results[0], collectionName: "÷ (Deluxe) - Single" }] };
  const album = { ...a, title: "÷ (Deluxe)", record_type: "album" };
  const other = { ...b, title: "+ (Deluxe)" };
  const net = releases([[`${apple}?id=`, JSON.stringify(source)], search([album, other])]);
  assert.deepEqual(await open("deezer", net), found("deezer", three));
  assert.deepEqual(details(net), []);
});

test("the title's signs distinguish editions only when they are the whole name", () => {
  const titles = ["÷", "+", "×", "=", "−", "++"];
  for (const title of titles) {
    for (const other of titles) {
      assert.equal(sameVersion(title, other), title === other);
      assert.equal(sameVersion(`${title} (Deluxe)`, `${other} [Deluxe]`), title === other);
      assert.equal(sameVersion(`${title} (Deluxe)`, `${other} (Deluxe Edition)`), title === other);
    }
  }
  assert.equal(sameVersion("+ + (Deluxe)", "++ (Deluxe)"), true);
  assert.equal(sameVersion("÷ (Deluxe)", "Deluxe"), false);
  assert.equal(sameVersion("Deluxe", "÷ (Deluxe)"), false);
  assert.equal(sameVersion("AC/DC (Deluxe)", "ACDC Deluxe"), true);
  assert.equal(sameVersion("P!nk (Deluxe)", "Pink Deluxe"), false);
  assert.equal(sameVersion("A + B", "AB"), true);
});

for (const target of services) {
  test(`${target} prefers the requested edition across song counts of the same single or EP`, async () => {
    for (const [suffix, kind] of [["Single", "single"], ["EP", "ep"]]) {
      for (const explicit of [true, false]) {
        const source = { ...clocks[two].results[0], collectionName: `Clocks - ${suffix}`, collectionExplicitness: explicit ? "explicit" : "cleaned" };
        const rows = [{ ...a, record_type: kind, explicit_lyrics: !explicit }, { ...b, record_type: kind, explicit_lyrics: explicit }];
        const net = releases([
          [`${apple}?id=`, JSON.stringify({ results: [source] })], search(rows),
          [`${tidal}?upc=${second}&`, JSON.stringify({ items: [{ ...clocks[second].items[0], explicit }] })],
        ]);
        assert.deepEqual(await open(target, net), found(target, two));
        assert.deepEqual(reverse(net), []);
      }
    }
  });

  test(`${target} checks each tied release only once, even if song counts or search order change`, async () => {
    const net = releases([search([b, { ...a, nb_tracks: b.nb_tracks }])]);
    assert.deepEqual(await open(target, net, three), found(target, three));
    assert.deepEqual(details(net).sort(), [`${deezer}/album/303446`, `${deezer}/album/303447`]);
    assert.deepEqual(reverse(net).sort(), [`${apple}?upc=${second}&country=us`, `${apple}?upc=${first}&country=us`]);
    assert.deepEqual(net.asked.filter((url) => url.startsWith(tidal)).map((url) => new URL(url).searchParams.get("upc")),
      target === "tidal" ? [first] : []);
  });

  test(`${target} keeps the first release if the collection or the barcode isn't unique`, async () => {
    const several = { results: [clocks[two].results[0], clocks[three].results[0]] };
    const row = clocks[two].results[0];
    for (const reply of [several, {}, { results: [] }, { results: [null] }, { results: [{ ...row, wrapperType: "track" }] },
      { results: [{ wrapperType: "collection" }] }, clocks[three]]) {
      const net = releases([[`${apple}?upc=${second}&`, JSON.stringify(reply)]]);
      assert.deepEqual(await open(target, net), found(target, three));
    }
    for (const reply of [several, clocks[two], { results: [{ ...row, collectionId: null }] }, { results: [{ ...row, collectionId: "abc" }] },
      { results: [{ ...row, collectionId: "bad1" }] }, { results: [{ ...row, collectionId: "1bad" }] }]) {
      const net = releases([[`${apple}?upc=${first}&`, JSON.stringify(reply)]]);
      assert.deepEqual(await open(target, net), found(target, three));
    }
  });

  test(`${target} keeps the first ranked release when the second replies first and both claim the link`, async () => {
    const net = releases([
      [`${deezer}/album/303447`, async () => {
        await new Promise((resolve) => setImmediate(resolve));
        return JSON.stringify(clocks["303447"]);
      }],
      [`${apple}?upc=${first}&`, JSON.stringify(clocks[two])],
    ]);
    assert.deepEqual(await open(target, net), found(target, three));
    assert.deepEqual(reverse(net).map((url) => new URL(url).searchParams.get("upc")), [second, first]);
  });

  test(`${target} treats a malformed Apple response as a failed lookup`, async () => {
    for (const invalid of ["null", "[]", "false", "3", '"malformed"']) {
      for (const upc of [first, second]) {
        const net = releases([[`${apple}?upc=${upc}&`, invalid]]);
        assert.deepEqual(await open(target, net), { kind: "leave" });
        assert.equal(net.asked.some((url) => url.startsWith(tidal)), false);
      }
    }
  });

  test(`${target} passes over an album that Deezer has taken down`, async () => {
    const gone = JSON.stringify({ error: { code: 800 } });
    const net = releases([[`${deezer}/album/303447`, gone]]);
    assert.deepEqual(await open(target, net), found(target, two));
    assert.deepEqual(reverse(net), []);
    assert.equal(details(net).length, 2);

    const neither = releases([[`${deezer}/album/`, gone]]);
    const url = target === "deezer" ? "https://www.deezer.com/search/Clocks%20Coldplay" : "https://listen.tidal.com/search?q=Clocks%20Coldplay";
    assert.deepEqual(await open(target, neither), { kind: "go", how: "search", url });
    assert.equal(details(neither).length, 2);

    // An existing album without a barcode can still open on Deezer.
    const noCode = releases([[`${deezer}/album/303447`, "{}"]]);
    assert.deepEqual(await open(target, noCode), found(target, target === "deezer" ? three : two));
    assert.equal(details(noCode).length, 2);
  });

  test(`${target} skips Apple when one barcode is repeated, missing or invalid`, async () => {
    for (const reply of [{ upc: first }, { upc: "bad&country=jp" }, { upc: 724355207852 }, {}, { error: { code: 800 } }]) {
      const net = releases([[`${deezer}/album/303446`, JSON.stringify(reply)]]);
      assert.deepEqual(await open(target, net), found(target, three));
      assert.deepEqual(reverse(net), []);
      assert.equal(details(net).length, 2);
    }
  });

  test(`${target} needs a tie at the top, of the same kind and explicitness, before asking Apple`, async () => {
    for (const rows of [[a], [a, { ...b, record_type: "album" }], [a, { ...b, explicit_lyrics: true }],
      [a, { ...b, artist: { name: "Someone Else" } }], [a, a],
      [{ ...a, record_type: " " }, { ...b, record_type: " " }],
      [{ ...a, record_type: "" }, { ...b, record_type: "" }], [{ ...a, record_type: null }, { ...b, record_type: null }]]) {
      const net = releases([search(rows)]);
      assert.deepEqual(await open(target, net), found(target, three));
      assert.deepEqual(reverse(net), []);
      if (target === "deezer") assert.equal(net.asked.length, 2);
    }
    const unknown = { results: [{ ...clocks[two].results[0], collectionExplicitness: "unknown" }] };
    for (const rows of [[a, b], [a, { ...b, explicit_lyrics: undefined }]]) {
      const net = releases([[`${apple}?id=`, JSON.stringify(unknown)], search(rows)]);
      assert.deepEqual(await open(target, net), found(target, three));
      assert.deepEqual(reverse(net), []);
    }
    const url = target === "deezer" ? "https://www.deezer.com/search/Clocks%20Coldplay" : "https://listen.tidal.com/search?q=Clocks%20Coldplay";
    assert.deepEqual(await open(target, releases([search([])])), { kind: "go", how: "search", url });
  });

  test(`${target} keeps the store order when Apple names no release kind`, async () => {
    const source = { results: [{ ...clocks[two].results[0], collectionName: "Clocks" }] };
    const net = releases([[`${apple}?id=`, JSON.stringify(source)], search([a, { ...b, record_type: undefined }])]);
    assert.deepEqual(await open(target, net), found(target, three));
    assert.deepEqual(reverse(net), []);
  });

  test(`${target} prefers Apple's single or EP to another or unknown release kind before checking barcodes`, async () => {
    for (const [suffix, kind] of [["Single", "single"], ["EP", "ep"]]) {
      const source = { results: [{ ...clocks[two].results[0], collectionName: `Clocks - ${suffix}` }] };
      for (const other of ["", null, "album"]) {
        const net = releases([[`${apple}?id=`, JSON.stringify(source)], search([{ ...a, record_type: other }, { ...b, record_type: kind }])]);
        assert.deepEqual(await open(target, net), found(target, two));
        assert.deepEqual(reverse(net), []);
      }
    }
  });

  test(`${target} leaves the link alone if the edition check fails`, async () => {
    for (const route of [`${apple}?upc=${first}&`, `${apple}?upc=${second}&`, `${deezer}/album/303446`]) {
      assert.deepEqual(await open(target, releases([[route, "unreachable"]])), { kind: "leave" });
    }
    assert.deepEqual(await open(target, releases([[`${deezer}/album/303446`, JSON.stringify({ error: { code: 4 } })]])), { kind: "leave" });
  });
}

test("TIDAL cannot substitute another barcode even when that album is more popular", async () => {
  const other = { ...clocks[first].items[0], popularity: 100 };
  const ours = clocks[second].items[0];
  for (const upc of [ours.upc, second, "00" + second, undefined, ""]) {
    const net = releases([[`${tidal}?upc=${second}&`, JSON.stringify({ items: [other, { ...ours, upc, popularity: 1 }] })]]);
    assert.deepEqual(await open("tidal", net), found("tidal", two));
    assert.equal(net.asked.filter((url) => url.startsWith(tidal)).length, 1);
  }
});

test("TIDAL still has to return the requested barcode if both codes are numbers", async () => {
  const other = { ...clocks[first].items[0], upc: Number(first), popularity: 100 };
  const ours = { ...clocks[second].items[0], upc: Number(second), popularity: 1 };
  const net = releases([[`${tidal}?upc=${second}&`, JSON.stringify({ items: [other, ours] })]]);
  assert.deepEqual(await open("tidal", net), found("tidal", two));
});

test("TIDAL accepts a shorter UPC when Deezer padded its barcode with zeros", async () => {
  const padded = "00" + second;
  const net = releases([
    [`${deezer}/album/303446`, JSON.stringify({ upc: padded })],
    [`${apple}?upc=${padded}&`, JSON.stringify(clocks[two])],
    [`${tidal}?upc=${padded}&`, JSON.stringify({ items: [{ ...clocks[second].items[0], upc: second }] })],
  ]);
  assert.deepEqual(await open("tidal", net), found("tidal", two));
  assert.equal(net.asked.filter((url) => url.startsWith(tidal)).length, 1);
});

test("a missing or conflicting TIDAL edition keeps the existing ranking without repeating any lookup", async () => {
  const copy = clocks[second].items[0];
  for (const items of [[], [{ ...copy, explicit: true }], [{ ...copy, explicit: undefined }], [{ ...copy, artists: [{ name: "Someone Else" }] }]]) {
    const net = releases([[`${tidal}?upc=${second}&`, JSON.stringify({ items })]]);
    assert.deepEqual(await open("tidal", net), found("tidal", three));
    assert.equal(new Set(net.asked).size, net.asked.length);
    assert.equal(net.asked.filter((url) => url.startsWith(tidal)).length, 2);
  }
  assert.deepEqual(await open("tidal", releases([[`${tidal}?upc=${second}&`, "unreachable"]])), { kind: "leave" });
});

test("no extra Deezer requests for a missing ID, invalid destination or a fourth candidate", async () => {
  for (const rows of [[{ ...a, id: 0 }, a, b], [a, { ...b, id: 0 }], [a, { ...b, link: "https://example.org/" }],
    [a, { ...b, explicit_lyrics: true }, { ...b, record_type: "album" }, b]]) {
    const net = releases([search(rows)]);
    assert.deepEqual(await open("deezer", net), found("deezer", three));
    assert.equal(net.asked.length, 2);
  }
});

test("a repeated Deezer row costs one album lookup, and the third result can prove the release", async () => {
  for (const target of services) {
    const net = releases([search([a, a, b])]);
    assert.deepEqual(await open(target, net), found(target, two));
    assert.equal(details(net).length, 2);
    assert.equal(reverse(net).length, 2);
  }
});

test("the link's store applies to barcode checks even when the listener is elsewhere", async () => {
  const net = releases([
    [`${apple}?upc=${first}&country=jp`, JSON.stringify(clocks[three])],
    [`${apple}?upc=${second}&country=jp`, JSON.stringify(clocks[two])],
  ]);
  assert.deepEqual(await decide(`https://music.apple.com/jp/album/${two}`, "deezer", { fetch: net.fetch, country: "AR" }), found("deezer", two));
  assert.deepEqual(reverse(net).map((url) => new URL(url).searchParams.get("country")), ["jp", "jp"]);
});

test("a slow Apple check shares the lookup deadline and stops before asking TIDAL", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  let reading: AbortSignal | undefined;
  const net = releases([[`${apple}?upc=${second}&`, (_, init) => {
    reading = init?.signal;
    return new Promise<never>(() => {});
  }]]);
  const answer = open("tidal", net);
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(reading?.aborted, false);
  t.mock.timers.tick(5000);
  assert.deepEqual(await answer, { kind: "leave" });
  assert.equal(reading?.aborted, true);
  assert.equal(net.asked.some((url) => url.startsWith(tidal)), false);
});

test("missing edition flags on both services do not establish an Apple tie", async () => {
  const net = releases([search([{ ...a, explicit_lyrics: undefined }, { ...b, explicit_lyrics: undefined }])]);
  const album = { type: "album", artist: "Coldplay", title: "Clocks", appleAlbum: { id: two, country: "us" } } as const;
  assert.deepEqual(await lookFor("deezer", album, new Apis(net.fetch, "AR")), { kind: "found", url: found("deezer", three).url });
  assert.deepEqual(details(net), []);
  assert.deepEqual(reverse(net), []);
});

test("an Apple album without a store uses the same US default as the source lookup", async () => {
  const net = releases();
  const album = { type: "album", artist: "Coldplay", title: "Clocks", explicit: false, appleAlbum: { id: two, country: undefined } } as const;
  assert.deepEqual(await lookFor("deezer", album, new Apis(net.fetch, "AR")), { kind: "found", url: found("deezer", two).url });
  assert.deepEqual(reverse(net).map((url) => new URL(url).searchParams.get("country")), ["us", "us"]);
});

test("a Deezer album with its own barcode needs no search or Apple checks", async () => {
  const net = releases();
  assert.deepEqual(await decide(a.link, "tidal", { fetch: net.fetch, country: "AR" }), found("tidal", three));
  assert.equal(net.asked.length, 2);
  assert.deepEqual(reverse(net), []);
});

test("only numeric barcodes of a supported length go to Apple, with leading zeros intact", async () => {
  for (const upc of ["01234567", "012345678901", "0123456789012", "01234567890123"]) {
    const net = releases([[`${deezer}/album/303446`, JSON.stringify({ upc })], [`${apple}?upc=${upc}&`, JSON.stringify(clocks[two])]]);
    assert.deepEqual(await open("deezer", net), found("deezer", two));
    assert.equal(reverse(net).length, 2);
  }
  for (const upc of ["1234567", "123456789", "12345678901", "123456789012345", "x12345678", "123456789012x"]) {
    const net = releases([[`${deezer}/album/303446`, JSON.stringify({ upc })]]);
    assert.deepEqual(await open("deezer", net), found("deezer", three));
    assert.deepEqual(reverse(net), []);
  }
});

// Apple returned the same three collections for each of the three US barcodes on 2026-12-16.
const misfits = JSON.parse(readFileSync(new URL("../../app/src/test/resources/tidal/misfits.json", import.meta.url), "utf8"));
const standard = "1642495688";
const deluxe = "1530142463";
function kinks(routes: Parameters<typeof internet>[0] = []) {
  return internet([
    ...routes,
    [`${apple}?id=${standard}&`, JSON.stringify(misfits[standard])],
    [`${apple}?id=${deluxe}&`, JSON.stringify(misfits[deluxe])],
    [`${deezer}/search/album`, JSON.stringify(misfits.search)],
    [`${deezer}/album/`, (url) => JSON.stringify(misfits[url.split("/").at(-1) ?? ""])],
    [`${apple}?upc=`, JSON.stringify(misfits.reverse)],
    [`${tidal}?upc=`, (url) => JSON.stringify(misfits[new URL(url).searchParams.get("upc") ?? ""])],
  ]);
}

function openMisfits(id: string, target: Target, net: ReturnType<typeof kinks>) {
  return decide(`https://music.apple.com/us/album/misfits/${id}`, target, { fetch: net.fetch, country: "US" });
}

for (const target of services) {
  for (const [id, dz, tid] of [[standard, 882427662, 483996215], [deluxe, 881980942, 483838869]] as const) {
    test(`Apple's Misfits ${id} opens its own edition on ${target}`, async () => {
      const net = kinks();
      const url = target === "deezer" ? `https://www.deezer.com/album/${dz}` : `https://tidal.com/browse/album/${tid}`;
      assert.deepEqual(await openMisfits(id, target, net), { kind: "go", how: "exact", url });
      assert.equal(net.asked[0], `${apple}?id=${id}&country=us&entity=song`);
      assert.equal(details(net).length, 3);
      assert.equal(new Set(net.asked).size, net.asked.length);
    });
  }
}

test("a shared Apple barcode needs one complete list in order, with both services agreeing on its size", async () => {
  const album = misfits["881980942"];
  const copy = misfits["882427662"];
  const tracks = album.tracks.data;
  const [, row] = misfits.reverse.results;
  const other = misfits.reverse.results[0];
  const variants: Parameters<typeof internet>[0] = [
    [`${apple}?id=${deluxe}&`, JSON.stringify({ results: misfits[deluxe].results.slice(0, -1) })],
    [`${apple}?upc=`, JSON.stringify({ results: [other, { ...row, wrapperType: "track" }] })],
    [`${apple}?upc=`, JSON.stringify({ results: [other, { ...row, trackCount: 10 }] })],
    [`${apple}?upc=`, JSON.stringify({ results: [row] })],
    [`${apple}?upc=886444600934`, JSON.stringify({ results: [] })],
    [`${deezer}/album/881980942`, JSON.stringify({ ...album, tracks: { data: tracks.toReversed() } })],
    [`${deezer}/album/881980942`, JSON.stringify({ ...album, tracks: { data: tracks.slice(0, -1) } })],
    [`${deezer}/album/881980942`, JSON.stringify({ ...album, nb_tracks: 12 })],
    [`${deezer}/album/881980942`, JSON.stringify({ ...album, upc: "bad" })],
    [`${deezer}/album/881980942`, JSON.stringify({ error: { code: 800 } })],
    [`${deezer}/album/881980942`, "null"],
    [`${deezer}/album/882427662`, JSON.stringify({ ...copy, nb_tracks: 11, tracks: album.tracks })],
    search([...misfits.search.data.slice(0, 2), { ...album, artist: { name: "The Other Band" } }]),
    search([...misfits.search.data.slice(0, 2), { ...album, link: "https://example.org" }]),
    search([...misfits.search.data.slice(0, 2), { ...album, title: "Misfits (Live)" }]),
  ];
  for (const route of variants) {
    for (const target of services) {
      const net = kinks([route]);
      const url = target === "deezer" ? "https://www.deezer.com/album/902078362" : "https://tidal.com/browse/album/491551256";
      assert.deepEqual(await openMisfits(deluxe, target, net), { kind: "go", how: "exact", url }, String(route[0]));
    }
  }
});

test("only track rows supply album titles and only supported destinations ask for them", async () => {
  assert.equal(appleMusic(null, "album"), null);
  const collection = misfits[deluxe].results[0];
  const track = misfits[deluxe].results[1];
  assert.deepEqual(appleMusic({ results: [collection, collection, track] }, "album")?.appleTracks, ["Misfits"]);
  const net = kinks();
  const link = { service: "applemusic", type: "album", id: standard, url: `https://music.apple.com/album/${standard}` } as const;
  await resolveMetadata(link, net.fetch, new Apis(net.fetch, "AR"), "spotify");
  assert.deepEqual(net.asked, [`${apple}?id=${standard}&country=us`]);
});

test("a Deluxe Edition label needs proof and never becomes a fallback", async () => {
  const [remaster, original, extra] = misfits.search.data;
  const title = "Misfits (Deluxe Edition)";
  const net = kinks([search([remaster, original, { ...extra, title }])]);
  assert.deepEqual(await openMisfits(deluxe, "deezer", net), { kind: "go", how: "exact", url: extra.link });
  const missing = kinks([[`${apple}?id=${deluxe}&`, JSON.stringify({ results: [misfits[deluxe].results[0]] })]]);
  assert.deepEqual(await openMisfits(deluxe, "deezer", missing), { kind: "go", how: "exact", url: remaster.link });
  assert.equal(details(missing).length, 2);
});
