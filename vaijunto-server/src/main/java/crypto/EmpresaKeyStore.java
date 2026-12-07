package crypto;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/** Loads a node's private consensus key and its explicitly provisioned public-key roster. */
public final class EmpresaKeyStore {
    private EmpresaKeyStore() {}

    public record Identity(PrivateKey privateKey, Map<String, PublicKey> publicKeys) {}

    public static Identity load(String dataDir, String empresaId, Set<String> peerIds) throws IOException {
        Path directory = Path.of(dataDir);
        Path privatePath = directory.resolve("company-private.pk8");
        Path publicPath = directory.resolve("company-public.x509");
        Path rosterPath = directory.resolve("consortium-public-keys.properties");
        if (!Files.isRegularFile(privatePath) || !Files.isRegularFile(publicPath)
                || !Files.isRegularFile(rosterPath)) {
            throw new IOException("Identidade do nó não provisionada em " + directory
                    + ". Execute o provisionamento de chaves do consórcio antes de iniciar.");
        }
        validarPermissaoChavePrivada(privatePath);

        String privateBase64 = Files.readString(privatePath).trim();
        String localPublicBase64 = Files.readString(publicPath).trim();
        PrivateKey privateKey = CriptoUtil.stringParaChavePrivada(privateBase64);
        PublicKey localPublicKey = CriptoUtil.stringParaChavePublica(localPublicBase64);
        String identityProof = "VAIJUNTO-CONSENSUS-KEY|" + empresaId;
        if (!CriptoUtil.verificarAssnatura(identityProof,
                CriptoUtil.assinar(identityProof, privateKey), localPublicKey)) {
            throw new IOException("A chave privada e a chave pública local não formam um par: " + directory);
        }

        Properties roster = new Properties();
        try (Reader reader = Files.newBufferedReader(rosterPath)) {
            roster.load(reader);
        }
        Map<String, PublicKey> publicKeys = new HashMap<>();
        for (String id : roster.stringPropertyNames()) {
            try {
                publicKeys.put(id, CriptoUtil.stringParaChavePublica(roster.getProperty(id).trim()));
            } catch (RuntimeException e) {
                throw new IOException("Chave pública inválida para " + id + " em " + rosterPath, e);
            }
        }
        if (!localPublicBase64.equals(roster.getProperty(empresaId))
                || !publicKeys.containsKey(empresaId)
                || !publicKeys.keySet().containsAll(peerIds)) {
            throw new IOException("Roster de chaves incompleto ou divergente para " + empresaId
                    + "; esperado nó local e peers: " + peerIds);
        }
        return new Identity(privateKey, Map.copyOf(publicKeys));
    }

    private static void validarPermissaoChavePrivada(Path path) throws IOException {
        try {
            Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(path);
            if (permissions.contains(PosixFilePermission.GROUP_READ)
                    || permissions.contains(PosixFilePermission.GROUP_WRITE)
                    || permissions.contains(PosixFilePermission.GROUP_EXECUTE)
                    || permissions.contains(PosixFilePermission.OTHERS_READ)
                    || permissions.contains(PosixFilePermission.OTHERS_WRITE)
                    || permissions.contains(PosixFilePermission.OTHERS_EXECUTE)) {
                throw new IOException("A chave privada do nó deve ter permissões restritas (0600): " + path);
            }
        } catch (UnsupportedOperationException ignored) {
            throw new IOException("Não é possível verificar permissões restritas da chave privada neste sistema: "
                    + path, ignored);
        }
    }
}
