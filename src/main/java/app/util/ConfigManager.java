/*
 * SPDX-License-Identifier: MPL-2.0
 */
package app.util;

import app.archipelago.APClient;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonSyntaxException;
import com.google.gson.reflect.TypeToken;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static app.util.ConfigPaths.getConnectionConfigFile;
import static app.util.ConfigPaths.getSettingsFile;

public class ConfigManager {

    private static final Logger LOGGER = LoggerFactory.getLogger(ConfigManager.class);

    private static final String SLOTS_KEY = "slots";

    /** Keys that live in settings.json rather than connection.json. */
    private static final List<String> APP_SETTING_KEYS =
            List.of("dark_mode", "deathlink", "session_restore", "companion_server", "volume");

    /** Volume used when nothing valid is persisted — the old fixed slider default. */
    static final double DEFAULT_VOLUME = 100.0;

    private ConfigManager() {} // utility class

    public static boolean saveConnectionSettings(String host, int port, String slot, String password, String gameName) {
        Map<String, Object> data = loadAllSettings();
        data.put("host", host);
        data.put("port", String.valueOf(port));
        Map<String, String> slots = slotsMap(data);
        slots.entrySet().removeIf(e -> gameName.equalsIgnoreCase(e.getKey()));
        slots.put(gameName, slot);
        // Passwords belong in the OS credential store, never in connection.json.
        data.remove("password");
        boolean saved = write(data);
        CredentialStore.store(accountKey(host, port), password);
        return saved;
    }

