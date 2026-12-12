/*
 * SPDX-License-Identifier: MPL-2.0
 */
package app.logic;

import app.archipelago.APClient;
import app.archipelago.ItemListener;
import app.player.Album;
import app.player.PlaybackController;
import app.player.ui.ConnectionPanel;
import app.player.ui.PlayerPanel;
import app.remote.CompanionController;
import app.ui.TreeController;
import app.util.AlbumLibrary;
import app.util.AlbumOrderManager;
import app.util.PlayHistoryStore;
import javafx.concurrent.Task;
import javafx.scene.control.TreeView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static app.util.AlbumUtils.generateDefaultAlbumFolders;
import static app.util.ConfigManager.loadBrowseFolder;
import static app.util.ConfigManager.saveBrowseFolder;
import static app.util.ConfigPaths.getAlbumConfigFile;
import static app.util.ConfigPaths.getConfigDir;
import static app.util.Dialogs.showError;

/**
 * Loads and scans music libraries, then applies the result to session state and UI.
 * Owns the load/scan task wiring so {@code MusicAppDemo} only provides collaborators.
 */
public class LibraryLoadController {

    private static final Logger LOGGER = LoggerFactory.getLogger(LibraryLoadController.class);

    public interface Host {
        SessionState state();
        ItemListener itemListener();
        APClient client();
        void enableOfflineMode();
        void applySlotData();
        void applyOfflineUnlocks();
        void refreshTree();
        void scheduleSessionRestoreApply();
        void onGoalProgressChanged();
        List<File> albumMusicRoots();
    }

    private final Host host;
    private final LibraryLoadService libraryLoadService;
    private final AlbumOrderManager albumOrderManager;
    private final PlaybackController playback;
    private final CompanionController companion;
    private final TreeController treeController;
    private final LibraryController libraryController;
    private final PlayerPanel playerPanel;
    private final ConnectionPanel connectionPanel;
    private final TreeView<String> treeView;

    public LibraryLoadController(Host host, LibraryLoadService libraryLoadService,
            AlbumOrderManager albumOrderManager, PlaybackController playback,
            CompanionController companion, TreeController treeController,
            LibraryController libraryController, PlayerPanel playerPanel,
            ConnectionPanel connectionPanel, TreeView<String> treeView) {
        this.host = host;
        this.libraryLoadService = libraryLoadService;
        this.albumOrderManager = albumOrderManager;
        this.playback = playback;
        this.companion = companion;
        this.treeController = treeController;
        this.libraryController = libraryController;
        this.playerPanel = playerPanel;
        this.connectionPanel = connectionPanel;
        this.treeView = treeView;
    }

    public void reloadGameLibrary() {
        prepareForLoad("Loading...");
        Task<LoadResult> loadTask = createLoadTask();
        new Thread(loadTask).start();
    }

    /**
     * Loads a local folder into a playable library without any Archipelago
     * manual. Disconnects (offline mode), clears the previous library, and scans
     * the folder on a background thread.
     */
    public void browseFolder(File folder) {
        // Enter offline mode first; this disconnects any active connection
        host.enableOfflineMode();
        connectionPanel.getOfflineCheck().setSelected(true);

        prepareForLoad("Scanning...");
        connectionPanel.setStatus("Scanning " + folder.getName() + "...");
        final String persistedBrowsePath = loadBrowseFolder();
        final int generation = host.state().loadGeneration().get();

        Task<List<Album>> scanTask = new Task<>() {
            @Override
            protected List<Album> call() throws Exception {
                return FolderScanner.scanFolder(folder);
            }
        };

        scanTask.setOnSucceeded(_ -> {
            if (generation != host.state().loadGeneration().get()) return; // stale scan — discard
            List<Album> scanned = scanTask.getValue();
            if (scanned == null || scanned.isEmpty()) {
                LOGGER.warn("No audio files found under {}", folder);
                if (persistedBrowsePath != null
                        && persistedBrowsePath.equals(folder.getAbsolutePath())) {
                    saveBrowseFolder(null); // clear stale remembered folder so we can fall back to the normal library
                }
                applyFailureControls();
                connectionPanel.setStatus("No music found in " + folder.getName());
                showError("No Music Found", "Folder scan found nothing",
                        "No .mp3, .m4a or .wav files were found in: " + folder.getAbsolutePath());
                return;
            }

            saveBrowseFolder(folder.getAbsolutePath()); // persist only once playable files are found
            SessionState state = host.state();
            state.albums().addAll(scanned);
            state.setUsingMusicLibrary(true);
            state.bonusLocations().clear();

            buildLibraryState(state);
            state.goalManager().loadFromLocal(PlayHistoryStore.load());

            treeController.installTreeCellFactory();
            host.applyOfflineUnlocks();
            host.refreshTree();

            companion.start(List.of(folder));
            restoreLibraryControls();
            connectionPanel.setStatus("Browsing " + folder.getName()
                    + " (" + state.albums().size() + " albums, "
                    + state.albums().stream().mapToInt(a -> a.getSongs().size()).sum() + " tracks)");
        });

        scanTask.setOnFailed(_ -> {
            if (generation != host.state().loadGeneration().get()) return; // stale scan — discard
            Throwable err = scanTask.getException();
            LOGGER.error("Folder scan failed", err);
            ItemListener itemListener = host.itemListener();
            if (itemListener != null) {
                itemListener.discardBuffer();
            }
            if (persistedBrowsePath != null
                    && persistedBrowsePath.equals(folder.getAbsolutePath())) {
                saveBrowseFolder(null); // clear stale remembered folder so the normal library restores
            }
            applyFailureControls();
            connectionPanel.setStatus("Folder scan failed");

            String detail = err == null ? "Unknown error"
                    : (err.getMessage() == null || err.getMessage().isBlank()
                    ? err.getClass().getSimpleName() : err.getMessage());
            showError("Folder Scan Failed", "Could not scan the selected folder", detail);
        });

        new Thread(scanTask).start();
    }

