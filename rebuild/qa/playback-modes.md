# Playback modes

This slice is queue logic only. It does not add the visible mode selector or change the audio/OS integration.

- In order: manual movement stays in the queue; natural completion stops at its last playable entry.
- Repeat one: only an accepted natural completion may replay. Manual, projected or unavailable items do not trigger it.
- Repeat queue: wraps to an eligible item in the same bounded snapshot. A singleton naturally repeats; manual Previous/Next never acts as Restart.
- Shuffle: preserves current and all earlier entries, only shuffles the eligible suffix once on deliberate mode entry or a new source selection. Play All from first thus shuffles everything after that chosen track. It follows the edited effective queue and stops at its last entry.
- A seek to end, pause, interruption, stale completion or unavailable item is not natural EOF. Sleep timer wins before a repeat or advance. Cold resume remains paused; its checkpoint records order but no mode. Switching out of Shuffle must not revert explicit edits.
- Before UI release verify same-track selection and two source lists, current position does not jump, queue edits stay, real EOF versus seek to end, lock-screen actions when paused, repeat plus timed stop, bilingual selector and large text over immersive cover. A native screenshot alone does not establish that audible playback followed the correct order.
