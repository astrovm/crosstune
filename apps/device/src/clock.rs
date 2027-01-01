//! Where a player is, when all it has to say is where it was.

use std::time::Duration;

/// A position off by no more than this many milliseconds from where time took it moved with time.
const LIVE_WITHIN: f64 = 500.0;
/// A position this many milliseconds past the song's end is one left from the song before.
const PAST_THE_END: f64 = 2_000.0;
/// Firefox says its position in whole seconds, which it's half of one past on average.
const WHOLE: f64 = 1_000.0;

/// What a player says of its song.
#[derive(Clone, Debug, PartialEq)]
pub struct Said {
    pub playing: bool,
    /// How fast it plays, 1 for most.
    pub rate: f64,
    pub position_ms: Option<f64>,
    pub duration_ms: Option<f64>,
}

/// What was made of it the last time.
#[derive(Clone, Debug)]
pub struct Clock {
    said: Said,
    /// When it was asked.
    asked: Duration,
    /// How far it went since it first said this position, at the speeds it had, None when that was before the first look at it.
    gone: Option<f64>,
    /// Whether its position was seen to move with time in this song. One that then stands still is waiting for the network. In a
    /// browser, the next song's page may only say where it was at the last seek.
    live: bool,
}

impl Clock {
    /// Where the player is [now], by what it [said], and what to remember for the next look. [still] is whether it's at the
    /// song it was at [before]. [now] is any clock's that never goes back.
    ///
    /// A player can say nothing, or 0 while it plays: Firefox and Chrome do when the page doesn't tell them. Others say
    /// where they were at the last pause or seek, so the time since is added.
    pub fn tell(
        before: Option<&Clock>,
        still: bool,
        said: Said,
        now: Duration,
    ) -> (Option<u64>, Clock) {
        let in_song = before.filter(|_| still);
        let is_known = |position: &f64| *position > 0.0 || *position == 0.0 && !said.playing;
        let mut clock = Clock {
            said: Said {
                position_ms: said.position_ms.filter(is_known),
                ..said
            },
            asked: now,
            gone: before.map(|_| 0.0),
            live: in_song.is_some_and(|before| before.live),
        };
        let position = clock.position(in_song);
        (position.map(|position| position as u64), clock)
    }

    fn position(&mut self, before: Option<&Clock>) -> Option<f64> {
        let said = &self.said;
        let position = said.position_ms?;
        if said
            .duration_ms
            .is_some_and(|duration| position > duration + PAST_THE_END)
        {
            return None;
        }
        if !said.playing {
            return Some(position);
        }
        let mut told = position;
        if let Some(before) = before.filter(|before| before.said.playing) {
            let time = millis(self.asked.saturating_sub(before.asked)) * said.rate;
            if before.said.position_ms == said.position_ms {
                self.gone = before.gone.map(|gone| gone + time);
                if !self.live {
                    told += self.gone?;
                }
            } else if let Some(was) = before.said.position_ms {
                self.live |= (position - was - time).abs() < LIVE_WITHIN;
            }
        }
        if self.live && position % WHOLE == 0.0 {
            told += WHOLE / 2.0;
        }
        Some(
            said.duration_ms
                .map_or(told, |duration| told.min(duration.max(position))),
        )
    }
}

