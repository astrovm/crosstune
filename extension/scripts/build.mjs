// Builds the extension for Chrome (and Edge, Brave) and for Firefox into dist/chrome and dist/firefox,
// around the shared core that scripts/core.mjs compiled.
//   node scripts/core.mjs && node scripts/build.mjs

import { build } from "esbuild";
import { cp, mkdir, readFile, rm, writeFile } from "node:fs/promises";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { Japanese, initSync } from "../core/pkg/core.js";
import pkg from "../package.json" with { type: "json" };
import { manifestFor } from "../src/manifest.ts";
import { japaneseFile } from "./japanese.ts";

const root = join(dirname(fileURLToPath(import.meta.url)), "..");

initSync({ module: await readFile(join(root, "core/pkg/core_bg.wasm")) });

const manifests = { chrome: manifestFor("chrome", pkg.version), firefox: manifestFor("firefox", pkg.version) };

for (const [target, manifest] of Object.entries(manifests)) {
  const out = join(root, "dist", target);
  await rm(out, { recursive: true, force: true });
  await mkdir(out, { recursive: true });
  await build({
    entryPoints: ["background", "content", "options", "panel"].map((name) => join(root, "src", `${name}.ts`)),
    outdir: out,
    bundle: true,
    format: "iife",
    target: ["chrome120", "firefox142"],
    legalComments: "none",
  });
  await cp(join(root, "core/pkg/core_bg.wasm"), join(out, "core.wasm"));
  for (const name of Japanese.files()) await cp(japaneseFile(name), join(out, "japanese", name));
  await cp(join(root, "core/licenses.html"), join(out, "licenses.html"));
  await cp(join(root, "src/options.html"), join(out, "options.html"));
  await cp(join(root, "src/panel.html"), join(out, "panel.html"));
  await cp(join(root, "src/rules.json"), join(out, "rules.json"));
  await cp(join(root, "_locales"), join(out, "_locales"), { recursive: true });
  await cp(join(root, "icons"), join(out, "icons"), { recursive: true });
  await writeFile(join(out, "manifest.json"), `${JSON.stringify(manifest, null, 2)}\n`);
  console.log(`built dist/${target}`);
}
