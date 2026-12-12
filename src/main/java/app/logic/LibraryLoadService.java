/*
 * SPDX-License-Identifier: MPL-2.0
 */
package app.logic;

import app.player.Album;
import app.player.AlbumConverter;
import app.player.json.AlbumMetadata;
import app.player.json.AlbumMetadataLoader;
import app.player.json.LibraryLoader;
import app.player.json.MusicLibraryLoader;
import app.player.json.SongJSON;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Reads a game's music library from disk, falling back to the bundled sample.
 * Pure I/O and parsing — no UI or session-state mutation.
 */
public class LibraryLoadService {

    private static final Logger LOGGER = LoggerFactory.getLogger(LibraryLoadService.class);

    /**
     * Loads albums and bonus locations for {@code gameFolder}.
     *
     * <p>Prefers the user's own data (music_library.json, then legacy
     * locations.json) over the bundled sample library.
     */
    public LoadResult loadGameLibrary(File gameFolder) throws Exception {
        File musicLibraryFile = new File(gameFolder, "music_library.json");
        File localLocations = new File(gameFolder, "locations.json");
        MusicLibraryLoader musicLoader = new MusicLibraryLoader();
        LibraryLoader loader = new LibraryLoader();

        // Primary: music_library.json (new hierarchical format). The user's
        // own data — in either format — must win over the bundled sample.
        if (musicLibraryFile.exists()) {
            try {
                List<Album> loaded = musicLoader.loadFromFile(musicLibraryFile);
                List<String> bonus = new ArrayList<>(musicLoader.loadBonusLocations(musicLibraryFile));
                return new LoadResult(loaded, true, bonus);
            } catch (Exception e) {
                LOGGER.warn("Failed to load music_library.json, trying locations.json", e);
            }
        }

        // Legacy: locations.json in the game folder (flat format)
        if (localLocations.exists()) {
            try (Reader reader = new FileReader(localLocations, StandardCharsets.UTF_8)) {
                List<SongJSON> rawSongs = loader.loadSongsFromReader(reader);
                Map<String, AlbumMetadata> metadata = AlbumMetadataLoader.loadAlbumMetadata(gameFolder);
                AlbumConverter converter = new AlbumConverter(metadata);
                List<Album> result = converter.convert(rawSongs);
                List<String> bonus = new ArrayList<>(converter.getBonusLocations());
                LOGGER.info("Loaded {} albums from locations.json in game folder", result.size());
                return new LoadResult(result, false, bonus);
            } catch (Exception e) {
                LOGGER.warn("Failed to load locations.json in game folder, falling back to bundled sample", e);
            }
        }

        // Fallback: bundled music_library.json (current sample), so a fresh
        // install or a game without per-game config still loads a sample library.
        try {
            List<Album> loaded = musicLoader.loadFromResource("/music_library.json");
            List<String> bonus = new ArrayList<>(musicLoader.loadBonusLocationsResource("/music_library.json"));
            LOGGER.info("No music_library.json or locations.json in game folder; using bundled sample library");
            return new LoadResult(loaded, true, bonus);
        } catch (Exception e) {
            LOGGER.warn("Bundled music_library.json unavailable, falling back to bundled locations.json", e);
        }

        // Fallback: bundled locations.json (legacy sample)
        List<SongJSON> rawSongs = loader.loadSongs("/locations.json");
        Map<String, AlbumMetadata> metadata = AlbumMetadataLoader.loadAlbumMetadata(gameFolder);
        AlbumConverter converter = new AlbumConverter(metadata);
        List<Album> result = converter.convert(rawSongs);
        List<String> bonus = new ArrayList<>(converter.getBonusLocations());
        return new LoadResult(result, false, bonus);
    }
}
