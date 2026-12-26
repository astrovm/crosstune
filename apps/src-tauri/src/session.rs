//! What a player says it plays, as `Session` in `apps/src/native.ts`.

use serde::Serialize;

#[derive(Clone, Debug, Default, PartialEq, Serialize)]
pub struct Can {
    pub play: bool,
    pub next: bool,
    pub previous: bool,
    pub seek: bool,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Session {
    pub id: String,
    pub app: String,
    pub browser: bool,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub url: Option<String>,
    pub duration_ms: Option<u64>,
    pub position_ms: Option<u64>,
    pub playing: bool,
    pub ad: bool,
    pub can: Can,
}
