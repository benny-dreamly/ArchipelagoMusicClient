/*
 * SPDX-License-Identifier: MPL-2.0
 */
package app;

import app.archipelago.APClient;
import app.archipelago.ConnectionListener;
import app.archipelago.DeathLinkListener;
import app.archipelago.EnergyLinkListener;
import app.archipelago.ItemListener;
import app.archipelago.NameGroupsListener;
import app.archipelago.PrintJsonListener;
import app.archipelago.SlotDataHelper;
import app.logic.GoalManager;
import app.logic.LibraryController;
import app.logic.LibraryLoadController;
import app.logic.LibraryLoadService;
import app.logic.QueueManager;
import app.logic.SessionState;
import app.logic.SessionRestoreController;
import app.logic.UnlockManager;
import app.player.Album;
import app.player.PlaybackController;
import app.player.Song;
import app.player.ui.AlbumArtPanel;
import app.player.ui.ConnectionPanel;
import app.player.ui.PlayerControlsController;
import app.player.ui.PlayerPanel;
import app.player.ui.SettingsWindow;
import app.remote.CompanionController;
import app.ui.TreeController;
import app.util.AlbumLibrary;
import app.util.AlbumOrderManager;
import app.util.SentBonusStore;
import app.util.StateManager;
import com.google.gson.JsonElement;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.TextField;
import javafx.scene.control.TreeView;
import javafx.scene.image.Image;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.DirectoryChooser;
import javafx.util.Duration;

import java.io.File;

import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static app.util.ConfigManager.saveConnectionSettings;
import static app.util.ConfigManager.loadDarkMode;
import static app.util.ConfigManager.saveDarkMode;
import static app.util.ConfigManager.loadDeathLink;
import static app.util.ConfigManager.saveDeathLink;
import static app.util.ConfigManager.saveSessionRestore;
import static app.util.ConfigManager.saveCompanionServer;
import static app.util.ConfigPaths.getConfigDir;
import static app.util.ConfigPaths.checkIfGameFolderExists;
import static app.util.Dialogs.showError;
import static app.util.SlotDataUtils.parseSlotData;

public class MusicAppDemo extends Application implements AppContext {

    public static final Logger LOGGER = LoggerFactory.getLogger(MusicAppDemo.class);

    private final SessionState sessionState = new SessionState(this::refreshTree);
    private SessionRestoreController sessionRestore;

    private AlbumOrderManager albumOrderManager;
    private StateManager stateManager;

    private TreeView<String> treeView;
    private TextField searchField;

    private APClient client;
    private ItemListener itemListener;
    private EnergyLinkListener energyLinkListener;


    // playback
    private PlaybackController playback;

    // player panel buttons + keyboard shortcuts
    private PlayerControlsController playerControls;

    // companion phone server
    private CompanionController companion;

    // album tree
    private TreeController treeController;

    // library maintenance actions
    private LibraryController libraryController;

    // library loading (disk/resources -> albums)
    private final LibraryLoadService libraryLoadService = new LibraryLoadService();
    private LibraryLoadController libraryLoadController;

    // various fields and stuff for the UI (the others are above or locally defined)
    private ConnectionPanel connectionPanel;
    private PlayerPanel playerPanel;
    private AlbumArtPanel albumArtPanel;
    private SettingsWindow settingsWindow;
    private HBox albumPanel;
    private Scene scene;
    private final ContextMenu contextMenu = new ContextMenu();
    @SuppressWarnings("FieldCanBeLocal")
    private HBox bottomBar;
    @SuppressWarnings("FieldCanBeLocal")
    private VBox root;

    @SuppressWarnings("unused")
    public static void main(String[] args) {
        launch();
    }

