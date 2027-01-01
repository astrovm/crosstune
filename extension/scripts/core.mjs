// Compiles the shared core, the Rust in ../core with what joins it to TypeScript in core/, into core/pkg:
// the module the browser runs, its JavaScript and its types. Needs Rust, by rustup, which reads the exact
// version from core/rust-toolchain.toml.
//   node scripts/core.mjs

import { execFileSync } from "node:child_process";
import { existsSync, symlinkSync } from "node:fs";
import { homedir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const folder = join(dirname(fileURLToPath(import.meta.url)), "..", "core");
const target = process.env["CARGO_TARGET_DIR"] ?? join(folder, "target");
const cargo = (args, env = {}) => execFileSync("cargo", args, { cwd: folder, stdio: "inherit", env: { ...process.env, ...env } });

// The module says where in the code it stopped if it ever does. Said the same wherever it's built, so that anyone
// who builds it gets the same bytes.
const places = { [resolve(folder, "..", "..")]: "/crosstune", [process.env["CARGO_HOME"] ?? join(homedir(), ".cargo")]: "/cargo" };
const flags = Object.entries(places).map(([place, said]) => `--remap-path-prefix=${place}=${said}`);
// Cargo orders the code by the full path of what's outside this crate's folder. Through a link inside it, the shared
// core has the same path everywhere.
const shared = join(folder, ".shared");
if (!existsSync(shared)) symlinkSync(join("..", "..", "core"), shared, "junction");
const inside = `paths=${JSON.stringify([shared])}`;
const wasm = "wasm32-unknown-unknown";
cargo(["build", "--locked", "--release", "--lib", "--target", wasm, "--config", inside], { CARGO_ENCODED_RUSTFLAGS: flags.join("\x1f") });

const compiled = join(target, wasm, "release", "crosstune_extension.wasm");
cargo(["run", "--locked", "--release", "--quiet", "-p", "crosstune-bindgen", "--", compiled, join(folder, "pkg")]);
