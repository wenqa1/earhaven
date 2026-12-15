            #if DEBUG && targetEnvironment(simulator)
            // Test-only guard in the disposable copy, never in the distribution target.
            let qa = FileManager.default.temporaryDirectory
            guard ProcessInfo.processInfo.arguments.contains("--qa-bright-player"),
                  FileManager.default.fileExists(atPath: qa.appendingPathComponent("qa-player-opt-in").path)
            else { return }
            func mark(_ value: String) {
                try? Data(value.utf8).write(to: qa.appendingPathComponent("qa-player-stage"), options: .atomic)
            }
            guard track.lastPathComponent == "QA-Dawn.m4a", playback.tracks == [track],
                  loaded.title == "初雪来信", loaded.artist == "静听 · 山色",
                  loaded.artwork?.width == 960, loaded.artwork?.height == 960 else {
                mark("fail-artwork")
                return
            }
            mark("mounted")
            for _ in 0..<250 {
                if Task.isCancelled || playback.current != track { return }
                if abs(playback.duration - 32) < 0.35 && !playback.playing { break }
                try? await Task.sleep(nanoseconds: 100_000_000)
            }
            guard playback.current == track, !playback.playing, abs(playback.duration - 32) < 0.35 else {
                mark("fail-duration")
                return
            }
            playback.seek(to: 9, saveCheckpoint: false)
            for _ in 0..<600 {
                if Task.isCancelled || playback.current != track { return }
                if playback.hasPausedLyricPosition(9) {
                    mark("paused-9")
                    for _ in 0..<600 {
                        if Task.isCancelled || playback.current != track || !playback.hasPausedLyricPosition(9) {
                            mark("fail-state")
                            return
                        }
                        if FileManager.default.fileExists(atPath: qa.appendingPathComponent("qa-player-captured").path) {
                            mark("confirmed")
                            return
                        }
                        try? await Task.sleep(nanoseconds: 100_000_000)
                    }
                    mark("fail-ack")
                    return
                }
                try? await Task.sleep(nanoseconds: 100_000_000)
            }
            mark("fail-seek")
            #endif
