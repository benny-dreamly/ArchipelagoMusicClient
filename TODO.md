# TODO

## Known Bugs (flagged during Phase 3 refactor, not fixed — pure refactor only)
- ~~**`queueSongNext` lock bypass for null-album songs** — `MusicAppDemo.java:476` uses `album == null || album.isFullAlbumUnlock() || ...`, so a locked song with no album can be queued. `playSong` correctly requires `songUnlocked` for null-album songs; `queueSongNext` should match.~~ ✅ FIXED — `queueSongNext` now uses `UnlockManager.canPlay`, which requires `songUnlocked` for null-album songs.
- ~~Queue All Songs doesn't obey the currently unlocked state, as well as Play Next~~ ✅ FIXED — `Album.getQueueableSongs`, `UnlockManager.canPlay`/`canQueue`, `playSong`, and `queueSongNext` now all require the album itself to be unlocked (`albumUnlocked && (fullAlbumUnlock || songUnlocked)`), matching `handleTreeSelection` and the design (full-album unlock → album item unlocks the whole album; otherwise song + album items needed).

## Dead Code
- ~~**`MusicAppDemo.unlockSong` is unused** — the public delegate at `MusicAppDemo.java:493` has no callers anywhere (never used by `ItemListener` or anything else). Keep `UnlockManager.unlockSong` (used by `unlockAlbum` + tests). Decide: remove the dead `MusicAppDemo` wrapper.~~ ✅ DONE — the dead `MusicAppDemo.unlockSong` wrapper no longer exists; `UnlockManager.unlockSong` remains and is covered by `UnlockManagerTest`.

## Folder Scanner (Browse Folder mode)
Add a "Browse Folder" button that imports local music without needing an Archipelago manual:

- Recursively scan a chosen folder for audio files (.mp3, .m4a, .wav) ✅
- Group files by immediate parent directory into synthetic `Album` objects ✅
- Assign file paths directly (no fuzzy matching needed) ✅
- Set `fullAlbumUnlock = true` on everything so all songs are playable ✅
- Skip `locations.json` / `album_metadata.json` loading entirely in this mode ✅
- Add a button in the connection panel (or alongside the offline checkbox) ✅
- Might need a new class like `FolderScanner` to keep concerns separate ✅

Resolved design decisions: entering Browse Folder forces offline mode (disconnects any
connection, disables it, enables all unlocks); the chosen folder is persisted to
`connection.json` (`browse_folder`) and restored on next launch; scan recurses fully
(`root/Artist/Album` → one synthetic album per immediate parent dir).

## Queue Improvements
- **Save/restore queue** — persist queue to `queue.json` on exit, restore on startup ✅
- **Shuffle queue** button — randomize the play queue ✅
- **Repeat modes** — repeat song, repeat queue, repeat album ✅
- **Drag-to-reorder queue** — reorder songs in the queue by dragging ✅
- **"Play Next"** — right-click a song to insert at the front of the queue instead of the back ✅
- **Now-playing indicator in queue** — highlight the currently playing entry and keep it visible ✅
- **Played-aware "Queue All Songs"** — `MusicAppDemo.queueAlbum` (MusicAppDemo.java:851) queues every queueable song in an album. When connected to Archipelago, songs whose check id is already played (we track played songs by id) shouldn't be re-queued, so re-queueing an album plays the unplayed checks instead of re-running completed ones. ✅
  - Resolved design: added a second context-menu item **"Queue Unplayed"** (shown while connected) next to the existing "Queue All Songs" — `MusicAppDemo.queueUnplayedAlbum` (MusicAppDemo.java:877) filters through `GoalManager.isSongPlayed` (key: `albumName + "::" + songTitle`, GoalManager.java:44). "Queue All Songs" keeps queueing everything for deliberate re-listens, no extra settings toggle.