    @Override
    public void start(Stage stage) {
        AtomicReference<File> gameFolder = new AtomicReference<>();

        initUIComponents();

        albumOrderManager = new AlbumOrderManager();
        stateManager = new StateManager(this, albumOrderManager);

        createBottomBar();

        playerPanel = new PlayerPanel();
        albumArtPanel = new AlbumArtPanel();
        playback = new PlaybackController(this, playerPanel, albumArtPanel);
        companion = new CompanionController(this, playback);
        sessionRestore = new SessionRestoreController(this, playback);

        treeController = new TreeController(this, playback, treeView, searchField, contextMenu);
        treeController.bind();
        treeController.refreshTree();

        connectionPanel = new ConnectionPanel(gameFolder, () -> client,
                playback::setPlaybackSpeedCommand);

        playerControls = new PlayerControlsController(this, playback, playerPanel, connectionPanel);
        playerControls.bindPanel();

        // Add panels to bottom bar
        bottomBar.getChildren().addAll(connectionPanel, playerPanel);

        albumPanel = new HBox(10);
        VBox treeBox = new VBox(10);
        treeBox.setPrefWidth(400);
        treeBox.getChildren().addAll(searchField, treeView);
        HBox.setHgrow(treeBox, javafx.scene.layout.Priority.ALWAYS);
        VBox.setVgrow(treeView, javafx.scene.layout.Priority.ALWAYS);
        albumPanel.getChildren().addAll(treeBox, albumArtPanel);
        VBox.setVgrow(albumPanel, javafx.scene.layout.Priority.ALWAYS);

        root = new VBox(10, albumPanel, bottomBar);
        scene = new Scene(root, 800, 600);
        scene.getStylesheets().add(getClass().getResource("/app.css").toExternalForm());
        stage.setScene(scene);
        stage.setTitle("Archipelago Music Client");
        setWindowIcons(stage);
        stage.show();

        playerControls.bindKeyboard(scene);

        // Dedicated settings window: dark mode, deathlink, session restore.
        // Built before the initial browse/load flow below, which needs
        // libraryController.
        settingsWindow = new SettingsWindow(stage);
        libraryController = new LibraryController(this, settingsWindow);
        libraryLoadController = new LibraryLoadController(
                new LibraryLoadController.Host() {
                    @Override public SessionState state() { return sessionState; }
                    @Override public ItemListener itemListener() { return itemListener; }
                    @Override public APClient client() { return client; }
                    @Override public void enableOfflineMode() { MusicAppDemo.this.enableOfflineMode(); }
                    @Override public void applySlotData() { MusicAppDemo.this.applySlotData(); }
                    @Override public void applyOfflineUnlocks() { MusicAppDemo.this.applyOfflineUnlocks(); }
                    @Override public void refreshTree() { MusicAppDemo.this.refreshTree(); }
                    @Override public void scheduleSessionRestoreApply() {
                        MusicAppDemo.this.scheduleSessionRestoreApply();
                    }
                    @Override public void onGoalProgressChanged() { MusicAppDemo.this.onGoalProgressChanged(); }
                    @Override public List<File> albumMusicRoots() {
                        return MusicAppDemo.this.albumMusicRoots();
                    }
                },
                libraryLoadService, albumOrderManager, playback, companion,
                treeController, libraryController, playerPanel, connectionPanel, treeView);

        File savedBrowse = libraryController.savedBrowseFolder();
        if (savedBrowse != null) {
            libraryLoadController.browseFolder(savedBrowse);
        } else {
            libraryLoadController.reloadGameLibrary();
        }

        // Disable the game field if connected
        connectionPanel.disableGameField(client != null && client.isConnected());
        connectionPanel.setGameFieldTooltip(client != null && client.isConnected()
                ? "Cannot change game while connected"
                : null);

        // Archipelago connection handler
        connectionPanel.getConnectButton().setOnAction(_ -> {
            if (client == null || (!client.isConnected() && !client.isReconnecting())) {
                connectToServer(gameFolder);
            } else {
                disconnectFromServer();
            }
        });

        // Offline mode toggle
        connectionPanel.getOfflineCheck().selectedProperty().addListener((_, _, isOffline) -> {
            if (isOffline) {
                enableOfflineMode();
            } else {
                disableOfflineMode();
            }
        });

        // Browse Folder mode
        connectionPanel.getBrowseFolderBtn().setOnAction(_ -> {
            DirectoryChooser chooser = new DirectoryChooser();
            chooser.setTitle("Select Music Folder");
            File selected = chooser.showDialog(stage);
            if (selected != null) {
                libraryLoadController.browseFolder(selected);
            }
        });

        // Dark mode toggle
        if (loadDarkMode()) {
            scene.getStylesheets().add(getClass().getResource("/dark.css").toExternalForm());
        }

        connectionPanel.getOpenSettingsButton().setOnAction(_ -> settingsWindow.show());
        settingsWindow.getDarkModeCheck().selectedProperty().addListener((_, _, isDark) -> {
            String darkCss = getClass().getResource("/dark.css").toExternalForm();
            scene.getStylesheets().remove(darkCss);
            if (isDark) {
                scene.getStylesheets().add(darkCss);
            }
            settingsWindow.setDarkMode(isDark);
            saveDarkMode(isDark);
        });

        // Deathlink toggle
        settingsWindow.getDeathLinkCheck().selectedProperty().addListener((_, _, enabled) -> {
            saveDeathLink(enabled);
            applyDeathLinkEnabled(enabled);
        });

        // Session restore toggle
        settingsWindow.getSessionRestoreCheck().selectedProperty().addListener((_, _, enabled) ->
                saveSessionRestore(enabled));

        // Companion phone server toggle: start/stop live so the LAN ports are
        // only reserved while the setting is on.
        settingsWindow.getCompanionServerCheck().selectedProperty().addListener((_, _, enabled) -> {
            saveCompanionServer(enabled);
            if (enabled) {
                companion.restart();
            } else {
                companion.stop();
            }
        });

        // Library converter: rebuild music_library.json from locations.json
        settingsWindow.getConvertLibraryButton().setOnAction(_ -> libraryController.convertLocationsToLibrary());

        // Open this game's config folder in the OS file manager
        settingsWindow.getOpenConfigFolderButton().setOnAction(_ -> libraryController.openConfigFolder());

        // Periodically snapshot the queue and playback position while the
        // library exists, so a later same-slot connect can restore it.
        Timeline sessionSaver = new Timeline(new KeyFrame(Duration.seconds(5),
                _ -> sessionRestore.saveSnapshot()));
        sessionSaver.setCycleCount(Timeline.INDEFINITE);
        sessionSaver.play();
    }


