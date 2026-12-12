/*
 * SPDX-License-Identifier: MPL-2.0
 */
package app.remote;

import app.MusicAppDemo;
import app.archipelago.APClient;
import app.archipelago.ConnectionListener;
import app.archipelago.DeathLinkListener;
import app.archipelago.EnergyLinkListener;
import app.archipelago.ItemListener;
import app.archipelago.NameGroupsListener;
import app.archipelago.PrintJsonListener;
import app.logic.LibraryController;
import app.logic.SessionRestoreController;
import app.logic.SessionState;
import app.util.StateManager;
import app.player.PlaybackController;
import app.archipelago.SlotDataHelper;
import app.player.ui.ConnectionPanel;
import app.player.ui.PlayerPanel;
import javafx.application.Platform;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.util.concurrent.atomic.AtomicReference;

import static app.util.ConfigManager.loadDeathLink;
import static app.util.ConfigManager.saveConnectionSettings;
import static app.util.ConfigPaths.checkIfGameFolderExists;
import static app.util.ConfigPaths.getConfigDir;
import static app.util.Dialogs.showError;

/**
 * Owns the Archipelago connection lifecycle: connect/disconnect, offline mode,
 * and the live client/listener instances. UI updates go through the injected
 * panels; library/session side effects go through {@link Host}.
 */
public class ConnectionController {

    private static final Logger LOGGER = LoggerFactory.getLogger(ConnectionController.class);

    public interface Host {
        SessionState state();
        PlaybackController playback();
        SessionRestoreController sessionRestore();
        StateManager stateManager();
        LibraryController libraryController();
        ConnectionPanel connectionPanel();
        PlayerPanel playerPanel();
        MusicAppDemo app();
        void reloadGameLibrary();
        void refreshTree();
    }

    private final Host host;

    private APClient client;
    private ItemListener itemListener;
    private EnergyLinkListener energyLinkListener;

    public ConnectionController(Host host) {
        this.host = host;
    }

    public APClient client() {
        return client;
    }

    public ItemListener itemListener() {
        return itemListener;
    }

    public EnergyLinkListener energyLinkListener() {
        return energyLinkListener;
    }

    public void enableOfflineMode() {
        SessionState state = host.state();
        ConnectionPanel connectionPanel = host.connectionPanel();
        state.setOfflineMode(true);

        // Disconnect any active connection first
        if (client != null && (client.isConnected() || client.isReconnecting())) {
            client.close();
            connectionPanel.setConnectButtonText("Connect");
            connectionPanel.disableGameField(false);
            connectionPanel.setGameFieldTooltip(null);
        }

        connectionPanel.setStatus("Offline Mode");
        connectionPanel.setConnectionFieldsDisabled(true);

        if (!state.albums().isEmpty()) {
            applyOfflineUnlocks();
        }
        // If albums aren't loaded yet, applyOfflineUnlocks will be called after load completes
    }

    public void disableOfflineMode() {
        SessionState state = host.state();
        ConnectionPanel connectionPanel = host.connectionPanel();
        state.setOfflineMode(false);
        connectionPanel.setStatus("Not connected");
        connectionPanel.setConnectionFieldsDisabled(false);

        if (client != null) {
            client.close();
        }

        host.stateManager().clearUnlocks();
        state.unlockManager().getEnabledAlbums().clear();
        host.refreshTree();
    }

    public void applyOfflineUnlocks() {
        SessionState state = host.state();
        state.unlockManager().applyOfflineUnlocks(state.albums());
    }

    public void applyDeathLinkEnabled(boolean enabled) {
        if (client != null) {
            client.setDeathLinkEnabled(enabled);
            LOGGER.info("Deathlink {} for connection", enabled ? "enabled" : "disabled");
        }
    }