- **Local playback tracking — 5.5.0 target** — `GoalManager` only persists played-song tracking via Archipelago server data storage (`musictools/played_songs_<slot>`, GoalManager.java:23), so played state is effectively Archipelago-only. Separate overhaul (later): track and persist played songs for local/offline libraries (e.g. `queue.json`-style local store) so "Queue Unplayed" and played counts also work in "Browse Folder" / offline mode. ✅
  - Resolved design: `PlayHistoryStore` (`app.util`) persists the same `album::song` key set to a global `play_history.json` (sibling of `connection.json`). `GoalManager.markPlayed` writes through to the server when connected, otherwise to the local store; `loadFromLocal` seeds a freshly-built library, and **strict separation** — `loadFromServer` replaces rather than merges, so offline plays never inflate a slot's server state or auto-send `CLIENT_GOAL` (guarded: `checkGoal` only runs on a live connection). "Queue Unplayed" is now offered whenever a library/GoalManager exists (offline + Browse included) and tree played-counts reflect local history automatically. Covering `PlayHistoryStoreTest`.
  - Key finding: `GoalManager.reset()` had no callers; each library load already recreates the manager, so seeding via `loadFromLocal` is the single clean entry point.
- **Session restore on reconnect** — on reconnecting to the same slot, restore the queue state and the current song's playback position. Feels like an opt-in toggle rather than a default behavior (you may not want an accidental reconnect to resume/push you into a queue). Where that toggle lives ties into the Settings/Configuration item below. ✅
  - Resolved design: opt-in "Restore session on reconnect" toggle in the settings popup. `SessionStore` persists a global `session.json` (game + slot + queue entries + current song + position ms) — saved by a 5s timeline while the library exists, on every queue update, and on stop/disconnect. `connectToServer` arms a pending restore only when the snapshot's game+slot match; the library fires one `ReceiveItemEvent` per starting-inventory item with no batch-complete signal, so the restore applies via a 150ms quiescence debounce (`scheduleSessionRestoreApply`, re-armed by every item event) once both the library, connection, and unlock state are settled (generation-guarded). It only applies while the queue is empty so it can never clobber live state, and stays pending if nothing is playable yet so a pre-items attempt can't consume it. Position resumes via a one-shot `pendingSeek` consumed in `playSong`'s `setOnReady`.
  - Key finding: auto-reconnect (`APClient.scheduleReconnect`) is socket-level only and never loses queue/playback state — state is wiped by `reloadGameLibrary` on manual connect, so that is what restore actually recovers. Auto-reconnect therefore never triggers a restore (which would have seeked a still-playing song).
  - Covered by `SessionStoreTest`.

## Settings / Configuration
- **Options beyond the UI** — some behaviors (e.g. the session-restore toggle above, or playback tracking scope) don't belong as more UI toggles; they should live in a config file (like `connection.json` does today) so the UI stays uncluttered. Figure out the right home/format for non-UI configuration, and how it feeds these behaviors. ✅
  - Resolved design: **global `settings.json`** (sibling of `connection.json`, not per-game) holds `dark_mode`, `deathlink`, `session_restore`; `connection.json` keeps connection data (`host`, `port`, `slots`, `browse_folder`). `ConfigManager.loadSettings` migrates old keys out of `connection.json` on first read. New non-UI options (playback tracking scope, remote mode/port) go in `settings.json` via the same load/save pair.
- **Store connection passwords in the OS credential store** — `ConfigManager` no longer persists passwords to `connection.json`; `CredentialStore` uses macOS Keychain (`security`) and Linux Secret Service (`secret-tool`), keyed by `host:port`, and deletes the entry when the password is cleared. ✅
  - Windows has no built-in CLI that can read generic credentials back, so passwords are not persisted there yet (a warning is logged on connect). If that matters, revisit with a JNA/DPAPI-backed implementation rather than `cmdkey`.
- **Settings belong in a dedicated place, not crammed into the connection panel** — dark mode (appearance), offline mode, and deathlink are currently toggles squatting in the connection panel; moving them out risks them being harder to find. Prefer a **settings popup/window** (e.g. a gear/settings button) rather than more inline controls, because the default window size can't fit all options when album art is open. Decide which settings move to the popup vs stay in the panel, and weigh discoverability of relocated toggles. ✅
  - Resolved design: `SettingsWindow` (`app.player.ui`) — separate non-modal `Stage` opened by a **⚙ Settings** button in `ConnectionPanel` (next to the renamed "▾ Connection" collapse toggle). Moved in: dark mode, deathlink, session restore. Stayed in the connection panel: game/host/port/slot/password/connect/text-client/status plus Offline Mode and Browse Folder (connection-mode concerns). Wired in `MusicAppDemo.start`; the window owns only controls, behavior stays in the app class.
  - This section was a **prerequisite for the 6.0.0 mobile player** — configuration format and settings popup have now landed, so the remote-control work is no longer blocked on it.
