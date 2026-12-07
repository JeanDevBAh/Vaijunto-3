package controller;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import api.ClienteConsorcio;
import api.MonitorPeers;
import api.TrechoRef;
import blockchain.TipoTransacao;
import blockchain.Blockchain;
import blockchain.Bloco;
import blockchain.ConsensoService;
import blockchain.Transacao;
import blockchain.ValidarEstado;
import blockchain.VotoBloco;
import config.Config;
import crypto.CriptoUtil;
import model.Carona;
import model.Cidades;
import model.Grafo;
import model.Itinerario;
import model.Reserva;
import model.TipoUser;
import model.Trecho;
import model.Usuario;
import wal.Evento;
import wal.Wal;
/**
 * Fachada central dos serviços de negócio do servidor.
 *
 * Reúne e coordena UserService, CaronaService e ReservaService, oferecendo
 * uma interface única para o ClientHandler.
 *
 * Também realiza a validação inicial das sessões antes de permitir operações
 * protegidas, como oferecer caronas, cancelar caronas ou criar reservas.
 *
 * Essa classe reduz o acoplamento entre a camada de comunicação e os serviços
 * específicos da aplicação.
 */
public class GegenciarGeral {
    private final Map<String, java.security.PublicKey> chavesEmpresasConsorcio = new HashMap<>();
    private java.security.PrivateKey chavePrivadaEmpresa;
    private Blockchain blockchain;
    private final Map<String, String> carteirasMotoristas = new ConcurrentHashMap<>();
    private volatile ConsensoService consensoService;
    private final CaronaService caronaService;
    private final ReservaService reservaService;
    private final UserService userService;
    private final Grafo grafo;
    private final String empresaId;
    private final Wal wal;
    private final Map<String, String> peers;
    private final ClienteConsorcio clienteConsorcio;
    private volatile MonitorPeers monitorPeers;
    private final Map<String, ReservaDistribuidaPendente> reservasDistribuidasPendentes = new ConcurrentHashMap<>();
    private final Map<String, String> transacoesLocais = new ConcurrentHashMap<>();
    private final Map<String, List<String>> transacoesParticipantes = new ConcurrentHashMap<>();
    private final Map<String, String> decisoesTx = new ConcurrentHashMap<>();
    private final Map<Integer, String> votosBlocosEmitidos = new ConcurrentHashMap<>();
    private final Map<String, RetryTx> filaRetentativas = new ConcurrentHashMap<>();
    private final Map<String, RetryCancelamento> filaRetentativasCancelamento = new ConcurrentHashMap<>();
    private final ScheduledExecutorService executorRetentativas = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "tx-retry");
        t.setDaemon(true);
        return t;
    });

    /** Sem log: tudo em memória (usado pelos testes de concorrência). */
    public GegenciarGeral(){
        this((Wal) null, "LOCAL", Collections.emptyMap());
    }

    /** Usado pelo servidor: abre o log no caminho informado e usa a identidade da Config. */
    public GegenciarGeral(String caminhoWal, Config config) {
        this(new Wal(caminhoWal), config.empresaId, config.peers,
                caminhoLedger(config));
    }

    private static String caminhoLedger(Config config) {
        java.nio.file.Path destino = java.nio.file.Paths.get(config.dataDir, "ledger_" + config.empresaId + ".json");
        java.nio.file.Path anterior = java.nio.file.Paths.get("ledger_" + config.empresaId + ".json");
        try {
            java.nio.file.Files.createDirectories(destino.toAbsolutePath().getParent());
            if (!java.nio.file.Files.exists(destino) && java.nio.file.Files.exists(anterior)
                    && !destino.toAbsolutePath().normalize().equals(anterior.toAbsolutePath().normalize())) {
                java.nio.file.Files.copy(anterior, destino);
                System.out.println("[BLOCKCHAIN] Ledger anterior copiado para " + destino);
            }
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException("Falha ao preparar o ledger em " + destino, e);
        }
        return destino.toString();
    }

    /**
     * Com log. Primeiro REPRODUZ todos os eventos já gravados (sem regravá-los)
     * e só depois o servidor fica pronto para novas operações.
     */
    public GegenciarGeral(Wal wal, String empresaId){
        this(wal, empresaId, Collections.emptyMap());
    }

    public GegenciarGeral(Wal wal, String empresaId, Map<String, String> peers) {
        this(wal, empresaId, peers, null);
    }

    public GegenciarGeral(Wal wal, String empresaId, Map<String, String> peers, String caminhoLedger) {
        this.grafo = new Grafo();
        this.empresaId = empresaId;
        this.wal = wal;
        this.userService = new UserService(wal);
        this.caronaService = new CaronaService(this.grafo, wal, empresaId);
        this.reservaService = new ReservaService(this.grafo, wal);
        this.peers = peers == null ? Collections.emptyMap() : new HashMap<>(peers);
        this.clienteConsorcio = new ClienteConsorcio();

        if (wal != null) {
            List<Evento> eventosRecuperados = wal.recuperar();
            for (Evento e : eventosRecuperados) {
                aplicarEvento(e);
            }
            reconciliarReservasPendentes();
            System.out.println("[RECUPERACAO] " + eventosRecuperados.size() + " eventos reproduzidos do log.");
        }
        executorRetentativas.scheduleWithFixedDelay(this::processarRetentativasPendentes, 2, 2, TimeUnit.SECONDS);
        java.security.KeyPair parLocal = crypto.CriptoUtil.gerarParDeChavesDeterministico(empresaId);
        this.chavePrivadaEmpresa = parLocal.getPrivate();
        this.chavesEmpresasConsorcio.put(empresaId, parLocal.getPublic());
        for (String peerId : this.peers.keySet()) {
            this.chavesEmpresasConsorcio.put(peerId, crypto.CriptoUtil.gerarParDeChavesDeterministico(peerId).getPublic());
        }
        String caminhoLedgerEfetivo = caminhoLedger == null || caminhoLedger.isBlank()
                ? "ledger_" + empresaId + ".json" : caminhoLedger;
        this.blockchain = new Blockchain(caminhoLedgerEfetivo, this.chavesEmpresasConsorcio);
        this.consensoService = new ConsensoService(empresaId, chavePrivadaEmpresa, blockchain,
                new MonitorPeers(this.peers, clienteConsorcio, 5000), clienteConsorcio,
                this.peers, wal, votosBlocosEmitidos);
        executorRetentativas.scheduleWithFixedDelay(
                this::processarRetentativasCancelamento, 2, 2, TimeUnit.SECONDS);
        executorRetentativas.scheduleWithFixedDelay(() -> {
            if (monitorPeers != null) {
                consensoService.sincronizarComRede();
            }
        }, 5, 5, TimeUnit.SECONDS);
    }


    /** Replay: despacha cada evento para o serviço dono dele (sem gravar no log). */
    private void aplicarEvento(Evento e) {
        switch (e.tipo) {
            case USUARIO_CADASTRADO:    userService.aplicarCadastro(e); break;
            case USUARIO_SENHA_ATUALIZADA: userService.aplicarSenhaAtualizada(e); break;
            case USUARIO_TIPO_ALTERADO: userService.aplicarMudancaTipo(e); break;
            case CARONA_CRIADA:         caronaService.aplicarCriacao(e); break;
            case CARONA_CANCELADA:      caronaService.aplicarCancelamento(e); break;
            case RESERVA_CRIADA:        reservaService.aplicarCriacao(e, caronaService, userService); break;
            case RESERVA_CANCELADA:     reservaService.aplicarCancelamento(e); break;
            case RESERVA_DISTRIBUIDA_INICIADA:
                registrarReservaPendente(e.idLocal, e.login, extrairMapaRemotas(e));
                break;
            case RESERVA_DISTRIBUIDA_CONFIRMADA:
                confirmarReservaPendente(e.idLocal); break;
            case RESERVA_DISTRIBUIDA_CANCELADA:
                cancelarReservaPendente(e.idLocal); break;
            case TX_INICIADA:
                registrarParticipantesTx(e.txId, e.participantes);
                registrarEstadoTransacao(e.txId, "INICIADA");
                break;
            case TX_PREPARADA:
                registrarEstadoTransacao(e.txId, "PREPARADA");
                recuperarPreparacaoTx(e);
                break;
            case TX_COMMIT:
                registrarDecisaoTx(e.txId, "COMMIT");
                reservaService.aplicarConfirmacaoTx(e.txId);
                registrarEstadoTransacao(e.txId, "COMMIT");
                break;
            case TX_ABORT:
                if (!"COMMIT".equalsIgnoreCase(decisoesTx.get(e.txId))) {
                    reservaService.abortarTx(e.txId);
                    registrarDecisaoTx(e.txId, "ABORT");
                    registrarEstadoTransacao(e.txId, "ABORT");
                }
                break;
            case TX_COMMIT_CONFIRMADO:
                registrarEstadoTransacao(e.txId, "COMMIT_CONFIRMADO"); break;
            case TX_ABORT_CONFIRMADO:
                registrarEstadoTransacao(e.txId, "ABORT_CONFIRMADO"); break;
            case TX_RETRY_SCHEDULED:
                registrarEstadoTransacao(e.txId, "RETRY");
                registrarRetryTx(e);
                break;
            case BLOCO_VOTO_REGISTRADO:
                if (e.indiceBloco != null && e.hashBloco != null) {
                    votosBlocosEmitidos.put(e.indiceBloco, e.hashBloco);
                }
                break;
            case CANCELACAO_RETRY_SCHEDULED:
                registrarRetryCancelamento(e);
                break;
            case CANCELACAO_RETRY_CONCLUIDA:
                filaRetentativasCancelamento.remove(e.cancelamentoId);
                break;
        }
    }
    // ==========================================
    // FLUXOS DE USUÁRIO (Encaminha para o UserService)
    // ==========================================
    public boolean cadastrarUsuario(String login, String senha, TipoUser tipo) {
        if (!userService.cadastrarUsuario(login, senha, tipo)) {
            return false;
        }
        Usuario usuario = userService.buscarPorLogin(login);
        if (usuario != null) {
            emitirCreditosInicial(usuario, 1000.0);
        }
        return true;
    }

    public String fazerLogin(String login, String senha) {
        return userService.fazerLogin(login, senha);
    }

    public boolean fazerLogout(String token) {
        return userService.logout(token);
    }

    public boolean mudarTipoUsuario(String token, TipoUser tipoUser){
        return userService.mudaTipoUser(token, tipoUser);
    }

    public Usuario validarSessao(String token) {
        return userService.validarSessao(token);
    }

    // ==========================================
    // FLUXOS DE MOTORISTA (Encaminha para o CaronaService)
    // ==========================================
    public String oferecerCarona(String token, List<Cidades> rota, String data, String hora, 
                                int vagasTotais, boolean ativaOuNao, List<Double> precos) {
        // Opcional: Validar se o token pertence a um usuário válido antes de criar
        Usuario user = userService.validarSessao(token);
        if (user == null) {
            throw new SecurityException("Usuário não autenticado.");
        }

        return caronaService.criarCarona(rota, data, hora, vagasTotais, ativaOuNao, precos,  user.getLogin());
    }
    public List<Carona> listaCaronas(String token){
        Usuario motorista = userService.validarSessao(token);
        if (motorista == null) {
            throw new SecurityException("Usuário não autenticado.");
        }
        return caronaService.buscaCaronasPorMotorista(motorista.getLogin());
    }
    public boolean cancelarCarona(String token, String id){
        Usuario motorista = userService.validarSessao(token);
        if (motorista == null) {
            throw new SecurityException("Usuário não autenticado.");
        }
        return caronaService.cancelarCarona(id, motorista.getLogin());
    }

    public Map<String, List<String>> consultarPassageiros(String token, String idCarona){
        Usuario motorista = userService.validarSessao(token);
        if (motorista == null) {
            throw new SecurityException("Usuário não autenticado.");
        }
        return caronaService.consultarPassageirosDaCarona(idCarona, motorista.getLogin());
    }


    // ==========================================
    // FLUXOS DE PASSAGEIRO (Encaminha para o ReservaService)
    // ==========================================
