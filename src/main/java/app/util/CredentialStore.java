/*
 * SPDX-License-Identifier: MPL-2.0
 */
package app.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Stores connection passwords in the operating system's native credential store
 * instead of on disk in plain text.
 *
 * <ul>
 *   <li>macOS: Keychain via the {@code security} CLI</li>
 *   <li>Linux: Secret Service via {@code secret-tool}</li>
 *   <li>Windows: Credential Manager via JNA ({@link WindowsCredentialStore})</li>
 * </ul>
 */
public final class CredentialStore {

    private static final Logger LOGGER = LoggerFactory.getLogger(CredentialStore.class);

    private static final String SERVICE = "ArchipelagoMusicClient";

    private static final long TIMEOUT_SECONDS = 10;

    private CredentialStore() {
    }

    public static void store(String account, String password) {
        String osName = os();
        store(account, password, osName, CredentialStore::execute,
                isWindows(osName) ? new WindowsCredentialStore() : null);
    }

    public static String load(String account) {
        String osName = os();
        return load(account, osName, CredentialStore::execute,
                isWindows(osName) ? new WindowsCredentialStore() : null);
    }

    public static void clear(String account) {
        String osName = os();
        clear(account, osName, CredentialStore::execute,
                isWindows(osName) ? new WindowsCredentialStore() : null);
    }

    static void store(String account, String password, String osName, CommandRunner runner,
            WindowsBackend windows) {
        if (account == null || account.isEmpty()) {
            return;
        }
        if (password == null || password.isEmpty()) {
            clear(account, osName, runner, windows);
            return;
        }
        if (isWindows(osName)) {
            try {
                windows.store(account, password);
            } catch (Exception | LinkageError e) {
                LOGGER.warn("Failed to store password in the Windows credential store", e);
            }
            return;
        }
        try {
            String stdin = isMac(osName) ? null : password;
            CommandResult result = runner.run(storeCommand(osName, account, password), stdin);
            if (result.exitCode() != 0) {
                LOGGER.warn("Credential store rejected the password for {}", account);
            }
        } catch (Exception e) {
            LOGGER.warn("Failed to store password in credential store", e);
        }
    }

    static String load(String account, String osName, CommandRunner runner, WindowsBackend windows) {
        if (account == null || account.isEmpty()) {
            return null;
        }
        if (isWindows(osName)) {
            try {
                return windows.load(account);
            } catch (Exception | LinkageError e) {
                LOGGER.warn("Failed to read password from the Windows credential store", e);
                return null;
            }
        }
        try {
            CommandResult result = runner.run(loadCommand(osName, account), null);
            if (result.exitCode() != 0) {
                return null;
            }
            String out = stripTrailingNewline(result.stdout() == null ? "" : result.stdout());
            return out.isEmpty() ? null : out;
        } catch (Exception e) {
            LOGGER.info("No password stored for {}", account);
            return null;
        }
    }

    static void clear(String account, String osName, CommandRunner runner, WindowsBackend windows) {
        if (account == null || account.isEmpty()) {
            return;
        }
        if (isWindows(osName)) {
            try {
                windows.clear(account);
            } catch (Exception | LinkageError e) {
                LOGGER.debug("Failed to clear the Windows credential store", e);
            }
            return;
        }
        try {
            runner.run(clearCommand(osName, account), null);
        } catch (Exception e) {
            LOGGER.debug("Nothing to clear for {}", account, e);
        }
    }

    static List<String> storeCommand(String osName, String account, String password) {
        if (isMac(osName)) {
            return List.of("security", "add-generic-password", "-a", account, "-s", SERVICE,
                    "-w", password, "-U");
        }
        return List.of("secret-tool", "store", "--label=" + SERVICE,
                "service", SERVICE, "account", account);
    }

    static List<String> loadCommand(String osName, String account) {
        if (isMac(osName)) {
            return List.of("security", "find-generic-password", "-a", account, "-s", SERVICE, "-w");
        }
        return List.of("secret-tool", "lookup", "service", SERVICE, "account", account);
    }

    static List<String> clearCommand(String osName, String account) {
        if (isMac(osName)) {
            return List.of("security", "delete-generic-password", "-a", account, "-s", SERVICE);
        }
        return List.of("secret-tool", "clear", "service", SERVICE, "account", account);
    }

    private static boolean isMac(String osName) {
        return osName.toLowerCase(Locale.ROOT).contains("mac");
    }

    private static boolean isWindows(String osName) {
        return osName.toLowerCase(Locale.ROOT).contains("win");
    }

    private static String os() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
    }

    private static CommandResult execute(List<String> command, String stdin)
            throws IOException, InterruptedException {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        try (OutputStream input = process.getOutputStream()) {
            if (stdin != null) {
                input.write(stdin.getBytes(StandardCharsets.UTF_8));
            }
        }
        if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            return new CommandResult(-1, "");
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new CommandResult(process.exitValue(), output);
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

    /** Injectable seam so Windows dispatch can be tested without a real Credential Manager. */
    interface WindowsBackend {
        void store(String account, String password);

        String load(String account);

        void clear(String account);
    }

    @FunctionalInterface
    interface CommandRunner {
        CommandResult run(List<String> command, String stdin) throws IOException, InterruptedException;
    }

    record CommandResult(int exitCode, String stdout) {
    }
}
