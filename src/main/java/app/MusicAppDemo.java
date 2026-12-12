/*
 * SPDX-License-Identifier: MPL-2.0
 */
package app;

import app.archipelago.APClient;
import app.archipelago.EnergyLinkListener;
import app.remote.ConnectionController;
import app.archipelago.ItemListener;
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

import static app.util.ConfigManager.loadDarkMode;
import static app.util.ConfigManager.saveDarkMode;
import static app.util.ConfigManager.saveDeathLink;
import static app.util.ConfigManager.saveSessionRestore;
import static app.util.ConfigManager.saveCompanionServer;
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

    private ConnectionController connectionController;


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

        connectionPanel = new ConnectionPanel(gameFolder,
                () -> connectionController == null ? null : connectionController.client(),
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
        connectionController = new ConnectionController(new ConnectionController.Host() {
            @Override public SessionState state() { return sessionState; }
            @Override public PlaybackController playback() { return playback; }
            @Override public SessionRestoreController sessionRestore() { return sessionRestore; }
            @Override public StateManager stateManager() { return stateManager; }
            @Override public LibraryController libraryController() { return libraryController; }
            @Override public ConnectionPanel connectionPanel() { return connectionPanel; }
            @Override public PlayerPanel playerPanel() { return playerPanel; }
            @Override public MusicAppDemo app() { return MusicAppDemo.this; }
            @Override public void reloadGameLibrary() { MusicAppDemo.this.reloadGameLibrary(); }
            @Override public void refreshTree() { MusicAppDemo.this.refreshTree(); }
        });

        libraryLoadController = new LibraryLoadController(
                new LibraryLoadController.Host() {
                    @Override public SessionState state() { return sessionState; }
                    @Override public ItemListener itemListener() { return connectionController.itemListener(); }
                    @Override public APClient client() { return connectionController.client(); }
                    @Override public void enableOfflineMode() { connectionController.enableOfflineMode(); }
                    @Override public void applySlotData() { MusicAppDemo.this.applySlotData(); }
                    @Override public void applyOfflineUnlocks() { connectionController.applyOfflineUnlocks(); }
                    @Override public void refreshTree() { MusicAppDemo.this.refreshTree(); }
                    @Override public void scheduleSessionRestoreApply() {
                        MusicAppDemo.this.scheduleSessionRestoreApply();
                    }
                    @Override public void onGoalProgressChanged() { MusicAppDemo.this.onGoalProgressChanged(); }
                    @Override public List<File> albumMusicRoots() {
                        return MusicAppDemo.this.albumMusicRoots();
                    }
                },
                new LibraryLoadService(), albumOrderManager, playback, companion,
                treeController, libraryController, playerPanel, connectionPanel, treeView);

        File savedBrowse = libraryController.savedBrowseFolder();
        if (savedBrowse != null) {
            libraryLoadController.browseFolder(savedBrowse);
        } else {
            libraryLoadController.reloadGameLibrary();
        }

        // Disable the game field if connected
        APClient existingClient = connectionController.client();
        connectionPanel.disableGameField(existingClient != null && existingClient.isConnected());
        connectionPanel.setGameFieldTooltip(existingClient != null && existingClient.isConnected()
                ? "Cannot change game while connected"
                : null);

        // Archipelago connection handler
        connectionPanel.getConnectButton().setOnAction(_ -> {
            APClient c = connectionController.client();
            if (c == null || (!c.isConnected() && !c.isReconnecting())) {
                connectionController.connectToServer(gameFolder);
            } else {
                connectionController.disconnectFromServer();
            }
        });

        // Offline mode toggle
        connectionPanel.getOfflineCheck().selectedProperty().addListener((_, _, isOffline) -> {
            if (isOffline) {
                connectionController.enableOfflineMode();
            } else {
                connectionController.disableOfflineMode();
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
            connectionController.applyDeathLinkEnabled(enabled);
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
        if (connectionController != null && connectionController.client() != null) {
            connectionController.client().close();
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
        APClient client = connectionController.client();
        if (client == null || client.getSlotData() == null) return;

        JsonElement json = client.getSlotData();
        Map<String, Object> slotMap = parseSlotData(json);

        sessionState.unlockManager().applySlotData(slotMap, sessionState.albums());
    }

    public void applyOfflineUnlocks() {
        connectionController.applyOfflineUnlocks();
    }

    public void handleDeathLink(String source, String cause) {
        connectionController.handleDeathLink(source, cause);
    }

    public void resetTextClientReadyState() {
        connectionController.resetTextClientReadyState();
    }

    public void setConnectButtonText(String text) {
        connectionController.setConnectButtonText(text);
    }

    public void setGameFieldDisabled(boolean disabled) {
        connectionController.setGameFieldDisabled(disabled);
    }

    public void startEnergyLinkSync() {
        connectionController.startEnergyLinkSync();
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
        APClient client = connectionController == null ? null : connectionController.client();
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
        APClient client = connectionController == null ? null : connectionController.client();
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
        return connectionController == null ? null : connectionController.energyLinkListener();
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
        APClient client = connectionController == null ? null : connectionController.client();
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