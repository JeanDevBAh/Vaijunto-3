package blockchain;

import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.List;

import crypto.CriptoUtil;

public class Bloco {
    
    private int indice;
    private long timestamp;
    private List<Transacao> transacoes;
    private String hashAnterior;
    private String empresaPropositora; //ID ou chabe publica da empresa que criou
    private String assinaturaPropositora; 
    private String hashAtual;
    private List<VotoBloco> votosQuorum = new ArrayList<>();

    public Bloco(int indice, List<Transacao> transacoes, String hashAnterior, String empresaPropositora) {
        this.indice = indice;
        this.timestamp = (indice == 0) ? 0L : System.currentTimeMillis(); // Bloco 0 determinístico
        this.transacoes = transacoes != null ? transacoes : new ArrayList<>();
        this.hashAnterior = hashAnterior;
        this.empresaPropositora = empresaPropositora;
        this.hashAtual = calcularHash();
    }

    public String calcularHash(){
        StringBuilder sbTransacoes = new StringBuilder();
        for(Transacao tx : transacoes){
            sbTransacoes.append(tx.getDadosParaAssinatura()).append(tx.getAssinatura());
        }
        String conteudo = indice + "|" + timestamp + "|" + sbTransacoes + "|" + hashAnterior + "|" + empresaPropositora;
        return CriptoUtil.aplicarSha256(conteudo);
    }

    public void assinarBloco(PrivateKey chavePrivadaEmpresa){
        this.hashAtual = calcularHash();
        this.assinaturaPropositora = CriptoUtil.assinar(this.hashAtual, chavePrivadaEmpresa);
    }

    public boolean isAssinaturaBlocoValida(PublicKey chavePublicaEmpresa){
        if(assinaturaPropositora == null) return false;
        return CriptoUtil.verificarAssnatura(this.hashAtual, assinaturaPropositora, chavePublicaEmpresa);
    }

    public void definirVotosQuorum(List<VotoBloco> votos) {
        this.votosQuorum = votos == null ? new ArrayList<>() : new ArrayList<>(votos);
    }

    //GETTERS
    public int getIndice() {
        return indice;
    }
    public long getTimestamp() {
        return timestamp;
    }
    public List<Transacao> getTransacoes() {
        return transacoes;
    }
    public String getHashAnterior() {
        return hashAnterior;
    }
    public String getEmpresaPropositora() {
        return empresaPropositora;
    }
    public String getAssinaturaPropositora() {
        return assinaturaPropositora;
    }
    public String getHashAtual() {
        return hashAtual;
    }
    public List<VotoBloco> getVotosQuorum() {
        return votosQuorum == null ? new ArrayList<>() : new ArrayList<>(votosQuorum);
    }
}
