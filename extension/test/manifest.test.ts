import assert from "node:assert/strict";
import { test } from "node:test";
import { LYRICS_HOSTS, PLAYER_HOSTS, WATCHED_HOSTS, isWatched } from "../src/hosts.ts";
import { manifestFor } from "../src/manifest.ts";

const chrome = manifestFor("chrome", "1.2.3");
const firefox = manifestFor("firefox", "1.2.3");

test("Chrome gets a side panel and Firefox a sidebar, each its own", () => {
  assert.deepEqual(chrome["side_panel"], { default_path: "panel.html" });
  assert.equal(chrome["sidebar_action"], undefined);
  assert.equal((firefox["sidebar_action"] as { default_panel: string }).default_panel, "panel.html");
  assert.equal((firefox["sidebar_action"] as { open_at_install: boolean }).open_at_install, false);
  assert.equal(firefox["side_panel"], undefined);
});

test("the permissions are the narrow ones, each with a reason in the store's README", () => {
  assert.deepEqual(chrome["permissions"], ["webNavigation", "storage", "declarativeNetRequestWithHostAccess", "sidePanel", "scripting"]);
  assert.deepEqual(firefox["permissions"], ["webNavigation", "storage", "declarativeNetRequestWithHostAccess", "scripting"]);
});

test("pages run only the package's own code, the core's module with it, and ask over HTTPS", () => {
  for (const manifest of [chrome, firefox]) {
    assert.deepEqual(manifest["content_security_policy"], { extension_pages: "script-src 'self' 'wasm-unsafe-eval'; object-src 'self'; upgrade-insecure-requests" });
  }
});

test("no permission for every site, or to read every tab", () => {
  for (const manifest of [chrome, firefox]) {
    assert.ok(!(manifest["permissions"] as string[]).includes("tabs"));
    assert.ok(!(manifest["permissions"] as string[]).includes("activeTab"));
    for (const host of manifest["host_permissions"] as string[]) assert.doesNotMatch(host, /<all_urls>|^\*|^https:\/\/\*\/|^https:\/\/\*\.[a-z]+\/\*$/);
  }
});

test("the lyrics add only the two sites that won't answer otherwise", () => {
  const hosts = chrome["host_permissions"] as string[];
  for (const host of LYRICS_HOSTS) assert.ok(hosts.includes(`https://${host}/*`));
  assert.ok(!hosts.some((host) => host.includes("lrclib") || host.includes("sscdn")));
});

test("a link is watched by its host alone", () => {
  for (const host of [...WATCHED_HOSTS, "abc.spotify.link"]) assert.ok(isWatched(`https://${host}/a`), host);
  for (const url of ["https://example.com/open.spotify.com", "https://spotify.com/a", "https://notspotify.link/a", "about:blank"]) assert.ok(!isWatched(url), url);
});

test("Amazon Music plays songs but its links are not redirected", () => {
  for (const manifest of [chrome, firefox]) {
    const [script] = manifest["content_scripts"] as { matches: string[] }[];
    assert.equal(script?.matches.includes("https://music.amazon.com/*"), false);
    assert.equal((manifest["host_permissions"] as string[]).includes("https://music.amazon.com/*"), false);
    assert.deepEqual(manifest["optional_host_permissions"], ["https://music.amazon.com/*"]);
  }
  assert.ok(!WATCHED_HOSTS.some((host) => host.endsWith("amazon.com")));
});

test("the content script runs only on the music sites, each with host permission", () => {
  const watched: readonly string[] = WATCHED_HOSTS;
  for (const host of PLAYER_HOSTS) {
    assert.ok(watched.includes(host), host);
    assert.ok((chrome["host_permissions"] as string[]).includes(`https://${host}/*`));
  }
  const [script] = chrome["content_scripts"] as { matches: string[] }[];
  assert.deepEqual(script?.matches, PLAYER_HOSTS.map((host) => `https://${host}/*`));
});
