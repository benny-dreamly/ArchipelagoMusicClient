# Archipelago Music Client — Mobile Remote Contributor Brief

## Goal

Ship a **real-device Android MVP** that can control desktop playback over LAN, without breaking desktop-only use.

The desktop remains the source of truth for the Archipelago session (checks, EnergyLink, queue progression, unlock/goal state). The phone is a remote playback endpoint/UI, not an AP client.

iOS is a stretch goal / separate project: only `ios/ProtocolCore` exists on `origin/github/companion-server`; no app shell. Local iOS validation is currently blocked by Xcode/OS/cert constraints.

---

## Current State

### On `main` (desktop side, already merged)
- `src/main/java/app/remote/CompanionServer.java` — LAN server:
  - HTTP `:8311` (`/health`, Range-capable `/stream/<path>`)
  - WS `:8312` (JSON commands/events/state)
  - active-phone selection, broadcast, unicast `send(...)`
- `src/main/java/app/remote/CompanionController.java` — desktop integration:
  - starts only when `ConfigManager.loadCompanionServer()` is enabled
  - publishes state every ~500ms
  - swaps playback sink desktop <-> phone (`PhonePlayback` / `LocalPlayback`)
  - handles commands/events and reconciles phone playback
- `src/main/java/app/remote/CompanionState.java`, `RootedPathResolver.java`, `RangeFileHandler.java`
- Settings toggle exists: `SettingsWindow` “Enable Companion Server (LAN remote)”, off by default.
- Tests: `CompanionServerTest`, `RangeFileHandlerTest`, `RootedPathResolverTest`, e2e harness (`app.e2e.CompanionHarness`).

### On `origin/github/companion-server` (mobile-side WIP, not merged)
- `mobile/PROTOCOL.md` (protocol contract, copied below)
- Android skeleton: `PhoneSession`, `RemotePlayer`, `MainActivity`, Gradle wrapper, one test (`CompanionStateTest`)
- iOS protocol core only: `ios/ProtocolCore` Swift package + tests

### Known pain / why this stalled
- Emulator testing was misleading (janky, audio/render issues).
- Remote playback must be reliable on real phones, not just “connects”.
- The hard part is state ownership/reconciliation, not UI.

---

## MVP Scope (Android only)

In scope:
- Enter desktop IP/host (or discovered address), ping `/health`, connect WS.
- Show current song/album/position/duration/playing/volume/queue.
- Controls: play/pause, next, seek, volume.
- Stream current track from desktop HTTP stream URL.
- Report player events back to desktop accurately.
- Background playback + notification/media controls (at least pause/resume/next).
- Clean reconnect behavior.

Out of scope for MVP:
- iOS app UI (ProtocolCore only).
- Browsing/selecting arbitrary songs from phone (desktop owns queue).
- AP login/text client on phone.
- WAN/Internet access, auth, TLS (LAN-only MVP).

---

## Acceptance Criteria (real device)

- Remote mode off: desktop opens no companion ports and behaves exactly as before.
- Remote mode on: desktop listens on 8311/8312; `/health` returns ok.
- Phone can connect on same LAN; bad IP fails fast with clear error.
- Play/pause/next/seek/volume work both directions (phone UI and desktop UI) without fighting.
- `ended` advances queue exactly once and desktop records AP check/energy only once.
- Switching desktop<->phone mode does not double-play audio.
- Phone lock screen/background playback works for one full track transition.
- WS disconnect/reconnect recovers state without app restart.
- No crashes on malformed/missing JSON fields.

---

## Work Plan

### 1. Desktop contract/stability (small, first)
- [ ] Confirm settings toggle fully gates server lifecycle (start/stop on toggle and app startup).
- [ ] Document/verify command names actually supported (`toggle` vs `play/pause/resume`; `rate` support or remove from protocol doc).
- [ ] Make protocol docs match real JSON shapes exactly (field names/nullability).
- [ ] Add/adjust tests for command parsing, active-phone handoff, and `ended` -> next/check behavior.
- [ ] Ensure no port bind when disabled (already intended; add test/manual check).

### 2. Android networking/session
- [ ] `PhoneSession`: health check, WS connect, reconnect/backoff, parse state/command messages defensively.
- [ ] Keep one source of truth for “active streamPath”.
- [ ] Ignore stale `ended` events from previous stream.
- [ ] Expose connection state for UI (disconnected/connecting/connected/error).

### 3. Android playback
- [ ] Use a real media player suited to HTTP Range streaming (ExoPlayer/Media3 recommended).
- [ ] Implement `play(streamUrl, title, positionMs)`, `pause/resume/seek/setVolume/stop`.
- [ ] Emit events with correct `positionMs` and current `streamPath`.
- [ ] Handle buffering/errors; send `error` event with useful message.
- [ ] Guarantee `ended` is emitted once per completed track.

