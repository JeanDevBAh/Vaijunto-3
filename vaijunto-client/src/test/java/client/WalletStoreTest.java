package client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.GeneralSecurityException;
import java.util.Set;

import org.junit.Test;

public class WalletStoreTest {
    @Test
    public void walletIsEncryptedAndOnlyUnlocksWithItsPassword() throws Exception {
        Path home = Files.createTempDirectory("vaijunto-wallet-test");
        String oldHome = System.getProperty("user.home");
        System.setProperty("user.home", home.toString());
        Path walletDirectory = home.resolve(".vaijunto/wallets");
        try {
            WalletStore.Wallet created = WalletStore.create("alice", "correct-horse".toCharArray());
            WalletStore.Wallet loaded = WalletStore.load("alice", "correct-horse".toCharArray());

            assertEquals(created.publicKey(), loaded.publicKey());
            assertNotNull(loaded.keyPair().getPrivate());
            try {
                WalletStore.load("alice", "wrong-password".toCharArray());
                fail("A carteira não deve ser desbloqueada com uma senha incorreta.");
            } catch (GeneralSecurityException expected) {
                // Expected authentication failure from AES-GCM.
            }

            try (DirectoryStream<Path> files = Files.newDirectoryStream(walletDirectory, "*.wallet")) {
                Path walletFile = files.iterator().next();
                Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(walletFile);
                assertEquals(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), permissions);
            }
        } finally {
            if (oldHome == null) {
                System.clearProperty("user.home");
            } else {
                System.setProperty("user.home", oldHome);
            }
            if (Files.exists(walletDirectory)) {
                try (DirectoryStream<Path> files = Files.newDirectoryStream(walletDirectory)) {
                    for (Path file : files) {
                        Files.deleteIfExists(file);
                    }
                }
                Files.deleteIfExists(walletDirectory);
            }
            Files.deleteIfExists(home.resolve(".vaijunto"));
            Files.deleteIfExists(home);
        }
    }
}
