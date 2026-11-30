import assert from "node:assert/strict";
import { test } from "node:test";
import { SecondsClock, readingOf } from "../src/timeline.ts";

test("a progress bar says where the song is and how long it lasts, in seconds", () => {
  assert.deepEqual(readingOf("9", "249"), { seconds: 9, lengthSeconds: 249 });
  assert.deepEqual(readingOf("0", "249"), { seconds: 0, lengthSeconds: 249 });
});

test("a bar that's empty or says nothing sensible says nothing", () => {
  assert.equal(readingOf(null, "249"), null);
  assert.equal(readingOf("9", null), null);
  assert.equal(readingOf("", "249"), null);
  assert.equal(readingOf("9", " "), null);
  assert.equal(readingOf("soon", "249"), null);
  assert.equal(readingOf("9", "long"), null);
  assert.equal(readingOf("-1", "249"), null);
  assert.equal(readingOf("0", "0"), null);
});

test("the part of a second since the bar last moved is added to its whole seconds", () => {
  const clock = new SecondsClock();
  assert.equal(clock.positionMs(9, true, 1_000), 9_000);
  assert.equal(clock.positionMs(9, true, 1_400), 9_400);
  assert.equal(clock.positionMs(10, true, 2_000), 10_000);
  assert.equal(clock.positionMs(10, true, 2_250), 10_250);
});

test("a bar that stalls doesn't run on past its second", () => {
  const clock = new SecondsClock();
  clock.positionMs(9, true, 1_000);
  assert.equal(clock.positionMs(9, true, 6_000), 9_999);
});

test("a time that went backwards adds nothing", () => {
  const clock = new SecondsClock();
  clock.positionMs(9, true, 1_000);
  assert.equal(clock.positionMs(9, true, 900), 9_000);
});

test("paused, the position stays on its second, and starts over once it goes again", () => {
  const clock = new SecondsClock();
  clock.positionMs(9, true, 1_000);
  assert.equal(clock.positionMs(9, false, 1_500), 9_000);
  assert.equal(clock.positionMs(9, false, 9_000), 9_000);
  assert.equal(clock.positionMs(9, true, 9_100), 9_100);
});

test("a seek lands on the new second", () => {
  const clock = new SecondsClock();
  clock.positionMs(9, true, 1_000);
  assert.equal(clock.positionMs(120, true, 1_300), 120_000);
  assert.equal(clock.positionMs(120, true, 1_800), 120_500);
});

test("Deezer's bar, in parts of a second a few times one, is followed on between its moves", () => {
  const clock = new SecondsClock();
  // A first move says where the song is, and nothing yet says it's going on.
  assert.equal(clock.positionMs(3.71316, true, 1_000), 3_713.16);
  assert.equal(clock.positionMs(3.71316, true, 1_100), 3_713.16);
  // In step with the move before, the song plays: the time since counts until the next move.
  assert.equal(clock.positionMs(3.973111, true, 1_260), 3_973.111);
  assert.equal(clock.positionMs(3.973111, true, 1_400), 4_113.111);
  assert.equal(clock.positionMs(4.239, true, 1_526), 4_239);
  assert.equal(clock.positionMs(4.239, true, 1_826), 4_539);
});

test("Deezer's bar stops, and the position holds a step on at most, without stepping back", () => {
  const clock = new SecondsClock();
  clock.positionMs(3.71316, true, 1_000);
  clock.positionMs(3.973111, true, 1_260);
  // Paused: the bar still counts as moving for a while, yet the position goes no further than its next move would.
  assert.equal(clock.positionMs(3.973111, clock.moving(2_000), 2_000), 4_273.111);
  assert.equal(clock.moving(2_000), true);
  assert.equal(clock.positionMs(3.973111, clock.moving(3_000), 3_000), 4_273.111);
  assert.equal(clock.moving(3_000), false);
  assert.equal(clock.positionMs(3.973111, false, 60_000), 4_273.111);
});

test("a seek on Deezer while paused is where the bar says, and doesn't creep", () => {
  const clock = new SecondsClock();
  clock.positionMs(3.71316, true, 1_000);
  clock.positionMs(3.973111, true, 1_260);
  assert.equal(clock.positionMs(41.5, clock.moving(9_000), 9_000), 41_500);
  assert.equal(clock.positionMs(41.5, clock.moving(9_250), 9_250), 41_500);
  // Playing again: the first move after is taken as said, the next is in step.
  assert.equal(clock.positionMs(41.6, true, 20_000), 41_600);
  assert.equal(clock.positionMs(41.866, true, 20_266), 41_866);
  assert.equal(clock.positionMs(41.866, true, 20_366), 41_966);
});

test("playing again on Deezer after a pause, the position waits for the bar, and doesn't step back", () => {
  const clock = new SecondsClock();
  clock.positionMs(3.71, true, 1_000);
  clock.positionMs(3.976, true, 1_266);
  // Paused a moment after: the place holds a step on.
  assert.equal(clock.positionMs(3.976, clock.moving(4_000), 4_000), 4_276);
  // The bar's first move after says a place before it, and its next is past it.
  assert.equal(clock.positionMs(4.026, clock.moving(5_000), 5_000), 4_276);
  assert.equal(clock.positionMs(4.026, clock.moving(5_100), 5_100), 4_276);
  assert.equal(clock.positionMs(4.292, clock.moving(5_266), 5_266), 4_292);
  assert.equal(clock.positionMs(4.292, clock.moving(5_366), 5_366), 4_392);
  // A seek back is a seek, however near: further back than a step, the place is the bar's.
  assert.equal(clock.positionMs(3.9, clock.moving(5_400), 5_400), 3_900);
});

test("Deezer's bar dragged along while paused isn't the song going on", () => {
  const clock = new SecondsClock();
  clock.positionMs(10.2, false, 1_000);
  clock.positionMs(15.7, clock.moving(1_030), 1_030);
  clock.positionMs(22.4, clock.moving(1_060), 1_060);
  assert.equal(clock.positionMs(30.1, clock.moving(1_090), 1_090), 30_100);
  assert.equal(clock.positionMs(30.1, clock.moving(1_300), 1_300), 30_100);
  assert.equal(clock.positionMs(30.1, clock.moving(6_000), 6_000), 30_100);
});

test("Deezer's bar on a whole second is still Deezer's: it runs on a step, not a second", () => {
  const clock = new SecondsClock();
  clock.positionMs(3.734, true, 1_000);
  assert.equal(clock.positionMs(4, true, 1_266), 4_000);
  // Paused there, with the bar still counted as moving.
  assert.equal(clock.positionMs(4, clock.moving(2_200), 2_200), 4_300);
});

test("a bar is moving while it changes, and stopped once it hasn't for a while", () => {
  const clock = new SecondsClock();
  assert.equal(clock.moving(0), false);
  clock.positionMs(3.7, false, 1_000);
  assert.equal(clock.moving(1_000), true);
  clock.positionMs(3.7, false, 2_000);
  assert.equal(clock.moving(2_500), true);
  assert.equal(clock.moving(2_501), false);
  clock.positionMs(4.0, false, 2_600);
  assert.equal(clock.moving(2_600), true);
});