    @Override
    public void stop() throws Exception {
        super.stop();
        if (sessionRestore != null) {
            sessionRestore.saveSnapshot(); // persist queue + position for session restore
        }
        if (playerControls != null) {
            // A volume change from the last 300 ms may still be waiting for the
            // debounce; saveVolume writes synchronously, so nothing is lost by
            // the System.exit below.
            playerControls.flushVolumeSave();
        }
        if (playback != null) {
            playback.shutdown();
        }
        if (client != null) {
            client.close();
        }
        System.exit(0); // ensures all threads are killed
    }

    private void setWindowIcons(Stage stage) {
        try {
            Image icon = new Image(getClass().getResourceAsStream("/icons/app-icon-512.png"));
            if (!icon.isError()) {
                stage.getIcons().add(icon);
            }
        } catch (Exception e) {
            LOGGER.warn("Could not set the window icon, continuing with the default.", e);
        }
    }


    @Override
    public void reloadGameLibrary() {
        libraryLoadController.reloadGameLibrary();
    }

    /**
     * Loads a local folder into a playable library without any Archipelago
     * manual. Disconnects (offline mode), clears the previous library, and scans
     * the folder on a background thread.
     */
    private void browseFolder(File folder) {
        libraryLoadController.browseFolder(folder);
    }

    private void onGoalProgressChanged() {
        Platform.runLater(() -> refreshTree());
    }

    public void refreshTree() {
        if (treeController != null) {
            treeController.refreshTree();
        }
    }

    public void unlockAlbum(String albumName) {
        sessionState.unlockManager().unlockAlbum(albumName, sessionState.albums());
    }

    public Set<String> getEnabledSets() {
        return sessionState.unlockManager().getEnabledSets();
    }

    public void enableAlbumForDisplay(String albumName) {
        sessionState.unlockManager().enableAlbumForDisplay(albumName);
    }

    private List<File> albumMusicRoots() {
        return sessionState.albums().stream()
                .map(Album::getFolderPath)
                .filter(path -> path != null && !path.isBlank())
                .map(File::new)
                .filter(File::isDirectory)
                .distinct()
                .toList();
    }

    @Override
    public void publishRemoteState() {
        companion.publishState();
    }

    @Override
    public void highlightCurrentSong(Album album, String songTitle) {
        treeController.highlightCurrentSong(album, songTitle);
    }

