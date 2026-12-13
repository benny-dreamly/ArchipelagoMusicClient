/*
 * SPDX-License-Identifier: MPL-2.0
 */
package app.util;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class CredentialStoreTest {

    private static final String MAC = "Mac OS X";
    private static final String LINUX = "Linux";
    private static final String WINDOWS = "Windows 11";

    @Test
    void blankAccountsAreIgnored() {
        CredentialStore.store("", "secret");
        CredentialStore.clear("");
        assertNull(CredentialStore.load(""));

        CredentialStore.store(null, "secret");
        CredentialStore.clear(null);
        assertNull(CredentialStore.load(null));
    }

    @Test
    void macStoreUsesKeychainAndKeepsPasswordOffStdin() {
        FakeRunner runner = new FakeRunner();

        CredentialStore.store("example.com:38281", "secret", MAC, runner);

        assertEquals(List.of("security", "add-generic-password",
                "-a", "example.com:38281", "-s", "ArchipelagoMusicClient",
                "-w", "secret", "-U"), runner.command);
        assertNull(runner.stdin);
        assertEquals(1, runner.calls);
    }

    @Test
    void linuxStoreUsesSecretToolAndSendsPasswordOnStdin() {
        FakeRunner runner = new FakeRunner();

        CredentialStore.store("example.com:38281", "secret", LINUX, runner);

        assertEquals(List.of("secret-tool", "store", "--label=ArchipelagoMusicClient",
                "service", "ArchipelagoMusicClient", "account", "example.com:38281"), runner.command);
        assertEquals("secret", runner.stdin);
        assertEquals(1, runner.calls);
    }

    @Test
    void windowsStoreDoesNotPersistAnything() {
        FakeRunner runner = new FakeRunner();

        CredentialStore.store("example.com:38281", "secret", WINDOWS, runner);

        assertNull(runner.command);
        assertEquals(0, runner.calls);
    }

    @Test
    void emptyPasswordClearsTheStoredEntry() {
        FakeRunner runner = new FakeRunner();

        CredentialStore.store("example.com:38281", "", MAC, runner);

        assertEquals(List.of("security", "delete-generic-password",
                "-a", "example.com:38281", "-s", "ArchipelagoMusicClient"), runner.command);
        assertNull(runner.stdin);
    }

    @Test
    void loadReturnsPasswordWithoutTouchingRealWhitespace() {
        FakeRunner runner = new FakeRunner().returning("  pw with spaces  \n");

        String password = CredentialStore.load("example.com:38281", MAC, runner);

        assertEquals("  pw with spaces  ", password);
        assertEquals(List.of("security", "find-generic-password",
                "-a", "example.com:38281", "-s", "ArchipelagoMusicClient", "-w"), runner.command);
    }

    @Test
    void loadReturnsNullWhenTheStoreHasNoEntry() {
        FakeRunner runner = new FakeRunner().failing(1);

        assertNull(CredentialStore.load("example.com:38281", MAC, runner));
        assertNull(CredentialStore.load("example.com:38281", LINUX, runner));
    }

    @Test
    void loadReturnsNullOnWindowsAndBlankAccounts() {
        FakeRunner runner = new FakeRunner().returning("secret");

        assertNull(CredentialStore.load("example.com:38281", WINDOWS, runner));
        assertNull(CredentialStore.load("", MAC, runner));
        assertNull(CredentialStore.load(null, LINUX, runner));
        assertEquals(0, runner.calls);
    }

    @Test
    void clearUsesThePlatformCommand() {
        FakeRunner mac = new FakeRunner();
        CredentialStore.clear("example.com:38281", MAC, mac);
        assertEquals(List.of("security", "delete-generic-password",
                "-a", "example.com:38281", "-s", "ArchipelagoMusicClient"), mac.command);
        assertNull(mac.stdin);

        FakeRunner linux = new FakeRunner();
        CredentialStore.clear("example.com:38281", LINUX, linux);
        assertEquals(List.of("secret-tool", "clear", "service", "ArchipelagoMusicClient",
                "account", "example.com:38281"), linux.command);
    }

    @Test
    void stripTrailingNewline_removesOnlyTheCliLineEnding() {
        assertEquals("pw", CredentialStore.stripTrailingNewline("pw\n"));
        assertEquals("pw", CredentialStore.stripTrailingNewline("pw\r\n"));
        assertEquals(" pw ", CredentialStore.stripTrailingNewline(" pw \n"));
        assertEquals(" p w ", CredentialStore.stripTrailingNewline(" p w "));
    }

    private static final class FakeRunner implements CredentialStore.CommandRunner {

        private List<String> command;
        private String stdin;
        private int calls;
        private int exitCode;
        private String stdout = "";

        FakeRunner returning(String output) {
            this.stdout = output;
            return this;
        }

        FakeRunner failing(int code) {
            this.exitCode = code;
            return this;
        }

        @Override
        public CredentialStore.CommandResult run(List<String> command, String stdin) {
            this.command = command;
            this.stdin = stdin;
            this.calls++;
            return new CredentialStore.CommandResult(exitCode, stdout);
        }
    }
}