### 4. Android UI/UX
- [ ] Connection screen (host/IP, connect button, health status).
- [ ] Now-playing screen (art placeholder ok), transport controls, seek bar, volume, queue list.
- [ ] Reflect desktop state broadcasts; avoid seek jitter/fighting while user is scrubbing.
- [ ] Keep screen simple; desktop remains full manager.

### 5. Integration tests/manual checklist
- [ ] Desktop + real Android phone on same Wi-Fi.
- [ ] Desktop + real Android phone on hotspot / different subnet edge case.
- [ ] Toggle remote mode on/off while connected.
- [ ] Kill/restart desktop server; phone reconnects.
- [ ] Phone app backgrounded during track transition.
- [ ] Queue empty/end-of-queue behavior.

---

## Known Traps

- **Double audio / dual source of truth:** only one engine should play at a time. Phone mode must hand off position cleanly.
- **Seek feedback loop:** state broadcasts every 500ms can fight local seek bar; suppress remote position updates while scrubbing.
- **Duplicate `ended`:** can double-advance queue / double-send checks. Deduplicate by streamPath+playback id.
- **Stale active phone:** handled on desktop, but test disconnect/reconnect races.
- **Range/seek support:** server supports ranges; mobile player must use it correctly.
- **LAN-only assumptions:** no auth. Keep feature opt-in and clearly labeled LAN remote.
- **Build/tooling drift:** `mobile/` is on an old Gradle/AGP setup on the branch; expect modernization work.

---

## Suggested Milestones

1. **Protocol + desktop gate solid** (1 PR): docs match code, tests green.
2. **Android connects + shows state** (no audio): health + WS + UI.
3. **Android plays audio + sends ended**: real-device pass.
4. **Control polish**: seek/volume/reconnect/background.
5. **Merge as experimental/opt-in** behind settings toggle.

## Definition of “ready for contributor”

Provide:
- this brief,
- the protocol below,
- desktop `CompanionServer`/`CompanionController` as reference,
- a known-good desktop run command (`./gradlew run`),
- one test manual/world setup,
- and a rule: no AP logic on phone; desktop owns checks/energy/queue.

---

# Appendix: Companion Protocol (`mobile/PROTOCOL.md`)

The desktop runs a small LAN server so a phone can act as a remote player.
Ports: HTTP **8311** (streaming + health), WebSocket **8312** (control).

The desktop owns the Archipelago session (checks, energy, queue). The phone
is a dumb endpoint: it streams what it is told and reports player truth back.

## Phone -> desktop

### Commands (JSON over WS, `{ "type": "command" }`)

```json
{ "type": "command", "cmd": "toggle" }
{ "type": "command", "cmd": "play" }
{ "type": "command", "cmd": "pause" }
{ "type": "command", "cmd": "next" }
{ "type": "command", "cmd": "seek", "positionMs": 420000 }
{ "type": "command", "cmd": "volume", "value": 60 }
```

### Events (JSON over WS, `{ "type": "event" }`)

```json
{ "type": "event", "event": "started", "streamPath": "/stream/Library/music.mp3", "title": "…", "positionMs": 0, "durationMs": 245789 }
{ "type": "event", "event": "paused",  "positionMs": 40123 }
{ "type": "event", "event": "resumed", "positionMs": 40123 }
{ "type": "event", "event": "position", "positionMs": 45222 }
{ "type": "event", "event": "ended",   "positionMs": 245789 }
{ "type": "event", "event": "error",   "message": "…" }
```

`ended` is the important one: the desktop responds by running its check,
energy grant, and next-track logic. `started` carries the `streamPath` the
phone is playing so the desktop can reconcile.

## Desktop -> phone

### Commands (unicast to the active phone)

```json
{ "type": "command", "cmd": "play",   "streamPath": "/stream/Library/music.mp3", "title": "…" }
{ "type": "command", "cmd": "pause" }
{ "type": "command", "cmd": "resume" }
{ "type": "command", "cmd": "stop" }
{ "type": "command", "cmd": "seek",   "positionMs": 420000 }
{ "type": "command", "cmd": "rate",   "rate": 1.5 }
{ "type": "command", "cmd": "volume", "value": 60 }
```

### State broadcast (no `type` field — anything that isn't a command decodes as state)

```json
{
  "songTitle": "…",
  "album": "…",
  "streamPath": "/stream/Library/music.mp3",
  "durationMs": 245789,
  "positionMs": 45222,
  "playing": true,
  "volume": 60,
  "queue": ["Song A", "Song B"],
  "activeSource": "phone"
}
```

`activeSource` is `"desktop"` or `"phone"`; broadcasts go out every ~500ms.

## HTTP

- `GET /stream/<path>` — Range-capable file server. The phone seeks by doing
  `Range: bytes=start-end` requests. Stream URL on the phone is
  `http://<host>:8311<streamPath>`.
- `GET /health` — `{"ok": true, "clients": 1, "activePhone": true}`. The phone
  pings this before establishing the WebSocket so a wrong IP fails fast.

## Sessions

- Multiple phones may connect; the first one to connect becomes the active
  phone and receives commands. The active slot only transfers after that
  phone disconnects.
