// Zips the built extension for the stores into dist/: crosstune-<version>-chrome.zip (Chrome, Edge),
// crosstune-<version>-firefox.zip, and crosstune-<version>-source.zip, the committed extension/ and core/
// folders, with the word lists, that Firefox's reviewers build it again from. Needs zip and git. The same code gives the same bytes.
//   npm run build && node scripts/package.mjs

import { execFileSync } from "node:child_process";
import { readdir, rm, utimes } from "node:fs/promises";
import { dirname, join, relative } from "node:path";
import { fileURLToPath } from "node:url";
import pkg from "../package.json" with { type: "json" };
import { japaneseFile } from "./japanese.ts";

const root = join(dirname(fileURLToPath(import.meta.url)), "..");
const dist = join(root, "dist");
/** The earliest a zip can say, instead of when each file was built. */
const NO_TIME = new Date("1980-01-01T00:00:00Z");

for (const target of ["chrome", "firefox"]) {
  const zip = join(dist, `crosstune-${pkg.version}-${target}.zip`);
  await rm(zip, { force: true });
  // From inside, so manifest.json is at the zip's top, as the stores want.
  const cwd = join(dist, target);
  const all = await readdir(cwd, { recursive: true, withFileTypes: true });
  const files = all.filter((entry) => entry.isFile()).map((entry) => join(entry.parentPath, entry.name));
  await Promise.all(files.map((file) => utimes(file, NO_TIME, NO_TIME)));
  const names = files.map((file) => file.slice(cwd.length + 1)).sort();
  execFileSync("zip", ["-qX9", zip, "-@"], { cwd, input: names.join("\n"), env: { ...process.env, TZ: "UTC" } });
  console.log(zip);
}
const source = join(dist, `crosstune-${pkg.version}-source.zip`);
// The core's tests hold a few megabytes of answers, which its build doesn't read. It does take the lists the Android app has.
const lists = (await readdir(join(dist, "firefox", "japanese"))).filter((name) => name.endsWith(".txt")).map((name) => relative(join(root, ".."), japaneseFile(name)));
execFileSync("git", ["archive", "--format=zip", "-o", source, "HEAD", "--", "LICENSE", "extension", "core", ":(exclude)core/tests", ...lists], { cwd: join(root, "..") });
console.log(source);
