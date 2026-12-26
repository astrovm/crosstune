// What the desktop and iOS apps ask of their native side (src-tauri), and nothing else: what's playing, the
// player's buttons, the microphone and a text's language. The rest of the app is the same on every system.

import { invoke } from "@tauri-apps/api/core";
import type { Detected } from "../../extension/src/translation.ts";

/** Something a player on this device says it plays, as it says it. */
export interface Session {
  /** The player, the same for as long as it runs, e.g. "org.mpris.MediaPlayer2.spotify" or "apple-music". */
  id: string;
  /** The player's name as people know it, e.g. "Spotify". */
  app: string;
  /** Whether it's a web browser, whose title can be any page's video. */
  browser: boolean;
  title: string;
  artist: string;
  album: string;
  /** The page or track playing, when the player says. */
  url: string | null;
  durationMs: number | null;
  /** Where it was when it was asked, null when it doesn't say. */
  positionMs: number | null;
  playing: boolean;
  /** An ad under a song's name, or one the player marks as such. */
  ad: boolean;
  can: { play: boolean; next: boolean; previous: boolean; seek: boolean };
}

export type Action = "toggle" | "next" | "previous" | "seek";

/** Why something native couldn't be done, as src-tauri names it. */
export type Failure = "microphone_denied" | "microphone_unavailable" | "music_denied" | "failed";

export interface Native {
  /** "linux", "windows", "macos" or "ios". */
  platform(): Promise<string>;
  /** Every player, none when there's none; rejects with "music_denied" when the person said no to reading it. */
  sessions(): Promise<Session[]>;
  control(id: string, action: Action, positionMs?: number): Promise<void>;
  /** [seconds] of the microphone, mono 16-bit at 16 kHz, little-endian, in base64. Rejects with a [Failure]. */
  listen(seconds: number): Promise<string>;
  /** Ends a listen early: it then answers with what it has. */
  stopListening(): Promise<void>;
  detectLanguage(text: string): Promise<Detected>;
  /** Keeps the window over the others; false where the system doesn't let an app ask. */
  keepOnTop(on: boolean): Promise<boolean>;
}

export const native: Native = {
  platform: () => invoke("platform"),
  sessions: () => invoke("sessions"),
  control: (id, action, positionMs) => invoke("control", { id, action, positionMs: positionMs ?? null }),
  listen: (seconds) => invoke("listen", { seconds }),
  stopListening: () => invoke("stop_listening"),
  detectLanguage: (text) => invoke("detect_language", { text }),
  keepOnTop: (on) => invoke("keep_on_top", { on }),
};
