// Some players keep their audio outside the document. SoundCloud and Amazon Music report
// progress in whole seconds, Deezer in parts of a second.

export function progressBarSelector(host: string): string {
  return host === "music.amazon.com"
    ? '#transport #progress-container[role="slider"]'
    : '.playbackTimeline__progressWrapper, input[data-testid="progress_bar"]';
}

/** A bar that moved this lately is playing; it moves at least once a second while it does. */
const MOVING_MS = 1_500;
/** Deezer's bar moves every 266 ms or so while it plays, 273 at most of 53 moves timed. */
const FINE_STEP_MS = 300;
/** How far a move of the bar may be from the time since its move before, and still be the song going on. */
const IN_STEP_SLACK_MS = 100;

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
  /** Whether the bar has said a part of a second, as Deezer's does: one that has is never read as whole seconds again. */
  #fine = false;
  /** Whether a bar in parts of a second moved in step with its move before, so the song is going on. */
  #inStep = false;
  /** The place last said for a bar in parts of a second. */
  #said = Number.NEGATIVE_INFINITY;

  /** The position in milliseconds, when the bar says [seconds] at [at] (a clock in milliseconds). */
  positionMs(seconds: number, playing: boolean, at: number): number {
    if (!Number.isInteger(seconds)) this.#fine = true;
    if (seconds !== this.#seconds) {
      // In step, the bar went on by about the time since its last move, a step at most: the song plays. A seek
      // doesn't, nor the bar dragged along while paused, nor the first move after a pause.
      const since = at - this.#changedAt;
      this.#inStep = since <= FINE_STEP_MS && Math.abs((seconds - this.#seconds) * 1_000 - since) <= IN_STEP_SLACK_MS;
      this.#changedAt = at;
    }
    // Paused, the part of a second isn't running; once it goes again, it starts over from the bar's next move.
    if (seconds !== this.#seconds || !playing) {
      this.#seconds = seconds;
      this.#movedAt = at;
    }
    if (!this.#fine) return seconds * 1_000 + Math.min(Math.max(at - this.#movedAt, 0), 999);
    // A bar in parts of a second, Deezer's, says where the song was at its last move, and the song has gone on
    // since by one step at most. Only a bar moving in step is followed on, as nothing else says it plays, and
    // never past a step: once paused the place holds there.
    const place = seconds * 1_000 + (this.#inStep ? Math.min(Math.max(at - this.#changedAt, 0), FINE_STEP_MS) : 0);
    // The place held through a pause can be a little past where the song stopped, and the bar's first move
    // after says so. The place waits for the bar there, so the lit line doesn't step back and ahead again.
    const ahead = this.#said - place;
    if (ahead <= 0 || ahead > FINE_STEP_MS) this.#said = place;
    return this.#said;
  }

  /** Whether the bar was moving at [at]: Deezer's says it plays only that way, as it tells the browser nothing. */
  moving(at: number): boolean {
    return at - this.#changedAt <= MOVING_MS;
  }
}
