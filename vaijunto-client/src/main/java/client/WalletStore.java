package client;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.EnumSet;
import java.util.Set;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/** Stores a client-owned signing key encrypted with the user's account password. */
public final class WalletStore {
    private static final int MAGIC = 0x564A5731;
    private static final int SALT_SIZE = 16;
    private static final int IV_SIZE = 12;
    private static final int PBKDF2_ITERATIONS = 210_000;
    private static final Path WALLET_DIRECTORY =
            Path.of(System.getProperty("user.home"), ".vaijunto", "wallets");

    private WalletStore() {}

    public record Wallet(KeyPair keyPair, String publicKey) {}

    public static Wallet create(String login, char[] password) throws IOException, GeneralSecurityException {
        Wallet wallet = generate();
        store(login, password, wallet);
        return wallet;
    }

    public static Wallet generate() throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair pair = generator.generateKeyPair();
        return new Wallet(pair, Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()));
    }

    public static void store(String login, char[] password, Wallet wallet)
            throws IOException, GeneralSecurityException {
        validateCredentials(login, password);
        if (wallet == null || wallet.keyPair() == null) {
            throw new IllegalArgumentException("Carteira inválida.");
        }
        storeWallet(login, password, wallet);
    }

    public static Wallet load(String login, char[] password) throws IOException, GeneralSecurityException {
        validateCredentials(login, password);
        Path path = walletPath(login);
        byte[] file = Files.readAllBytes(path);
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(file))) {
            if (input.readInt() != MAGIC) {
                throw new IOException("Formato de carteira inválido.");
            }
            byte[] salt = input.readNBytes(SALT_SIZE);
            byte[] iv = input.readNBytes(IV_SIZE);
            byte[] ciphertext = input.readAllBytes();
            if (salt.length != SALT_SIZE || iv.length != IV_SIZE || ciphertext.length == 0) {
                throw new IOException("Arquivo de carteira incompleto.");
            }

            byte[] plaintext;
            try {
                plaintext = crypt(Cipher.DECRYPT_MODE, password, salt, iv, ciphertext);
            } catch (AEADBadTagException e) {
                throw new GeneralSecurityException("Senha incorreta ou carteira adulterada.", e);
            }
            String[] keys = new String(plaintext, StandardCharsets.UTF_8).split("\\n", 2);
            if (keys.length != 2) {
                throw new IOException("Conteúdo de carteira inválido.");
            }
            KeyFactory factory = KeyFactory.getInstance("EC");
            KeyPair pair = new KeyPair(
                    factory.generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(keys[0]))),
                    factory.generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(keys[1]))));
            return new Wallet(pair, keys[0]);
        }
    }

    public static void delete(String login) throws IOException, GeneralSecurityException {
        Files.deleteIfExists(walletPath(login));
    }

    public static String sign(String data, PrivateKey privateKey) throws GeneralSecurityException {
        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(privateKey);
        signer.update(data.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(signer.sign());
    }

    private static void storeWallet(String login, char[] password, Wallet wallet)
            throws IOException, GeneralSecurityException {
        Files.createDirectories(WALLET_DIRECTORY);
        setPermissions(WALLET_DIRECTORY.getParent(), EnumSet.of(
                PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE));
        setPermissions(WALLET_DIRECTORY, EnumSet.of(
                PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE));

        byte[] salt = new byte[SALT_SIZE];
        byte[] iv = new byte[IV_SIZE];
        java.security.SecureRandom random = new java.security.SecureRandom();
        random.nextBytes(salt);
        random.nextBytes(iv);
        String plaintext = wallet.publicKey() + "\n"
                + Base64.getEncoder().encodeToString(wallet.keyPair().getPrivate().getEncoded());
        byte[] ciphertext = crypt(Cipher.ENCRYPT_MODE, password, salt, iv,
                plaintext.getBytes(StandardCharsets.UTF_8));

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream output = new DataOutputStream(bytes)) {
            output.writeInt(MAGIC);
            output.write(salt);
            output.write(iv);
            output.write(ciphertext);
        }

        Path destination = walletPath(login);
        Path temporary = Files.createTempFile(WALLET_DIRECTORY, ".wallet-", ".tmp");
        try {
            setPermissions(temporary, EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
            Files.write(temporary, bytes.toByteArray());
            Files.move(temporary, destination);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static byte[] crypt(int mode, char[] password, byte[] salt, byte[] iv, byte[] input)
            throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(password, salt, PBKDF2_ITERATIONS, 256);
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            byte[] keyBytes = factory.generateSecret(spec).getEncoded();
            SecretKey key = new SecretKeySpec(keyBytes, "AES");
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(128, iv));
            return cipher.doFinal(input);
        } finally {
            spec.clearPassword();
        }
    }

    private static Path walletPath(String login) throws GeneralSecurityException {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(login.getBytes(StandardCharsets.UTF_8));
        return WALLET_DIRECTORY.resolve(Base64.getUrlEncoder().withoutPadding().encodeToString(digest) + ".wallet");
    }

    private static void validateCredentials(String login, char[] password) {
        if (login == null || login.isBlank() || password == null || password.length == 0) {
            throw new IllegalArgumentException("Login e senha são obrigatórios para acessar a carteira.");
        }
    }

    private static void setPermissions(Path path, Set<PosixFilePermission> permissions) throws IOException {
        try {
            Files.setPosixFilePermissions(path, permissions);
        } catch (UnsupportedOperationException ignored) {
            boolean readable = path.toFile().setReadable(false, false)
                    && path.toFile().setReadable(true, true);
            boolean writable = path.toFile().setWritable(false, false)
                    && path.toFile().setWritable(true, true);
            boolean executable = !Files.isDirectory(path)
                    || (path.toFile().setExecutable(false, false)
                    && path.toFile().setExecutable(true, true));
            if (!readable || !writable || !executable) {
                throw new IOException("Não foi possível restringir as permissões da carteira.");
            }
        }
    }
}
