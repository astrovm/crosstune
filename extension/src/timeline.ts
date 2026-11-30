// SoundCloud's and Deezer's players keep no <audio> or <video> in the page, so there is nothing to read
// the position from. Their progress bars say it, SoundCloud's in whole seconds and Deezer's in parts of
// one a few times a second, which is what the words follow when there is no element.

/** The progress bars of SoundCloud's player and of Deezer's, which hold where the song is and how long it lasts. */
export const PROGRESS_BAR = '.playbackTimeline__progressWrapper, input[data-testid="progress_bar"]';

/** A bar that moved this lately is playing; it moves at least once a second while it does. */
const MOVING_MS = 1_500;

/** Where a player says it is, in seconds. */
export interface Reading {
  seconds: number;
  lengthSeconds: number;
}

/** What a progress bar says, from its aria-valuenow and aria-valuemax; null while it's empty or says nothing sensible. */
export function readingOf(now: string | null, max: string | null): Reading | null {
  if (now === null || max === null || now.trim() === "" || max.trim() === "") return null;
  const seconds = Number(now);
  const lengthSeconds = Number(max);
  if (!Number.isFinite(seconds) || !Number.isFinite(lengthSeconds) || seconds < 0 || lengthSeconds <= 0) return null;
  return { seconds, lengthSeconds };
}

/**
 * The progress bar moves a whole second at a time, but the words change within one. From the moment it
 * last moved, the part of a second gone since is known, which puts the position within a few milliseconds.
 */
export class SecondsClock {
  #seconds = -1;
  #movedAt = 0;
  #changedAt = Number.NEGATIVE_INFINITY;

  /** The position in milliseconds, when the bar says [seconds] at [at] (a clock in milliseconds). */
  positionMs(seconds: number, playing: boolean, at: number): number {
    if (seconds !== this.#seconds) this.#changedAt = at;
    // Paused, the part of a second isn't running; once it goes again, it starts over from the bar's next move.
    if (seconds !== this.#seconds || !playing) {
      this.#seconds = seconds;
      this.#movedAt = at;
    }
    // A bar in parts of a second, Deezer's, says where it is by itself. Adding the time since it moved would
    // run on past a pause until the bar is seen to have stopped, and the lit line would step ahead and back.
    if (!Number.isInteger(seconds)) return seconds * 1_000;
    return seconds * 1_000 + Math.min(Math.max(at - this.#movedAt, 0), 999);
  }

  /** Whether the bar was moving at [at]: Deezer's says it plays only that way, as it tells the browser nothing. */
  moving(at: number): boolean {
    return at - this.#changedAt <= MOVING_MS;
  }
}
