package blockchain;

import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.TreeMap;
import java.util.UUID;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import crypto.CriptoUtil;

public class Transacao {
    public static final String EMISSAO_INICIAL_SIMULADA = "SIMULACAO_INICIAL_V1";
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
    private String dadosAutorizacao;
    private String nonce;
    private String chavePublicaAutorizador;
    private String assinaturaAutorizacao;
    private String empresaRecebedora;
    private String assinaturaEmpresa;
    private Map<String, Map<String, Double>> rateioPorEmpresa;
    private List<String> trechosAutorizados;
    private List<Lancamento> lancamentos;
    private String politicaEmissao;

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
        if (inicioViagemEm != null) {
            dados += "|" + inicioViagemEm;
        }
        if (assinaturaAutorizacao != null) {
            dados += "|" + codificar(chavePublicaAutorizador) + "|" + codificar(dadosAutorizacao)
                    + "|" + codificar(assinaturaAutorizacao) + "|" + codificar(nonce);
        }
        if (empresaRecebedora != null) {
            dados += "|" + codificar(empresaRecebedora) + "|"
                    + (assinaturaEmpresa == null ? "" : codificar(assinaturaEmpresa));
        }
        if (rateioPorEmpresa != null) {
            dados += "|" + codificar(canonicalMapAninhado(rateioPorEmpresa));
        }
        if (lancamentos != null) {
            dados += "|" + codificar(lancamentos.toString());
        }
        if (politicaEmissao != null) {
            dados += "|" + codificar(politicaEmissao);
        }
        return dados;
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
            if (assinaturaAutorizacao != null) {
                if (tipo != TipoTransacao.DEPOSITO || empresaRecebedora != null || assinaturaEmpresa != null) {
                    return false;
                }
                PublicKey chaveAutorizador = CriptoUtil.stringParaChavePublica(chavePublicaAutorizador);
                return CriptoUtil.verificarAssnatura(
                            getDadosParaAssinatura(), assinatura, pubKey)
                        && CriptoUtil.verificarAssnatura(
                            dadosAutorizacao, assinaturaAutorizacao, chaveAutorizador)
                        && autorizacaoCompativel();
            }
            if (dadosAutorizacao != null) {
                return CriptoUtil.verificarAssnatura(dadosAutorizacao, assinatura, pubKey)
                        && autorizacaoCompativel() && assinaturaEmpresaValida();
            }
            return empresaRecebedora == null && assinaturaEmpresa == null
                    && CriptoUtil.verificarAssnatura(getDadosParaAssinatura(), assinatura, pubKey);
        } catch (RuntimeException e) {
            return false;
        }
    }

    public void assinarOperacao(String dadosAutorizacao, String assinatura, String nonce) {
        this.dadosAutorizacao = dadosAutorizacao;
        this.assinatura = assinatura;
        this.nonce = nonce;
        this.id = nonce;
    }

    public void adicionarAutorizacaoUsuario(
            String chavePublica, String dadosAutorizacao, String assinatura, String nonce) {
        this.chavePublicaAutorizador = chavePublica;
        this.dadosAutorizacao = dadosAutorizacao;
        this.assinaturaAutorizacao = assinatura;
        this.nonce = nonce;
        this.id = nonce;
    }

    public void autorizarEmpresa(String empresa, PrivateKey chavePrivada) {
        this.empresaRecebedora = empresa;
        this.assinaturaEmpresa = CriptoUtil.assinar(dadosAutorizacao + "|" + assinatura, chavePrivada);
    }

    private boolean assinaturaEmpresaValida() {
        if (tipo != TipoTransacao.ESCROW_LOCK) {
            return assinaturaEmpresa == null;
        }
        if (empresaRecebedora == null) {
            return assinaturaEmpresa == null;
        }
        return assinaturaEmpresa != null && CriptoUtil.verificarAssnatura(
                dadosAutorizacao + "|" + assinatura, assinaturaEmpresa,
                CriptoUtil.stringParaChavePublica(empresaRecebedora));
    }

    private boolean autorizacaoCompativel() {
        String[] campos = dadosAutorizacao.split("\\|", -1);
        if ((campos.length != 21 && campos.length != 22 && campos.length != 23 && campos.length != 25)
                || nonce == null || !nonce.equals(decodificar(campos[1]))) {
            return false;
        }
        String acao = decodificar(campos[0]);
        return switch (tipo) {
            case DEPOSITO -> assinaturaAutorizacao != null
                    && "DEPOSITAR".equals(acao)
                    && chavePublicaAutorizador != null
                    && chavePublicaAutorizador.equals(destinatarios.keySet().stream().findFirst().orElse(null))
                    && destinatarios.size() == 1
                    && decodificar(campos[13]) != null
                    && Double.compare(destinatarios.values().iterator().next(),
                            Double.parseDouble(decodificar(campos[13]))) == 0;
            case ESCROW_LOCK -> "RESERVAR".equals(acao)
                    && nonce.equals(idItinerario)
                    && inicioViagemEm != null
                    && inicioViagemEm.equals(Long.valueOf(decodificar(campos[20])))
                    && canonicalMap(destinatarios).equals(decodificar(campos[19]))
                    && (empresaRecebedora == null ? campos.length == 21
                            : (campos.length == 22 || campos.length == 23 || campos.length == 25)
                                    && empresaRecebedora.equals(decodificar(campos[21])))
                    && (rateioPorEmpresa == null ? campos.length < 23
                            : campos.length >= 23
                                    && canonicalMapAninhado(rateioPorEmpresa).equals(decodificar(campos[22])))
                    && (trechosAutorizados == null ? campos.length != 25
                            : campos.length == 25 && !trechosAutorizados.isEmpty()
                                    && trechosAutorizados.stream().allMatch(s -> s != null && !s.isBlank())
                                    && trechosAutorizados.equals(trechosAutorizados.stream().sorted().distinct().toList())
                                    && network.DTORequest.canonicoTrechos(trechosAutorizados).equals(decodificar(campos[23]))
                                    && decodificar(campos[24]) != null);
            case ESCROW_RELEASE -> "CONCLUIR_VIAGEM".equals(acao)
                    && idItinerario.equals(decodificar(campos[14]));
            case CANCELAMENTO -> "CANCELAR_RESERVA".equals(acao)
                    && idItinerario.equals(decodificar(campos[10]));
            case AVALIACAO -> "AVALIAR".equals(acao)
                    && idItinerario.equals(decodificar(campos[14]))
                    && destinatarios.size() == 1
                    && destinatarios.containsKey(decodificar(campos[15]))
                    && nota != null && nota.toString().equals(decodificar(campos[16]))
                    && descricao.equals(decodificar(campos[17]));
            case OCORRENCIA -> "OCORRENCIA".equals(acao)
                    && idItinerario.equals(decodificar(campos[14]))
                    && destinatarios.size() == 1
                    && destinatarios.containsKey(decodificar(campos[15]))
                    && descricao.equals(decodificar(campos[17]));
            default -> false;
        };
    }

    private static String decodificar(String valor) {
        if (valor == null || valor.isEmpty()) {
            return null;
        }
        return new String(Base64.getUrlDecoder().decode(valor), StandardCharsets.UTF_8);
    }

    private static String codificar(String valor) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(valor.getBytes(StandardCharsets.UTF_8));
    }

    private static String canonicalMap(Map<String, Double> valores) {
        return new TreeMap<>(valores).toString();
    }

    private static String canonicalMapAninhado(Map<String, Map<String, Double>> valores) {
        Map<String, Map<String, Double>> ordenado = new TreeMap<>();
        valores.forEach((empresa, rateio) -> ordenado.put(empresa, new TreeMap<>(rateio)));
        return ordenado.toString();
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
    public String getDadosAutorizacao() { return dadosAutorizacao; }
    public String getNonce() { return nonce; }
    public String getChavePublicaAutorizador() { return chavePublicaAutorizador; }
    public String getAssinaturaAutorizacao() { return assinaturaAutorizacao; }
    public String getPoliticaEmissao() { return politicaEmissao; }
    public void setPoliticaEmissao(String politicaEmissao) { this.politicaEmissao = politicaEmissao; }
    public String getEmpresaRecebedora() { return empresaRecebedora; }
    public String getAssinaturaEmpresa() { return assinaturaEmpresa; }
    public Map<String, Map<String, Double>> getRateioPorEmpresa() { return rateioPorEmpresa; }
    public void setRateioPorEmpresa(Map<String, Map<String, Double>> rateioPorEmpresa) {
        this.rateioPorEmpresa = rateioPorEmpresa;
    }
    public List<String> getTrechosAutorizados() { return trechosAutorizados; }
    public void setTrechosAutorizados(List<String> trechosAutorizados) {
        this.trechosAutorizados = trechosAutorizados == null ? null : List.copyOf(trechosAutorizados);
    }

    public boolean autorizaPreparacao(String empresaId, String login, List<String> trechosLocais) {
        if (tipo != TipoTransacao.ESCROW_LOCK || dadosAutorizacao == null || trechosAutorizados == null
                || empresaId == null || login == null || trechosLocais == null) return false;
        String[] campos = dadosAutorizacao.split("\\|", -1);
        if (campos.length != 25 || !java.util.Objects.equals(
                network.DTORequest.hashLoginReserva(nonce, login), decodificar(campos[24]))) return false;
        List<String> esperados = trechosAutorizados.stream()
                .filter(id -> id.startsWith(empresaId + ":")).toList();
        return !esperados.isEmpty() && esperados.equals(trechosLocais.stream().sorted().toList());
    }
    public List<Lancamento> getLancamentos() { return lancamentos; }
    public void setLancamentos(List<Lancamento> lancamentos) { this.lancamentos = lancamentos; }

    public void setEmpresaRecebedora(String empresaRecebedora) {
        this.empresaRecebedora = empresaRecebedora;
    }

    public void setInicioViagemEm(Long inicioViagemEm) {
        this.inicioViagemEm = inicioViagemEm;
    }

    public Long getInicioViagemEm() {
        return inicioViagemEm;
    }
}
