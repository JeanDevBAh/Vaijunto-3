package crypto;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

public final class Senhas {
    private static final int ITERACOES = 210_000;
    private static final int TAMANHO_BITS = 256;
    private static final SecureRandom RANDOM = new SecureRandom();

    private Senhas() {
    }

    public static String criarHash(String senha) {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        byte[] hash = derivar(senha, salt, ITERACOES);
        return ITERACOES + ":" + Base64.getEncoder().encodeToString(salt)
                + ":" + Base64.getEncoder().encodeToString(hash);
    }

    public static boolean verificar(String senha, String registro) {
        if (senha == null || registro == null) {
            return false;
        }
        try {
            String[] partes = registro.split(":", -1);
            if (partes.length != 3) {
                throw new IllegalArgumentException("Formato de hash inválido");
            }
            int iteracoes = Integer.parseInt(partes[0]);
            if (iteracoes < 1 || iteracoes > 1_000_000) {
                throw new IllegalArgumentException("Número de iterações inválido");
            }
            byte[] salt = Base64.getDecoder().decode(partes[1]);
            byte[] esperado = Base64.getDecoder().decode(partes[2]);
            if (salt.length != 16 || esperado.length != TAMANHO_BITS / 8) {
                throw new IllegalArgumentException("Tamanho de hash inválido");
            }
            return MessageDigest.isEqual(esperado, derivar(senha, salt, iteracoes));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Registro de senha inválido", e);
        }
    }

    private static byte[] derivar(String senha, byte[] salt, int iteracoes) {
        PBEKeySpec spec = new PBEKeySpec(senha.toCharArray(), salt, iteracoes, TAMANHO_BITS);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Falha ao derivar hash da senha", e);
        } finally {
            spec.clearPassword();
        }
    }
}
