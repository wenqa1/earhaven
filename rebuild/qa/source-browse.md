# Sources · read-only directory acceptance

The reducer holds an in-memory navigation stack. This checklist is not evidence of a shipped screen or a network connection. Local playback and its queue are not reducer inputs and cannot be written by its actions.

## Host checks

- Opening Sources is not a connection. Explicit open/retry describes one read for the chosen source and exact directory. A file, unknown folder or noncurrent result never creates a new description.
- A confirmed zero-row response can be empty. An unconfirmed or partial zero-row response cannot. A failed read is not an empty listing.
- Switch sources, retry, go up, close and reopen. Complete each old fixture request late; it must not display. The last accepted parent stays available without a speculative read.
- Offline, timeout, authentication required, forbidden, certificate failure, invalid response and response limits are separate states. No fallback service or automatic redirect.

## Future native visual checks

- Enter at Music Library → Sources / 音乐库 → 来源. Keep playing view, queue, filters and scroll position when dismissing. Fixture sources are separate from release behavior.
- Show a synthetic root 共享音乐, child 雨夜 and mixed long Chinese/English names. Use alias, not URL. Only folders open. Large fonts, narrow screens and split view must not hide Back or Retry.
- On entry, focus moves to the new title; on Back, to the previous folder. TalkBack and VoiceOver identify folders as controls and audio files as text, not play actions.
- Label browse-only limits: “只能浏览目录，暂不支持播放或下载。” / “Browse only. Playback and downloads aren’t available yet.” No Save, Play, Download or queue affordance until actually available.
- A partial result is explicitly labeled; it is not authority to remove local records or cached content.

## Evidence still required

Host fixtures prove state behavior only. Platform accessibility and screenshots require a native UI build. Local-network denial, actual trust, file reads and a real account require independent evidence. Do not contact a private NAS or use actual credentials for development.
