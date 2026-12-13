/*
 * SPDX-License-Identifier: MPL-2.0
 */
package app.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Stores connection passwords in the operating system's native credential store
 * instead of on disk in plain text.
 *
 * <ul>
 *   <li>macOS: Keychain via the {@code security} CLI</li>
 *   <li>Linux: Secret Service via {@code secret-tool}</li>
 * </ul>
 *
 * <p>Windows has no built-in CLI that can read generic credentials back, so
 * passwords are not persisted there yet. Callers keep working, they just have
 * to re-enter the password on each run.
 */
public final class CredentialStore {

    private static final Logger LOGGER = LoggerFactory.getLogger(CredentialStore.class);

    private static final String SERVICE = "ArchipelagoMusicClient";

    private static final long TIMEOUT_SECONDS = 10;

    private CredentialStore() {
    }

    public static void store(String account, String password) {
        if (account == null || account.isEmpty()) {
            return;
        }
        if (password == null || password.isEmpty()) {
            clear(account);
            return;
        }
        if (isWindows()) {
            LOGGER.warn("Credential storage is not supported on Windows; password not persisted");
            return;
        }
        try {
            boolean stored;
            if (isMac()) {
                stored = run("security", "add-generic-password", "-a", account, "-s", SERVICE,
                        "-w", password, "-U");
            } else {
                stored = runWithStdin(password, "secret-tool", "store", "--label=" + SERVICE,
                        "service", SERVICE, "account", account);
            }
            if (!stored) {
                LOGGER.warn("Credential store rejected the password for {}", account);
            }
        } catch (Exception e) {
            LOGGER.warn("Failed to store password in credential store", e);
        }
    }

    public static String load(String account) {
        if (account == null || account.isEmpty() || isWindows()) {
            return null;
        }
        try {
            String out;
            if (isMac()) {
                out = runOutput("security", "find-generic-password", "-a", account, "-s", SERVICE, "-w");
            } else {
                out = runOutput("secret-tool", "lookup", "service", SERVICE, "account", account);
            }
            return out == null || out.isEmpty() ? null : out;
        } catch (Exception e) {
            LOGGER.info("No password stored for {}", account);
            return null;
        }
    }

    public static void clear(String account) {
        if (account == null || account.isEmpty() || isWindows()) {
            return;
        }
        try {
            if (isMac()) {
                run("security", "delete-generic-password", "-a", account, "-s", SERVICE);
            } else {
                run("secret-tool", "clear", "service", SERVICE, "account", account);
            }
        } catch (Exception e) {
            LOGGER.debug("Nothing to clear for {}", account, e);
        }
    }

    private static boolean isMac() {
        return os().contains("mac");
    }

    private static boolean isWindows() {
        return os().contains("win");
    }

    private static String os() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
    }

    private static boolean run(String... cmd) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(cmd).inheritIO().start();
        if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            return false;
        }
        return p.exitValue() == 0;
    }

    private static boolean runWithStdin(String input, String... cmd) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(cmd).start();
        try (OutputStream os = p.getOutputStream()) {
            os.write(input.getBytes(StandardCharsets.UTF_8));
        }
        if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            return false;
        }
        return p.exitValue() == 0;
    }

    private static String runOutput(String... cmd) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(cmd).start();
        if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            return null;
        }
        if (p.exitValue() != 0) {
            return null;
        }
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return stripTrailingNewline(out);
    }

    /** Drops the trailing line ending the CLIs add, without touching real whitespace. */
    static String stripTrailingNewline(String value) {
        if (value.endsWith("\r\n")) {
            return value.substring(0, value.length() - 2);
        }
        if (value.endsWith("\n")) {
            return value.substring(0, value.length() - 1);
        }
        return value;
    }
}