public void setMonitorPeers(MonitorPeers monitorPeers) {
        this.monitorPeers = monitorPeers;
    this.consensoService = new ConsensoService(empresaId, chavePrivadaEmpresa, blockchain,
            monitorPeers, clienteConsorcio, peers, wal, votosBlocosEmitidos);
        consensoService.sincronizarComRede();
        reconciliarTransacoesPendentes();
    }

    public List<Itinerario> buscarViagens(Cidades origem, Cidades destino, String data) {
        List<Trecho> trechos = new ArrayList<>(caronaService.listarTrechosPorData(data));
        for (Trecho trecho : trechos) {
            String chaveMotorista = getChavePublicaUsuario(trecho.getMotorista());
            trecho.setChavePublicaMotorista(chaveMotorista);
            if (chaveMotorista != null) {
                carteirasMotoristas.put(trecho.getTrechoId(), chaveMotorista);
            }
        }
        List<CompletableFuture<List<Trecho>>> tarefas = new ArrayList<>();

        for (Map.Entry<String, String> peer : peers.entrySet()) {
            final String empresa = peer.getKey();
            final String urlBase = peer.getValue();
            if (monitorPeers != null && !monitorPeers.estaOnline(empresa)) {
                continue;
            }
            tarefas.add(CompletableFuture.supplyAsync(() -> {
                List<Trecho> trechosRemotos = new ArrayList<>();
                try {
                    for (TrechoRef ref : clienteConsorcio.listarTrechos(urlBase, data)) {
                        if (ref == null) {
                            continue;
                        }
                        if (ref.chavePublicaMotorista != null) {
                            carteirasMotoristas.put(ref.trechoId, ref.chavePublicaMotorista);
                        }
                        Cidades origemRef = Cidades.fromString(ref.origem);
                        Cidades destinoRef = Cidades.fromString(ref.destino);
                        Trecho trechoRemoto = new Trecho(ref.caronaId, ref.empresaId, ref.data, ref.hora,
                                origemRef, destinoRef, ref.vagas, ref.preco, ref.motoristaLogin);
                        trechoRemoto.setChavePublicaMotorista(ref.chavePublicaMotorista);
                        trechosRemotos.add(trechoRemoto);
                    }
                    return trechosRemotos;
                } catch (RuntimeException e) {
                    System.out.println("[CONSORCIO] Peer " + empresa + " indisponível: " + e.getMessage());
                    return Collections.emptyList();
                }
            }));
        }

        for (CompletableFuture<List<Trecho>> tarefa : tarefas) {
            trechos.addAll(tarefa.join());
        }
        return buscarItinerariosComTrechos(origem, destino, data, trechos);
    }

    private List<Itinerario> buscarItinerariosComTrechos(Cidades origem, Cidades destino, String data, List<Trecho> trechos) {
        if (origem == null || destino == null || data == null || origem == destino) {
            return Collections.emptyList();
        }

        Map<Cidades, List<Trecho>> adjacencias = new HashMap<>();
        for (Cidades cidade : Cidades.values()) {
            adjacencias.put(cidade, new ArrayList<>());
        }

        for (Trecho trecho : trechos) {
            if (trecho == null || trecho.getData() == null || !trecho.getData().equals(data)) {
                continue;
            }
            if (trecho.getCidadeOrigem() == null || trecho.getCidadeDestino() == null) {
                continue;
            }
            if (trecho.getLugaresDisponiveis() <= 0 || !trecho.getCidadeDestino().isDisponivel()) {
                continue;
            }
            adjacencias.computeIfAbsent(trecho.getCidadeOrigem(), k -> new ArrayList<>()).add(trecho);
        }

        List<Itinerario> resultado = new ArrayList<>();
        List<Trecho> caminhoAtual = new ArrayList<>();
        Set<Cidades> visitadas = new HashSet<>();
        visitadas.add(origem);
        dfsBusca(origem, destino, data, adjacencias, caminhoAtual, visitadas, resultado);
        return resultado;
    }

    private void dfsBusca(Cidades atual, Cidades destino, String data,
                          Map<Cidades, List<Trecho>> adjacencias,
                          List<Trecho> caminhoAtual,
                          Set<Cidades> visitadas,
                          List<Itinerario> resultado) {
        if (atual == destino) {
            resultado.add(new Itinerario(new ArrayList<>(caminhoAtual)));
            return;
        }

        for (Trecho trecho : adjacencias.getOrDefault(atual, Collections.emptyList())) {
            Cidades proxima = trecho.getCidadeDestino();
            if (!trecho.getData().equals(data) || !proxima.isDisponivel() || visitadas.contains(proxima)) {
                continue;
            }
            visitadas.add(proxima);
            caminhoAtual.add(trecho);
            dfsBusca(proxima, destino, data, adjacencias, caminhoAtual, visitadas, resultado);
            caminhoAtual.remove(caminhoAtual.size() - 1);
            visitadas.remove(proxima);
        }
    }

