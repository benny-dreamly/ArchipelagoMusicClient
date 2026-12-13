/*
 * SPDX-License-Identifier: MPL-2.0
 */
package app.util;

import com.sun.jna.Native;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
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

        CredentialStore.store("example.com:38281", "secret", MAC, runner, new FakeWindowsBackend());

        assertEquals(List.of("security", "add-generic-password",
                "-a", "example.com:38281", "-s", "ArchipelagoMusicClient",
                "-w", "secret", "-U"), runner.command);
        assertNull(runner.stdin);
        assertEquals(1, runner.calls);
    }

    @Test
    void linuxStoreUsesSecretToolAndSendsPasswordOnStdin() {
        FakeRunner runner = new FakeRunner();

        CredentialStore.store("example.com:38281", "secret", LINUX, runner, new FakeWindowsBackend());

        assertEquals(List.of("secret-tool", "store", "--label=ArchipelagoMusicClient",
                "service", "ArchipelagoMusicClient", "account", "example.com:38281"), runner.command);
        assertEquals("secret", runner.stdin);
        assertEquals(1, runner.calls);
    }

    @Test
    void windowsStoreUsesCredentialManager() {
        FakeRunner runner = new FakeRunner();
        FakeWindowsBackend windows = new FakeWindowsBackend();

        CredentialStore.store("example.com:38281", "secret", WINDOWS, runner, windows);

        assertEquals("secret", windows.storedPassword);
        assertEquals(1, windows.stores);
        assertEquals(0, runner.calls);
    }

    @Test
    void emptyPasswordClearsTheStoredEntry() {
        FakeRunner runner = new FakeRunner();

        CredentialStore.store("example.com:38281", "", MAC, runner, new FakeWindowsBackend());

        assertEquals(List.of("security", "delete-generic-password",
                "-a", "example.com:38281", "-s", "ArchipelagoMusicClient"), runner.command);
        assertNull(runner.stdin);
    }

    @Test
    void windowsEmptyPasswordClearsTheStoredEntry() {
        FakeWindowsBackend windows = new FakeWindowsBackend();

        CredentialStore.store("example.com:38281", "", WINDOWS, new FakeRunner(), windows);

        assertEquals(0, windows.stores);
        assertEquals(1, windows.clears);
    }

    @Test
    void loadReturnsPasswordWithoutTouchingRealWhitespace() {
        FakeRunner runner = new FakeRunner().returning("  pw with spaces  \n");

        String password = CredentialStore.load("example.com:38281", MAC, runner, new FakeWindowsBackend());

        assertEquals("  pw with spaces  ", password);
        assertEquals(List.of("security", "find-generic-password",
                "-a", "example.com:38281", "-s", "ArchipelagoMusicClient", "-w"), runner.command);
    }

    @Test
    void windowsLoadReadsCredentialManager() {
        FakeWindowsBackend windows = new FakeWindowsBackend().returning("secret");

        String password = CredentialStore.load("example.com:38281", WINDOWS, new FakeRunner(), windows);

        assertEquals("secret", password);
        assertEquals(1, windows.loads);
    }

    @Test
    void windowsLoadReturnsNullWhenTheStoreHasNoEntry() {
        FakeWindowsBackend windows = new FakeWindowsBackend();

        assertNull(CredentialStore.load("example.com:38281", WINDOWS, new FakeRunner(), windows));
        assertEquals(1, windows.loads);
    }

    @Test
    void loadReturnsNullWhenTheStoreHasNoEntry() {
        FakeRunner runner = new FakeRunner().failing(1);
        FakeWindowsBackend windows = new FakeWindowsBackend();

        assertNull(CredentialStore.load("example.com:38281", MAC, runner, windows));
        assertNull(CredentialStore.load("example.com:38281", LINUX, runner, windows));
    }

    @Test
    void blankAccountsNeverTouchAnyBackend() {
        FakeRunner runner = new FakeRunner().returning("secret");
        FakeWindowsBackend windows = new FakeWindowsBackend().returning("secret");

        assertNull(CredentialStore.load("", MAC, runner, windows));
        assertNull(CredentialStore.load(null, LINUX, runner, windows));
        assertEquals(0, runner.calls);
        assertEquals(0, windows.loads);
    }

    @Test
    void clearUsesThePlatformCommand() {
        FakeRunner mac = new FakeRunner();
        CredentialStore.clear("example.com:38281", MAC, mac, new FakeWindowsBackend());
        assertEquals(List.of("security", "delete-generic-password",
                "-a", "example.com:38281", "-s", "ArchipelagoMusicClient"), mac.command);
        assertNull(mac.stdin);

        FakeRunner linux = new FakeRunner();
        CredentialStore.clear("example.com:38281", LINUX, linux, new FakeWindowsBackend());
        assertEquals(List.of("secret-tool", "clear", "service", "ArchipelagoMusicClient",
                "account", "example.com:38281"), linux.command);
    }

    @Test
    void windowsClearDeletesTheStoredEntry() {
        FakeWindowsBackend windows = new FakeWindowsBackend();

        CredentialStore.clear("example.com:38281", WINDOWS, new FakeRunner(), windows);

        assertEquals(1, windows.clears);
    }

    @Test
    void windowsCredentialStructMatchesTheNativeLayout() {
        int expected = Native.POINTER_SIZE == 8 ? 80 : 52;
        assertEquals(expected, new WindowsCredentialStore.Credential().size());
    }

    @Test
    void windowsCredentialBlobRoundTripsAsUtf16LittleEndian() {
        assertArrayEquals(new byte[]{'h', 0, 'i', 0}, WindowsCredentialStore.encode("hi"));
        assertEquals("pässwörd", WindowsCredentialStore.decode(WindowsCredentialStore.encode("pässwörd")));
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

    private static final class FakeWindowsBackend implements CredentialStore.WindowsBackend {

        private String storedPassword;
        private String password;
        private int stores;
        private int loads;
        private int clears;

        FakeWindowsBackend returning(String value) {
            this.password = value;
            return this;
        }

        @Override
        public void store(String account, String password) {
            this.storedPassword = password;
            this.stores++;
        }

        @Override
        public String load(String account) {
            this.loads++;
            return password;
        }

        @Override
        public void clear(String account) {
            this.clears++;
        }
    }
}