    private void prepareForLoad(String statusLabel) {
        ItemListener itemListener = host.itemListener();
        if (itemListener != null) {
            itemListener.setLibraryLoading(true);
        }
        host.state().loadGeneration().incrementAndGet(); // invalidate any in-flight load task
        companion.stop();
        playback.resetTrack();

        host.state().clearLoadedLibrary();
        albumOrderManager.clearAlbumOrderCache();
        playerPanel.clearQueueDisplay();
        playerPanel.clearPlaybackState();
        playerPanel.setCurrentSongLabel(statusLabel);

        treeView.setDisable(true);
        playerPanel.getPlayButton().setDisable(true);
        playerPanel.getPauseButton().setDisable(true);
        playerPanel.getRepeatButton().setDisable(true);
        playerPanel.getSaveQueueBtn().setDisable(true);
        playerPanel.getLoadQueueBtn().setDisable(true);
        playerPanel.getShuffleQueueBtn().setDisable(true);
        playerPanel.getClearQueueBtn().setDisable(true);
        playerPanel.getRemoveSelectedBtn().setDisable(true);
    }

    private Task<LoadResult> createLoadTask() {
        final int generation = host.state().loadGeneration().get();
        final File gameFolder = getConfigDir();
        final File albumConfigFile = getAlbumConfigFile();
        Task<LoadResult> loadTask = new Task<>() {
            @Override
            protected LoadResult call() throws Exception {
                return libraryLoadService.loadGameLibrary(gameFolder);
            }
        };

        loadTask.setOnSucceeded(_ -> {
            LoadResult result = loadTask.getValue();
            if (generation != host.state().loadGeneration().get()) return; // stale load — discard

            SessionState state = host.state();
            state.albums().addAll(result.albums());
            state.setUsingMusicLibrary(result.usingMusicLibrary());
            state.bonusLocations().clear();
            state.bonusLocations().addAll(result.bonusLocations());

            if (!state.isUsingMusicLibrary()) {
                generateDefaultAlbumFolders(state.albums());
            }

            buildLibraryState(state);
            // Seed locally-tracked plays; a later server response replaces them (strict
            // separation so offline listening never inflates a slot's server state).
            state.goalManager().loadFromLocal(PlayHistoryStore.load());

            // Re-apply slot data against the populated album list in case the
            // connection callback fired before the library finished loading.
            host.applySlotData();

            // Replay any item events that buffered while library was loading
            ItemListener itemListener = host.itemListener();
            if (itemListener != null) {
                itemListener.drainBuffer();
            }

            applyPendingPlayedSongs(state);

            treeController.installTreeCellFactory();
            applyAlbumFolderFallbacks(state, albumConfigFile);

            // add fallback album to unlocked albums
            for (Album album : state.albums()) {
                if ("Songs".equals(album.getName())) {
                    state.unlockManager().getUnlockedAlbums().add("Songs");
                    state.unlockManager().getEnabledAlbums().add("Songs");
                    // optional: allow its songs to appear
                    state.unlockManager().getEnabledSets().add(album.getType());
                    break;
                }
            }

            // After assigning folder paths in loadTask.setOnSucceeded
            libraryController.assignFilesToSongs();

            host.refreshTree(); // populate TreeView after loading

            // If offline mode was activated before load finished, apply it now
            if (state.isOfflineMode()) {
                host.applyOfflineUnlocks();
            }

            companion.start(host.albumMusicRoots());

            restoreLibraryControls();

            // Library is ready — schedule a pending session restore so it applies
            // only after the starting-inventory items have updated unlock state.
            host.scheduleSessionRestoreApply();
        });

        loadTask.setOnFailed(_ -> {
            if (generation != host.state().loadGeneration().get()) return; // stale load — discard
            Throwable err = loadTask.getException();
            LOGGER.error("Library load task failed", err);
            // Discard buffered item events — library failed to load
            ItemListener itemListener = host.itemListener();
            if (itemListener != null) {
                itemListener.discardBuffer();
            }
            // Re-enable safe controls on failure; keep playback/queue controls
            // disabled when library or queueManager is null to avoid NPE on dereference
            applyFailureControls();

            String detail = err == null ? "Unknown error"
                    : (err.getMessage() == null || err.getMessage().isBlank()
                    ? err.getClass().getSimpleName() : err.getMessage());
            showError("Library Load Failed", "Could not load the music library", detail);
        });
        return loadTask;
    }

