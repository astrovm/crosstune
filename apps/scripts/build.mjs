// Builds the app's page into dist/, for src-tauri to show.
//   node scripts/build.mjs

import { build } from "esbuild";
import { cp, mkdir, rm } from "node:fs/promises";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const root = join(dirname(fileURLToPath(import.meta.url)), "..");
const out = join(root, "dist");
await rm(out, { recursive: true, force: true });
await mkdir(out, { recursive: true });
await build({ entryPoints: [join(root, "src", "main.ts")], outdir: out, bundle: true, format: "iife", target: ["chrome120", "safari16.4"], legalComments: "none" });
await cp(join(root, "src", "index.html"), join(out, "index.html"));
console.log("built dist");