- **"Open Config Folder" button in the settings popup** — the per-game config folder (e.g. `~/Library/Application Support/MusicAppDemo/<ManualName>` on macOS) is annoying to reach by hand when editing `music_library.json`, `locations.json`, `albumOrder.json`, or `queue.json`. Add a button alongside the settings fields (or Appearance) that opens the current game's config folder in the OS file manager (e.g. `Desktop.getDesktop().open(gameFolder)`). Repeat: the path must be the **per-game** folder, not the top-level data dir. ✅
  - Resolved design: `SettingsWindow` gains an **Open Config Folder** button under a new "Configuration" section; `MusicAppDemo.openConfigFolder()` resolves `ConfigPaths.getConfigDir()` (the per-game folder, created on demand) and opens it with `java.awt.Desktop`, showing an error dialog when `Desktop.Action.OPEN` isn't supported or the open call fails.

## Playback / UI
- **Volume slider** — add a volume control to `PlayerPanel` (currently none) ✅
- **Keyboard shortcuts** — space (play/pause), left/right arrows (seek), cmd+right (next track) ✅
- **Gate seek shortcuts behind "Enable Seek Slider"** — the left/right arrow seek shortcuts in `MusicAppDemo` still work when the seek checkbox (`PlayerPanel.enableSeekCheck`) is off; they should be disabled while seeking is disabled ✅
- **Next/Previous song buttons** — no dedicated next/prev buttons in the player UI; skipping forward currently works only via the `N` key / `playNextInQueue()`, and there is no skip-backward at all ✅
- **Dark mode** — presentable dark theme ✅
- **Album art** — display cover art from the file's metadata if available ✅
- **Crossfade / gapless playback** — smooth transitions between songs. Previously attempted on the `crossfade` branch but never worked well; the refactors since mean it would have to be recreated from scratch if attempted again. Parked — may never work, fine to leave as a stretch goal.
- **Search/filter tree** — filter the album tree by song or album name ✅

## Archipelago
- **Send goal status to server** — report goal/win status; requires tracking progress toward the goal, which means state tracking across connections for the same slot. Likely requires deeper digging into the Archipelago client library — there's basically no docs, so it means reading the library source and how other projects use it. ✅
- **Deathlink support** — stop/skip playback on deathlink ✅
- **Auto-reconnect** — retry connection if the server drops ✅
- **Track completion percentage** — show unlock progress per album/world ✅
- **Alternate goal types (e.g. clear specific albums / N songs)** — *parked idea, option only.*
  - Today the goal is hardwired in `GoalManager.checkGoal` (GoalManager.java:122-149): every enabled album fully played → `CLIENT_GOAL`. A user suggested supporting "clear N songs" / "clear specific albums" instead.
  - Preferred shape if ever done: **slot_data-driven**, not a settings toggle. The world author declares it in `slot_data.json` (e.g. `"goal": { "type": "songs", "count": 50 }` or `{ "type": "albums", "names": [...] }`); the client parses it when building the library and `checkGoal` evaluates against it while still reporting `CLIENT_GOAL` unchanged. One code path, no new UI.
  - Why parked: the goal is really the world's concern — if the client invents a goal the server doesn't know, goal timing can disagree with how the multiworld actually ends. 100% is the safe convention. Scope if picked up: slot_data schema + parsing, a small `Goal` value object, `checkGoal`/`isAlbumFullyPlayed` rework, and tests.