    private void buildLibraryState(SessionState state) {
        state.setLibrary(new AlbumLibrary(state.albums()));
        state.setQueueManager(new QueueManager(state.library(), state.unlockManager()));
        state.setGoalManager(new GoalManager(
                state.unlockManager(), state.albums(), host::onGoalProgressChanged));
    }

    private void applyPendingPlayedSongs(SessionState state) {
        if (state.isPendingPlayedSnapshotReceived()
                && state.pendingPlayedGeneration() == state.loadGeneration().get()) {
            APClient client = host.client();
            if (client != null && client.isConnected() && state.pendingPlayedSlot() != null
                    && state.pendingPlayedSlot().equals(String.valueOf(client.getSlot()))) {
                state.goalManager().loadFromServer(state.pendingPlayedSongs(), client);
            } else {
                LOGGER.warn("Discarding deferred played songs: slot mismatch (expected={}, current={})",
                        state.pendingPlayedSlot(), client != null ? client.getSlot() : "null");
            }
            state.clearPendingPlayedSnapshot();
        }
    }

    private void applyAlbumFolderFallbacks(SessionState state, File configFile) {
        boolean anyMissingPaths = state.albums().stream().anyMatch(a -> a.getFolderPath() == null
                || a.getFolderPath().isBlank());
        if (!anyMissingPaths) {
            return;
        }
        Map<String, String> albumFolders = new HashMap<>();
        if (configFile.exists()) {
            try (Reader reader = new FileReader(configFile, StandardCharsets.UTF_8)) {
                java.lang.reflect.Type type = new com.google.gson.reflect.TypeToken<Map<String, String>>() {
                }.getType();
                Map<String, String> parsed = new com.google.gson.Gson().fromJson(reader, type);
                if (parsed != null) {
                    albumFolders = parsed;
                }
            } catch (Exception ex) {
                LOGGER.error("Error loading album folders configuration", ex);
            }
        }

        for (Album album : state.albums()) {
            if (album.getFolderPath() == null || album.getFolderPath().isBlank()) {
                String path = albumFolders.get(album.getName());
                if (path != null && !path.isBlank()) {
                    album.setFolderPath(path);
                }
            }
        }
    }

    private void restoreLibraryControls() {
        playerPanel.getLoadQueueBtn().setDisable(false);
        playerPanel.getPlayButton().setDisable(false);
        playerPanel.getPauseButton().setDisable(false);
        playerPanel.getRepeatButton().setDisable(false);
        playerPanel.getSaveQueueBtn().setDisable(false);
        playerPanel.getShuffleQueueBtn().setDisable(false);
        playerPanel.getClearQueueBtn().setDisable(false);
        playerPanel.getRemoveSelectedBtn().setDisable(false);
        treeView.setDisable(false);
        playerPanel.setCurrentSongLabel("Currently Playing: None");
    }

    private void applyFailureControls() {
        boolean noLibrary = host.state().library() == null || host.state().queueManager() == null;
        playerPanel.getLoadQueueBtn().setDisable(host.state().queueManager() == null);
        treeView.setDisable(noLibrary);
        playerPanel.getPlayButton().setDisable(noLibrary);
        playerPanel.getPauseButton().setDisable(noLibrary);
        playerPanel.getRepeatButton().setDisable(noLibrary);
        playerPanel.getSaveQueueBtn().setDisable(noLibrary);
        playerPanel.getShuffleQueueBtn().setDisable(noLibrary);
        playerPanel.getClearQueueBtn().setDisable(noLibrary);
        playerPanel.getRemoveSelectedBtn().setDisable(noLibrary);
        playerPanel.setCurrentSongLabel("Currently Playing: None");
    }
}
