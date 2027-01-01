//! Makes the app's texts from the Android app's, in every language it has, so each is written and translated once. `texts.txt`
//! lists those this app uses.

use std::collections::BTreeMap;
use std::error::Error;
use std::path::{Path, PathBuf};
use std::{env, fs};

#[path = "src/phrases.rs"]
mod phrases;

const RESOURCES: &str = "../../app/src/main/res";
/// What the licences of all in the app are written to before it's packed, by cargo-about. Without it, the app has no link to them.
const LICENSES: &str = "licenses.html";

fn main() -> Result<(), Box<dyn Error>> {
    write_texts()?;
    println!("cargo::rerun-if-changed={LICENSES}");
    let licenses = if Path::new(LICENSES).exists() { fs::read_to_string(LICENSES)? } else { String::new() };
    fs::write(PathBuf::from(env::var("OUT_DIR")?).join(LICENSES), licenses)?;
    if env::var("CARGO_CFG_WINDOWS").is_ok() {
        embed_resource::compile("package/windows/crosstune.rc", embed_resource::NONE).manifest_required()?;
    }
    Ok(())
}

fn write_texts() -> Result<(), Box<dyn Error>> {
    println!("cargo::rerun-if-changed=texts.txt");
    println!("cargo::rerun-if-changed={RESOURCES}");
    let list = fs::read_to_string("texts.txt")?;
    let names: Vec<&str> = list.lines().filter(|name| !name.is_empty()).collect();
    let mut languages = BTreeMap::new();
    for folder in fs::read_dir(RESOURCES)? {
        let folder = folder?.path();
        let file = folder.join("strings.xml");
        let Some(tag) = folder.file_name().and_then(|name| name.to_str()).and_then(phrases::tag) else { continue };
        if file.exists() {
            languages.insert(tag, phrases::texts(&fs::read_to_string(&file)?)?);
        }
    }
    let code = phrases::code(&names, &languages)?;
    fs::write(PathBuf::from(env::var("OUT_DIR")?).join("texts.rs"), code)?;
    Ok(())
}
