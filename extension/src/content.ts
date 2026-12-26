// Runs on music sites' pages and reads what they say is playing: the Media Session they fill in for
// the browser's own media controls, and the position of their <video> or <audio>, for the sites that
// keep one in the page. It reads and tells the extension; it never changes the page, and sends nothing out.

import { POSITION_MESSAGE, SONG_MESSAGE, STOP_AMAZON, videoIdOf, type PlayerPosition, type SongMessage } from "./song.ts";
import { SecondsClock, progressBarSelector, readingOf, type Reading } from "./timeline.ts";

const PROGRESS_BAR = progressBarSelector(location.hostname);
const CHECK_MS = 1_000;
/** A new song waits a check more, for the player to hold its length rather than the last song's. */
const SETTLED_CHECKS = 2;
/** A player still loading gets this many checks to say how long the recording is, which picks its timed words. */
const PLAYER_LOADING_CHECKS = 8;

function isAdShowing(): boolean {
  // YouTube's two sites name an ad in the Media Session as they would a song, and mark the player.
  return document.querySelector(".ad-showing") !== null;
}

/** The media element making the sound: the one going, the longest if there are several; else one that's loaded. */
function mediaElement(): HTMLMediaElement | null {
  const all = [...document.querySelectorAll<HTMLMediaElement>("video, audio")].filter((media) => Number.isFinite(media.duration) && media.duration > 0);
  const going = all.filter((media) => !media.paused && !media.ended);
  return [...(going.length > 0 ? going : all)].sort((a, b) => b.duration - a.duration)[0] ?? null;
}

/** The progress bar's reading, for the sites that keep no media element in the page. */
function progressBar(): Reading | null {
  const bar = document.querySelector(PROGRESS_BAR);
  return bar === null ? null : readingOf(bar.getAttribute("aria-valuenow"), bar.getAttribute("aria-valuemax"));
}

/** Where a progress bar is within its second, and whether it's moving. */
const clock = new SecondsClock();

function isPlaying(media: HTMLMediaElement | null): boolean {
  if (media !== null) return !media.paused && !media.ended;
  const state = navigator.mediaSession.playbackState;
  // A site that doesn't say, as Deezer, plays while its bar moves.
  return state === "playing" || (state === "none" && clock.moving(performance.now()));
}

/** What the site names, in its own words. */
function liveSong() {
  const metadata = navigator.mediaSession.metadata;
  if (metadata === null) return null;
  const { title, artist, album } = metadata;
  return { host: location.hostname, title, artist, album };
}

function report(): SongMessage["song"] {
  const named = liveSong();
  if (named === null) return null;
  const media = mediaElement();
  const lengthMs = media === null ? progressBar()?.lengthSeconds : media.duration;
  const id = videoIdOf(location.hostname, location.search);
  return {
    ...named,
    playing: isPlaying(media),
    ...(lengthMs === undefined ? {} : { lengthMs: Math.round(lengthMs * 1_000) }),
    ...(id === undefined ? {} : { videoId: id }),
  };
}

let told = "";
let seen = "";
let seenFor = 0;
let timer: ReturnType<typeof setInterval> | undefined;

function check(): void {
  if (isAdShowing()) return;
  const song = report();
  const text = JSON.stringify(song);
  const name = JSON.stringify([song?.title, song?.artist]);
  seenFor = name === seen ? seenFor + 1 : 1;
  seen = name;
  const playerLoading = song !== null && song.lengthMs === undefined && document.querySelector("video, audio") !== null && seenFor < PLAYER_LOADING_CHECKS;
  if (text === told || seenFor < SETTLED_CHECKS || playerLoading) return;
  told = text;
  const message: SongMessage = { type: SONG_MESSAGE, song };
  try {
    void chrome.runtime.sendMessage(message).catch(() => {});
  } catch {
    // The extension was updated or removed: a page's old copy of this script has nothing left to tell.
    clearInterval(timer);
  }
}

function position(): Pick<PlayerPosition, "positionMs" | "durationMs" | "playing"> | null {
  if (isAdShowing()) return null;
  const media = mediaElement();
  if (media !== null) return { positionMs: Math.round(media.currentTime * 1_000), durationMs: Math.round(media.duration * 1_000), playing: isPlaying(media) };
  const reading = progressBar();
  if (reading === null) return null;
  const playing = isPlaying(null);
  return { positionMs: Math.round(clock.positionMs(reading.seconds, playing, performance.now())), durationMs: Math.round(reading.lengthSeconds * 1_000), playing };
}

// The bar's moves are what time the part of a second, so they're noted as they happen, not when asked.
const observer = new MutationObserver((changes) => {
  if (changes.some((change) => change.target instanceof Element && change.target.matches(PROGRESS_BAR))) position();
});
observer.observe(document, { attributes: true, attributeFilter: ["aria-valuenow"], subtree: true });

chrome.runtime.onMessage.addListener((message: { type?: string } | undefined, _sender, respond) => {
  if (message?.type === STOP_AMAZON && location.hostname === "music.amazon.com") {
    clearInterval(timer);
    timer = undefined;
    observer.disconnect();
  }
  if (timer === undefined || message?.type !== POSITION_MESSAGE) return;
  const current = position();
  const named = liveSong();
  if (current === null || named === null) return respond(null);
  const { title, artist } = named;
  respond({ title, artist, ...current, videoId: videoIdOf(location.hostname, location.search) } satisfies PlayerPosition);
});

timer = setInterval(check, CHECK_MS);
check();