    public void handleDeathLink(String source, String cause) {
        LOGGER.info("Deathlink activated by {}: {}", source, cause);

        // Stop current playback on death
        host.playback().stopCurrentSong();
        host.playerPanel().setCurrentSongLabel("Currently Playing: None");
        host.connectionPanel().setStatus("Deathlink from " + source);
        host.connectionPanel().getTextClientWindow().appendOutput(
                "You died from " + source + (cause == null || cause.isBlank() ? "" : " (" + cause + ")") + "\n");
    }

    public void resetTextClientReadyState() {
        host.connectionPanel().getTextClientWindow().resetReadyState();
    }

    public void setConnectButtonText(String text) {
        host.connectionPanel().setConnectButtonText(text);
    }

    public void setGameFieldDisabled(boolean disabled) {
        host.connectionPanel().disableGameField(disabled);
    }

    public void startEnergyLinkSync() {
        EnergyLinkListener link = energyLinkListener;
        if (link != null) {
            link.sync();
        }
    }

    public void disconnectFromServer() {
        ConnectionPanel connectionPanel = host.connectionPanel();
        // Snapshot the session before playback is torn down so reconnecting to
        // the same slot can restore it.
        host.sessionRestore().saveSnapshot();

        // DISCONNECT
        client.close();
        connectionPanel.setStatus("Disconnected");
        connectionPanel.setConnectButtonText("Connect"); // toggle button text

        // Re-enable game field
        connectionPanel.disableGameField(false);
        connectionPanel.setGameFieldTooltip(null);

        // stop playback
        host.playback().stopCurrentSong();
        host.playerPanel().clearPlaybackState();

        // stop any active playback boost and clear energy state
        host.playback().reset();
        energyLinkListener = null;
        host.playerPanel().setEnergyLabel("Energy: --");

        // CLEAR ALL UNLOCKED / ENABLED DATA
        host.stateManager().clearUnlocks();

        // Refresh tree so nothing shows
        host.refreshTree();
    }

    public void connectToServer(AtomicReference<File> gameFolder) {
        ConnectionPanel connectionPanel = host.connectionPanel();
        String hostName = connectionPanel.getHost();
        int port = connectionPanel.getPort();
        String slot = connectionPanel.getSlot();
        String password = connectionPanel.getPassword();

        String gameName = connectionPanel.getGameName();
        if (!saveConnectionSettings(hostName, port, slot, password, gameName)) {
            LOGGER.warn("Failed to save connection settings; changes will not persist across restarts");
        }
        APClient.saveGameNameStatic(gameName);

        if (client != null) {
            client.close();
        }
        client = new APClient(hostName, port, slot, password);

        host.stateManager().resetGameState();
        connectionPanel.getTextClientWindow().clearNameGroups();
        client.setGameName(gameName);

        gameFolder.set(getConfigDir());
        checkIfGameFolderExists(gameFolder.get(), LOGGER);

        // reload slot options after game changes
        SlotDataHelper.loadSlotOptions(gameFolder.get());

        host.libraryController().ensureGameDefaults(gameFolder.get());
        host.reloadGameLibrary();
        // After the reload bumped the load generation, so the pending restore
        // tracks the library load this connect kicked off.
        host.sessionRestore().arm(gameName, slot);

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
                client, host.app()));
            itemListener = new ItemListener(host.app());
            client.getEventManager().registerListener(itemListener);
            client.getEventManager().registerListener(new PrintJsonListener(client,
                    connectionPanel.getTextClientWindow()::appendMessage));
            APClient source = client;
            client.getEventManager().registerListener(new NameGroupsListener(
                    result -> Platform.runLater(() ->
                            connectionPanel.getTextClientWindow()
                                    .onNameGroupsRetrieved(source, result))));
            energyLinkListener = new EnergyLinkListener(client, value -> Platform.runLater(() ->
                    host.playerPanel().setEnergyLabel("Energy: " + EnergyLinkListener.formatEnergy(value))));
            client.getEventManager().registerListener(energyLinkListener);
            client.getEventManager().registerListener(new DeathLinkListener(host.app()));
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
}
