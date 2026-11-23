package network;

import java.util.List;
import model.TipoUser;

/**
 * Objeto de transferência utilizado nas requisições enviadas pelo cliente.
 *
 * Reúne todos os campos possíveis do protocolo remoto, incluindo as operações
 * financeiras, de reputação e de auditoria do ledger distribuído.
 */
public class DTORequest {
    private String acao;
    private String data;
    private String hora;
    private List<String> rota;
    private List<Double> precos;
    private String idCarona;
    private String token;
    private Boolean ativaOuNao;
    private String login;
    private String senha;
    private String origem;
    private String destino;
    private Integer vagas;
    private String idReserva; 
    private TipoUser tipoUser;
    private Integer indiceItinerario;

    // Novos campos para Blockchain / Ledger (Problema 3)
    private Double valor;
    private String idItinerario;
    private String chavePublicaAlvo;
    private Integer nota;
    private String descricao;
    private Boolean cancelamentoTardio;

    // Construtor vazio (necessário para o Gson desserializar direito)
    public DTORequest() {}
    public DTORequest(String acao) {
        this.acao = acao;
    }

    // Getters e Setters existentes
    public String getAcao() { return acao; }
    public void setAcao(String acao) { this.acao = acao; }
    
    public TipoUser getTipoUser() { return tipoUser; }
    public void setTipoUser(TipoUser tipoUser) { this.tipoUser = tipoUser; }

    public String getLogin() { return login; }
    public void setLogin(String login) { this.login = login; }

    public String getSenha() { return senha; }
    public void setSenha(String senha) { this.senha = senha; }

    public String getOrigem() { return origem; }
    public void setOrigem(String origem) { this.origem = origem; }

    public String getDestino() { return destino; }
    public void setDestino(String destino) { this.destino = destino; }

    public Integer getVagas() { return vagas; }
    public void setVagas(int vagas) { this.vagas = vagas; }

    public String getIdReserva() { return idReserva; }
    public void setIdReserva(String idReserva) { this.idReserva = idReserva; }

    public String getData() { return data; }
    public void setData(String data) { this.data = data; }

    public String getHora() { return hora; }
    public void setHora(String hora) { this.hora = hora; }

    public List<String> getRota() { return rota; }
    public void setRota(List<String> rota) { this.rota = rota; }

    public List<Double> getPrecos() { return precos; }
    public void setPrecos(List<Double> precos) { this.precos = precos; }

    public String getIdCarona() { return idCarona; }
    public void setIdCarona(String idCarona) { this.idCarona = idCarona; }

    public String getToken() { return token; }
    public void setToken(String token) { this.token = token; }

    public Boolean isAtivaOuNao() { return ativaOuNao; }
    public void setAtivaOuNao(boolean ativaOuNao) { this.ativaOuNao = ativaOuNao; }

    public Integer getIndiceItinerario() { return indiceItinerario; }
    public void setIndiceItinerario(Integer indiceItinerario) { this.indiceItinerario = indiceItinerario; }

    // Getters e Setters dos novos campos
    public Double getValor() { return valor; }
    public void setValor(Double valor) { this.valor = valor; }

    public String getIdItinerario() { return idItinerario; }
    public void setIdItinerario(String idItinerario) { this.idItinerario = idItinerario; }

    public String getChavePublicaAlvo() { return chavePublicaAlvo; }
    public void setChavePublicaAlvo(String chavePublicaAlvo) { this.chavePublicaAlvo = chavePublicaAlvo; }

    public Integer getNota() { return nota; }
    public void setNota(Integer nota) { this.nota = nota; }

    public String getDescricao() { return descricao; }
    public void setDescricao(String descricao) { this.descricao = descricao; }

    public Boolean getCancelamentoTardio() { return cancelamentoTardio; }
    public void setCancelamentoTardio(Boolean cancelamentoTardio) { this.cancelamentoTardio = cancelamentoTardio; }
}