package client;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.Socket;
import java.util.List;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.security.GeneralSecurityException;
import java.security.KeyPair;

import model.TipoUser;
import network.DTORequest;
import network.DTOResponse;
import network.JsonUtil;

/**
 * Cliente TCP utilizado pela aplicação JavaFX para acessar o servidor.
 *
 * Encapsula a criação do socket, os streams de entrada e saída e o envio de
 * requisições JSON.
 *
 * Disponibiliza métodos de alto nível para todas as operações do protocolo,
 * como login, cadastro, oferta de carona, busca de viagens e reservas.
 *
 * A conexão possui timeout de leitura e é mantida aberta durante a sessão do
 * usuário, pois o servidor associa o resultado da última busca à conexão.
 */
public final class VaiJuntoClient implements Closeable {
    private static final String SERVER_HOST_ENV = "VAIJUNTO_SERVER_HOST";
    private static final String SERVER_PORT_ENV = "VAIJUNTO_SERVER_PORT";
    public static final String DEFAULT_HOST = obterHostPadrao();
    public static final int DEFAULT_PORT = obterPortaPadrao();
    private static final int DEFAULT_TIMEOUT = 10_000;

    private final Socket socket;
    private final BufferedReader reader;
    private final PrintWriter writer;
    private KeyPair walletKeyPair;
    private String loginAtual;
    private List<?> ultimosItinerarios = List.of();
    private static final Set<String> ACOES_ASSINADAS = Set.of(
            "MUDAR_TIPO_USUARIO", "OFERECER_CARONA", "CANCELAR_CARONA", "RESERVAR",
            "CANCELAR_RESERVA", "DEPOSITAR", "CONCLUIR_VIAGEM", "AVALIAR", "OCORRENCIA");

    public VaiJuntoClient() throws IOException{
        this(DEFAULT_HOST,DEFAULT_PORT,DEFAULT_TIMEOUT);
    }

    public VaiJuntoClient(String host, int port) throws IOException {
        this(host, port, DEFAULT_TIMEOUT);
    }