    // Queue helpers -----------------------------------------------------

    @Override
    public void updateQueueDisplay() {
        playerPanel.clearQueueDisplay();
        for (Song s : sessionState.queueManager().asList()) {
            playerPanel.addToQueueDisplay(s);
        }
        publishRemoteState();
        sessionRestore.saveSnapshot();
    }

    public Set<String> getUnlockedSongs() {
        return sessionState.unlockManager().getUnlockedSongs();
    }

    public Set<String> getUnlockedAlbums() {
        return sessionState.unlockManager().getUnlockedAlbums();
    }

    public void applySlotData() {
        if (client == null || client.getSlotData() == null) return;

        JsonElement json = client.getSlotData();
        Map<String, Object> slotMap = parseSlotData(json);

        sessionState.unlockManager().applySlotData(slotMap, sessionState.albums());
    }

    private void enableOfflineMode() {
        sessionState.setOfflineMode(true);

        // Disconnect any active connection first
        if (client != null && (client.isConnected() || client.isReconnecting())) {
            client.close();
            connectionPanel.setConnectButtonText("Connect");
            connectionPanel.disableGameField(false);
            connectionPanel.setGameFieldTooltip(null);
        }

        connectionPanel.setStatus("Offline Mode");
        connectionPanel.setConnectionFieldsDisabled(true);

        if (!sessionState.albums().isEmpty()) {
            applyOfflineUnlocks();
        }
        // If sessionState.albums() aren't loaded yet, applyOfflineUnlocks will be called in onSucceeded
    }

    private void disableOfflineMode() {
        sessionState.setOfflineMode(false);
        connectionPanel.setStatus("Not connected");
        connectionPanel.setConnectionFieldsDisabled(false);

        if (client != null) {
            client.close();
        }

        stateManager.clearUnlocks();
        sessionState.unlockManager().getEnabledAlbums().clear();
        refreshTree();
    }

    private void applyOfflineUnlocks() {
        sessionState.unlockManager().applyOfflineUnlocks(sessionState.albums());
    }

    private void applyDeathLinkEnabled(boolean enabled) {
        if (client != null) {
            client.setDeathLinkEnabled(enabled);
            LOGGER.info("Deathlink {} for connection", enabled ? "enabled" : "disabled");
        }
    }

    public void handleDeathLink(String source, String cause) {
        LOGGER.info("Deathlink activated by {}: {}", source, cause);

        // Stop current playback on death
        playback.stopCurrentSong();
        playerPanel.setCurrentSongLabel("Currently Playing: None");
        connectionPanel.setStatus("Deathlink from " + source);
        connectionPanel.getTextClientWindow().appendOutput(
                "You died from " + source + (cause == null || cause.isBlank() ? "" : " (" + cause + ")") + "\n");
    }

    public void resetTextClientReadyState() {
        connectionPanel.getTextClientWindow().resetReadyState();
    }

    public void setConnectButtonText(String text) {
        connectionPanel.setConnectButtonText(text);
    }

    public void setGameFieldDisabled(boolean disabled) {
        connectionPanel.disableGameField(disabled);
    }

    public void startEnergyLinkSync() {
        EnergyLinkListener link = energyLinkListener;
        if (link != null) {
            link.sync();
        }
    }

    private void disconnectFromServer() {
        // Snapshot the session before playback is torn down so reconnecting to
        // the same slot can restore it.
        sessionRestore.saveSnapshot();

        // DISCONNECT
        client.close();
        connectionPanel.setStatus("Disconnected");
        connectionPanel.setConnectButtonText("Connect"); // toggle button text

        // Re-enable game field
        connectionPanel.disableGameField(false);
        connectionPanel.setGameFieldTooltip(null);

        // stop playback
        playback.stopCurrentSong();
        playerPanel.clearPlaybackState();

        // stop any active playback boost and clear energy state
        playback.reset();
        energyLinkListener = null;
        playerPanel.setEnergyLabel("Energy: --");

        // CLEAR ALL UNLOCKED / ENABLED DATA
        stateManager.clearUnlocks();

        // Refresh tree so nothing shows
        refreshTree();
    }