public String reservarViagem(String token, Itinerario itinerario) {
        Usuario passageiro = userService.validarSessao(token);
        if (passageiro == null) {
            throw new SecurityException("Usuário não autenticado.");
        }
        if (itinerario == null || itinerario.getTrechos().isEmpty()) {
            return null;
        }
        Long timestampPartida = calcularTimestampPartida(itinerario);
        if (timestampPartida == null) {
            return null;
        }

        List<Trecho> trechosOrdenados = new ArrayList<>(itinerario.getTrechos());
        trechosOrdenados.sort(Comparator.comparing(Trecho::getTrechoId));

        Map<String, List<Trecho>> trechosPorEmpresa = new LinkedHashMap<>();
        for (Trecho trecho : trechosOrdenados) {
            String empresa = trecho.getEmpresaId();
            if (empresa == null || empresa.equals(empresaId)) {
                empresa = empresaId;
            }
            trechosPorEmpresa.computeIfAbsent(empresa, k -> new ArrayList<>()).add(trecho);
        }

        String txId = UUID.randomUUID().toString();
        List<String> participantes = new ArrayList<>(trechosPorEmpresa.keySet());
        List<String> trechosTx = trechosOrdenados.stream().map(Trecho::getTrechoId).toList();
        if (wal != null) {
            wal.adicionar(Evento.txIniciada(txId, passageiro.getLogin(), participantes, trechosTx));
        }
        registrarEstadoTransacao(txId, "INICIADA");
        registrarParticipantesTx(txId, participantes);

        boolean falhou = false;
        boolean escrowPreparado = false;
        String motivo = "sem vaga";

        try {
            // 1. FASE PREPARE (Reserva temporária dos assentos nas empresas participantes)
            for (Map.Entry<String, List<Trecho>> entrada : trechosPorEmpresa.entrySet()) {
                String empresaPeer = entrada.getKey();
                List<Trecho> trechosEmpresa = entrada.getValue();
                boolean ok;
                if (empresaPeer.equals(empresaId)) {
                    ok = prepararTxLocal(txId, passageiro.getLogin(), trechosEmpresa, 10_000L);
                } else {
                    String urlBase = peers.get(empresaPeer);
                    if (urlBase == null) {
                        falhou = true;
                        motivo = "peer ausente: " + empresaPeer;
                        break;
                    }
                    List<TrechoRef> refs = trechosEmpresa.stream().map(TrechoRef::de).toList();
                    ok = clienteConsorcio.prepararTx(urlBase, txId, passageiro.getLogin(), refs, 10_000L);
                }
                if (!ok) {
                    falhou = true;
                    motivo = "prepare recusado por " + empresaPeer;
                    break;
                }
            }

            // 2. PREPARE financeiro: reserva saldo até o consenso decidir o lock ou o abort.
            if (!falhou) {
                Map<String, Double> divisaoMotoristas = new HashMap<>();
                for (Trecho t : trechosOrdenados) {
                    String chaveMot = carteirasMotoristas.get(t.getTrechoId());
                    if (chaveMot == null && (t.getEmpresaId() == null || empresaId.equals(t.getEmpresaId()))) {
                        chaveMot = getChavePublicaUsuario(t.getMotorista());
                    }
                    try {
                        if (chaveMot == null) {
                            throw new IllegalArgumentException("Carteira ausente");
                        }
                        CriptoUtil.stringParaChavePublica(chaveMot);
                    } catch (RuntimeException e) {
                        falhou = true;
                        motivo = "carteira ausente ou inválida para o trecho " + t.getTrechoId();
                        System.err.println("[2PC] " + motivo + ": " + e.getMessage());
                        break;
                    }
                    divisaoMotoristas.put(chaveMot, divisaoMotoristas.getOrDefault(chaveMot, 0.0) + t.getPreco());
                }

                if (falhou || divisaoMotoristas.isEmpty()) {
                    falhou = true;
                    if (divisaoMotoristas.isEmpty()) {
                        motivo = "não foi possível identificar as carteiras dos motoristas";
                    }
                } else if (!blockchain.getValidarEstado().prepararEscrow(
                        txId, passageiro.getChavePublica(), divisaoMotoristas)) {
                    falhou = true;
                    motivo = "saldo insuficiente ou escrow não pôde ser preparado";
                } else {
                    escrowPreparado = true;
                    Transacao txLock = new Transacao(
                            TipoTransacao.ESCROW_LOCK,
                            passageiro.getChavePublica(),
                            divisaoMotoristas,
                            txId,
                            null,
                            "Bloqueio de reserva do itinerário " + txId
                    );
                    txLock.setInicioViagemEm(timestampPartida);
                    txLock.assinarTransacao(crypto.CriptoUtil.stringParaChavePrivada(passageiro.getChavePrivada()));

                    if (!consensoService.proporEConfirmarTransacao(txLock)) {
                        falhou = true;
                        motivo = "saldo insuficiente ou consenso financeiro recusado";
                    }
                }
            }
        } catch (RuntimeException e) {
            if (blockchain.getValidarEstado().getEscrowAtivo(txId) != null) {
                if (!"COMMIT".equalsIgnoreCase(decisoesTx.get(txId))) {
                    if (wal != null) {
                        wal.adicionar(Evento.txCommit(txId));
                    }
                    registrarDecisaoTx(txId, "COMMIT");
                    registrarEstadoTransacao(txId, "COMMIT");
                }
                System.err.println("[2PC] Erro após confirmação do escrow " + txId
                        + "; preservando commit: " + e.getMessage());
                if (!enviarDecisaoTx(txId, "COMMIT")) {
                    agendarRetryTx(txId, "COMMIT", participantes);
                }
                return txId;
            }
            if (escrowPreparado) {
                blockchain.getValidarEstado().abortarEscrowPreparado(txId);
            }
            System.err.println("[2PC] Falha durante prepare da transação " + txId + ": " + e.getMessage());
            executarRollbackDistribuido(txId, "ERRO_PREPARE");
            return null;
        }

        // O lock confirmado na blockchain é a decisão COMMIT durável do 2PC.
        // Antes dele, qualquer falha libera o saldo reservado e aborta os assentos.
        if (falhou) {
            if (escrowPreparado) {
                blockchain.getValidarEstado().abortarEscrowPreparado(txId);
            }
            executarRollbackDistribuido(txId, motivo);
            return null;
        }

        // 4. FASE COMMIT (Efetiva definitivamente os assentos nas empresas)
        if (wal != null) {
            wal.adicionar(Evento.txCommit(txId));
        }
        registrarDecisaoTx(txId, "COMMIT");
        registrarEstadoTransacao(txId, "COMMIT");

        if (!enviarDecisaoTx(txId, "COMMIT")) {
            agendarRetryTx(txId, "COMMIT", participantes);
        }

        return txId;
    }

    private Long calcularTimestampPartida(Itinerario itinerario) {
        try {
            Trecho primeiroTrecho = itinerario.getTrechos().get(0);
            if (primeiroTrecho.getData() == null || primeiroTrecho.getHora() == null) {
                return null;
            }
            LocalDate data = LocalDate.parse(primeiroTrecho.getData());
            LocalTime hora = LocalTime.parse(primeiroTrecho.getHora());
            return LocalDateTime.of(data, hora).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    public boolean cancelarReserva(String token, String idReserva) {
        Usuario passageiro = userService.validarSessao(token);
        if (passageiro == null) {
            return false;
        }
        if (idReserva == null || idReserva.isBlank()) {
            return false;
        }

        boolean ok = true;
        for (String item : idReserva.split("\\|")) {
            if (item.startsWith("LOCAL:")) {
                ok = reservaService.cancelarReserva(item.substring("LOCAL:".length()), passageiro.getLogin()) && ok;
            } else if (item.startsWith("REMOTE:")) {
                String[] partes = item.substring("REMOTE:".length()).split(":", 2);
                if (partes.length != 2) {
                    ok = false;
                    continue;
                }
                String empresaPeer = partes[0];
                String idRemota = partes[1];
                String urlBase = peers.get(empresaPeer);
                if (urlBase == null) {
                    ok = false;
                    continue;
                }
                ok = clienteConsorcio.cancelarReserva(urlBase, passageiro.getLogin(), idRemota) && ok;
            } else if (idReserva.indexOf('|') < 0) {
                ok = reservaService.cancelarReserva(item, passageiro.getLogin()) && ok;
            }
        }
        return ok;
    }

    public boolean prepararCancelamentoLocal(String cancelamentoId, String login, String idReserva) {
        return reservaService.prepararCancelamento(cancelamentoId, idReserva, login);
    }

    public boolean confirmarCancelamentoLocal(String cancelamentoId, String login, String idReserva) {
        consensoService.sincronizarComRede();
        if (!blockchain.getValidarEstado().isItinerarioCancelado(idReserva)) {
            return false;
        }
        return reservaService.confirmarCancelamento(cancelamentoId, idReserva, login);
    }

    public boolean abortarCancelamentoLocal(String cancelamentoId) {
        return reservaService.abortarCancelamento(cancelamentoId);
    }

    public synchronized boolean cancelarViagem(String token, String idReserva) {
        Usuario passageiro = userService.validarSessao(token);
        if (passageiro == null || idReserva == null || idReserva.isBlank()) {
            return false;
        }
        ValidarEstado validacao = blockchain.getValidarEstado();
        ValidarEstado.EscrowRegistro escrow = validacao.getEscrowAtivo(idReserva);
        if (escrow == null) {
            if (validacao.isItinerarioCancelado(idReserva)) {
                processarRetentativasCancelamento();
                return true;
            }
            if (validacao.isItinerarioFinalizado(idReserva)) {
                return false;
            }
            return cancelarReserva(token, idReserva);
        }
        if (!escrow.passageiro.equals(passageiro.getChavePublica())) {
            return false;
        }

        List<String> participantes = new ArrayList<>(
                transacoesParticipantes.getOrDefault(idReserva, Collections.singletonList(empresaId)));
        String cancelamentoId = UUID.randomUUID().toString();
        agendarRetryCancelamento(cancelamentoId, idReserva, passageiro.getLogin(),
                participantes, System.currentTimeMillis() + 60_000L, 0, "AGUARDANDO_DECISAO");

        for (String participante : participantes) {
            boolean ok;
            if (empresaId.equals(participante)) {
                ok = prepararCancelamentoLocal(cancelamentoId, passageiro.getLogin(), idReserva);
            } else {
                String urlBase = peers.get(participante);
                ok = urlBase != null && clienteConsorcio.prepararCancelamento(
                        urlBase, cancelamentoId, passageiro.getLogin(), idReserva);
            }
            if (!ok) {
                boolean abortado = abortarCancelamentosPreparados(cancelamentoId, participantes);
                if (abortado) {
                    concluirRetryCancelamento(cancelamentoId);
                } else {
                    agendarRetryCancelamento(cancelamentoId, idReserva, passageiro.getLogin(),
                            participantes, System.currentTimeMillis(), 0, "ABORT");
                }
                return false;
            }
        }

        Transacao txCancel = new Transacao(
                TipoTransacao.CANCELAMENTO,
                passageiro.getChavePublica(),
                new HashMap<>(),
                idReserva,
                null,
                "Cancelamento de reserva"
        );
        boolean tardio = txCancel.getTimestamp() >= escrow.timestampViagem;
        txCancel.getDestinatarios().putAll(
                construirRateioCancelamento(escrow, passageiro.getChavePublica(), tardio));
        txCancel.assinarTransacao(CriptoUtil.stringParaChavePrivada(passageiro.getChavePrivada()));
        if (!consensoService.proporEConfirmarTransacao(txCancel)) {
            if (blockchain.getValidarEstado().isItinerarioCancelado(idReserva)) {
                agendarRetryCancelamento(cancelamentoId, idReserva, passageiro.getLogin(),
                        participantes, System.currentTimeMillis(), 0, "COMMIT");
            } else if (abortarCancelamentosPreparados(cancelamentoId, participantes)) {
                concluirRetryCancelamento(cancelamentoId);
            } else {
                agendarRetryCancelamento(cancelamentoId, idReserva, passageiro.getLogin(),
                        participantes, System.currentTimeMillis(), 0, "ABORT");
            }
            return false;
        }

        agendarRetryCancelamento(cancelamentoId, idReserva, passageiro.getLogin(),
                participantes, System.currentTimeMillis(), 0, "COMMIT");
        processarRetentativasCancelamento();
        return true;
    }

    private Map<String, Double> construirRateioCancelamento(
            ValidarEstado.EscrowRegistro escrow, String passageiro, boolean tardio) {
        Map<String, Double> rateio = new HashMap<>();
        if (!tardio) {
            rateio.put(passageiro, escrow.valorTotal);
            return rateio;
        }
        rateio.put(passageiro, escrow.valorTotal * 0.70);
        escrow.divisaoMotoristas.forEach((motorista, valor) ->
                rateio.merge(motorista, valor * 0.30, Double::sum));
        return rateio;
    }

    private boolean abortarCancelamentosPreparados(String cancelamentoId, List<String> participantes) {
        boolean ok = true;
        for (String participante : participantes) {
            if (empresaId.equals(participante)) {
                ok = abortarCancelamentoLocal(cancelamentoId) && ok;
            } else {
                String urlBase = peers.get(participante);
                boolean abortado = urlBase != null
                        && clienteConsorcio.abortarCancelamento(urlBase, cancelamentoId);
                if (!abortado) System.err.println("[CANCELAMENTO] Falha ao abortar prepare em " + participante);
                ok = abortado && ok;
            }
        }
        return ok;
    }

    private static final class RetryCancelamento {
        private final String cancelamentoId;
        private final String idReserva;
        private final String login;
        private final List<String> participantes;
        private final long proximaTentativaEm;
        private final int tentativas;
        private final String decisao;

        private RetryCancelamento(String cancelamentoId, String idReserva, String login,
                                  List<String> participantes, long proximaTentativaEm,
                                  int tentativas, String decisao) {
            this.cancelamentoId = cancelamentoId;
            this.idReserva = idReserva;
            this.login = login;
            this.participantes = new ArrayList<>(participantes);
            this.proximaTentativaEm = proximaTentativaEm;
            this.tentativas = tentativas;
            this.decisao = decisao;
        }
    }

    private void agendarRetryCancelamento(String cancelamentoId, String idReserva, String login,
                                          List<String> participantes, long proximaTentativaEm,
                                          int tentativas, String decisao) {
        RetryCancelamento retry = new RetryCancelamento(cancelamentoId, idReserva, login,
                participantes, proximaTentativaEm, tentativas, decisao);
        filaRetentativasCancelamento.put(cancelamentoId, retry);
        if (wal != null) {
            wal.adicionar(Evento.cancelamentoRetryScheduled(
                    cancelamentoId, idReserva, login, participantes,
                    proximaTentativaEm, tentativas, decisao));
        }
    }

    private void registrarRetryCancelamento(Evento evento) {
        if (evento == null || evento.cancelamentoId == null || evento.idReservaCancelamento == null
                || evento.login == null || evento.participantes == null || evento.proximaTentativaEm == null) {
            return;
        }
        filaRetentativasCancelamento.put(evento.cancelamentoId, new RetryCancelamento(
                evento.cancelamentoId, evento.idReservaCancelamento, evento.login, evento.participantes,
                evento.proximaTentativaEm, evento.tentativasRetry,
                evento.motivo == null ? "AGUARDANDO_DECISAO" : evento.motivo));
    }

    private void concluirRetryCancelamento(String cancelamentoId) {
        filaRetentativasCancelamento.remove(cancelamentoId);
        if (wal != null) {
            wal.adicionar(Evento.cancelamentoRetryConcluida(cancelamentoId));
        }
    }

    private void processarRetentativasCancelamento() {
        if (consensoService == null || blockchain == null) {
            return;
        }
        for (RetryCancelamento retry : new ArrayList<>(filaRetentativasCancelamento.values())) {
            if (retry.proximaTentativaEm > System.currentTimeMillis()) {
                continue;
            }
            consensoService.sincronizarComRede();
            String decisao = retry.decisao;
            if ("AGUARDANDO_DECISAO".equals(decisao)) {
                if (blockchain.getValidarEstado().isItinerarioCancelado(retry.idReserva)) {
                    decisao = "COMMIT";
                } else if (blockchain.getValidarEstado().getEscrowAtivo(retry.idReserva) != null) {
                    decisao = "ABORT";
                } else {
                    reagendarRetryCancelamento(retry, decisao);
                    continue;
                }
            }

            boolean ok = true;
            for (String participante : retry.participantes) {
                boolean participanteOk;
                if (empresaId.equals(participante)) {
                    participanteOk = "COMMIT".equals(decisao)
                            ? confirmarCancelamentoLocal(retry.cancelamentoId, retry.login, retry.idReserva)
                            : abortarCancelamentoLocal(retry.cancelamentoId);
                } else {
                    String urlBase = peers.get(participante);
                    participanteOk = urlBase != null && ("COMMIT".equals(decisao)
                            ? clienteConsorcio.confirmarCancelamento(
                                    urlBase, retry.cancelamentoId, retry.login, retry.idReserva)
                            : clienteConsorcio.abortarCancelamento(urlBase, retry.cancelamentoId));
                }
                ok = participanteOk && ok;
            }
            if (ok) {
                concluirRetryCancelamento(retry.cancelamentoId);
            } else {
                reagendarRetryCancelamento(retry, decisao);
            }
        }
    }

    private void reagendarRetryCancelamento(RetryCancelamento retry, String decisao) {
        long proximaTentativa = System.currentTimeMillis()
                + Math.min(30_000L, 5_000L * (retry.tentativas + 1));
        agendarRetryCancelamento(retry.cancelamentoId, retry.idReserva, retry.login,
                retry.participantes, proximaTentativa, retry.tentativas + 1, decisao);
    }

    public List<Reserva> listarReservas(String token) {
        Usuario passageiro = userService.validarSessao(token);
        if (passageiro == null) {
            throw new SecurityException("Usuário não autenticado.");
        }
        return reservaService.listarReservasPorPassageiro(passageiro.getLogin());
    }

    public String reservarTrechosRemotos(String loginPassageiro, List<TrechoRef> trechos) {
        if (loginPassageiro == null || loginPassageiro.isBlank() || trechos == null || trechos.isEmpty()) {
            throw new IllegalArgumentException("loginPassageiro e lista de trechos são obrigatórios.");
        }
        Usuario passageiro = userService.buscarPorLogin(loginPassageiro);
        if (passageiro == null) {
            passageiro = new Usuario(loginPassageiro, null, loginPassageiro, TipoUser.PASSAGEIRO);
        }
        List<Trecho> trechosLocais = new ArrayList<>();
        for (TrechoRef ref : trechos) {
            if (ref == null) {
                continue;
            }
            Cidades origem = Cidades.fromString(ref.origem);
            Cidades destino = Cidades.fromString(ref.destino);
            Trecho trecho = caronaService.buscarTrecho(ref.caronaId, origem, destino);
            if (trecho == null) {
                throw new IllegalArgumentException("Trecho remoto não encontrado para o peer: " + ref.caronaId);
            }
            trechosLocais.add(trecho);
        }
        String idReserva = reservaService.efetuarReserva(passageiro, new Itinerario(trechosLocais));
        if (idReserva == null) {
            throw new IllegalStateException("Um ou mais trechos remotos ficaram indisponíveis no peer.");
        }
        return idReserva;
    }

    public boolean cancelarReservaRemota(String loginPassageiro, String idReserva) {
        if (loginPassageiro == null || loginPassageiro.isBlank() || idReserva == null || idReserva.isBlank()) {
            return false;
        }
        Usuario passageiro = userService.buscarPorLogin(loginPassageiro);
        if (passageiro == null) {
            passageiro = new Usuario(loginPassageiro, null, loginPassageiro, TipoUser.PASSAGEIRO);
        }
        return reservaService.cancelarReserva(idReserva, passageiro.getLogin());
    }

    private Map<String, String> extrairMapaRemotas(Evento e) {
        Map<String, String> mapa = new LinkedHashMap<>();
        if (e.reservasRemotas == null) {
            return mapa;
        }
        for (Evento.ReservaDistribuidaRef ref : e.reservasRemotas) {
            if (ref != null && ref.empresaId != null && ref.idRemota != null) {
                mapa.put(ref.empresaId, ref.idRemota);
            }
        }
        return mapa;
    }

    private void registrarReservaPendente(String idLocal, String login, Map<String, String> idsRemotosPorEmpresa) {
        if (idLocal == null || idsRemotosPorEmpresa == null || idsRemotosPorEmpresa.isEmpty()) {
            return;
        }
        reservasDistribuidasPendentes.put(idLocal, new ReservaDistribuidaPendente(login, idsRemotosPorEmpresa));
    }

    private void confirmarReservaPendente(String idLocal) {
        if (idLocal == null) {
            return;
        }
        reservasDistribuidasPendentes.remove(idLocal);
    }

    private void cancelarReservaPendente(String idLocal) {
        if (idLocal == null) {
            return;
        }
        reservasDistribuidasPendentes.remove(idLocal);
    }

    public boolean iniciarTx(String txId, String login, List<String> participantes, List<Trecho> trechos) {
        if (txId == null || txId.isBlank()) {
            return false;
        }
        registrarEstadoTransacao(txId, "INICIADA");
        if (wal != null) {
            wal.adicionar(Evento.txIniciada(txId, login, participantes, trechos == null ? new ArrayList<>()
                    : trechos.stream().map(Trecho::getTrechoId).toList()));
        }
        return true;
    }

    private void recuperarPreparacaoTx(Evento evento) {
        if (evento.login == null || evento.login.isBlank()
                || evento.trechosTx == null || evento.trechosTx.isEmpty()) {
            return;
        }
        List<Trecho> trechos = new ArrayList<>();
        for (String trechoId : evento.trechosTx) {
            Trecho trecho = caronaService.buscarTrechoPorId(trechoId);
            if (trecho == null) {
                System.err.println("[RECUPERACAO] Trecho preparado não encontrado: " + trechoId);
                return;
            }
            trechos.add(trecho);
        }
        long ttlRestante = evento.expiraEm == null
                ? 1L
                : Math.max(1L, evento.expiraEm - System.currentTimeMillis());
        if (!reservaService.prepararTx(evento.txId, evento.login, trechos, ttlRestante)) {
            System.err.println("[RECUPERACAO] Não foi possível restaurar o prepare da transação " + evento.txId);
        }
    }

    public synchronized boolean prepararTxLocal(String txId, String login, List<Trecho> trechos, long ttlMillis) {
        if (txId == null || txId.isBlank() || trechos == null || trechos.isEmpty()) {
            return false;
        }
        String decisao = decisoesTx.get(txId);
        if ("ABORT".equalsIgnoreCase(decisao) || "COMMIT".equalsIgnoreCase(decisao)) {
            return "COMMIT".equalsIgnoreCase(decisao);
        }
        String estadoAtual = getStatusTxLocal(txId);
        if ("PREPARADA".equalsIgnoreCase(estadoAtual) || "COMMIT".equalsIgnoreCase(estadoAtual)) {
            return true;
        }
        if ("ABORT".equalsIgnoreCase(estadoAtual) || "ABORT_CONFIRMADO".equalsIgnoreCase(estadoAtual)) {
            return false;
        }
        if (wal != null) {
            wal.adicionar(Evento.txPreparada(txId, empresaId, login,
                    trechos.stream().map(Trecho::getTrechoId).toList(), System.currentTimeMillis() + ttlMillis));
        }
        registrarEstadoTransacao(txId, "PREPARADA");
        boolean ok = reservaService.prepararTx(txId, login, trechos, ttlMillis);
        if (!ok) {
            registrarEstadoTransacao(txId, "ABORT");
            if (wal != null) {
                wal.adicionar(Evento.txAbort(txId, "PREPARE_REJEITADO_LOCAL"));
            }
        }
        return ok;
    }

    public synchronized boolean confirmarTxLocal(String txId) {
        if (txId == null || txId.isBlank()) {
            return false;
        }
        if ("ABORT".equalsIgnoreCase(decisoesTx.get(txId))) {
            return false;
        }
        String estadoAtual = getStatusTxLocal(txId);
        if ("ABORT".equalsIgnoreCase(estadoAtual) || "ABORT_CONFIRMADO".equalsIgnoreCase(estadoAtual)) {
            return false;
        }
        if (!"COMMIT".equalsIgnoreCase(decisoesTx.get(txId))) {
            if (wal != null) {
                wal.adicionar(Evento.txCommit(txId));
            }
            registrarDecisaoTx(txId, "COMMIT");
            registrarEstadoTransacao(txId, "COMMIT");
        }
        return reservaService.confirmarTx(txId);
    }

    public synchronized boolean abortarTxLocal(String txId, String motivo) {
        if (txId == null || txId.isBlank()) {
            return false;
        }
        if ("COMMIT".equalsIgnoreCase(decisoesTx.get(txId))) {
            return false;
        }
        if ("ABORT".equalsIgnoreCase(decisoesTx.get(txId))) {
            return reservaService.abortarTx(txId);
        }
        String estadoAtual = getStatusTxLocal(txId);
        if ("ABORT".equalsIgnoreCase(estadoAtual) || "ABORT_CONFIRMADO".equalsIgnoreCase(estadoAtual)) {
            return true;
        }
        if ("COMMIT".equalsIgnoreCase(estadoAtual) || "COMMIT_CONFIRMADO".equalsIgnoreCase(estadoAtual)) {
            return false;
        }
        if (wal != null) {
            wal.adicionar(Evento.txAbort(txId, motivo == null ? "ABORT_LOCAL" : motivo));
        }
        registrarDecisaoTx(txId, "ABORT");
        registrarEstadoTransacao(txId, "ABORT");
        boolean ok = reservaService.abortarTx(txId);
        return ok;
    }

    public String getStatusTxLocal(String txId) {
        if (txId == null || txId.isBlank()) {
            return "DESCONHECIDA";
        }
        return transacoesLocais.getOrDefault(txId, reservaService.getTxEstado(txId));
    }

    public void registrarEstadoTransacao(String txId, String estado) {
        if (txId == null || txId.isBlank() || estado == null || estado.isBlank()) {
            return;
        }
        transacoesLocais.put(txId, estado);
    }

    public void registrarParticipantesTx(String txId, List<String> participantes) {
        if (txId == null || txId.isBlank()) {
            return;
        }
        if (participantes == null || participantes.isEmpty()) {
            transacoesParticipantes.remove(txId);
            return;
        }
        transacoesParticipantes.put(txId, new ArrayList<>(participantes));
    }

    private void registrarDecisaoTx(String txId, String decisao) {
        if (txId == null || txId.isBlank() || decisao == null || decisao.isBlank()) {
            return;
        }
        decisoesTx.put(txId, decisao);
    }

    private void registrarRetryTx(Evento evento) {
        if (evento == null || evento.txId == null || evento.motivo == null
                || evento.proximaTentativaEm == null) {
            return;
        }
        List<String> participantes = evento.participantes == null
                ? Collections.emptyList()
                : evento.participantes;
        if (!participantes.isEmpty()) {
            registrarParticipantesTx(evento.txId, participantes);
        }
        registrarDecisaoTx(evento.txId, evento.motivo);
        filaRetentativas.put(evento.txId, new RetryTx(
                evento.txId, evento.motivo, participantes,
                evento.proximaTentativaEm, evento.tentativasRetry));
    }

    private void executarRollbackDistribuido(String txId, String motivo) {
        if ("COMMIT".equalsIgnoreCase(decisoesTx.get(txId))) {
            return;
        }
        if (!"ABORT".equalsIgnoreCase(decisoesTx.get(txId))) {
            if (wal != null) {
                wal.adicionar(Evento.txAbort(txId, motivo));
            }
            registrarDecisaoTx(txId, "ABORT");
            registrarEstadoTransacao(txId, "ABORT");
        }
        reservaService.abortarTx(txId);
        if (!enviarDecisaoTx(txId, "ABORT")) {
            agendarRetryTx(txId, "ABORT", transacoesParticipantes.getOrDefault(txId, Collections.emptyList()));
        }
    }

    private static final class RetryTx {
        private final String txId;
        private final String decisao;
        private final List<String> participantes;
        private final long proximaTentativaEm;
        private final int tentativas;

        private RetryTx(String txId, String decisao, List<String> participantes, long proximaTentativaEm, int tentativas) {
            this.txId = txId;
            this.decisao = decisao;
            this.participantes = participantes == null ? Collections.emptyList() : new ArrayList<>(participantes);
            this.proximaTentativaEm = proximaTentativaEm;
            this.tentativas = tentativas;
        }
    }

    private void agendarRetryTx(String txId, String decisao, List<String> participantes) {
        if (txId == null || txId.isBlank()) {
            return;
        }
        List<String> participantesValidos = participantes == null ? transacoesParticipantes.getOrDefault(txId, Collections.emptyList()) : participantes;
        if (participantesValidos == null || participantesValidos.isEmpty()) {
            return;
        }
        String decisaoRegistrada = decisoesTx.get(txId);
        if (decisaoRegistrada != null && !decisaoRegistrada.equalsIgnoreCase(decisao)) {
            return;
        }
        registrarDecisaoTx(txId, decisao);
        RetryTx retry = new RetryTx(txId, decisao, participantesValidos, System.currentTimeMillis() + 5_000L, 0);
        filaRetentativas.put(txId, retry);
        registrarEstadoTransacao(txId, "RETRY");
        if (wal != null) {
            wal.adicionar(Evento.txRetryScheduled(
                    txId, retry.proximaTentativaEm, decisao, retry.participantes, retry.tentativas));
        }
    }

    private boolean enviarDecisaoTx(String txId, String decisao) {
        if (txId == null || txId.isBlank()) {
            return false;
        }
        List<String> participantes = transacoesParticipantes.getOrDefault(txId, Collections.emptyList());
        if (participantes.isEmpty()) {
            return true;
        }
        boolean ok = true;
        for (String empresa : participantes) {
            if (empresa == null || empresa.isBlank()) {
                ok = false;
                continue;
            }
            if (empresaId.equals(empresa)) {
                boolean participanteOk = "COMMIT".equalsIgnoreCase(decisao)
                        ? (confirmarTxLocal(txId) || "COMMIT".equalsIgnoreCase(getStatusTxLocal(txId)))
                        : (abortarTxLocal(txId, "RECUPERACAO") || "ABORT".equalsIgnoreCase(getStatusTxLocal(txId)));
                ok = participanteOk && ok;
            } else {
                String urlBase = peers.get(empresa);
                if (urlBase == null) {
                    ok = false;
                    continue;
                }
                boolean participanteOk;
                if ("COMMIT".equalsIgnoreCase(decisao)) {
                    participanteOk = clienteConsorcio.confirmarTx(urlBase, txId);
                } else {
                    participanteOk = clienteConsorcio.abortarTx(urlBase, txId);
                }
                ok = participanteOk && ok;
            }
        }
        if (ok && "COMMIT".equalsIgnoreCase(decisao)) {
            if (wal != null) {
                wal.adicionar(Evento.txCommitConfirmado(txId, empresaId));
            }
            registrarEstadoTransacao(txId, "COMMIT_CONFIRMADO");
        } else if (ok && "ABORT".equalsIgnoreCase(decisao)) {
            if (wal != null) {
                wal.adicionar(Evento.txAbortConfirmado(txId, empresaId));
            }
            registrarEstadoTransacao(txId, "ABORT_CONFIRMADO");
        }
        return ok;
    }

    private void processarRetentativasPendentes() {
        long agora = System.currentTimeMillis();
        for (Map.Entry<String, RetryTx> entrada : new ArrayList<>(filaRetentativas.entrySet())) {
            RetryTx retry = entrada.getValue();
            if (retry == null || retry.proximaTentativaEm > agora) {
                continue;
            }
            boolean sucesso = enviarDecisaoTx(retry.txId, retry.decisao);
            if (sucesso) {
                filaRetentativas.remove(retry.txId);
                continue;
            }
            long novaTentativa = agora + Math.min(30_000L, 5_000L * (retry.tentativas + 1));
            RetryTx proxima = new RetryTx(
                    retry.txId, retry.decisao, retry.participantes, novaTentativa, retry.tentativas + 1);
            filaRetentativas.put(retry.txId, proxima);
            if (wal != null) {
                wal.adicionar(Evento.txRetryScheduled(
                        retry.txId, novaTentativa, retry.decisao, retry.participantes, proxima.tentativas));
            }
        }

        for (String txId : reservaService.listarTxsExpiradas()) {
            String estado = getStatusTxLocal(txId);
            if ("PREPARADA".equalsIgnoreCase(estado)) {
                consensoService.sincronizarComRede();
                if (blockchain.getValidarEstado().getEscrowAtivo(txId) != null) {
                    if (!confirmarTxLocal(txId)) {
                        agendarRetryTx(txId, "COMMIT", transacoesParticipantes.get(txId));
                    }
                    continue;
                }
                executarRollbackDistribuido(txId, "TTL_EXPIRADO");
            }
        }
    }

    private void reconciliarTransacoesPendentes() {
        for (Map.Entry<String, String> entrada : new HashMap<>(transacoesLocais).entrySet()) {
            String txId = entrada.getKey();
            String estado = entrada.getValue();
            List<String> participantes = transacoesParticipantes.getOrDefault(txId, Collections.emptyList());
            if (blockchain.getValidarEstado().getEscrowAtivo(txId) != null) {
                if (!"COMMIT".equalsIgnoreCase(decisoesTx.get(txId))) {
                    if (wal != null) {
                        wal.adicionar(Evento.txCommit(txId));
                    }
                    registrarDecisaoTx(txId, "COMMIT");
                    registrarEstadoTransacao(txId, "COMMIT");
                    reservaService.aplicarConfirmacaoTx(txId);
                }
                if (!participantes.isEmpty()
                        && !"COMMIT_CONFIRMADO".equalsIgnoreCase(estado)) {
                    agendarRetryTx(txId, "COMMIT", participantes);
                }
                continue;
            }
            String decisao = decisoesTx.get(txId);
            if ("INICIADA".equalsIgnoreCase(estado) && decisao == null) {
                executarRollbackDistribuido(txId, "RECUPERACAO_INICIADA_SEM_DECISAO");
            } else if ("COMMIT".equalsIgnoreCase(decisao)
                    && !"COMMIT_CONFIRMADO".equalsIgnoreCase(estado)
                    && !participantes.isEmpty()) {
                agendarRetryTx(txId, "COMMIT", participantes);
            } else if ("ABORT".equalsIgnoreCase(decisao)
                    && !"ABORT_CONFIRMADO".equalsIgnoreCase(estado)
                    && !participantes.isEmpty()) {
                agendarRetryTx(txId, "ABORT", participantes);
            }
        }
    }

    private void reconciliarReservasPendentes() {
        for (Map.Entry<String, ReservaDistribuidaPendente> entrada : reservasDistribuidasPendentes.entrySet()) {
            String idLocal = entrada.getKey();
            ReservaDistribuidaPendente reserva = entrada.getValue();
            boolean localExiste = reservaService.existeReservaLocal(idLocal);
            if (localExiste) {
                confirmarReservaPendente(idLocal);
                continue;
            }
            boolean algumaAtiva = false;
            for (Map.Entry<String, String> remote : reserva.idsRemotosPorEmpresa.entrySet()) {
                String urlBase = peers.get(remote.getKey());
                if (urlBase == null) {
                    continue;
                }
                try {
                    String status = clienteConsorcio.consultarStatusReserva(urlBase, remote.getValue(), reserva.login);
                    if ("ATIVA".equalsIgnoreCase(status) || "EXISTE".equalsIgnoreCase(status)) {
                        algumaAtiva = true;
                    }
                } catch (RuntimeException e) {
                    // peer indisponível; a recuperação continua para o próximo peer
                }
            }
            if (!algumaAtiva) {
                rollbackReservasRemotas(reserva.idsRemotosPorEmpresa, reserva.login);
                cancelarReservaPendente(idLocal);
            }
        }
    }

    public String getStatusReservaRemota(String loginPassageiro, String idReserva) {
        if (idReserva == null || idReserva.isBlank()) {
            return "INEXISTENTE";
        }
        boolean localExiste = reservaService.existeReservaLocal(idReserva);
        if (localExiste) {
            return "ATIVA";
        }
        return "INEXISTENTE";
    }

    private void rollbackReservasRemotas(Map<String, String> idsRemotosReservados, String loginPassageiro) {
        if (idsRemotosReservados == null || idsRemotosReservados.isEmpty()) {
            return;
        }
        for (Map.Entry<String, String> remoto : idsRemotosReservados.entrySet()) {
            String empresaPeer = remoto.getKey();
            String idReserva = remoto.getValue();
            String urlBase = peers.get(empresaPeer);
            if (urlBase == null || idReserva == null || idReserva.isBlank()) {
                continue;
            }
            try {
                clienteConsorcio.cancelarReserva(urlBase, loginPassageiro, idReserva);
            } catch (RuntimeException e) {
                System.out.println("[CONSORCIO] rollback remoto falhou para " + empresaPeer + ": " + e.getMessage());
            }
        }
    }

    private static final class ReservaDistribuidaPendente {
        private final String login;
        private final Map<String, String> idsRemotosPorEmpresa;

        private ReservaDistribuidaPendente(String login, Map<String, String> idsRemotosPorEmpresa) {
            this.login = login;
            this.idsRemotosPorEmpresa = new LinkedHashMap<>(idsRemotosPorEmpresa);
        }
    }

    public Trecho getTrechoPorReferencia(String caronaId, Cidades origem, Cidades destino) {
        if (caronaId == null || caronaId.isBlank()) {
            return null;
        }
        return caronaService.buscarTrecho(caronaId, origem, destino);
    }

    //=================================================
    //API
    //=================================================    
    public List<Trecho> getTrechosData(String data){
        return caronaService.listarTrechosPorData(data);
    }


    // Métodos chamados diretamente pela ServidorApi (Passo 3):
    public boolean avaliarPropostaDeBloco(Bloco candidato) {
        return consensoService.avaliarPropostaDePeer(candidato);
    }

    public VotoBloco votarPropostaDeBloco(Bloco candidato) {
        return consensoService.votarPropostaDePeer(candidato);
    }

    public boolean receberCommitDeBloco(Bloco confirmado) {
        return consensoService.receberCommitDePeer(confirmado);
    }

    public boolean isCadeiaLocalValida() {
        return !blockchain.isLedgerCorrompido() && blockchain.isCadeiaValida(blockchain.getCadeia());
    }

    public List<Bloco> getCadeiaBlockchain() {
        return blockchain.getCadeia();
    }

    public String getChavePublicaUsuario(String login) {
        Usuario u = userService.buscarPorLogin(login);
        return u != null ? u.getChavePublica() : null;
    }


    // ==========================================
    // OPERAÇÕES FINANCEIRAS E DE REPUTAÇÃO (LEDGER)
    // ==========================================

    public boolean depositarCreditos(String token, double valor) {
        Usuario u = userService.validarSessao(token);
        if (u == null || valor <= 0) return false;
        return emitirCreditos(u, valor, "Depósito autorizado pelo consórcio");
    }

    private boolean emitirCreditosInicial(Usuario usuario, double valor) {
        if (usuario == null || valor <= 0) return false;
        return emitirCreditos(usuario, valor, "Crédito inicial ao cadastrar");
    }

    private boolean emitirCreditos(Usuario usuario, double valor, String descricao) {
        java.security.PublicKey chaveEmpresa =
                chavesEmpresasConsorcio.get(empresaId);
        if (chaveEmpresa == null) return false;

        Transacao tx = new Transacao(
                TipoTransacao.DEPOSITO,
                CriptoUtil.chaveParaString(chaveEmpresa),
                Map.of(usuario.getChavePublica(), valor),
                null,
                null,
                descricao
        );
        tx.assinarTransacao(chavePrivadaEmpresa);
        return consensoService.proporEConfirmarTransacao(tx);
    }

    public boolean concluirViagem(String token, String idItinerario) {
        Usuario solicitante = userService.validarSessao(token);
        if (solicitante == null) return false;
        ValidarEstado.EscrowRegistro escrow =
                blockchain.getValidarEstado().getEscrowAtivo(idItinerario);
        if (escrow == null) return false;

        Transacao txRelease = new Transacao(
                TipoTransacao.ESCROW_RELEASE,
                solicitante.getChavePublica(),
                escrow.divisaoMotoristas,
                idItinerario,
                null,
                "Viagem concluída - repasse aos motoristas"
        );
        txRelease.assinarTransacao(crypto.CriptoUtil.stringParaChavePrivada(solicitante.getChavePrivada()));
        return consensoService.proporEConfirmarTransacao(txRelease);
    }

    public boolean cancelarComEstornoLedger(String token, String idItinerario, boolean ignorado) {
        return cancelarViagem(token, idItinerario);
    }

    public boolean registrarAvaliacao(String token, String chavePublicaAvaliado, String idItinerario, int nota, String comentario) {
        Usuario autor = userService.validarSessao(token);
        if (autor == null) return false;
        Transacao tx = new Transacao(
                TipoTransacao.AVALIACAO,
                autor.getChavePublica(),
                Map.of(chavePublicaAvaliado, 0.0),
                idItinerario,
                nota,
                comentario
        );
        tx.assinarTransacao(crypto.CriptoUtil.stringParaChavePrivada(autor.getChavePrivada()));
        return consensoService.proporEConfirmarTransacao(tx);
    }

    public boolean registrarOcorrencia(String token, String chavePublicaDenunciado, String idItinerario, String motivo) {
        Usuario autor = userService.validarSessao(token);
        if (autor == null) return false;
        Transacao tx = new Transacao(
                TipoTransacao.OCORRENCIA,
                autor.getChavePublica(),
                Map.of(chavePublicaDenunciado, 0.0),
                idItinerario,
                null,
                motivo
        );
        tx.assinarTransacao(crypto.CriptoUtil.stringParaChavePrivada(autor.getChavePrivada()));
        return consensoService.proporEConfirmarTransacao(tx);
    }

    public Map<String, Object> consultarCarteiraEReputacao(String token) {
        Usuario u = userService.validarSessao(token);
        if (u == null) return Collections.emptyMap();
        String pub = u.getChavePublica();
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("chavePublica", pub);
        info.put("saldoDisponivel", blockchain.getValidarEstado().getSaldoDisponivel(pub));
        info.put("saldoBloqueado", blockchain.getValidarEstado().getSaldoBloqueado(pub));
        info.put("notaMedia", blockchain.getValidarEstado().getMediaReputacao(pub));
        info.put("ocorrencias", blockchain.getValidarEstado().getOcorrencias(pub));
        return info;
    }

    public List<Transacao> auditarLedger(String filtroItinerarioOuChave) {
        return blockchain.auditarPorItinerarioOuUsuario(filtroItinerarioOuChave);
    }
}