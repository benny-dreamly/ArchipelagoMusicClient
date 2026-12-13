# `MusicAppDemo` Decomposition — Progress

Durable notes for the split of the `MusicAppDemo` god class into focused
controllers. Written as a "future me" scratchpad: where we ended up, what moved
where, and what is deliberately left in place.

**Status: done.** The remaining large clusters (#42 library load flow, #43
connection lifecycle, #44 shared state model, #45 wrapper cleanup) have all
landed on `main`. `MusicAppDemo` is now the window/wiring/interface shell only.

## Where we are

`MusicAppDemo`: **2531 → ~625 total lines**.

Everything below landed on `main`, gate green after every commit
(`compileJava test checkstyleMain checkstyleTest spotbugsMain spotbugsTest`,
checkstyle clean, SpotBugs 0):

| What moved out | Target |
| --- | --- |
| playback boost/speed/energy, engine, current song, seek, history, artwork | `app.player.PlaybackController` |
| companion server lifecycle, ticker, state broadcast, mode switch | `app.remote.CompanionController` |
| pending session restore, debounce, snapshot | `app.logic.SessionRestoreController` |
| shared host interface replacing per-controller callbacks | `app.AppContext` |
| player panel buttons + keyboard + volume-adjust mode | `app.player.ui.PlayerControlsController` |
| album tree: build/selection/context-menu/highlight + cell factory | `app.ui.TreeController` |
| library maintenance: convert locations, open config, defaults | `app.logic.LibraryController` |
| shared mutable session/library state | `app.logic.SessionState` |
| library disk/resource read + fallback chain | `app.logic.LibraryLoadService` (`LoadResult`) |
| load/scan task wiring, session-state application, control toggling | `app.logic.LibraryLoadController` |
| connect/disconnect, offline mode, deathlink, client/listener ownership | `app.remote.ConnectionController` |

`MusicAppDemo` implements `app.AppContext` and keeps thin delegates for the few
methods listeners/controllers call back into (`refreshTree`,
`publishRemoteState`, `highlightCurrentSong`, `updateQueueDisplay`,
`togglePlayPause`, `scheduleSessionRestoreApply`, …).

## The seam: `AppContext`

`AppContext` is a single interface implemented once by `MusicAppDemo`. Controllers
depend on it instead of adding another set of bespoke callbacks. Current surface
lives in `src/main/java/app/AppContext.java`; the implementation is the run of
one-line `@Override` methods near the bottom of `MusicAppDemo`.

## What is deliberately still in `MusicAppDemo`

These are the irreducible "window + wiring + interface impl" core; extracting
them further would hurt readability more than it helps:

- `main`, `start`, `stop`, `setWindowIcons` — window/scene construction + wiring.
- The `AppContext` implementation (the interface genuinely has ~30 members
  because panels and listeners need them).
- Listener-facing shims: `handleDeathLink`, `resetTextClientReadyState`,
  `setConnectButtonText`, `setGameFieldDisabled`, `startEnergyLinkSync`
  (called by `ConnectionListener`/`DeathLinkListener`).
- `ItemListener`-facing shims: `getLibrary`, `getLoadGeneration`,
  `getGoalManager`, `setPendingPlayedSongs`, `unlockAlbum`, `getEnabledSets`,
  `getUnlockedSongs`, `getUnlockedAlbums`, `enableAlbumForDisplay`,
  `activateReverseTrap`.
- `albumMusicRoots` and `onGoalProgressChanged` (used by the
  `LibraryLoadController.Host` adapter).

Narrowing `AppContext` into role interfaces was considered and skipped: it is
mostly cosmetic churn, and every member has a real caller.

## Rules of engagement (unchanged)

- Behavior must stay identical; this was a pure refactor.
- Run the full gate after **every** extraction:
  `./gradlew compileJava test checkstyleMain checkstyleTest spotbugsMain spotbugsTest`
- The load fallback chain now has unit coverage in
  `LibraryLoadServiceTest` (music_library.json → locations.json → bundled
  sample, plus the omitted-bonus-locations case). `MusicAppDemo` itself still has
  no unit tests — validate by gate + diff review; the only end-to-end coverage is
  `app.e2e.CompanionHarness`.
- Keep the extraction pattern: controller in a focused package, constructed with
  `AppContext` + injected collaborators; panels stay dumb.
- File header `SPDX-License-Identifier: MPL-2.0`; no star imports; ≤120 cols.
