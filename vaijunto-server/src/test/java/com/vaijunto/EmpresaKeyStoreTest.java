package com.vaijunto;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import crypto.CriptoUtil;
import crypto.EmpresaKeyStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.KeyPair;
import java.util.Set;
import org.junit.Test;

public class EmpresaKeyStoreTest {
    @Test
    public void carregaChaveAleatoriaLocalEExigeRosterDePeersRestrito() throws Exception {
        Path directory = Files.createTempDirectory("company-keystore-test");
        KeyPair empresaA = CriptoUtil.gerarParDeChaves();
        KeyPair empresaB = CriptoUtil.gerarParDeChaves();
        String empresaAPublica = CriptoUtil.chaveParaString(empresaA.getPublic());
        String empresaBPublica = CriptoUtil.chaveParaString(empresaB.getPublic());
        Path privatePath = directory.resolve("company-private.pk8");

        Files.writeString(privatePath, CriptoUtil.chaveParaString(empresaA.getPrivate()));
        Files.setPosixFilePermissions(privatePath, Set.of(
                PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        Files.writeString(directory.resolve("company-public.x509"), empresaAPublica);
        Files.writeString(directory.resolve("consortium-public-keys.properties"),
                "EMPRESA_A=" + empresaAPublica + "\nEMPRESA_B=" + empresaBPublica + "\n");

        EmpresaKeyStore.Identity identity = EmpresaKeyStore.load(
                directory.toString(), "EMPRESA_A", Set.of("EMPRESA_B"));
        assertEquals(empresaA.getPrivate(), identity.privateKey());
        assertEquals(empresaB.getPublic(), identity.publicKeys().get("EMPRESA_B"));

        assertThrows(java.io.IOException.class, () -> EmpresaKeyStore.load(
                directory.toString(), "EMPRESA_A", Set.of("EMPRESA_C")));

        Files.deleteIfExists(privatePath);
        Files.deleteIfExists(directory.resolve("company-public.x509"));
        Files.deleteIfExists(directory.resolve("consortium-public-keys.properties"));
        Files.deleteIfExists(directory);
    }
}
