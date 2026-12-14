# Playback modes

Both immersive players expose one bilingual mode selector below transport. The selector never starts playback. Existing manual system-control behavior is unchanged apart from mode boundaries; do not infer lock-screen parity from simulator snapshots.

- In order: manual movement stays in the queue; natural completion stops at its last playable entry.
- Repeat one: only an accepted natural completion may replay. Manual, projected or unavailable items do not trigger it.
- Repeat queue: wraps to an eligible item in the same bounded snapshot. A singleton naturally repeats; manual Previous/Next never acts as Restart.
- Shuffle: preserves current and all earlier entries, only shuffles the eligible suffix once on deliberate mode entry or a new source selection. Play All from first thus shuffles everything after that chosen track. It follows the edited effective queue and stops at its last entry.
- A seek to end, pause, interruption, stale completion or unavailable item is not natural EOF. Sleep timer wins before a repeat or advance. Cold resume remains paused; its checkpoint records order but no mode. Switching out of Shuffle must not revert explicit edits.
- Before UI release verify same-track selection and two source lists, current position does not jump, queue edits stay, real EOF versus seek to end, lock-screen actions when paused, repeat plus timed stop, bilingual selector and large text over immersive cover. A native screenshot alone does not establish that audible playback followed the correct order.

The iOS screenshot attempt uses three bundled-by-CI synthetic tracks, selects Shuffle while paused, and records the chosen mode and unchanged upfront selection/membership. It is neither a human interaction recording nor an audio or real-device test.
