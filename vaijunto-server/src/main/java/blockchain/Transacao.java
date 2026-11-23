package blockchain;

import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import crypto.CriptoUtil;

public class Transacao {
    private String id;
    private TipoTransacao tipo;
    private String remetente; //chave publica de que, originou
    private Map<String, Double> destinatarios; // Chave publica -> valor
    private String idItinerario;
    private Integer nota; //usado em AVALIAÇÂO de 1 a 5
    private String descricao; //comentario da avaliação
    private long timestamp;
    private Long inicioViagemEm;
    private String assinatura;

    public Transacao(TipoTransacao tipo, String remetente, Map<String, Double> destinatarios,
                     String idItinerario, Integer nota, String descricao) {
        this.id = UUID.randomUUID().toString();
        this.tipo = tipo;
        this.remetente = remetente;
        this.destinatarios = destinatarios != null ? destinatarios : new HashMap<>();
        this.idItinerario = idItinerario;
        this.nota = nota;
        this.descricao = descricao;
        this.timestamp = System.currentTimeMillis();
    }


    public String getDadosParaAssinatura(){
        String dados = id + "|" + tipo + "|" + remetente + "|" + destinatarios.toString() + "|"
                + idItinerario + "|" + nota + "|" + descricao + "|" + timestamp;
        return inicioViagemEm == null ? dados : dados + "|" + inicioViagemEm;
    }

    public void assinarTransacao(PrivateKey chavePrivada){
        this.assinatura = CriptoUtil.assinar(getDadosParaAssinatura(), chavePrivada);
    }

    public boolean isAssinaturaValida(){
        if (id == null || id.isBlank() || tipo == null || remetente == null || remetente.isBlank()
                || destinatarios == null || assinatura == null || assinatura.isBlank()) {
            return false;
        }
        try {
            PublicKey pubKey = CriptoUtil.stringParaChavePublica(remetente);
            return CriptoUtil.verificarAssnatura(getDadosParaAssinatura(), assinatura, pubKey);
        } catch (RuntimeException e) {
            return false;
        }
    }

//GETTERS
    public String getId() {
        return id;
    }
    public TipoTransacao getTipo() {
        return tipo;
    }
    public String getRemetente() {
        return remetente;
    }
    public Map<String, Double> getDestinatarios() {
        return destinatarios;
    }
    public String getIdItinerario() {
        return idItinerario;
    }
    public Integer getNota() {
        return nota;
    }
    public String getDescricao() {
        return descricao;
    }
    public long getTimestamp() {
        return timestamp;
    }
    public String getAssinatura() {
        return assinatura;
    }

    public void setInicioViagemEm(Long inicioViagemEm) {
        this.inicioViagemEm = inicioViagemEm;
    }

    public Long getInicioViagemEm() {
        return inicioViagemEm;
    }
}