    public static String getSlotForGame(String gameName) {
        Object slots = loadAllSettings().get(SLOTS_KEY);
        if (slots instanceof Map<?, ?> map) {
            Object slot = map.get(gameName);
            if (slot == null && gameName != null) {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (gameName.equalsIgnoreCase(String.valueOf(entry.getKey()))) {
                        slot = entry.getValue();
                        break;
                    }
                }
            }
            return slot == null ? "" : slot.toString();
        }
        return "";
    }

    public static Map<String, String> loadConnectionSettings() {
        Map<String, String> flat = new HashMap<>();
        for (Map.Entry<String, Object> entry : loadAllSettings().entrySet()) {
            Object value = entry.getValue();
            if (value instanceof String s) {
                flat.put(entry.getKey(), s);
            } else if (value instanceof Number n) {
                flat.put(entry.getKey(), n.toString());
            }
        }
        String host = flat.get("host");
        int port = parsePort(flat.get("port"));
        String password = CredentialStore.load(accountKey(host, port));
        if (password != null) {
            flat.put("password", password);
        }
        return flat;
    }

    public static boolean loadDarkMode() {
        return loadSettings().get("dark_mode") instanceof Boolean bool && bool;
    }

    public static void saveDarkMode(boolean darkMode) {
        Map<String, Object> data = loadSettings();
        if (darkMode == (data.get("dark_mode") instanceof Boolean bool && bool)) {
            return;
        }
        data.put("dark_mode", darkMode);
        writeSettings(data);
    }

    public static boolean loadDeathLink() {
        return loadSettings().get("deathlink") instanceof Boolean bool && bool;
    }

    public static void saveDeathLink(boolean deathLink) {
        Map<String, Object> data = loadSettings();
        if (deathLink == (data.get("deathlink") instanceof Boolean bool && bool)) {
            return;
        }
        data.put("deathlink", deathLink);
        writeSettings(data);
    }

    public static boolean loadSessionRestore() {
        return loadSettings().get("session_restore") instanceof Boolean bool && bool;
    }

    public static void saveSessionRestore(boolean sessionRestore) {
        Map<String, Object> data = loadSettings();
        if (sessionRestore == (data.get("session_restore") instanceof Boolean bool && bool)) {
            return;
        }
        data.put("session_restore", sessionRestore);
        writeSettings(data);
    }

    public static boolean loadCompanionServer() {
        return loadSettings().get("companion_server") instanceof Boolean bool && bool;
    }

    public static void saveCompanionServer(boolean enabled) {
        Map<String, Object> data = loadSettings();
        if (enabled == (data.get("companion_server") instanceof Boolean bool && bool)) {
            return;
        }
        data.put("companion_server", enabled);
        writeSettings(data);
    }

    public static double loadVolume() {
        return clampVolume(loadSettings().get("volume"));
    }

    public static void saveVolume(double volume) {
        Map<String, Object> data = loadSettings();
        if (data.get("volume") instanceof Number number && number.doubleValue() == volume) {
            return;
        }
        data.put("volume", volume);
        writeSettings(data);
    }

    /**
     * Reads a persisted volume, clamped to the slider's range. Anything that
     * isn't a finite number (missing key, hand-edited junk, NaN) falls back
     * to the default instead of reaching the slider.
     */
    static double clampVolume(Object value) {
        if (value instanceof Number number) {
            double volume = number.doubleValue();
            if (!Double.isNaN(volume) && !Double.isInfinite(volume)) {
                return Math.max(0, Math.min(100, volume));
            }
        }
        return DEFAULT_VOLUME;
    }

    public static String loadBrowseFolder() {
        Object value = loadAllSettings().get("browse_folder");
        return value instanceof String s && !s.isBlank() ? s : null;
    }

    public static void saveBrowseFolder(String path) {
        Map<String, Object> data = loadAllSettings();
        String current = loadBrowseFolder();
        if (path == null || path.isBlank()) {
            if (current == null) {
                return;
            }
            data.remove("browse_folder");
        } else {
            if (path.equals(current)) {
                return;
            }
            data.put("browse_folder", path);
        }
        write(data);
    }

    static int parsePort(String port) {
        if (port == null || port.isEmpty()) {
            return 0;
        }
        try {
            return Integer.parseInt(port.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> slotsMap(Map<String, Object> data) {
        Object existing = data.get(SLOTS_KEY);
        if (existing instanceof Map<?, ?> map) {
            return (Map<String, String>) map;
        }
        Map<String, String> fresh = new HashMap<>();
        data.put(SLOTS_KEY, fresh);
        return fresh;
    }

    private static Map<String, Object> loadAllSettings() {
        Map<String, Object> migrated = migrateLegacySettings();
        if (migrated != null) {
            return migrated;
        }
        return readGlobalSettings();
    }

    /**
     * Reads settings.json, first migrating any app-setting keys that still live
     * in connection.json so older installs keep their preferences.
     */
    private static Map<String, Object> loadSettings() {
        Map<String, Object> settings = readJsonFile(getSettingsFile());

        Map<String, Object> connection = loadAllSettings();
        boolean moved = false;
        for (String key : APP_SETTING_KEYS) {
            if (!settings.containsKey(key) && connection.containsKey(key)) {
                settings.put(key, connection.get(key));
                connection.remove(key);
                moved = true;
            }
        }
        if (moved) {
            LOGGER.info("Migrating app settings {} into {}",
                    APP_SETTING_KEYS, getSettingsFile().getAbsolutePath());
            // Persist the new home first so a mid-migration failure can't lose
            // preferences; only drop the legacy keys once settings.json is written.
            if (writeSettings(settings)) {
                write(connection);
            } else {
                LOGGER.error("Settings write failed; keeping legacy keys in connection.json");
            }
        }
        return settings;
    }

    private static boolean writeSettings(Map<String, Object> data) {
        return writeJsonFile(getSettingsFile(), data, "settings");
    }

    private static Map<String, Object> readJsonFile(File file) {
        if (!file.exists()) {
            return new HashMap<>();
        }
        try (Reader reader = new FileReader(file, StandardCharsets.UTF_8)) {
            Type type = new TypeToken<Map<String, Object>>(){}.getType();
            Map<String, Object> data = new Gson().fromJson(reader, type);
            return data == null ? new HashMap<>() : data;
        } catch (IOException e) {
            LOGGER.error("Failed to load settings from {}", file.getAbsolutePath(), e);
            return new HashMap<>();
        } catch (JsonSyntaxException e) {
            LOGGER.error("Malformed settings in {}", file.getAbsolutePath(), e);
            return new HashMap<>();
        }
    }

    private static Map<String, Object> migrateLegacySettings() {
        File baseDir = getConnectionConfigFile().getParentFile();
        if (baseDir == null || !baseDir.isDirectory()) return null;

        File[] gameDirs = baseDir.listFiles(File::isDirectory);
        if (gameDirs == null) return null;

        Map<String, Map<String, String>> legacyByGame = new LinkedHashMap<>();
        List<File> migratedFiles = new ArrayList<>();

        for (File gameDir : gameDirs) {
            File legacy = new File(gameDir, "connection.json");
            if (!legacy.isFile()) continue;

            Map<String, String> old = readLegacySettings(legacy);
            if (old == null) continue;

            legacyByGame.put(gameDir.getName(), old);
            migratedFiles.add(legacy);
        }
        if (legacyByGame.isEmpty()) return null;

        Map<String, Object> data = readGlobalSettings();
        boolean oldFormat = !data.containsKey(SLOTS_KEY);
        Map<String, String> slots = slotsMap(data);

        for (Map.Entry<String, Map<String, String>> entry : legacyByGame.entrySet()) {
            String slot = entry.getValue().get("slot");
            if (slot != null) {
                slots.putIfAbsent(entry.getKey(), slot);
            }
        }

        if (oldFormat) {
            String currentGame = APClient.loadSavedGameNameStatic();
            Map<String, String> preferred = findIgnoreCase(legacyByGame, currentGame);
            if (preferred == null) {
                preferred = legacyByGame.values().iterator().next();
            }
            copyIfPresent(preferred, data, "host");
            copyIfPresent(preferred, data, "port");
        }
        data.remove("slot");

        if (!write(data)) {
            LOGGER.error("Write failed; preserving legacy connection files");
            return data;
        }
        for (File legacy : migratedFiles) {
            if (legacy.delete()) {
                LOGGER.info("Migrated and removed legacy connection settings {}", legacy.getAbsolutePath());
            }
        }
        LOGGER.info("Migrated legacy per-game connection settings into {}",
                getConnectionConfigFile().getAbsolutePath());
        return data;
    }

    private static Map<String, Object> readGlobalSettings() {
        File file = getConnectionConfigFile();
        if (!file.exists()) return new HashMap<>();

        try (Reader reader = new FileReader(file, StandardCharsets.UTF_8)) {
            Type type = new TypeToken<Map<String, Object>>(){}.getType();
            Map<String, Object> data = new Gson().fromJson(reader, type);
            if (data == null) {
                LOGGER.warn("connection.json is empty in {}", file.getAbsolutePath());
                return new HashMap<>();
            }
            validateConnectionSettings(data);
            return data;
        } catch (IOException e) {
            LOGGER.error("Failed to load connection settings from {}", file.getAbsolutePath(), e);
            return new HashMap<>();
        } catch (JsonSyntaxException e) {
            LOGGER.error("Malformed connection settings in {}", file.getAbsolutePath(), e);
            return new HashMap<>();
        }
    }

    private static void validateConnectionSettings(Map<String, Object> data) {
        Object host = data.get("host");
        if (host != null && String.valueOf(host).isBlank()) {
            data.remove("host");
            LOGGER.error("Ignoring blank 'host' in connection.json");
        }

        Object port = data.get("port");
        if (port != null) {
            String portText = String.valueOf(port).trim();
            int portValue;
            try {
                portValue = Integer.parseInt(portText);
            } catch (NumberFormatException e) {
                portValue = -1;
            }
            if (portValue < 1 || portValue > 65535) {
                data.remove("port");
                LOGGER.error("Ignoring invalid 'port' '{}' in connection.json", port);
            } else {
                data.put("port", portValue);
            }
        }

    }

    private static Map<String, String> findIgnoreCase(Map<String, Map<String, String>> map, String key) {
        for (Map.Entry<String, Map<String, String>> entry : map.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(key)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static void copyIfPresent(Map<String, String> source, Map<String, Object> target, String key) {
        if (source.containsKey(key)) {
            target.put(key, source.get(key));
        }
    }

    private static Map<String, String> readLegacySettings(File file) {
        try (Reader reader = new FileReader(file, StandardCharsets.UTF_8)) {
            Type type = new TypeToken<Map<String, String>>(){}.getType();
            return new Gson().fromJson(reader, type);
        } catch (IOException e) {
            LOGGER.error("Failed to read legacy connection settings from {}", file.getAbsolutePath(), e);
            return null;
        } catch (JsonSyntaxException e) {
            LOGGER.error("Malformed legacy connection settings in {}", file.getAbsolutePath(), e);
            return null;
        }
    }

    private static boolean write(Map<String, Object> data) {
        return writeJsonFile(getConnectionConfigFile(), data, "connection settings");
    }

    private static boolean writeJsonFile(File file, Map<String, Object> data, String label) {
        File parent = file.getParentFile();
        if (parent != null) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        try (Writer writer = new FileWriter(file, StandardCharsets.UTF_8)) {
            new GsonBuilder().setPrettyPrinting().create().toJson(data, writer);
            LOGGER.info("Saved {} to {}", label, file.getAbsolutePath());
            return true;
        } catch (IOException e) {
            LOGGER.error("Failed to save {} to {}", label, file.getAbsolutePath(), e);
            return false;
        }
    }

    static String accountKey(String host, int port) {
        String h = host == null || host.isEmpty() ? "default" : host;
        return h + ":" + port;
    }
}
