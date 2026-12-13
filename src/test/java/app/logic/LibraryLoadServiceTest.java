/*
 * SPDX-License-Identifier: MPL-2.0
 */
package app.logic;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LibraryLoadServiceTest {

    @TempDir
    File tempDir;

    private final LibraryLoadService service = new LibraryLoadService();

    private void write(String name, String content) throws IOException {
        Files.writeString(new File(tempDir, name).toPath(), content, StandardCharsets.UTF_8);
    }

    private static String musicLibrary(String albumName, String songTitle, String bonusLocations) {
        String bonus = bonusLocations == null ? "" : "\"bonus_locations\": " + bonusLocations + ",";
        return """
                {
                  "artist": "Test Artist",
                  %s
                  "albums": [
                    {
                      "name": "%s",
                      "songs": [{"title": "%s"}]
                    }
                  ]
                }
                """.formatted(bonus, albumName, songTitle);
    }

    private static String locations(String region, String songTitle, String bonusName) {
        return """
                [
                  {"name": "%s", "region": "Bonus Locations", "category": [], "requires": []},
                  {"name": "%s", "region": "%s", "category": ["%s"], "requires": ["|%s|"]}
                ]
                """.formatted(bonusName, songTitle, region, region, songTitle);
    }

    @Test
    void loadsMusicLibraryFileWhenPresent() throws Exception {
        write("music_library.json", musicLibrary("Local Album", "Local Song", "[\"Local Bonus\"]"));

        LoadResult result = service.loadGameLibrary(tempDir);

        assertTrue(result.usingMusicLibrary());
        assertNotNull(result.albums());
        assertEquals(1, result.albums().size());
        assertEquals("Local Album", result.albums().get(0).getName());
        assertEquals("Local Song", result.albums().get(0).getSongs().get(0).getTitle());
        assertEquals(1, result.bonusLocations().size());
        assertEquals("Local Bonus", result.bonusLocations().get(0));
    }

    @Test
    void musicLibraryWithoutBonusLocationsStillWins() throws Exception {
        write("music_library.json", musicLibrary("No Bonus Album", "No Bonus Song", null));
        // A valid legacy file is also present; the newer format must still win.
        write("locations.json", locations("Legacy Album", "Legacy Song", "Legacy Bonus"));

        LoadResult result = service.loadGameLibrary(tempDir);

        assertTrue(result.usingMusicLibrary());
        assertEquals(1, result.albums().size());
        assertEquals("No Bonus Album", result.albums().get(0).getName());
        assertTrue(result.bonusLocations().isEmpty());
    }

    @Test
    void fallsBackToLegacyLocationsFileWhenMusicLibraryMissing() throws Exception {
        write("locations.json", locations("Legacy Album", "Legacy Song", "Legacy Bonus"));

        LoadResult result = service.loadGameLibrary(tempDir);

        assertFalse(result.usingMusicLibrary());
        assertEquals(1, result.albums().size());
        assertEquals("Legacy Album", result.albums().get(0).getName());
        assertEquals("Legacy Song", result.albums().get(0).getSongs().get(0).getTitle());
        assertEquals(1, result.bonusLocations().size());
        assertEquals("Legacy Bonus", result.bonusLocations().get(0));
    }

    @Test
    void malformedMusicLibraryFallsBackToLegacyLocationsFile() throws Exception {
        write("music_library.json", "{ not valid json");
        write("locations.json", locations("Legacy Album", "Legacy Song", "Legacy Bonus"));

        LoadResult result = service.loadGameLibrary(tempDir);

        assertFalse(result.usingMusicLibrary());
        assertEquals("Legacy Album", result.albums().get(0).getName());
    }

    @Test
    void emptyGameFolderFallsBackToBundledSample() throws Exception {
        LoadResult result = service.loadGameLibrary(tempDir);

        assertTrue(result.usingMusicLibrary());
        assertNotNull(result.albums());
        assertFalse(result.albums().isEmpty());
    }
}