fn millis(time: Duration) -> f64 {
    time.as_secs_f64() * 1000.0
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A song of three minutes, playing at [position_ms].
    fn at(position_ms: f64) -> Said {
        Said {
            playing: true,
            rate: 1.0,
            position_ms: Some(position_ms),
            duration_ms: Some(180_000.0),
        }
    }

    /// Where a player is told to be at each look, by when in milliseconds it's looked at and what it says then.
    fn told(looks: impl IntoIterator<Item = (u64, Said)>) -> Vec<Option<u64>> {
        told_of(looks.into_iter().map(|(now, said)| (now, true, said)))
    }

    /// The same, with whether each look is still at the song of the one before.
    fn told_of(looks: impl IntoIterator<Item = (u64, bool, Said)>) -> Vec<Option<u64>> {
        let mut clock = None;
        looks
            .into_iter()
            .map(|(now, still, said)| {
                let (position, next) =
                    Clock::tell(clock.as_ref(), still, said, Duration::from_millis(now));
                clock = Some(next);
                position
            })
            .collect()
    }

    #[test]
    fn a_position_that_moves_is_taken_as_it_is() {
        assert_eq!(
            told([
                (0, at(10_010.0)),
                (1000, at(11_020.0)),
                (2000, at(12_005.0))
            ]),
            [Some(10_010), Some(11_020), Some(12_005)]
        );
    }

    #[test]
    fn a_player_can_say_nothing() {
        let silent = Said {
            position_ms: None,
            ..at(0.0)
        };
        assert_eq!(told([(0, silent.clone()), (1000, silent)]), [None, None]);
        assert_eq!(told([(0, at(-1.0))]), [None]);
    }

    #[test]
    fn nought_while_it_plays_is_that_it_does_not_know() {
        assert_eq!(
            told([(0, at(0.0)), (1000, at(0.0)), (2000, at(2010.0))]),
            [None, None, Some(2010)]
        );
        assert_eq!(
            told([(
                0,
                Said {
                    playing: false,
                    ..at(0.0)
                }
            )]),
            [Some(0)]
        );
    }

    /// A browser only says its last known place, so the first it knows may come a while after the song began.
    #[test]
    fn what_a_player_does_not_know_is_nothing_to_move_from() {
        for unknown in [0.0, -1.0] {
            assert_eq!(
                told([
                    (0, at(unknown)),
                    (1100, at(1100.0)),
                    (2200, at(1100.0)),
                    (3300, at(1100.0))
                ]),
                [None, Some(1100), Some(2200), Some(3300)]
            );
        }
        assert_eq!(told([(0, at(0.5))]), [Some(0)]);
    }

    #[test]
    fn one_left_from_the_song_before_is_not_told() {
        assert_eq!(told([(0, at(182_001.0))]), [None]);
        assert_eq!(told([(0, at(182_000.0))]), [Some(182_000)]);
        assert_eq!(
            told([(
                0,
                Said {
                    duration_ms: None,
                    ..at(182_001.0)
                }
            )]),
            [Some(182_001)]
        );
    }

    #[test]
    fn a_position_that_only_moves_at_a_seek_gets_the_time_since() {
        let looks = [
            (0, at(10_010.0)),
            (1000, at(60_010.0)),
            (2000, at(60_010.0)),
            (5000, at(60_010.0)),
        ];
        assert_eq!(
            told(looks),
            [Some(10_010), Some(60_010), Some(61_010), Some(64_010)]
        );
    }

    #[test]
    fn it_gets_the_time_at_the_speed_it_plays() {
        let fast = |position| Said {
            rate: 2.0,
            ..at(position)
        };
        assert_eq!(
            told([
                (0, fast(10_010.0)),
                (1000, fast(60_010.0)),
                (2000, fast(60_010.0))
            ]),
            [Some(10_010), Some(60_010), Some(62_010)]
        );
        // Two seconds in one are as they should be, so it stands still when it does.
        assert_eq!(
            told([
                (0, fast(10_010.0)),
                (1000, fast(12_010.0)),
                (2000, fast(12_010.0))
            ]),
            [Some(10_010), Some(12_010), Some(12_010)]
        );
    }

    #[test]
    fn the_next_songs_page_may_only_say_where_it_was_at_a_seek() {
        assert_eq!(
            told_of([
                (0, false, at(10_010.0)),
                (1000, true, at(11_010.0)),
                (2000, false, at(20_010.0)),
                (3000, true, at(20_010.0)),
                (12_000, true, at(20_010.0))
            ]),
            [
                Some(10_010),
                Some(11_010),
                Some(20_010),
                Some(21_010),
                Some(30_010)
            ]
        );
    }

    #[test]
    fn another_speed_changes_only_what_comes_after() {
        let slow = Said {
            rate: 0.5,
            ..at(60_010.0)
        };
        assert_eq!(
            told([
                (0, at(10_010.0)),
                (1000, at(60_010.0)),
                (11_000, at(60_010.0)),
                (12_000, slow.clone()),
                (14_000, slow)
            ]),
            [
                Some(10_010),
                Some(60_010),
                Some(70_010),
                Some(70_510),
                Some(71_510)
            ]
        );
    }

    #[test]
    fn one_still_since_before_the_first_look_is_not_known() {
        assert_eq!(
            told([
                (0, at(10_010.0)),
                (1000, at(10_010.0)),
                (2000, at(10_010.0))
            ]),
            [Some(10_010), None, None]
        );
    }

    #[test]
    fn one_that_moved_with_time_and_stands_still_waits_for_the_network() {
        let looks = [
            (0, at(10_010.0)),
            (1000, at(11_010.0)),
            (2000, at(11_010.0)),
            (3000, at(11_010.0)),
        ];
        assert_eq!(
            told(looks),
            [Some(10_010), Some(11_010), Some(11_010), Some(11_010)]
        );
    }

    #[test]
    fn moving_with_time_is_to_within_half_a_second() {
        // Off by 499 ms it's live, so it stays where it stands. By 500 it isn't, so time is added.
        for (moved_to, then) in [
            (11_509.0, 11_509),
            (11_510.0, 12_510),
            (10_511.0, 10_511),
            (10_510.0, 11_510),
        ] {
            assert_eq!(
                told([
                    (0, at(10_010.0)),
                    (1000, at(moved_to)),
                    (2000, at(moved_to))
                ])[2],
                Some(then),
                "{moved_to}"
            );
        }
    }

    #[test]
    fn a_pause_holds_it_and_time_counts_again_after() {
        let paused = Said {
            playing: false,
            ..at(10_010.0)
        };
        let looks = [
            (0, paused.clone()),
            (5000, paused),
            (6000, at(10_010.0)),
            (7000, at(10_010.0)),
        ];
        assert_eq!(
            told(looks),
            [Some(10_010), Some(10_010), Some(10_010), Some(11_010)]
        );
    }

    #[test]
    fn a_new_song_starts_its_own_time() {
        assert_eq!(
            told_of([
                (0, false, at(10_010.0)),
                (1000, false, at(10_010.0)),
                (3000, true, at(10_010.0))
            ]),
            [Some(10_010), Some(10_010), Some(12_010)]
        );
    }

    #[test]
    fn a_player_that_starts_to_say_gets_the_time_since() {
        let silent = Said {
            position_ms: None,
            ..at(0.0)
        };
        assert_eq!(
            told([(0, silent), (1000, at(60_010.0)), (2000, at(60_010.0))]),
            [None, Some(60_010), Some(61_010)]
        );
    }

    #[test]
    fn a_player_that_starts_to_say_near_the_start_was_not_seen_to_move() {
        let silent = Said {
            position_ms: None,
            ..at(0.0)
        };
        let there = (1..4).map(|look| (look * 1000, at(1_100.0)));
        assert_eq!(
            told([(0, silent)].into_iter().chain(there)),
            [None, Some(1_100), Some(2_100), Some(3_100)]
        );
    }

    #[test]
    fn whole_seconds_are_half_a_second_behind() {
        let looks = [
            (0, at(10_000.0)),
            (1000, at(11_000.0)),
            (2000, at(12_000.0)),
            (
                3000,
                Said {
                    playing: false,
                    ..at(12_000.0)
                },
            ),
        ];
        assert_eq!(
            told(looks),
            [Some(10_000), Some(11_500), Some(12_500), Some(12_000)]
        );
    }

    #[test]
    fn never_past_the_end() {
        let looks = [
            (0, at(10_010.0)),
            (1000, at(179_010.0)),
            (5000, at(179_010.0)),
        ];
        assert_eq!(told(looks), [Some(10_010), Some(179_010), Some(180_000)]);
        let endless = |position| Said {
            duration_ms: None,
            ..at(position)
        };
        assert_eq!(
            told([
                (0, endless(10_010.0)),
                (1000, endless(179_010.0)),
                (5000, endless(179_010.0))
            ])[2],
            Some(183_010)
        );
        assert_eq!(
            told([
                (0, at(10_010.0)),
                (1000, at(181_010.0)),
                (5000, at(181_010.0))
            ])[2],
            Some(181_010)
        );
    }
}
