import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { test } from "node:test";
import { read } from "./support.ts";

test("the page of licences names each crate in the core's module, in the version that's in it", () => {
  const crate = new URL("../core", import.meta.url);
  const tree = ["tree", "--locked", "--offline", "--target", "wasm32-unknown-unknown", "--edges", "normal", "--prefix", "none", "--format", "{p}"];
  const crates = new Set(execFileSync("cargo", tree, { cwd: crate, encoding: "utf8" }).split("\n").filter((line) => line !== "" && !/\((?:\/|[A-Za-z]:)/.test(line)));
  const named = new Set([...read("core/licenses.html").matchAll(/<summary>[^:]*: ([^<]*)/g)].flatMap(([, list = ""]) => list.split(", ")));
  const missing = [...crates].map((line) => line.replace(/ \(.*$/, "").replace(" v", " ")).filter((name) => !named.has(name));
  assert.ok(crates.size > 20);
  assert.deepEqual(missing, [], "run npm run licenses");
  assert.match(read("src/options.html"), /href="licenses\.html"/);
});

test("the page of licences is made with what its template says of the data", () => {
  const [data] = read("core/about.hbs").match(/<h2>Data<\/h2>[^]*?(?=<h2>)/) ?? [];
  assert.match(data ?? "", /IPADIC[^]*JMdict[^]*Nara Institute/);
  assert.ok(read("core/licenses.html").includes(data ?? "?"), "run npm run licenses");
});