    public VaiJuntoClient(String host, int port, int timeoutMillis) throws IOException {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("O endereço do servidor não pode ser vazio.");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("A porta deve estar entre 1 e 65535.");
        }
        if (timeoutMillis < 1) {
            throw new IllegalArgumentException("O timeout deve ser positivo.");
        }
        socket = new Socket(host, port);
        socket.setSoTimeout(timeoutMillis);
        reader = new BufferedReader(new InputStreamReader(socket.getInputStream()));
        writer = new PrintWriter(socket.getOutputStream(), true);
    }

    private static String obterHostPadrao() {
        String host = System.getenv(SERVER_HOST_ENV);
        return host == null || host.isBlank() ? "127.0.0.1" : host;
    }

    private static int obterPortaPadrao() {
        String porta = System.getenv(SERVER_PORT_ENV);
        if (porta == null || porta.isBlank()) {
            return 8080;
        }
        try {
            return Integer.parseInt(porta);
        } catch (NumberFormatException exception) {
            throw new IllegalStateException(
                    "A variável " + SERVER_PORT_ENV + " deve conter uma porta numérica.",
                    exception);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public synchronized DTOResponse enviar(DTORequest request) throws IOException {
        Objects.requireNonNull(request, "A requisição não pode ser nula.");
        prepararAssinatura(request);
        writer.println(JsonUtil.paraJson(request));
        if (writer.checkError()) {
            throw new IOException("Não foi possível enviar a requisição ao servidor.");
        }
        String resposta = reader.readLine();
        if (resposta == null) {
            throw new IOException("O servidor encerrou a conexão sem responder.");
        }
        try {
            return JsonUtil.paraObject(resposta, DTOResponse.class);
        } catch (RuntimeException exception) {
            throw new IOException("Resposta inválida recebida do servidor.", exception);
        }
    }

    /**===================================
     * Teste de cominicação com o servidor
     * ===================================
     */
    public DTOResponse<?> ping() throws IOException {
        return enviar(new DTORequest("PING"));
    }

    /**===================================
     * Cliente Geral
     * ===================================
     */
    public DTOResponse<?> cadastro(String login, String senha, TipoUser tipoUser) throws IOException{
        return cadastro(login, senha, tipoUser, null);
    }

    public DTOResponse<?> cadastro(String login, String senha, TipoUser tipoUser,
                                   String chavePublica) throws IOException{
        DTORequest request = new DTORequest("CADASTRAR");
        request.setLogin(Objects.requireNonNull(login));
        request.setSenha(Objects.requireNonNull(senha));
        request.setTipoUser(Objects.requireNonNull(tipoUser));
        request.setChavePublica(chavePublica);
        return enviar(request);
    }

    public DTOResponse<?> login(String login, String senha) throws IOException{
        return login(login, senha, null);
    }

    public DTOResponse<?> login(String login, String senha, String chavePublica) throws IOException{
        DTORequest request = new DTORequest("LOGIN");
        request.setLogin(Objects.requireNonNull(login));
        request.setSenha(Objects.requireNonNull(senha));
        request.setChavePublica(chavePublica);
        DTOResponse<?> resposta = enviar(request);
        loginAtual = resposta.isSucesso() ? login : null;
        return resposta;
    }

    public void setWalletKeyPair(KeyPair walletKeyPair) {
        this.walletKeyPair = Objects.requireNonNull(walletKeyPair);
    }

    private void prepararAssinatura(DTORequest request) throws IOException {
        String acao = request.getAcao() == null ? "" : request.getAcao().trim().toUpperCase();
        if (!ACOES_ASSINADAS.contains(acao)) {
            return;
        }
        if (walletKeyPair == null) {
            throw new IOException("Desbloqueie a carteira do cliente antes de assinar esta operação.");
        }
        request.setNonce(UUID.randomUUID().toString());
        try {
            request.setAssinatura(WalletStore.sign(
                    request.getDadosParaAssinatura(), walletKeyPair.getPrivate()));
        } catch (GeneralSecurityException e) {
            throw new IOException("Não foi possível assinar a operação com a carteira do cliente.", e);
        }
    }

    public DTOResponse<?> logout(String token) throws IOException{
        DTORequest request = new DTORequest("LOGOUT");
        request.setToken(Objects.requireNonNull(token));
        DTOResponse<?> resposta = enviar(request);
        if (resposta.isSucesso()) loginAtual = null;
        return resposta;
    }

    public DTOResponse<?> mudarTipo(String token, TipoUser tipoUser) throws IOException{
        DTORequest request = new DTORequest("MUDAR_TIPO_USUARIO");
        request.setToken(Objects.requireNonNull(token));
        request.setTipoUser(tipoUser);
        return enviar(request);
    }


    /**===================================
     * Cliente Motorista
     * ===================================
     */
    public DTOResponse<?> oferecerCarona(String token, String data, String hora,
                List<String> rota, List<Double> precos, Integer vagas) throws IOException{
        DTORequest request = new DTORequest("OFERECER_CARONA");
        request.setRota(List.copyOf(rota));
        request.setData(Objects.requireNonNull(data));
        request.setPrecos(List.copyOf(precos));
        request.setHora(Objects.requireNonNull(hora));
        request.setToken(Objects.requireNonNull(token));
        request.setAtivaOuNao(true);
        request.setVagas(Objects.requireNonNull(vagas));
        return enviar(request);
    }
    public DTOResponse<?> minhasCaronas(String token) throws IOException{
        DTORequest request = new DTORequest("MINHAS_CARONAS");
        request.setToken(Objects.requireNonNull(token));
        return enviar(request);
    }
    public DTOResponse<?> consultaPassageiros(String token, String idCarona) throws IOException{
        DTORequest request = new DTORequest("CONSULTA_PASSAGEIROS");
        request.setToken(Objects.requireNonNull(token));
        request.setIdCarona(Objects.requireNonNull(idCarona));
        return enviar(request);
    }
    public DTOResponse<?> cancelaCarona(String token, String idCarona) throws IOException{
        DTORequest request = new DTORequest("CANCELAR_CARONA");
        request.setToken(Objects.requireNonNull(token));
        request.setIdCarona(Objects.requireNonNull(idCarona));
        return enviar(request);
    }


    /**===================================
     * Cliente Passageiro
     * ===================================
     */
    public DTOResponse<?> buscarViagens(String origem, String destino, String data) throws IOException {
        DTORequest request = new DTORequest("BUSCAR_VIAGENS");
        request.setOrigem(Objects.requireNonNull(origem, "Origem obrigatória seu animal"));
        request.setDestino(Objects.requireNonNull(destino, "Destino obrigatório"));
        request.setData(Objects.requireNonNull(data, "informe da data"));
        DTOResponse<?> resposta = enviar(request);
        Object dados = resposta.getDados();
        ultimosItinerarios = resposta.isSucesso() && dados instanceof List<?> lista
                ? new ArrayList<>(lista) : List.of();
        return resposta;
    }
    public DTOResponse<?> reservar(Integer indiceItinerario, String token) throws IOException{
        DTORequest request = new DTORequest("RESERVAR");
        request.setIndiceItinerario(Objects.requireNonNull(indiceItinerario));
        request.setToken(Objects.requireNonNull(token));
        if (indiceItinerario < 0 || indiceItinerario >= ultimosItinerarios.size()) {
            throw new IOException("Refaça a busca antes de selecionar o itinerário para reserva.");
        }
        Object itinerario = ultimosItinerarios.get(indiceItinerario);
        if (!(itinerario instanceof Map<?, ?> mapa)
                || !(mapa.get("timestampPartida") instanceof Number timestampPartida)
                || !(mapa.get("empresaRecebedora") instanceof String empresaRecebedora)
                || empresaRecebedora.isBlank()) {
            throw new IOException("O itinerário selecionado não contém horário ou empresa recebedora válidos.");
        }
        request.setDestinatariosAutorizados(rateioAssinado(itinerario));
        request.setRateioPorEmpresa(rateioPorEmpresa(itinerario));
        if (loginAtual == null) throw new IOException("Faça login antes de reservar.");
        request.setLogin(loginAtual);
        request.setTrechosAutorizados(idsTrechos(itinerario));
        request.setTimestampPartida(timestampPartida.longValue());
        request.setEmpresaRecebedora(empresaRecebedora);
        return enviar(request);
    }

    private static String idTrecho(Map<?, ?> trecho) throws IOException {
        if (!(trecho.get("empresaId") instanceof String empresa) || empresa.isBlank()
                || !(trecho.get("caronaId") instanceof String carona) || carona.isBlank()
                || !(trecho.get("cidadeOrigem") instanceof String origem) || origem.isBlank()
                || !(trecho.get("cidadeDestino") instanceof String destino) || destino.isBlank()) {
            throw new IOException("O itinerário selecionado contém um trecho inválido.");
        }
        return empresa + ":" + carona + ":" + origem + ">" + destino;
    }

    private static List<String> idsTrechos(Object itinerario) throws IOException {
        return new ArrayList<>(trechosOrdenados(itinerario).keySet());
    }

    private static Map<String, Map<?, ?>> trechosOrdenados(Object itinerario) throws IOException {
        if (!(itinerario instanceof Map<?, ?> mapa) || !(mapa.get("trechos") instanceof List<?> trechos)
                || trechos.isEmpty()) throw new IOException("O itinerário não contém trechos válidos.");
        Map<String, Map<?, ?>> ordenados = new java.util.TreeMap<>();
        for (Object item : trechos) {
            if (!(item instanceof Map<?, ?> trecho)) throw new IOException("Trecho inválido.");
            if (ordenados.put(idTrecho(trecho), trecho) != null) throw new IOException("Trechos duplicados.");
        }
        return ordenados;
    }

    private static Map<String, Double> rateioAssinado(Object itinerario) throws IOException {
        Map<String, Double> rateio = new HashMap<>();
        for (Map<?, ?> trecho : trechosOrdenados(itinerario).values()) {
            if (!(trecho.get("chavePublicaMotorista") instanceof String chave)
                    || chave.isBlank() || !(trecho.get("preco") instanceof Number preco)
                    || !Double.isFinite(preco.doubleValue()) || preco.doubleValue() <= 0) {
                throw new IOException("Não foi possível validar os motoristas e preços do itinerário.");
            }
            rateio.merge(chave, preco.doubleValue(), Double::sum);
        }
        return rateio;
    }

    private static Map<String, Map<String, Double>> rateioPorEmpresa(Object itinerario) throws IOException {
        Map<String, Map<String, Double>> resultado = new java.util.TreeMap<>();
        for (Map<?, ?> trecho : trechosOrdenados(itinerario).values()) {
            if (!(trecho.get("chavePublicaEmpresa") instanceof String empresa) || empresa.isBlank()
                    || !(trecho.get("chavePublicaMotorista") instanceof String motorista) || motorista.isBlank()
                    || !(trecho.get("preco") instanceof Number preco)
                    || !Double.isFinite(preco.doubleValue()) || preco.doubleValue() <= 0) {
                throw new IOException("Empresa, motorista ou preço inválido no itinerário.");
            }
            resultado.computeIfAbsent(empresa, k -> new java.util.TreeMap<>())
                    .merge(motorista, preco.doubleValue(), Double::sum);
        }
        return resultado;
    }
    public DTOResponse<?> cancelaReserva(String token, String idReserva) throws IOException{
        DTORequest request = new DTORequest("CANCELAR_RESERVA");
        request.setIdReserva(Objects.requireNonNull(idReserva));
        request.setToken(Objects.requireNonNull(token));
        return enviar(request);
    }
    public DTOResponse<?> minhasReservas(String token) throws IOException {
        DTORequest request = new DTORequest("MINHAS_RESERVAS");
        request.setToken(Objects.requireNonNull(token));
        return enviar(request);
    }

    public DTOResponse<?> depositar(String token, double valor) throws IOException {
        DTORequest request = new DTORequest("DEPOSITAR");
        request.setToken(Objects.requireNonNull(token));
        request.setValor(valor);
        return enviar(request);
    }

    public DTOResponse<?> concluirViagem(String token, String idItinerario) throws IOException {
        DTORequest request = new DTORequest("CONCLUIR_VIAGEM");
        request.setToken(Objects.requireNonNull(token));
        request.setIdItinerario(Objects.requireNonNull(idItinerario));
        return enviar(request);
    }

    public DTOResponse<?> avaliar(String token, String chavePublicaAlvo, String idItinerario,
                                  int nota, String descricao) throws IOException {
        DTORequest request = new DTORequest("AVALIAR");
        request.setToken(Objects.requireNonNull(token));
        request.setChavePublicaAlvo(Objects.requireNonNull(chavePublicaAlvo));
        request.setIdItinerario(Objects.requireNonNull(idItinerario));
        request.setNota(nota);
        request.setDescricao(descricao);
        return enviar(request);
    }

    public DTOResponse<?> registrarOcorrencia(String token, String chavePublicaAlvo,
                                               String idItinerario, String descricao) throws IOException {
        DTORequest request = new DTORequest("OCORRENCIA");
        request.setToken(Objects.requireNonNull(token));
        request.setChavePublicaAlvo(Objects.requireNonNull(chavePublicaAlvo));
        request.setIdItinerario(Objects.requireNonNull(idItinerario));
        request.setDescricao(Objects.requireNonNull(descricao));
        return enviar(request);
    }

    public DTOResponse<?> consultarCarteira(String token) throws IOException {
        DTORequest request = new DTORequest("CONSULTAR_CARTEIRA");
        request.setToken(Objects.requireNonNull(token));
        return enviar(request);
    }

    public DTOResponse<?> auditarLedger(String filtro) throws IOException {
        DTORequest request = new DTORequest("AUDITAR_LEDGER");
        request.setIdItinerario(Objects.requireNonNull(filtro));
        return enviar(request);
    }

    public DTOResponse<?> conciliarMes(String mes) throws IOException {
        DTORequest request = new DTORequest("CONCILIAR_MES");
        request.setData(Objects.requireNonNull(mes));
        return enviar(request);
    }
    
    @Override
    public void close() throws IOException {
        socket.close();}

}
