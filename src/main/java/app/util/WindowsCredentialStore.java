/*
 * SPDX-License-Identifier: MPL-2.0
 */
package app.util;

import com.sun.jna.LastErrorException;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.WString;
import com.sun.jna.platform.win32.WinBase.FILETIME;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.win32.StdCallLibrary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;

/**
 * Stores passwords in the Windows Credential Manager through JNA.
 *
 * <p>Only loaded on Windows; the macOS and Linux paths stay in
 * {@link CredentialStore} and use their command line tools instead.
 */
public final class WindowsCredentialStore implements CredentialStore.WindowsBackend {

    private static final Logger LOGGER = LoggerFactory.getLogger(WindowsCredentialStore.class);

    private static final int CRED_TYPE_GENERIC = 1;
    private static final int CRED_PERSIST_LOCAL_MACHINE = 2;
    private static final int ERROR_NOT_FOUND = 1168;

    private static final String TARGET_PREFIX = "ArchipelagoMusicClient/";

    private static volatile WinCred api;

    @Override
    public void store(String account, String password) {
        byte[] bytes = encode(password);
        Memory blob = new Memory(Math.max(1, bytes.length));
        blob.write(0, bytes, 0, bytes.length);
        try {
            Credential credential = new Credential();
            credential.Flags = 0;
            credential.Type = CRED_TYPE_GENERIC;
            credential.TargetName = target(account);
            credential.CredentialBlobSize = bytes.length;
            credential.CredentialBlob = blob;
            credential.Persist = CRED_PERSIST_LOCAL_MACHINE;
            credential.UserName = new WString(account);
            credential.write();
            if (!api().CredWriteW(credential, 0)) {
                LOGGER.warn("Windows Credential Manager rejected the password for {}", account);
            }
        } catch (LastErrorException e) {
            LOGGER.warn("Failed to store password in Windows Credential Manager (error {})",
                    e.getErrorCode(), e);
        } catch (LinkageError e) {
            LOGGER.warn("Windows Credential Manager is unavailable; password not persisted", e);
        } finally {
            blob.clear();
        }
    }

    @Override
    public String load(String account) {
        PointerByReference reference = new PointerByReference();
        try {
            if (!api().CredReadW(target(account), CRED_TYPE_GENERIC, 0, reference)) {
                return null;
            }
            Pointer pointer = reference.getValue();
            if (pointer == null) {
                return null;
            }
            try {
                Credential credential = new Credential(pointer);
                credential.read();
                if (credential.CredentialBlob == null || credential.CredentialBlobSize <= 0) {
                    return null;
                }
                byte[] bytes = credential.CredentialBlob.getByteArray(0, credential.CredentialBlobSize);
                return decode(bytes);
            } finally {
                api().CredFree(pointer);
            }
        } catch (LastErrorException e) {
            if (e.getErrorCode() != ERROR_NOT_FOUND) {
                LOGGER.info("Could not read password from Windows Credential Manager (error {})",
                        e.getErrorCode());
            }
            return null;
        } catch (LinkageError e) {
            LOGGER.warn("Windows Credential Manager is unavailable", e);
            return null;
        }
    }

    @Override
    public void clear(String account) {
        try {
            if (!api().CredDeleteW(target(account), CRED_TYPE_GENERIC, 0)) {
                LOGGER.debug("No stored credential to clear for {}", account);
            }
        } catch (LastErrorException e) {
            LOGGER.debug("Nothing to clear for {} (error {})", account, e.getErrorCode());
        } catch (LinkageError e) {
            LOGGER.warn("Windows Credential Manager is unavailable", e);
        }
    }

    private static WinCred api() {
        WinCred loaded = api;
        if (loaded == null) {
            synchronized (WindowsCredentialStore.class) {
                loaded = api;
                if (loaded == null) {
                    loaded = Native.load("advapi32", WinCred.class);
                    api = loaded;
                }
            }
        }
        return loaded;
    }

    private static WString target(String account) {
        return new WString(TARGET_PREFIX + account);
    }

    static byte[] encode(String password) {
        return password.getBytes(StandardCharsets.UTF_16LE);
    }

    static String decode(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_16LE);
    }

    @SuppressWarnings("checkstyle:MethodName")
    public interface WinCred extends StdCallLibrary {
        boolean CredWriteW(Credential credential, int flags) throws LastErrorException;

        boolean CredReadW(WString targetName, int type, int flags, PointerByReference credential)
                throws LastErrorException;

        boolean CredDeleteW(WString targetName, int type, int flags) throws LastErrorException;

        void CredFree(Pointer buffer);
    }

    @Structure.FieldOrder({"Flags", "Type", "TargetName", "Comment", "LastWritten", "CredentialBlobSize",
            "CredentialBlob", "Persist", "AttributeCount", "Attributes", "TargetAlias", "UserName"})
    public static class Credential extends Structure {

        public int Flags;
        public int Type;
        public WString TargetName;
        public WString Comment;
        public FILETIME LastWritten;
        public int CredentialBlobSize;
        public Pointer CredentialBlob;
        public int Persist;
        public int AttributeCount;
        public Pointer Attributes;
        public WString TargetAlias;
        public WString UserName;

        public Credential() {
        }

        public Credential(Pointer pointer) {
            super(pointer);
        }
    }
}
