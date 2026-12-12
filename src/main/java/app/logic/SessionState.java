/*
 * SPDX-License-Identifier: MPL-2.0
 */
package app.logic;

import app.player.Album;
import app.util.AlbumLibrary;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared mutable library/session state. This is the single place that owns the
 * currently loaded library, queue/progress state, and the small bits of session
 * state that multiple controllers need to read or update.
 *
 * <p>It exists so extractions like the library loader and connection controller
 * can work against one model instead of mutating fields scattered across
 * {@code MusicAppDemo}.
 */
public class SessionState {

    private final List<Album> albums = new ArrayList<>();
    private final List<String> bonusLocations = new ArrayList<>();
    private final UnlockManager unlockManager;
    private final AtomicInteger loadGeneration = new AtomicInteger(0);

    private AlbumLibrary library;
    private QueueManager queueManager;
    private GoalManager goalManager;

    private boolean usingMusicLibrary;
    private boolean offlineMode;

    private Set<String> pendingPlayedSongs = Collections.emptySet();
    private String pendingPlayedSlot;
    private boolean pendingPlayedSnapshotReceived;
    private int pendingPlayedGeneration = -1;

    public SessionState(Runnable onUnlockChanged) {
        this.unlockManager = new UnlockManager(onUnlockChanged);
    }

    public List<Album> albums() {
        return albums;
    }

    public List<String> bonusLocations() {
        return bonusLocations;
    }

    public UnlockManager unlockManager() {
        return unlockManager;
    }

    public AtomicInteger loadGeneration() {
        return loadGeneration;
    }

    public AlbumLibrary library() {
        return library;
    }

    public void setLibrary(AlbumLibrary library) {
        this.library = library;
    }

    public QueueManager queueManager() {
        return queueManager;
    }

    public void setQueueManager(QueueManager queueManager) {
        this.queueManager = queueManager;
    }

    public GoalManager goalManager() {
        return goalManager;
    }

    public void setGoalManager(GoalManager goalManager) {
        this.goalManager = goalManager;
    }

    public boolean isUsingMusicLibrary() {
        return usingMusicLibrary;
    }

    public void setUsingMusicLibrary(boolean usingMusicLibrary) {
        this.usingMusicLibrary = usingMusicLibrary;
    }

    public boolean isOfflineMode() {
        return offlineMode;
    }

    public void setOfflineMode(boolean offlineMode) {
        this.offlineMode = offlineMode;
    }

    public Set<String> pendingPlayedSongs() {
        return pendingPlayedSongs;
    }

    public void setPendingPlayedSongs(Set<String> pendingPlayedSongs) {
        this.pendingPlayedSongs = pendingPlayedSongs;
    }

    public String pendingPlayedSlot() {
        return pendingPlayedSlot;
    }

    public void setPendingPlayedSlot(String pendingPlayedSlot) {
        this.pendingPlayedSlot = pendingPlayedSlot;
    }

    public boolean isPendingPlayedSnapshotReceived() {
        return pendingPlayedSnapshotReceived;
    }

    public void setPendingPlayedSnapshotReceived(boolean pendingPlayedSnapshotReceived) {
        this.pendingPlayedSnapshotReceived = pendingPlayedSnapshotReceived;
    }

    public int pendingPlayedGeneration() {
        return pendingPlayedGeneration;
    }

    public void setPendingPlayedGeneration(int pendingPlayedGeneration) {
        this.pendingPlayedGeneration = pendingPlayedGeneration;
    }

    /** Stores a played-songs snapshot that arrived before the goal manager was ready. */
    public void setPendingPlayedSnapshot(Set<String> songs, String slot, int generation) {
        this.pendingPlayedSongs = songs;
        this.pendingPlayedSlot = slot;
        this.pendingPlayedSnapshotReceived = (slot != null);
        this.pendingPlayedGeneration = generation;
    }

    /** Clears the deferred played-songs snapshot after it has been applied or discarded. */
    public void clearPendingPlayedSnapshot() {
        pendingPlayedSongs = Collections.emptySet();
        pendingPlayedSlot = null;
        pendingPlayedSnapshotReceived = false;
        pendingPlayedGeneration = -1;
    }

    /**
     * Clears the loaded library and progress state so a fresh load can repopulate it.
     * Keeps the load generation and offline mode, which are managed by the caller.
     */
    public void clearLoadedLibrary() {
        albums.clear();
        bonusLocations.clear();
        unlockManager.getUnlockedAlbums().clear();
        unlockManager.getUnlockedSongs().clear();
        unlockManager.getEnabledSets().clear();
        unlockManager.getEnabledAlbums().clear();
        goalManager = null;
        library = null;
        queueManager = null;
        clearPendingPlayedSnapshot();
    }
}