    private void connectToServer(AtomicReference<File> gameFolder) {
        String host = connectionPanel.getHost();
        int port = connectionPanel.getPort();
        String slot = connectionPanel.getSlot();
        String password = connectionPanel.getPassword();

        String gameName = connectionPanel.getGameName();
        if (!saveConnectionSettings(host, port, slot, password, gameName)) {
            LOGGER.warn("Failed to save connection settings; changes will not persist across restarts");
        }
        APClient.saveGameNameStatic(gameName);

        if (client != null) {
            client.close();
        }
        client = new APClient(host, port, slot, password);

        stateManager.resetGameState();
        connectionPanel.getTextClientWindow().clearNameGroups();
        client.setGameName(gameName);

        gameFolder.set(getConfigDir());
        checkIfGameFolderExists(gameFolder.get(), LOGGER);

        // ✅ reload slot options after game changes
        SlotDataHelper.loadSlotOptions(gameFolder.get());

        libraryController.ensureGameDefaults(gameFolder.get());
        reloadGameLibrary();
        // After the reload bumped the load generation, so the pending restore
        // tracks the sessionState.library() load this connect kicked off.
        sessionRestore.arm(gameName, slot);

        client.setOnErrorCallback(ex -> {
            connectionPanel.setStatus("Connection failed");
            showError("Connection Failed",
                    "Failed to connect to Archipelago server",
                    "Reason: " + ex.getMessage());

            // Reset button and fields so user can try again
            connectionPanel.setConnectButtonText("Connect");
            connectionPanel.disableGameField(false);
        });

        client.setOnReconnectStatusCallback(status ->
                connectionPanel.setStatus(status));
        client.setOnReconnectFailedCallback(() -> {
            LOGGER.warn("Auto-reconnect failed after {} attempts", APClient.MAX_RECONNECT_ATTEMPTS_PUBLIC);
            connectionPanel.setStatus("Connection lost");
            connectionPanel.setConnectButtonText("Connect");
            connectionPanel.disableGameField(false);
            connectionPanel.setGameFieldTooltip(null);
        });

        try {
            client.getEventManager().registerListener(new ConnectionListener(connectionPanel.getStatusLabel(),
                client, this));
            itemListener = new ItemListener(this);
            client.getEventManager().registerListener(itemListener);
            client.getEventManager().registerListener(new PrintJsonListener(client,
                    connectionPanel.getTextClientWindow()::appendMessage));
            APClient source = client;
            client.getEventManager().registerListener(new NameGroupsListener(
                    result -> Platform.runLater(() ->
                            connectionPanel.getTextClientWindow()
                                    .onNameGroupsRetrieved(source, result))));
            energyLinkListener = new EnergyLinkListener(client, value -> Platform.runLater(() ->
                    playerPanel.setEnergyLabel("Energy: " + EnergyLinkListener.formatEnergy(value))));
            client.getEventManager().registerListener(energyLinkListener);
            client.getEventManager().registerListener(new DeathLinkListener(this));
            applyDeathLinkEnabled(loadDeathLink());
            client.connect();
            connectionPanel.setStatus("Connected!");
            connectionPanel.setConnectButtonText("Disconnect"); // toggle button text

            // --- Disable the game field after connecting ---
            connectionPanel.disableGameField(true);
            connectionPanel.setGameFieldTooltip("Cannot change game while connected");

        } catch (Exception ex) {
            connectionPanel.setStatus("Connection failed");
            showError("Connection Failed", "Failed to connect to Archipelago server", ex.getMessage());
            connectionPanel.setConnectButtonText("Connect");
        }
    }

    /**
     * Re-arms the pending-restore debounce; called on every item event.
     * Must be called on the FX thread.
     */
    public void scheduleSessionRestoreApply() {
        sessionRestore.scheduleApply();
    }

    private void createBottomBar() {
        // Bottom controls HBox
        bottomBar = new HBox(20);
        bottomBar.setPadding(new Insets(10));
        bottomBar.setAlignment(Pos.CENTER);
    }

    @Override
    public void togglePlayPause() {
        playerControls.togglePlayPause();
    }

    @Override
    public boolean offlineMode() {
        return sessionState.isOfflineMode();
    }

    @Override
    public String lockedSongMessage(Song song, Album album) {
        if (album != null && !sessionState.unlockManager().isAlbumUnlocked(album.getName())) {
            return song.getTitle() + " requires album " + album.getName() + " to be unlocked!";
        }
        return song.getTitle() + " is not unlocked yet!";
    }

