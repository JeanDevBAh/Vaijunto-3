package blockchain;

import java.security.PrivateKey;
import java.security.PublicKey;

import crypto.CriptoUtil;

public class VotoBloco {
    private String empresaId;
    private String hashBloco;
    private String assinatura;

    public VotoBloco() {
    }

    private VotoBloco(String empresaId, String hashBloco, String assinatura) {
        this.empresaId = empresaId;
        this.hashBloco = hashBloco;
        this.assinatura = assinatura;
    }

    public static VotoBloco assinar(String empresaId, String hashBloco, PrivateKey chavePrivada) {
        String dados = dadosAssinatura(empresaId, hashBloco);
        return new VotoBloco(empresaId, hashBloco, CriptoUtil.assinar(dados, chavePrivada));
    }

    public boolean validar(PublicKey chavePublica, String hashEsperado) {
        return empresaId != null && !empresaId.isBlank()
                && hashBloco != null && hashBloco.equals(hashEsperado)
                && assinatura != null && !assinatura.isBlank()
                && CriptoUtil.verificarAssnatura(
                        dadosAssinatura(empresaId, hashBloco), assinatura, chavePublica);
    }

    private static String dadosAssinatura(String empresaId, String hashBloco) {
        return empresaId + "|" + hashBloco;
    }

    public String getEmpresaId() {
        return empresaId;
    }

    public String getHashBloco() {
        return hashBloco;
    }

    public String getAssinatura() {
        return assinatura;
    }
}
