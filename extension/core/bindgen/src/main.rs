//! Writes what joins the compiled core to TypeScript: the module the browser runs, its JavaScript and its types. It's here, and not
//! a tool to install, so `Cargo.lock` fixes its version with the rest.
//!   cargo run -p crosstune-bindgen -- <core.wasm> <folder>

use anyhow::{Context, Result};
use std::env::args_os;
use wasm_bindgen_cli_support::Bindgen;

fn main() -> Result<()> {
    let mut given = args_os().skip(1);
    let (compiled, folder) = given.next().zip(given.next()).context("usage: crosstune-bindgen <core.wasm> <folder>")?;
    Bindgen::new()
        .input_path(compiled)
        .web(true)?
        // The extension says where the module is.
        .omit_default_module_path(true)
        .remove_name_section(true)
        .remove_producers_section(true)
        .typescript(true)
        .out_name("core")
        .generate(folder)
}