    @Override
    public Album albumForSong(Song song) {
        return sessionState.library() == null ? null : sessionState.library().getAlbumForSong(song);
    }

    @Override
    public boolean canPlay(Song song, Album album) {
        return sessionState.unlockManager().canPlay(song, album);
    }

    @Override
    public boolean canQueue(Song song, Album album) {
        return sessionState.unlockManager().canQueue(song, album);
    }

    @Override
    public boolean libraryReady() {
        return sessionState.library() != null;
    }

    @Override
    public List<Album> albums() {
        return sessionState.albums();
    }

    @Override
    public AlbumLibrary library() {
        return sessionState.library();
    }

    @Override
    public UnlockManager unlockManager() {
        return sessionState.unlockManager();
    }

    @Override
    public GoalManager goalManager() {
        return sessionState.goalManager();
    }

    @Override
    public List<String> bonusLocations() {
        return sessionState.bonusLocations();
    }

    @Override
    public List<String> albumOrder() {
        return albumOrderManager.getAlbumOrder();
    }

    @Override
    public boolean connected() {
        return client != null && client.isConnected();
    }

    @Override
    public boolean sessionRestoreEnabled() {
        return settingsWindow != null && settingsWindow.getSessionRestoreCheck().isSelected();
    }

    @Override
    public String gameName() {
        return connectionPanel.getGameName();
    }

    @Override
    public String slot() {
        return connectionPanel.getSlot();
    }

    @Override
    public String port() {
        return connectionPanel.getPortText();
    }

    @Override
    public int loadGeneration() {
        return sessionState.loadGeneration().get();
    }

    @Override
    public QueueManager queueManager() {
        return sessionState.queueManager();
    }

    @Override
    public double volume() {
        return playerPanel.getVolumeSlider().getValue();
    }

    @Override
    public void setVolume(double percent) {
        playerPanel.getVolumeSlider().setValue(Math.max(0, Math.min(100, percent)));
    }

    @Override
    public void onSongFinished(Song song, Album album) {
        if (client != null && client.isConnected()) {
            client.sendCheck(song.getLocation());
            playback.creditSongEnergy();
        }
        // Connected or not, record the play; GoalManager routes it to
        // the server or the local play_history.json accordingly.
        if (sessionState.goalManager() != null && album != null) {
            sessionState.goalManager().markPlayed(song.getTitle(), album.getName(),
                    client != null && client.isConnected() ? client : null);
        }
    }

    @Override
    public EnergyLinkListener energyLink() {
        return energyLinkListener;
    }

    /** Audio Reversal trap from another player: the next song(s) you play get reversed. */
    public void activateReverseTrap() {
        playback.activateReverseTrap();
    }

    @Override
    public void appendOutput(String message) {
        connectionPanel.getTextClientWindow().appendOutput(message);
    }

    @Override
    public void sendBonusCheck(String location) {
        if (client != null && client.isConnected()) {
            if (client.sendCheck(location)) {
                sessionState.bonusLocations().remove(location);
                SentBonusStore.markSent(connectionPanel.getPortText(), connectionPanel.getSlot(), location);
                Platform.runLater(this::refreshTree);
                LOGGER.info("Sent bonus check: {}", location);
            } else {
                LOGGER.info("Cannot send bonus check '{}': location does not exist on this server", location);
                showError("Bonus Check Failed", "Cannot send bonus check",
                        "The server does not recognize the location \"" + location + "\". "
                        + "This bonus location is not defined for your game on this server.");
            }
        }
    }

    private void initUIComponents() {
        treeView = new TreeView<>();
        searchField = new TextField();
        searchField.setPromptText("Search songs or albums...");
        searchField.setText("");
    }

    public AlbumLibrary getLibrary() {
        return sessionState.library();
    }

    public int getLoadGeneration() {
        return sessionState.loadGeneration().get();
    }

    public GoalManager getGoalManager() {
        return sessionState.goalManager();
    }

    public void setPendingPlayedSongs(Set<String> songs, String slot, int generation) {
        sessionState.setPendingPlayedSnapshot(songs, slot, generation);
    }
}