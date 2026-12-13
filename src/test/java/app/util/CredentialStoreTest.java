/*
 * SPDX-License-Identifier: MPL-2.0
 */
package app.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class CredentialStoreTest {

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
    void stripTrailingNewline_removesOnlyTheCliLineEnding() {
        assertEquals("pw", CredentialStore.stripTrailingNewline("pw\n"));
        assertEquals("pw", CredentialStore.stripTrailingNewline("pw\r\n"));
        assertEquals(" pw ", CredentialStore.stripTrailingNewline(" pw \n"));
        assertEquals(" p w ", CredentialStore.stripTrailingNewline(" p w "));
    }
}