## Mobile / Remote Player — **6.0.0 target**
- **Player-system rewrite for remote control** — a whole rewrite of the playback core to allow the phone app to control playback. Sits on the `companion-server` branch with `mobile/` (Android) and `ios/ProtocolCore/` (iOS) built against it.
  - Status: started, but hit issues during testing; couldn't get everything working and tested on a separate computer without completing it. Needs the user's own fixes merged back into the branch before continuing.
  - **Prerequisite: configuration work must land first** — ✅ satisfied: the Settings/Configuration section shipped (global `settings.json` + `SettingsWindow` popup), so the rewrite is no longer blocked on config format. The remote-mode toggle itself still needs to be added to `SettingsWindow` when this work resumes.
  - **Blockers:** Xcode is not realistically installable on this Mac right now — would need an OS upgrade and likely a paid Apple developer certificate to run on real iOS hardware. Also unresolved: is the whole thing actually worth it? (see risk line)
  - **Android emulator findings:** playback was janky, no audio worked in the emulator, and some text didn't render — adequate to keep this as a "possibility", not a plan.
  - **Port principle:** the companion server must only bind/listen when remote mode is explicitly enabled (off by default). No port allocation on every launch — that's the argument for the config-first order and for remote mode living behind the settings toggle.
  - Risk: another "might never actually work" feature — remote playback needs to work reliably on a phone (seek, volume, queue control, connection) or it isn't worth 6.0.0. If it ships, it's a major because it rewrites the player API; otherwise it stays parked.

## Testing / Quality
- **Decompose `MusicAppDemo`** — was ~1956 lines (god class). Split into focused controllers/components (tree/context menu, playback/energy/link, queue UI, connection/deathlink/energylink, offline/browse folder). Hands-on task to reclaim the solving. Keep behavior identical; run the full gate after each extraction. ✅
  - **Done:** 2531 → **~625 lines**. Extracted: `PlaybackController`, `CompanionController`, `SessionRestoreController`, `AppContext` (shared host interface), `PlayerControlsController`, `TreeController`, `LibraryController`, `SessionState`, `LibraryLoadService`/`LibraryLoadController` (library load flow, #42), `ConnectionController` (connection lifecycle, #43). Wrapper cleanup (#45) landed too. Gate clean (zero warnings, SpotBugs 0).
  - What remains is deliberately the window/wiring/`AppContext` shell; splitting `start()` or narrowing `AppContext` further is cosmetic churn. Details in **`docs/refactor-musicappdemo.md`**.
- **Refactor follow-ups** (queue after the #42–#45 work):
  - ~~Refresh `docs/refactor-musicappdemo.md` — it still said "2531 → 1157 lines" and listed library-load/connection as remaining.~~ ✅ DONE — rewritten to describe the finished decomposition and the deliberate remainder.
  - ~~Unit-test the `LibraryLoadService` fallback chain — pure I/O, and the doc's biggest gap was "no tests for `MusicAppDemo` logic". Cover music_library.json → locations.json → bundled sample, plus a local `music_library.json` with omitted `bonus_locations` not falling back.~~ ✅ DONE — `LibraryLoadServiceTest` covers local/legacy/malformed/empty-folder/omitted-bonus cases.
  - **Narrow `AppContext` into role interfaces** — *considered, deferred.* The interface has ~30 members, but each has a real caller (`TreeController`, `PlaybackController`, listeners). Splitting it is mostly cosmetic; only worth it if the surface grows further.
- **Unit tests** — ✅ 22 test classes in `src/test/java` covering util, logic, player, json, remote and e2e harnesses; keep adding coverage alongside new logic.
- **Extract file matching** — pull `assignFilesToSongs` into a standalone utility for testability (it has zero JavaFX dependency) ✅
- **Logging cleanup** — replace remaining `e.printStackTrace()` calls with SLF4J ✅
- **Config validation** — validate JSON configs on load with proper error messages ✅

## Git / Workflow Conventions
- **main is the integration line** — not branch-protected, so wait to run the gate before pushing: `./gradlew compileJava test checkstyleMain checkstyleTest spotbugsMain spotbugsTest -q`
- **Short topic branches for anything non-trivial**; time-sensitive fixes/issues can land directly on main
- **Version bumps are ordinary commits on main** (avoid the protected-main trap from other projects: no PR-only rule here)
- Everything in this TODO file is fair game for a future session to pick up; treat this file as the durable "future me" scratchpad.
