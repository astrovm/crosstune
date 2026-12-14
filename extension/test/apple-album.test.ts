// Coldplay's two Clocks singles on 2026-12-13. Apple's lookup by ID and by barcode gave
// the same collection for each. Deezer lists the three-song release before the two-song one.
import assert from "node:assert/strict";
import { test } from "node:test";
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
