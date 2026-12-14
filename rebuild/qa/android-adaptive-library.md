# Android library playback preview

The adaptive pane uses available content width and height after Scaffold insets, not the device name. It opens alongside the Library at ≥840 dp wide and ≥520 dp tall, with font scale below 1.5. Short, narrow and large-text layouts stay single-pane. Phone playback remains immersive. A wide library can start tracks or playlists without leaving the list; Open player is a separate action, and neither resizing nor entering the pane acts on the playback model.

## Host versus native evidence

The pure decision tests cover exact thresholds, split, large font and invalid dimensions. They do not verify Compose positions or a tablet render. A normal native acceptance run must:

- Use exact branch APK and version/hash on a disposable emulator before any real device. Begin at normal app entry and import a synthetic audio fixture through the system picker, recording whether the actual picker was used.
- Cover narrow portrait, compact landscape, split, and a roomy tablet in Simplified Chinese and English, normal and largest practical font. Search in the library, play a visible item, then resize; retain query/filter and queue. Check no overlap with navigation or cut-off button bounds.
- In wide mode, play a row and verify current title changes in the pane without switching tabs; Open player then opens the normal full-screen playback view. Resize to single-pane and verify current media remains selected. Reopen player and return to library without refreshing the list.
- Record genuine emulator PNGs as emulator previews, not speaker, system-control or real tablet proof. If a simulator cannot run, report the missing lane; Debug/JVM/Lint do not replace it.
