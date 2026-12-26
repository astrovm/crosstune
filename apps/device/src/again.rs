//! Runs a test once more in a process of its own, for what a process takes from its environment and keeps.

use std::ffi::OsStr;
use std::{env, process::Command};

const INSIDE: &str = "CROSSTUNE_TEST_INSIDE";

/// Whether this is the process of its own.
pub fn inside() -> bool {
    env::var_os(INSIDE).is_some()
}

/// Runs only the test [name], such as "linux::tests::a_test", with [value] in its environment as [key].
pub fn run(name: &str, key: &str, value: impl AsRef<OsStr>) {
    let ran = Command::new(env::current_exe().unwrap())
        .args(["--exact", name])
        .env(INSIDE, "")
        .env(key, value)
        .output()
        .unwrap();
    let said = String::from_utf8_lossy(&ran.stdout);
    assert!(
        ran.status.success() && said.contains("1 passed"),
        "{said}{}",
        String::from_utf8_lossy(&ran.stderr)
    );
}
