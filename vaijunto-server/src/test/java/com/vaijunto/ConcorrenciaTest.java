package com.vaijunto;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import model.Cidades;
import model.TipoUser;
import crypto.CriptoUtil;
import network.DTORequest;
import network.DTOResponse;
import network.JsonUtil;
import server.ClientHandler;

public class ConcorrenciaTest {
    private ServidorDeTeste servidor;

    @Before
    public void iniciarServidor() throws IOException {
        servidor = new ServidorDeTeste();
        servidor.iniciar();
    }

    @After
    public void pararServidor() throws IOException {
        servidor.close();
    }

    @Test
    public void deveCadastrarUsuariosDiferentesSimultaneamente() throws Exception {
        int quantidade = 100;
        ExecutorService executor = Executors.newFixedThreadPool(quantidade);
        CountDownLatch inicio = new CountDownLatch(1);
        List<Future<DTOResponse<?>>> tarefas = new ArrayList<>();

        try {
            for (int i = 0; i < quantidade; i++) {
                final int indice = i;
                tarefas.add(executor.submit(() -> {
                    try (ClienteDeTeste client = novoCliente()) {
                        inicio.await();
                        return client.cadastro("concorrente-" + indice, "senha", TipoUser.PASSAGEIRO);
                    }
                }));
            }

            inicio.countDown();
            int sucessos = 0;
            for (Future<DTOResponse<?>> tarefa : tarefas) {
                if (tarefa.get(30, TimeUnit.SECONDS).isSucesso()) {
                    sucessos++;
                }
            }
            assertEquals(quantidade, sucessos);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void deveAceitarSomenteUmCadastroDoMesmoLogin() throws Exception {
        int quantidade = 20;
        ExecutorService executor = Executors.newFixedThreadPool(quantidade);
        CountDownLatch inicio = new CountDownLatch(1);
        List<Future<DTOResponse<?>>> tarefas = new ArrayList<>();

        try {
            for (int i = 0; i < quantidade; i++) {
                tarefas.add(executor.submit(() -> {
                    try (ClienteDeTeste client = novoCliente()) {
                        inicio.await();
                        return client.cadastro("login-compartilhado", "senha", TipoUser.PASSAGEIRO);
                    }
                }));
            }

            inicio.countDown();
            int sucessos = 0;
            for (Future<DTOResponse<?>> tarefa : tarefas) {
                if (tarefa.get(30, TimeUnit.SECONDS).isSucesso()) {
                    sucessos++;
                }
            }
            assertEquals(1, sucessos);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void depositoSolicitadoPeloUsuarioERecusado() throws Exception {
        try (ClienteDeTeste client = novoCliente()) {
            assertTrue(client.cadastro("sem-deposito", "senha", TipoUser.PASSAGEIRO).isSucesso());
            String token = fazerLogin(client, "sem-deposito");
            DTORequest pedido = new DTORequest();
            pedido.setAcao("DEPOSITAR");
            pedido.setToken(token);
            pedido.setValor(25.0);
            DTOResponse<?> resposta = client.enviar(pedido);
            assertFalse(resposta.isSucesso());
            assertTrue(resposta.getMensagem().contains("desabilitados"));
        }
    }

    @Test
    public void motoristaNaoPodeReservarSuaCaronaAposMudarDeTipo() throws Exception {
        try (ClienteDeTeste client = novoCliente()) {
            assertTrue(client.cadastro("motorista-proprio", "senha", TipoUser.MOTORISTA).isSucesso());
            String token = fazerLogin(client, "motorista-proprio");
            assertTrue(client.oferecerCarona(token, "2099-12-31", "10:00",
                    List.of("VALENTINE", "RHODES"), List.of(25.0), 1).isSucesso());
            DTORequest mudanca = ClienteDeTeste.request("MUDAR_TIPO_USUARIO");
            mudanca.setToken(token);
            mudanca.setTipoUser(TipoUser.PASSAGEIRO);
            assertTrue(client.enviar(mudanca).isSucesso());
            DTORequest carteira = ClienteDeTeste.request("CONSULTAR_CARTEIRA");
            carteira.setToken(token);
            Map<?, ?> antes = (Map<?, ?>) client.enviar(carteira).getDados();

            assertTrue(client.buscarViagens("VALENTINE", "RHODES", "2099-12-31").isSucesso());
            DTOResponse<?> resposta = client.reservar(0, token);
            assertFalse(resposta.isSucesso());
            assertTrue(resposta.getMensagem().contains("carona oferecida por você"));
            Map<?, ?> depois = (Map<?, ?>) client.enviar(carteira).getDados();
            assertEquals(antes.get("saldoDisponivel"), depois.get("saldoDisponivel"));
            assertEquals(antes.get("saldoBloqueado"), depois.get("saldoBloqueado"));
            DTOResponse<?> busca = client.buscarViagens("VALENTINE", "RHODES", "2099-12-31");
            assertTrue(((List<?>) busca.getDados()).size() > 0);
        }
    }

    @Test
    public void deveReservarTrechoDeOutraEmpresa() throws Exception {
        ServerSocket socketPeer = new ServerSocket(0);
        int portaPeer = socketPeer.getLocalPort();
        socketPeer.close();

        ServerSocket socketLocal = new ServerSocket(0);
        int portaLocal = socketLocal.getLocalPort();
        socketLocal.close();
        Map<String, String> peersLocal = new java.util.LinkedHashMap<>();
        Map<String, String> peersPeer = new java.util.LinkedHashMap<>();
        peersLocal.put("EMPRESA_B", "http://127.0.0.1:" + portaPeer);
        peersPeer.put("EMPRESA_A", "http://127.0.0.1:" + portaLocal);
        java.nio.file.Path dataDir = java.nio.file.Files.createTempDirectory("vaijunto-peer-reservation");
        KeyPair empresaA = CriptoUtil.gerarParDeChaves();
        KeyPair empresaB = CriptoUtil.gerarParDeChaves();
        Map<String, java.security.PublicKey> roster = Map.of(
                "EMPRESA_A", empresaA.getPublic(), "EMPRESA_B", empresaB.getPublic());
        controller.GegenciarGeral peer = new controller.GegenciarGeral(null, "EMPRESA_B", peersPeer,
                dataDir.resolve("ledger-b.json").toString(), empresaB, roster);
        controller.GegenciarGeral local = new controller.GegenciarGeral(null, "EMPRESA_A", peersLocal,
                dataDir.resolve("ledger-a.json").toString(), empresaA, roster);
        api.ServidorApi apiLocal = new api.ServidorApi(portaLocal, "EMPRESA_A", "vaijunto-local-token", local);
        api.ServidorApi apiPeer = new api.ServidorApi(portaPeer, "EMPRESA_B", "vaijunto-local-token", peer);
        apiLocal.iniciar();
        apiPeer.iniciar();

        try {
            KeyPair carteiraPassageiro = CriptoUtil.gerarParDeChaves();
            String chavePassageiro = CriptoUtil.chaveParaString(carteiraPassageiro.getPublic());
            assertTrue(local.cadastrarUsuario(
                    "passageiro-distribuido", "senha", TipoUser.PASSAGEIRO, chavePassageiro));
            String tokenPassageiro = local.fazerLogin("passageiro-distribuido", "senha");
            assertTrue(peer.cadastrarUsuario(
                    "passageiro-distribuido", "senha", TipoUser.PASSAGEIRO, chavePassageiro));
            String tokenPeer = peer.fazerLogin("passageiro-distribuido", "senha");

            KeyPair carteiraMotorista = CriptoUtil.gerarParDeChaves();
            assertTrue(peer.cadastrarUsuario("motorista-peer", "senha", TipoUser.MOTORISTA,
                    CriptoUtil.chaveParaString(carteiraMotorista.getPublic())));
            String tokenMotorista = peer.fazerLogin("motorista-peer", "senha");
            String idCarona = peer.oferecerCarona(
                    tokenMotorista,
                    List.of(Cidades.VALENTINE, Cidades.RHODES),
                    "2099-12-31",
                    "10:00",
                    2,
                    true,
                    List.of(25.0));
            assertNotNull(idCarona);

            List<model.Itinerario> itinerarios = local.buscarViagens(Cidades.VALENTINE, Cidades.RHODES, "2099-12-31");
            assertTrue("Deveria encontrar a viagem do peer", !itinerarios.isEmpty());
            model.Trecho trechoRemoto = itinerarios.get(0).getTrechos().get(0);
            assertEquals("motorista-peer", trechoRemoto.getMotorista());
            assertEquals("EMPRESA_B", trechoRemoto.getEmpresaId());
            assertNotNull(trechoRemoto.getChavePublicaMotorista());

            DTORequest autorizacao = new DTORequest();
            autorizacao.setAcao("RESERVAR");
            autorizacao.setNonce(UUID.randomUUID().toString());
            Map<String, Double> rateio = new java.util.TreeMap<>();
            itinerarios.get(0).getTrechos().stream()
                    .sorted(java.util.Comparator.comparing(model.Trecho::getTrechoId))
                    .forEach(trecho -> rateio.merge(
                            trecho.getChavePublicaMotorista(), trecho.getPreco(), Double::sum));
            autorizacao.setDestinatariosAutorizados(rateio);
            autorizacao.setTimestampPartida(itinerarios.get(0).getTimestampPartida());
            autorizacao.setEmpresaRecebedora(itinerarios.get(0).getEmpresaRecebedora());
            Map<String, Map<String, Double>> empresas = new java.util.TreeMap<>();
            itinerarios.get(0).getTrechos().stream()
                    .sorted(java.util.Comparator.comparing(model.Trecho::getTrechoId))
                    .forEach(trecho -> empresas.computeIfAbsent(trecho.getChavePublicaEmpresa(),
                            k -> new java.util.TreeMap<>()).merge(
                                    trecho.getChavePublicaMotorista(), trecho.getPreco(), Double::sum));
            autorizacao.setRateioPorEmpresa(empresas);
            autorizacao.setLogin("passageiro-distribuido");
            autorizacao.setTrechosAutorizados(itinerarios.get(0).getTrechos().stream()
                    .map(model.Trecho::getTrechoId).sorted().toList());
            autorizacao.setAssinatura(CriptoUtil.assinar(
                    autorizacao.getDadosParaAssinatura(), carteiraPassageiro.getPrivate()));
            local.iniciarAutorizacaoUsuario(autorizacao);
            String idReserva;
            try {
                idReserva = local.reservarViagem(tokenPassageiro, itinerarios.get(0));
            } finally {
                local.limparAutorizacaoUsuario();
            }
            assertNotNull(idReserva);
            assertTrue("Reserva distribuída não foi registrada no peer", !peer.listarReservas(tokenPeer).isEmpty());
        } finally {
            apiPeer.parar();
            apiLocal.parar();
            java.nio.file.Files.deleteIfExists(dataDir.resolve("ledger-a.json"));
            java.nio.file.Files.deleteIfExists(dataDir.resolve("ledger-b.json"));
            java.nio.file.Files.deleteIfExists(dataDir);
        }
    }

    @Test
    public void reservasSimultaneasNaoPodemExcederAsVagas() throws Exception {
        int vagas = 3;
        int quantidadePassageiros = 12;
        String data = "2099-12-31";

        try (ClienteDeTeste motorista = novoCliente()) {
            assertTrue(motorista.cadastro("motorista-concorrente", "senha", TipoUser.MOTORISTA).isSucesso());
            String tokenMotorista = fazerLogin(motorista, "motorista-concorrente");
            DTOResponse<?> oferta = motorista.oferecerCarona(
                    tokenMotorista,
                    data,
                    "10:00",
                    List.of("VALENTINE", "RHODES"),
                    List.of(25.0),
                    vagas);
            assertTrue(oferta.getMensagem(), oferta.isSucesso());
        }

        ExecutorService executor = Executors.newFixedThreadPool(quantidadePassageiros);
        CountDownLatch buscasConcluidas = new CountDownLatch(quantidadePassageiros);
        CountDownLatch iniciarReservas = new CountDownLatch(1);
        List<Future<Boolean>> tarefas = new ArrayList<>();

        try {
            for (int i = 0; i < quantidadePassageiros; i++) {
                final int indice = i;
                tarefas.add(executor.submit(() -> {
                            try (ClienteDeTeste passageiro = novoCliente()) {
                        String login = "passageiro-concorrente-" + indice;
                        assertTrue(passageiro.cadastro(login, "senha", TipoUser.PASSAGEIRO).isSucesso());
                        String token = fazerLogin(passageiro, login);
                        DTOResponse<?> busca = passageiro.buscarViagens("VALENTINE", "RHODES", data);
                        assertTrue(busca.getMensagem(), busca.isSucesso());
                        assertNotNull(busca.getDados());
                        buscasConcluidas.countDown();
                        iniciarReservas.await();
                        return passageiro.reservar(0, token).isSucesso();
                    }
                }));
            }

            assertTrue("Nem todos os clientes concluíram a busca",
                    buscasConcluidas.await(15, TimeUnit.SECONDS));
            iniciarReservas.countDown();

            int reservasConfirmadas = 0;
            for (Future<Boolean> tarefa : tarefas) {
                if (tarefa.get(15, TimeUnit.SECONDS)) {
                    reservasConfirmadas++;
                }
            }
            assertEquals(vagas, reservasConfirmadas);
        } finally {
            iniciarReservas.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    public void rejeitaMutacaoSemAssinaturaDaCarteira() throws Exception {
        try (ClienteDeTeste client = novoCliente()) {
            assertTrue(client.cadastro("sem-assinatura", "senha", TipoUser.MOTORISTA).isSucesso());
            String token = fazerLogin(client, "sem-assinatura");
            DTORequest request = ClienteDeTeste.DTORequestTestHelper.ofertaSemAssinatura(token);
            DTOResponse<?> resposta = client.enviarSemAssinar(request);
            assertTrue(resposta.getMensagem(), !resposta.isSucesso());
        }
    }

    @Test
    public void consultaConciliacaoPorTcpERejeitaMesInvalido() throws Exception {
        try (ClienteDeTeste client = novoCliente()) {
            DTORequest request = ClienteDeTeste.request("CONCILIAR_MES");
            request.setData("2026-12");
            DTOResponse<?> resposta = client.enviar(request);
            assertTrue(resposta.getMensagem(), resposta.isSucesso());
            assertTrue(resposta.getDados() instanceof Map<?, ?>);
            Map<?, ?> dados = (Map<?, ?>) resposta.getDados();
            assertEquals("2026-12", dados.get("mes"));
            assertEquals("UTC", dados.get("fuso"));
            assertEquals(Boolean.TRUE, dados.get("completo"));
            request.setData("2026-13");
            assertFalse(client.enviar(request).isSucesso());
        }
    }

    private ClienteDeTeste novoCliente() throws IOException {
        return new ClienteDeTeste("127.0.0.1", servidor.getPorta());
    }

    private static String fazerLogin(ClienteDeTeste client, String login) throws IOException {
        DTOResponse<?> resposta = client.login(login, "senha");
        assertTrue(resposta.getMensagem(), resposta.isSucesso());
        assertTrue(resposta.getDados() instanceof Map<?, ?>);
        Map<?, ?> dados = (Map<?, ?>) resposta.getDados();
        assertNotNull(dados.get("token"));
        return String.valueOf(dados.get("token"));
    }

    private static final class ClienteDeTeste implements AutoCloseable {
        private final Socket socket;
        private final BufferedReader reader;
        private final PrintWriter writer;
        private KeyPair wallet;
        private String loginAtual;
        private List<?> ultimosItinerarios = List.of();

        private ClienteDeTeste(String host, int porta) throws IOException {
            socket = new Socket(host, porta);
            socket.setSoTimeout(30_000);
            reader = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            writer = new PrintWriter(socket.getOutputStream(), true);
        }

        private DTOResponse<?> cadastro(String login, String senha, TipoUser tipo) throws IOException {
            wallet = CriptoUtil.gerarParDeChaves();
            DTORequest request = request("CADASTRAR");
            request.setLogin(login);
            request.setSenha(senha);
            request.setTipoUser(tipo);
            request.setChavePublica(CriptoUtil.chaveParaString(wallet.getPublic()));
            return enviar(request);
        }

        private DTOResponse<?> login(String login, String senha) throws IOException {
            DTORequest request = request("LOGIN");
            request.setLogin(login);
            request.setSenha(senha);
            if (wallet != null) {
                request.setChavePublica(CriptoUtil.chaveParaString(wallet.getPublic()));
            }
            DTOResponse<?> resposta = enviar(request);
            if (resposta.isSucesso()) loginAtual = login;
            return resposta;
        }

        private DTOResponse<?> oferecerCarona(String token, String data, String hora,
                List<String> rota, List<Double> precos, int vagas) throws IOException {
            DTORequest request = request("OFERECER_CARONA");
            request.setToken(token);
            request.setData(data);
            request.setHora(hora);
            request.setRota(rota);
            request.setPrecos(precos);
            request.setVagas(vagas);
            request.setAtivaOuNao(true);
            return enviar(request);
        }

        private DTOResponse<?> buscarViagens(String origem, String destino, String data)
                throws IOException {
            DTORequest request = request("BUSCAR_VIAGENS");
            request.setOrigem(origem);
            request.setDestino(destino);
            request.setData(data);
            DTOResponse<?> resposta = enviar(request);
            ultimosItinerarios = resposta.isSucesso() && resposta.getDados() instanceof List<?> lista
                    ? new ArrayList<>(lista) : List.of();
            return resposta;
        }

        private DTOResponse<?> reservar(int indice, String token) throws IOException {
            if (indice < 0 || indice >= ultimosItinerarios.size()
                    || !(ultimosItinerarios.get(indice) instanceof Map<?, ?> itinerario)
                    || !(itinerario.get("trechos") instanceof List<?> trechos)) {
                throw new IOException("Refaça a busca antes de reservar.");
            }
            DTORequest request = request("RESERVAR");
            request.setIndiceItinerario(indice);
            request.setToken(token);
            request.setLogin(loginAtual);
            List<Map<?, ?>> ordenados = new ArrayList<>();
            for (Object item : trechos) {
                if (!(item instanceof Map<?, ?> trecho)) {
                    throw new IOException("Trecho inválido no itinerário.");
                }
                ordenados.add(trecho);
            }
            List<String> ids = new ArrayList<>();
            for (Map<?, ?> trecho : ordenados) {
                ids.add(trecho.get("empresaId") + ":" + trecho.get("caronaId") + ":"
                        + trecho.get("cidadeOrigem") + ">" + trecho.get("cidadeDestino"));
            }
            ids.sort(String::compareTo);
            request.setTrechosAutorizados(ids);
            ordenados.sort(java.util.Comparator.comparing(trecho -> trecho.get("empresaId") + ":"
                    + trecho.get("caronaId") + ":" + trecho.get("cidadeOrigem") + ">" + trecho.get("cidadeDestino")));
            Map<String, Double> rateio = new java.util.TreeMap<>();
            Map<String, Map<String, Double>> empresas = new java.util.TreeMap<>();
            for (Map<?, ?> trecho : ordenados) {
                Object chave = trecho.get("chavePublicaMotorista");
                Object preco = trecho.get("preco");
                if (!(chave instanceof String publicKey) || !(preco instanceof Number valor)) {
                    throw new IOException("Carteira ou preço ausente no itinerário.");
                }
                rateio.merge(publicKey, valor.doubleValue(), Double::sum);
                if (!(trecho.get("chavePublicaEmpresa") instanceof String empresa)) {
                    throw new IOException("Empresa ausente no itinerário.");
                }
                empresas.computeIfAbsent(empresa, k -> new java.util.TreeMap<>())
                        .merge(publicKey, valor.doubleValue(), Double::sum);
            }
            request.setDestinatariosAutorizados(rateio);
            request.setRateioPorEmpresa(empresas);
            if (!(itinerario.get("timestampPartida") instanceof Number partida)) {
                throw new IOException("Horário de partida ausente no itinerário.");
            }
            request.setTimestampPartida(partida.longValue());
            if (!(itinerario.get("empresaRecebedora") instanceof String empresaRecebedora)) {
                throw new IOException("Empresa recebedora ausente no itinerário.");
            }
            request.setEmpresaRecebedora(empresaRecebedora);
            return enviar(request);
        }

        private DTOResponse<?> enviar(DTORequest request) throws IOException {
            if (Set.of("OFERECER_CARONA", "RESERVAR", "DEPOSITAR", "MUDAR_TIPO_USUARIO").contains(request.getAcao())) {
                if (wallet == null) {
                    throw new IOException("Carteira de teste não foi criada.");
                }
                request.setNonce(UUID.randomUUID().toString());
                request.setAssinatura(CriptoUtil.assinar(
                        request.getDadosParaAssinatura(), wallet.getPrivate()));
            }
            writer.println(JsonUtil.paraJson(request));
            String resposta = reader.readLine();
            if (resposta == null) {
                throw new IOException("Servidor encerrou a conexão.");
            }
            return JsonUtil.paraObject(resposta, DTOResponse.class);
        }

        private DTOResponse<?> enviarSemAssinar(DTORequest request) throws IOException {
            writer.println(JsonUtil.paraJson(request));
            String resposta = reader.readLine();
            if (resposta == null) {
                throw new IOException("Servidor encerrou a conexão.");
            }
            return JsonUtil.paraObject(resposta, DTOResponse.class);
        }

        private static DTORequest request(String acao) {
            DTORequest request = new DTORequest();
            request.setAcao(acao);
            return request;
        }

        private static final class DTORequestTestHelper {
            private static DTORequest ofertaSemAssinatura(String token) {
                DTORequest request = new DTORequest();
                request.setAcao("OFERECER_CARONA");
                request.setToken(token);
                request.setData("2099-12-31");
                request.setHora("10:00");
                request.setRota(List.of("VALENTINE", "RHODES"));
                request.setPrecos(List.of(20.0));
                request.setVagas(1);
                request.setAtivaOuNao(true);
                return request;
            }
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }

    private static final class ServidorDeTeste implements AutoCloseable {
        private final ServerSocket socket;
        private final java.nio.file.Path dataDir;
        private final controller.GegenciarGeral gerenciador;
        private final ExecutorService clientes = Executors.newCachedThreadPool();
        private volatile boolean executando;
        private Thread aceitador;

        private ServidorDeTeste() throws IOException {
            socket = new ServerSocket(0);
            dataDir = java.nio.file.Files.createTempDirectory("vaijunto-concorrencia");
            gerenciador = new controller.GegenciarGeral(
                    null, "LOCAL", Map.of(), dataDir.resolve("ledger.json").toString());
        }

        private int getPorta() {
            return socket.getLocalPort();
        }

        private void iniciar() {
            executando = true;
            aceitador = new Thread(() -> {
                while (executando) {
                    try {
                        Socket cliente = socket.accept();
                        clientes.submit(new ClientHandler(cliente, gerenciador));
                    } catch (IOException erro) {
                        if (executando) {
                            throw new RuntimeException("Falha no servidor de teste", erro);
                        }
                    }
                }
            }, "servidor-de-teste-aceitador");
            aceitador.setDaemon(true);
            aceitador.start();
        }

        @Override
        public void close() throws IOException {
            executando = false;
            socket.close();
            clientes.shutdownNow();
            gerenciador.encerrar();
            java.nio.file.Files.deleteIfExists(dataDir.resolve("ledger.json"));
            java.nio.file.Files.deleteIfExists(dataDir);
        }
    }
}
