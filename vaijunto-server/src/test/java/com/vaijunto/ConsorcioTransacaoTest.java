package com.vaijunto;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import api.ClienteConsorcio;
import api.MonitorPeers;
import api.ServidorApi;
import controller.GegenciarGeral;
import model.Cidades;
import model.Itinerario;
import model.TipoUser;
import model.Trecho;
import network.DTORequest;
import wal.Wal;
import wal.Evento;
import wal.TipoEvento;
import crypto.CriptoUtil;

public class ConsorcioTransacaoTest {
    private static final String TOKEN = "vaijunto-local-token";
    private final List<ServidorNode> nodes = new ArrayList<>();
    private final Map<String, KeyPair> carteirasUsuarios = new ConcurrentHashMap<>();
    private Map<String, KeyPair> companyKeys;
    private Map<String, java.security.PublicKey> publicRoster;

    @Before
    public void iniciarConsorcio() throws Exception {
        nodes.clear();
        Map<String, String> peersA = new LinkedHashMap<>();
        Map<String, String> peersB = new LinkedHashMap<>();
        Map<String, String> peersC = new LinkedHashMap<>();

        ServidorNode a = novoNo("EMPRESA_A", peersA);
        ServidorNode b = novoNo("EMPRESA_B", peersB);
        ServidorNode c = novoNo("EMPRESA_C", peersC);

        peersA.put("EMPRESA_B", b.baseUrl);
        peersA.put("EMPRESA_C", c.baseUrl);
        peersB.put("EMPRESA_A", a.baseUrl);
        peersB.put("EMPRESA_C", c.baseUrl);
        peersC.put("EMPRESA_A", a.baseUrl);
        peersC.put("EMPRESA_B", b.baseUrl);

        companyKeys = Map.of(
                "EMPRESA_A", CriptoUtil.gerarParDeChaves(),
                "EMPRESA_B", CriptoUtil.gerarParDeChaves(),
                "EMPRESA_C", CriptoUtil.gerarParDeChaves());
        publicRoster = new LinkedHashMap<>();
        companyKeys.forEach((id, pair) -> publicRoster.put(id, pair.getPublic()));
        a.geral = new GegenciarGeral(new Wal(a.walPath), "EMPRESA_A", peersA,
                Path.of(a.walPath).resolveSibling("ledger.json").toString(),
                companyKeys.get("EMPRESA_A"), publicRoster);
        b.geral = new GegenciarGeral(new Wal(b.walPath), "EMPRESA_B", peersB,
                Path.of(b.walPath).resolveSibling("ledger.json").toString(),
                companyKeys.get("EMPRESA_B"), publicRoster);
        c.geral = new GegenciarGeral(new Wal(c.walPath), "EMPRESA_C", peersC,
                Path.of(c.walPath).resolveSibling("ledger.json").toString(),
                companyKeys.get("EMPRESA_C"), publicRoster);

        a.api = new ServidorApi(a.portaHttp, "EMPRESA_A", TOKEN, a.geral);
        b.api = new ServidorApi(b.portaHttp, "EMPRESA_B", TOKEN, b.geral);
        c.api = new ServidorApi(c.portaHttp, "EMPRESA_C", TOKEN, c.geral);

        a.api.iniciar();
        b.api.iniciar();
        c.api.iniciar();

        a.geral.setMonitorPeers(null);
        b.geral.setMonitorPeers(null);
        c.geral.setMonitorPeers(null);

        nodes.add(a);
        nodes.add(b);
        nodes.add(c);
    }

    @After
    public void fecharConsorcio() {
        for (ServidorNode node : nodes) {
            if (node.monitor != null) {
                node.monitor.parar();
            }
            if (node.api != null) {
                node.api.parar();
            }
            if (node.geral != null) node.geral.encerrar();
        }
    }

    @Test
    public void deveConfirmarApenasUmUltimoAssentoEmConcorrencia() throws Exception {
        ServidorNode empresaA = nodes.get(0);
        ServidorNode empresaB = nodes.get(1);

        assertTrue(cadastrarUsuario(empresaB.geral, "motorista-ultimo-assento", "senha", TipoUser.MOTORISTA));
        String tokenMotorista = empresaB.geral.fazerLogin("motorista-ultimo-assento", "senha");
        String idCarona = empresaB.geral.oferecerCarona(
                tokenMotorista,
                List.of(Cidades.VALENTINE, Cidades.RHODES),
                "2099-12-31",
                "10:00",
                1,
                true,
                List.of(25.0));
        assertNotNull(idCarona);

        List<Itinerario> itinerarios = empresaA.geral.buscarViagens(Cidades.VALENTINE, Cidades.RHODES, "2099-12-31");
        assertFalse("Deveria encontrar a rota da empresa B", itinerarios.isEmpty());

        ExecutorService executor = Executors.newFixedThreadPool(8);
        CountDownLatch inicio = new CountDownLatch(1);
        List<Future<String>> tarefas = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            final int indice = i;
            tarefas.add(executor.submit(() -> {
                String login = "passageiro-ultimo-" + indice;
                cadastrarUsuario(empresaA.geral, login, "senha", TipoUser.PASSAGEIRO);
                String token = empresaA.geral.fazerLogin(login, "senha");
                inicio.await();
                return reservarViagem(empresaA.geral, login, token, itinerarios.get(0));
            }));
        }

        inicio.countDown();
        int confirmados = 0;
        for (Future<String> tarefa : tarefas) {
            String resultado = tarefa.get(20, TimeUnit.SECONDS);
            if (resultado != null && !resultado.isBlank()) {
                confirmados++;
            }
        }
        executor.shutdownNow();

        assertEquals("Deveria haver exatamente 1 assento confirmado para a última vaga.", 1, confirmados);
    }

    @Test
    public void passageiroConfirmadoApareceNaConsultaDoMotorista() {
        ServidorNode empresaA = nodes.get(0);
        ServidorNode empresaB = nodes.get(1);
        assertTrue(cadastrarUsuario(empresaA.geral, "passageiro-visivel", "senha", TipoUser.PASSAGEIRO));
        assertTrue(cadastrarUsuario(empresaB.geral, "motorista-visivel", "senha", TipoUser.MOTORISTA));
        String tokenPassageiro = empresaA.geral.fazerLogin("passageiro-visivel", "senha");
        String tokenMotorista = empresaB.geral.fazerLogin("motorista-visivel", "senha");
        String idCarona = empresaB.geral.oferecerCarona(
                tokenMotorista, List.of(Cidades.VALENTINE, Cidades.RHODES),
                "2099-12-31", "10:00", 2, true, List.of(25.0));
        assertNotNull(idCarona);

        List<Itinerario> itinerarios =
                empresaA.geral.buscarViagens(Cidades.VALENTINE, Cidades.RHODES, "2099-12-31");
        assertFalse(itinerarios.isEmpty());
        assertNotNull(reservarViagem(
                empresaA.geral, "passageiro-visivel", tokenPassageiro, itinerarios.get(0)));

        Map<String, List<String>> passageiros =
                empresaB.geral.consultarPassageiros(tokenMotorista, idCarona);
        assertNotNull(passageiros);
        assertTrue(passageiros.values().stream().anyMatch(lista -> lista.contains("passageiro-visivel")));
    }

    @Test
    public void buscaExibeReputacaoEOcorrenciasDoMotoristaRemoto() {
        GegenciarGeral empresaA = nodes.get(0).geral;
        GegenciarGeral empresaB = nodes.get(1).geral;
        assertTrue(cadastrarUsuario(empresaA, "passageiro-reputacao", "senha", TipoUser.PASSAGEIRO));
        assertTrue(cadastrarUsuario(empresaB, "motorista-reputacao", "senha", TipoUser.MOTORISTA));
        String passageiro = empresaA.fazerLogin("passageiro-reputacao", "senha");
        String motorista = empresaB.fazerLogin("motorista-reputacao", "senha");
        String chave = CriptoUtil.chaveParaString(carteirasUsuarios.get("motorista-reputacao").getPublic());
        assertNotNull(empresaB.oferecerCarona(motorista, List.of(Cidades.VALENTINE, Cidades.RHODES),
                "2020-01-01", "10:00", 2, true, List.of(25.0)));
        Itinerario inicial = empresaA.buscarViagens(Cidades.VALENTINE, Cidades.RHODES, "2020-01-01").get(0);
        assertEquals(0, inicial.getReputacaoMotoristas().get(chave).get("quantidadeAvaliacoes"));
        String id = reservarViagem(empresaA, "passageiro-reputacao", passageiro, inicial);
        assertNotNull(id);

        DTORequest conclusao = criarAutorizacao("passageiro-reputacao", "CONCLUIR_VIAGEM");
        conclusao.setIdItinerario(id);
        conclusao.setAssinatura(CriptoUtil.assinar(conclusao.getDadosParaAssinatura(),
                carteirasUsuarios.get("passageiro-reputacao").getPrivate()));
        empresaA.iniciarAutorizacaoUsuario(conclusao);
        try {
            assertTrue(empresaA.concluirViagem(passageiro, id));
        } finally {
            empresaA.limparAutorizacaoUsuario();
        }

        for (String acao : List.of("AVALIAR", "OCORRENCIA")) {
            DTORequest pedido = criarAutorizacao("passageiro-reputacao", acao);
            pedido.setIdItinerario(id);
            pedido.setChavePublicaAlvo(chave);
            pedido.setDescricao("Atraso na partida");
            if ("AVALIAR".equals(acao)) pedido.setNota(3);
            pedido.setAssinatura(CriptoUtil.assinar(pedido.getDadosParaAssinatura(),
                    carteirasUsuarios.get("passageiro-reputacao").getPrivate()));
            empresaA.iniciarAutorizacaoUsuario(pedido);
            try {
                assertTrue("AVALIAR".equals(acao)
                        ? empresaA.registrarAvaliacao(passageiro, chave, id, 3, "Atraso na partida")
                        : empresaA.registrarOcorrencia(passageiro, chave, id, "Atraso na partida"));
            } finally {
                empresaA.limparAutorizacaoUsuario();
            }
        }
        Itinerario atualizado = empresaA.buscarViagens(Cidades.VALENTINE, Cidades.RHODES, "2020-01-01").get(0);
        Map<String, Object> reputacao = atualizado.getReputacaoMotoristas().get(chave);
        assertEquals(3.0, ((Number) reputacao.get("notaMedia")).doubleValue(), 0.0);
        assertEquals(1, reputacao.get("quantidadeAvaliacoes"));
        assertEquals(List.of("[" + id + "] Atraso na partida"), reputacao.get("ocorrencias"));
        assertTrue(network.JsonUtil.paraJson(atualizado).contains("Atraso na partida"));
    }

    @Test
    public void rejeitaItinerarioComTrechoDoProprioPassageiroEmOutraEmpresa() {
        GegenciarGeral empresaA = nodes.get(0).geral;
        GegenciarGeral empresaB = nodes.get(1).geral;
        assertTrue(cadastrarUsuario(empresaA, "passageiro-proprio", "senha", TipoUser.PASSAGEIRO));
        assertTrue(cadastrarUsuario(empresaA, "outro-motorista", "senha", TipoUser.MOTORISTA));
        String mesmaCarteira = CriptoUtil.chaveParaString(carteirasUsuarios.get("passageiro-proprio").getPublic());
        assertTrue(empresaB.cadastrarUsuario("motorista-remoto", "senha", TipoUser.MOTORISTA, mesmaCarteira));
        String passageiro = empresaA.fazerLogin("passageiro-proprio", "senha");
        String motoristaA = empresaA.fazerLogin("outro-motorista", "senha");
        String motoristaB = empresaB.fazerLogin("motorista-remoto", "senha");
        String caronaA = empresaA.oferecerCarona(motoristaA, List.of(Cidades.VALENTINE, Cidades.RHODES),
                "2099-12-31", "10:00", 1, true, List.of(20.0));
        String caronaB = empresaB.oferecerCarona(motoristaB, List.of(Cidades.RHODES, Cidades.SAINT_DENIS),
                "2099-12-31", "11:00", 1, true, List.of(30.0));
        assertNotNull(caronaA);
        assertNotNull(caronaB);
        Itinerario itinerario = empresaA.buscarViagens(
                Cidades.VALENTINE, Cidades.SAINT_DENIS, "2099-12-31").get(0);
        Map<String, Object> antes = empresaA.consultarCarteiraEReputacao(passageiro);

        IllegalArgumentException erro = org.junit.Assert.assertThrows(IllegalArgumentException.class,
                () -> reservarViagem(empresaA, "passageiro-proprio", passageiro, itinerario));
        assertTrue(erro.getMessage().contains("carona oferecida por você"));
        Map<String, Object> depois = empresaA.consultarCarteiraEReputacao(passageiro);
        assertEquals(antes.get("saldoDisponivel"), depois.get("saldoDisponivel"));
        assertEquals(antes.get("saldoBloqueado"), depois.get("saldoBloqueado"));
        assertEquals(1, empresaA.getTrechoPorReferencia(caronaA, Cidades.VALENTINE, Cidades.RHODES)
                .getLugaresDisponiveis());
        assertEquals(1, empresaB.getTrechoPorReferencia(caronaB, Cidades.RHODES, Cidades.SAINT_DENIS)
                .getLugaresDisponiveis());
    }

    @Test
    public void permiteReservaDeMotoristaComMesmoLoginEmOutraEmpresaMasCarteiraDiferente() {
        GegenciarGeral empresaA = nodes.get(0).geral;
        GegenciarGeral empresaB = nodes.get(1).geral;
        assertTrue(cadastrarUsuario(empresaA, "login-repetido", "senha", TipoUser.PASSAGEIRO));
        KeyPair outraCarteira = CriptoUtil.gerarParDeChaves();
        assertTrue(empresaB.cadastrarUsuario("login-repetido", "senha", TipoUser.MOTORISTA,
                CriptoUtil.chaveParaString(outraCarteira.getPublic())));
        String passageiro = empresaA.fazerLogin("login-repetido", "senha");
        String motorista = empresaB.fazerLogin("login-repetido", "senha");
        assertNotNull(empresaB.oferecerCarona(motorista, List.of(Cidades.VALENTINE, Cidades.RHODES),
                "2099-12-31", "10:00", 1, true, List.of(25.0)));
        Itinerario itinerario = empresaA.buscarViagens(
                Cidades.VALENTINE, Cidades.RHODES, "2099-12-31").get(0);
        assertNotNull(reservarViagem(empresaA, "login-repetido", passageiro, itinerario));
    }

    @Test
    public void repasseEConciliacaoConvergemEntreEmpresas() {
        GegenciarGeral empresaA = nodes.get(0).geral;
        GegenciarGeral empresaB = nodes.get(1).geral;
        assertTrue(cadastrarUsuario(empresaA, "motorista-a", "senha", TipoUser.MOTORISTA));
        assertTrue(cadastrarUsuario(empresaB, "motorista-b", "senha", TipoUser.MOTORISTA));
        assertTrue(cadastrarUsuario(empresaA, "passageiro", "senha", TipoUser.PASSAGEIRO));
        String motoristaA = empresaA.fazerLogin("motorista-a", "senha");
        String motoristaB = empresaB.fazerLogin("motorista-b", "senha");
        String passageiro = empresaA.fazerLogin("passageiro", "senha");
        String data = "2020-01-01";
        assertNotNull(empresaA.oferecerCarona(motoristaA, List.of(Cidades.VALENTINE, Cidades.RHODES),
                data, "10:00", 1, true, List.of(40.0)));
        assertNotNull(empresaB.oferecerCarona(motoristaB, List.of(Cidades.RHODES, Cidades.SAINT_DENIS),
                data, "11:00", 1, true, List.of(60.0)));
        List<Itinerario> itinerarios = empresaA.buscarViagens(Cidades.VALENTINE, Cidades.SAINT_DENIS, data);
        assertFalse(itinerarios.isEmpty());
        String id = reservarViagem(empresaA, "passageiro", passageiro, itinerarios.get(0));
        assertNotNull(id);

        DTORequest autorizacao = criarAutorizacao("passageiro", "CONCLUIR_VIAGEM");
        autorizacao.setIdItinerario(id);
        autorizacao.setAssinatura(CriptoUtil.assinar(
                autorizacao.getDadosParaAssinatura(), carteirasUsuarios.get("passageiro").getPrivate()));
        empresaA.iniciarAutorizacaoUsuario(autorizacao);
        try {
            assertTrue(empresaA.concluirViagem(passageiro, id));
        } finally {
            empresaA.limparAutorizacaoUsuario();
        }

        assertEquals(1040.0, ((Number) empresaA.consultarCarteiraEReputacao(motoristaA)
                .get("saldoDisponivel")).doubleValue(), 0.0);
        assertEquals(1060.0, ((Number) empresaB.consultarCarteiraEReputacao(motoristaB)
                .get("saldoDisponivel")).doubleValue(), 0.0);
        java.time.YearMonth mes = java.time.YearMonth.now(java.time.ZoneOffset.UTC);
        blockchain.ConciliacaoMensal.Relatorio a = empresaA.conciliarMes(mes);
        blockchain.ConciliacaoMensal.Relatorio b = empresaB.conciliarMes(mes);
        assertEquals(a, b);
        assertTrue(a.completo());
        assertEquals(1, a.movimentos().size());
        assertEquals(2, a.totais().size());
        assertEquals(3, a.movimentos().get(0).lancamentos().size());
    }

    @Test
    public void quorumComUmNoForaERetornoSincronizaAutomaticamente() throws Exception {
        ServidorNode a = nodes.get(0);
        ServidorNode b = nodes.get(1);
        ServidorNode c = nodes.get(2);
        c.api.parar();
        int tamanhoInicial = c.geral.getCadeiaBlockchain().size();
        assertTrue(cadastrarUsuario(a.geral, "passageiro-quorum", "senha", TipoUser.PASSAGEIRO));
        assertEquals(tamanhoInicial + 1, a.geral.getCadeiaBlockchain().size());
        assertEquals(tamanhoInicial + 1, b.geral.getCadeiaBlockchain().size());
        assertEquals(tamanhoInicial, c.geral.getCadeiaBlockchain().size());
        c.api = new ServidorApi(c.portaHttp, c.empresaId, TOKEN, c.geral);
        c.api.iniciar();
        c.monitor = new MonitorPeers(c.peers, new ClienteConsorcio(TOKEN), 100L);
        c.geral.setMonitorPeers(c.monitor);
        assertEquals(tamanhoInicial, c.geral.getCadeiaBlockchain().size());
        c.monitor.iniciar();
        long limite = System.currentTimeMillis() + 15_000L;
        while (c.geral.getCadeiaBlockchain().size() < tamanhoInicial + 1
                && System.currentTimeMillis() < limite) {
            Thread.sleep(100);
        }
        assertEquals(a.geral.getCadeiaBlockchain().get(tamanhoInicial).getHashAtual(),
                c.geral.getCadeiaBlockchain().get(tamanhoInicial).getHashAtual());
    }

    @Test
    public void doisNosIndisponiveisImpedemEmissao() {
        ServidorNode a = nodes.get(0);
        nodes.get(1).api.parar();
        nodes.get(2).api.parar();
        int tamanho = a.geral.getCadeiaBlockchain().size();
        assertTrue(cadastrarUsuario(a.geral, "sem-quorum", "senha", TipoUser.PASSAGEIRO));
        String chave = CriptoUtil.chaveParaString(carteirasUsuarios.get("sem-quorum").getPublic());
        assertFalse(a.geral.creditoInicialConfirmado(chave));
        assertEquals(tamanho, a.geral.getCadeiaBlockchain().size());
    }

    @Test
    public void reservaSemQuorumPreservaPrepareDepoisDoPrazoEReinicio() throws Exception {
        ServidorNode a = nodes.get(0);
        assertTrue(cadastrarUsuario(a.geral, "motorista-pendente", "senha", TipoUser.MOTORISTA));
        assertTrue(cadastrarUsuario(a.geral, "passageiro-pendente", "senha", TipoUser.PASSAGEIRO));
        String motorista = a.geral.fazerLogin("motorista-pendente", "senha");
        String passageiro = a.geral.fazerLogin("passageiro-pendente", "senha");
        String data = "2099-12-31";
        assertNotNull(a.geral.oferecerCarona(motorista, List.of(Cidades.VALENTINE, Cidades.RHODES),
                data, "10:00", 1, true, List.of(20.0)));
        Itinerario itinerario = a.geral.buscarViagens(Cidades.VALENTINE, Cidades.RHODES, data).get(0);
        String caronaId = itinerario.getTrechos().get(0).getCaronaId();
        nodes.get(1).api.parar();
        nodes.get(2).api.parar();

        DTORequest autorizacao = criarAutorizacao("passageiro-pendente", "RESERVAR");
        assertNull(reservarViagem(a.geral, "passageiro-pendente", passageiro, itinerario, autorizacao));
        String txId = autorizacao.getNonce();
        assertEquals("AGUARDANDO_CONSENSO", a.geral.getStatusTxLocal(txId));
        assertFalse(a.geral.abortarTxLocal(txId, "SEM_DECISAO"));
        Thread.sleep(12_500L);
        assertEquals(0, a.geral.getTrechoPorReferencia(caronaId,
                Cidades.VALENTINE, Cidades.RHODES).getLugaresDisponiveis());
        assertEquals("AGUARDANDO_CONSENSO", a.geral.getStatusTxLocal(txId));

        a.geral.encerrar();
        a.api.parar();
        Path copia = Files.createTempDirectory("vaijunto-pendente-reinicio");
        Path walCopia = copia.resolve("wal.log");
        Path ledgerCopia = copia.resolve("ledger.json");
        Files.copy(Path.of(a.walPath), walCopia);
        Files.copy(Path.of(a.walPath).resolveSibling("ledger.json"), ledgerCopia);
        GegenciarGeral reiniciado = new GegenciarGeral(new Wal(walCopia.toString()), a.empresaId,
                a.peers, ledgerCopia.toString(), companyKeys.get(a.empresaId), publicRoster);
        try {
            reiniciado.setMonitorPeers(null);
            assertEquals("AGUARDANDO_CONSENSO", reiniciado.getStatusTxLocal(txId));
            assertFalse(reiniciado.abortarTxLocal(txId, "SEM_DECISAO"));
            assertEquals(0, reiniciado.getTrechoPorReferencia(caronaId,
                    Cidades.VALENTINE, Cidades.RHODES).getLugaresDisponiveis());
        } finally {
            reiniciado.encerrar();
        }
    }

    @Test
    public void cancelamentoSemQuorumPermaneceIndeterminado() throws Exception {
        ServidorNode a = nodes.get(0);
        assertTrue(cadastrarUsuario(a.geral, "motorista-cancel-pendente", "senha", TipoUser.MOTORISTA));
        assertTrue(cadastrarUsuario(a.geral, "passageiro-cancel-pendente", "senha", TipoUser.PASSAGEIRO));
        String motorista = a.geral.fazerLogin("motorista-cancel-pendente", "senha");
        String passageiro = a.geral.fazerLogin("passageiro-cancel-pendente", "senha");
        String data = "2099-12-31";
        assertNotNull(a.geral.oferecerCarona(motorista, List.of(Cidades.VALENTINE, Cidades.RHODES),
                data, "10:00", 1, true, List.of(20.0)));
        Itinerario itinerario = a.geral.buscarViagens(Cidades.VALENTINE, Cidades.RHODES, data).get(0);
        String reserva = reservarViagem(a.geral, "passageiro-cancel-pendente", passageiro, itinerario);
        assertNotNull(reserva);
        nodes.get(1).api.parar();
        nodes.get(2).api.parar();

        assertFalse(cancelarViagem(a.geral, "passageiro-cancel-pendente", passageiro, reserva));
        Thread.sleep(3_000L);
        assertTrue(a.geral.cancelamentoAguardandoDecisao(passageiro, reserva));
        assertTrue(a.geral.listarReservas(passageiro).get(0).isAtiva());
    }

    @Test
    public void deveSerIdempotenteParaPrepareCommitAbort() throws Exception {
        ServidorNode empresaA = nodes.get(0);

        assertTrue(cadastrarUsuario(empresaA.geral, "motorista-idempotente", "senha", TipoUser.MOTORISTA));
        String tokenMotorista = empresaA.geral.fazerLogin("motorista-idempotente", "senha");
        String idCarona = empresaA.geral.oferecerCarona(
                tokenMotorista,
                List.of(Cidades.VALENTINE, Cidades.RHODES),
                "2099-12-31",
                "11:00",
                2,
                true,
                List.of(18.0));
        assertNotNull(idCarona);

        List<Itinerario> itinerarios = empresaA.geral.buscarViagens(Cidades.VALENTINE, Cidades.RHODES, "2099-12-31");
        assertFalse(itinerarios.isEmpty());

        String login = "passageiro-idempotente";
        assertTrue(cadastrarUsuario(empresaA.geral, login, "senha", TipoUser.PASSAGEIRO));
        String token = empresaA.geral.fazerLogin(login, "senha");
        String txId = reservarViagem(empresaA.geral, login, token, itinerarios.get(0));
        assertNotNull(txId);
        Map<String, Object> carteira = empresaA.geral.consultarCarteiraEReputacao(token);
        assertEquals(982.0, ((Number) carteira.get("saldoDisponivel")).doubleValue(), 0.0001);
        assertEquals(18.0, ((Number) carteira.get("saldoBloqueado")).doubleValue(), 0.0001);

        String estadoDepois = empresaA.geral.getStatusTxLocal(txId);
        assertTrue("Estado inesperado: " + estadoDepois,
                "COMMIT".equalsIgnoreCase(estadoDepois)
                        || "COMMIT_CONFIRMADO".equalsIgnoreCase(estadoDepois)
                        || "RETRY".equalsIgnoreCase(estadoDepois));

        boolean okPrepare = empresaA.geral.prepararTxLocal(txId, login, itinerarios.get(0).getTrechos(), 5_000L);
        boolean okCommit = empresaA.geral.confirmarTxLocal(txId);
        boolean okAbort = empresaA.geral.abortarTxLocal(txId, "idempotencia");

        assertTrue(okPrepare);
        assertTrue(okCommit);
        assertFalse("Uma transação COMMIT não pode ser abortada.", okAbort);
        assertTrue(empresaA.geral.listarReservas(token).stream()
                .anyMatch(reserva -> reserva.getId().equals(txId)));
    }

    @Test
    public void rotasLegadasDeReservaECancelamentoNaoEstaoDisponiveis() throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        for (String path : List.of("/api/v1/reservas", "/api/v1/reservas/cancelar")) {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create(nodes.get(0).baseUrl + path))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"passageiroLogin\":\"outro-usuario\",\"trechos\":[]}"))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals("Rota legada deve permanecer fechada: " + path, 404, response.statusCode());
        }
    }

    @Test
    public void commitRemotoSemEscrowNaoGravaDecisaoNemCriaReservaMesmoNoReplay() throws Exception {
        ServidorNode alvo = nodes.get(0);
        assertTrue(cadastrarUsuario(alvo.geral, "motorista-sem-lock", "senha", TipoUser.MOTORISTA));
        String motorista = alvo.geral.fazerLogin("motorista-sem-lock", "senha");
        String carona = alvo.geral.oferecerCarona(motorista, List.of(Cidades.VALENTINE, Cidades.RHODES),
                "2099-12-31", "10:00", 1, true, List.of(20.0));
        assertTrue(cadastrarUsuario(alvo.geral, "passageiro", "senha", TipoUser.PASSAGEIRO));
        String txId = UUID.randomUUID().toString();
        assertEquals(200, postTx(alvo, txId, "prepare",
                "{\"login\":\"passageiro\",\"ttlMs\":60000,\"trechos\":[{\"caronaId\":\""
                        + carona + "\",\"origem\":\"VALENTINE\",\"destino\":\"RHODES\"}]}").statusCode());
        HttpResponse<String> resposta = postTx(alvo, txId, "commit", "{}");
        assertEquals(409, resposta.statusCode());
        assertTrue(resposta.body().contains("escrow"));
        assertEquals("PREPARADA", alvo.geral.getStatusTxLocal(txId));
        try (Wal wal = new Wal(alvo.walPath)) {
            assertFalse(wal.recuperar().stream().anyMatch(e ->
                    txId.equals(e.txId) && e.tipo == TipoEvento.TX_COMMIT));
        }

        Path walCopia = Files.createTempFile("vaijunto-replay-sem-lock", ".wal");
        Files.copy(Path.of(alvo.walPath), walCopia, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        try (Wal wal = new Wal(walCopia.toString())) {
            wal.recuperar();
            wal.adicionar(Evento.txCommit(txId));
        }
        Path ledgerCopia = Files.createTempFile("vaijunto-replay-sem-lock", ".json");
        Files.copy(Path.of(alvo.walPath).resolveSibling("ledger.json"), ledgerCopia,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        GegenciarGeral reiniciado = new GegenciarGeral(new Wal(walCopia.toString()), "EMPRESA_A",
                alvo.peers, ledgerCopia.toString(), companyKeys.get("EMPRESA_A"), publicRoster);
        assertFalse(reiniciado.confirmarTxLocal(txId));
        assertEquals(0, reiniciado.getTrechoPorReferencia(
                carona, Cidades.VALENTINE, Cidades.RHODES).getLugaresDisponiveis());
        assertTrue(reiniciado.listarReservas(reiniciado.fazerLogin("passageiro", "senha")).isEmpty());
        assertFalse(reiniciado.getStatusTxLocal(txId).equals("COMMIT_CONFIRMADO"));
    }

    @Test
    public void commitSincronizaEscrowCertificadoEConferePassageiroETrechos() throws Exception {
        ServidorNode coordenador = nodes.get(0);
        ServidorNode outro = nodes.get(1);
        ServidorNode alvo = nodes.get(2);
        assertTrue(cadastrarUsuario(alvo.geral, "motorista-prova", "senha", TipoUser.MOTORISTA));
        String motorista = alvo.geral.fazerLogin("motorista-prova", "senha");
        String carona = alvo.geral.oferecerCarona(motorista, List.of(Cidades.VALENTINE, Cidades.RHODES),
                "2020-01-01", "10:00", 2, true, List.of(20.0));
        assertTrue(cadastrarUsuario(outro.geral, "motorista-estranho", "senha", TipoUser.MOTORISTA));
        String motoristaOutro = outro.geral.fazerLogin("motorista-estranho", "senha");
        String caronaOutra = outro.geral.oferecerCarona(motoristaOutro, List.of(Cidades.RHODES, Cidades.STRAWBERRY),
                "2020-01-01", "11:00", 1, true, List.of(20.0));
        String login = "passageiro-prova";
        assertTrue(cadastrarUsuario(coordenador.geral, login, "senha", TipoUser.PASSAGEIRO));
        String token = coordenador.geral.fazerLogin(login, "senha");
        Itinerario itinerario = coordenador.geral.buscarViagens(
                Cidades.VALENTINE, Cidades.RHODES, "2020-01-01").get(0);
        Trecho trecho = itinerario.getTrechos().get(0);
        DTORequest autorizacao = criarAutorizacao(login, "RESERVAR");
        autorizacao.setLogin(login);
        autorizacao.setTimestampPartida(itinerario.getTimestampPartida());
        autorizacao.setEmpresaRecebedora(itinerario.getEmpresaRecebedora());
        Map<String, Double> rateio = Map.of(trecho.getChavePublicaMotorista(), trecho.getPreco());
        Map<String, Map<String, Double>> empresas = Map.of(trecho.getChavePublicaEmpresa(), rateio);
        autorizacao.setDestinatariosAutorizados(rateio);
        autorizacao.setRateioPorEmpresa(empresas);
        autorizacao.setTrechosAutorizados(List.of(trecho.getTrechoId()));
        String txId = autorizacao.getNonce();
        String payload = "{\"login\":\"" + login + "\",\"ttlMs\":60000,\"trechos\":[{\"caronaId\":\""
                + carona + "\",\"origem\":\"VALENTINE\",\"destino\":\"RHODES\"}]}";
        assertEquals(200, postTx(alvo, txId, "prepare", payload).statusCode());
        assertEquals(409, postTx(alvo, txId, "prepare",
                payload.replace(login, "outro-passageiro")).statusCode());
        assertEquals(409, postTx(alvo, txId, "commit", "{}").statusCode());
        Path walAntesDoCommit = Files.createTempFile("vaijunto-prepare-release", ".wal");
        Files.copy(Path.of(alvo.walPath), walAntesDoCommit, java.nio.file.StandardCopyOption.REPLACE_EXISTING);

        blockchain.Transacao lock = new blockchain.Transacao(blockchain.TipoTransacao.ESCROW_LOCK,
                CriptoUtil.chaveParaString(carteirasUsuarios.get(login).getPublic()), rateio, txId, null, "lock");
        lock.setInicioViagemEm(itinerario.getTimestampPartida());
        lock.setRateioPorEmpresa(empresas);
        lock.setTrechosAutorizados(autorizacao.getTrechosAutorizados());
        lock.assinarOperacao(autorizacao.getDadosParaAssinatura(), CriptoUtil.assinar(
                autorizacao.getDadosParaAssinatura(), carteirasUsuarios.get(login).getPrivate()), txId);
        lock.autorizarEmpresa(itinerario.getEmpresaRecebedora(), companyKeys.get("EMPRESA_A").getPrivate());
        assertTrue(lock.isAssinaturaValida());
        assertFalse(lock.autorizaPreparacao("EMPRESA_C", "outro-login", List.of(trecho.getTrechoId())));
        assertFalse(lock.autorizaPreparacao("EMPRESA_C", login, List.of("EMPRESA_C:outra:VALENTINE>RHODES")));
        List<blockchain.Bloco> cadeia = coordenador.geral.getCadeiaBlockchain();
        blockchain.Bloco bloco = new blockchain.Bloco(cadeia.size(), List.of(lock),
                cadeia.get(cadeia.size() - 1).getHashAtual(), "EMPRESA_A");
        bloco.assinarBloco(companyKeys.get("EMPRESA_A").getPrivate());
        bloco.definirVotosQuorum(List.of(
                blockchain.VotoBloco.assinar("EMPRESA_A", bloco.getHashAtual(), companyKeys.get("EMPRESA_A").getPrivate()),
                blockchain.VotoBloco.assinar("EMPRESA_B", bloco.getHashAtual(), companyKeys.get("EMPRESA_B").getPrivate())));
        ClienteConsorcio cliente = new ClienteConsorcio();
        String json = network.JsonUtil.paraJson(bloco);
        assertTrue(cliente.enviarCommitBloco(coordenador.baseUrl, json));
        assertTrue(cliente.enviarCommitBloco(outro.baseUrl, json));
        String payloadOutro = "{\"login\":\"" + login + "\",\"ttlMs\":60000,\"trechos\":[{\"caronaId\":\""
                + caronaOutra + "\",\"origem\":\"RHODES\",\"destino\":\"STRAWBERRY\"}]}";
        assertEquals(200, postTx(outro, txId, "prepare", payloadOutro).statusCode());
        assertEquals(409, postTx(outro, txId, "commit", "{}").statusCode());
        assertEquals("PREPARADA", outro.geral.getStatusTxLocal(txId));
        assertEquals(cadeia.size(), alvo.geral.getCadeiaBlockchain().size());
        assertEquals(200, postTx(alvo, txId, "commit", "{}").statusCode());
        assertEquals(cadeia.size() + 1, alvo.geral.getCadeiaBlockchain().size());
        assertEquals(200, postTx(alvo, txId, "commit", "{}").statusCode());

        DTORequest release = criarAutorizacao(login, "CONCLUIR_VIAGEM");
        release.setIdItinerario(txId);
        release.setAssinatura(CriptoUtil.assinar(release.getDadosParaAssinatura(),
                carteirasUsuarios.get(login).getPrivate()));
        coordenador.geral.iniciarAutorizacaoUsuario(release);
        try {
            assertTrue(coordenador.geral.concluirViagem(token, txId));
        } finally {
            coordenador.geral.limparAutorizacaoUsuario();
        }
        assertEquals(200, postTx(alvo, txId, "commit", "{}").statusCode());
        Path ledgerFinalizado = Files.createTempFile("vaijunto-release", ".json");
        Files.copy(Path.of(coordenador.walPath).resolveSibling("ledger.json"), ledgerFinalizado,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        GegenciarGeral atrasado = new GegenciarGeral(new Wal(walAntesDoCommit.toString()), "EMPRESA_C",
                alvo.peers, ledgerFinalizado.toString(), companyKeys.get("EMPRESA_C"), publicRoster);
        assertTrue("O lock histórico permite recuperar o prepare após o release.", atrasado.confirmarTxLocal(txId));
    }

    private HttpResponse<String> postTx(ServidorNode node, String txId, String acao, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(node.baseUrl + "/api/v1/tx/" + txId + "/" + acao))
                .header("Content-Type", "application/json")
                .header(ClienteConsorcio.HEADER_TOKEN, TOKEN)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    public void creditoInicialSoPodeSerEmitidoUmaVezParaACarteira() {
        ServidorNode empresa = nodes.get(0);
        String login = "passageiro-credito-inicial";
        assertTrue(cadastrarUsuario(empresa.geral, login, "senha", TipoUser.PASSAGEIRO));
        String token = empresa.geral.fazerLogin(login, "senha");
        String chave = CriptoUtil.chaveParaString(carteirasUsuarios.get(login).getPublic());
        assertTrue(nodes.get(1).geral.cadastrarUsuario(
                "mesma-carteira-outra-empresa", "senha", TipoUser.PASSAGEIRO, chave));
        long creditos = empresa.geral.getCadeiaBlockchain().stream()
                .flatMap(bloco -> bloco.getTransacoes().stream())
                .filter(tx -> tx.getTipo() == blockchain.TipoTransacao.DEPOSITO
                        && tx.getDestinatarios().containsKey(chave))
                .count();
        assertEquals(1, creditos);
        assertEquals(1000.0, ((Number) empresa.geral.consultarCarteiraEReputacao(token)
                .get("saldoDisponivel")).doubleValue(), 0.0);
    }

    @Test
    public void saldoInsuficienteAbortaPrepareELiberaAssentos() throws Exception {
        ServidorNode empresaA = nodes.get(0);
        ServidorNode empresaB = nodes.get(1);

        assertTrue(cadastrarUsuario(empresaB.geral, "motorista-sem-saldo", "senha", TipoUser.MOTORISTA));
        String tokenMotorista = empresaB.geral.fazerLogin("motorista-sem-saldo", "senha");
        String idCarona = empresaB.geral.oferecerCarona(
                tokenMotorista,
                List.of(Cidades.VALENTINE, Cidades.RHODES),
                "2099-12-31",
                "13:00",
                1,
                true,
                List.of(1500.0));
        assertNotNull(idCarona);

        String loginPassageiro = "passageiro-sem-saldo";
        assertTrue(cadastrarUsuario(empresaA.geral, loginPassageiro, "senha", TipoUser.PASSAGEIRO));
        String tokenPassageiro = empresaA.geral.fazerLogin(loginPassageiro, "senha");
        List<Itinerario> itinerarios = empresaA.geral.buscarViagens(
                Cidades.VALENTINE, Cidades.RHODES, "2099-12-31");
        assertFalse(itinerarios.isEmpty());

        assertNull(reservarViagem(empresaA.geral, loginPassageiro, tokenPassageiro, itinerarios.get(0)));

        Map<String, Object> carteira = empresaA.geral.consultarCarteiraEReputacao(tokenPassageiro);
        assertEquals(1000.0, ((Number) carteira.get("saldoDisponivel")).doubleValue(), 0.0001);
        assertEquals(0.0, ((Number) carteira.get("saldoBloqueado")).doubleValue(), 0.0001);
        assertEquals(1, empresaB.geral.getTrechosData("2099-12-31").get(0).getLugaresDisponiveis());
    }

    @Test
    public void rollbackDistribuidoERepetidoAposPeerRetornar() throws Exception {
        ServidorNode empresaA = nodes.get(0);
        ServidorNode empresaB = nodes.get(1);
        ServidorNode empresaC = nodes.get(2);
        String data = "2099-12-31";

        assertTrue(cadastrarUsuario(empresaA.geral, "motorista-rollback-a", "senha", TipoUser.MOTORISTA));
        String tokenMotoristaA = empresaA.geral.fazerLogin("motorista-rollback-a", "senha");
        assertNotNull(empresaA.geral.oferecerCarona(
                tokenMotoristaA, List.of(Cidades.VALENTINE, Cidades.RHODES),
                data, "14:00", 1, true, List.of(10.0)));

        assertTrue(cadastrarUsuario(empresaB.geral, "motorista-rollback-b", "senha", TipoUser.MOTORISTA));
        String tokenMotoristaB = empresaB.geral.fazerLogin("motorista-rollback-b", "senha");
        assertNotNull(empresaB.geral.oferecerCarona(
                tokenMotoristaB, List.of(Cidades.RHODES, Cidades.STRAWBERRY),
                data, "15:00", 1, true, List.of(10.0)));

        String loginPassageiro = "passageiro-rollback";
        assertTrue(cadastrarUsuario(empresaC.geral, loginPassageiro, "senha", TipoUser.PASSAGEIRO));
        String tokenPassageiro = empresaC.geral.fazerLogin(loginPassageiro, "senha");
        List<Itinerario> itinerarios = empresaC.geral.buscarViagens(
                Cidades.VALENTINE, Cidades.STRAWBERRY, data);
        assertFalse("Deveria encontrar o itinerário com trechos de A e B.", itinerarios.isEmpty());

        empresaB.api.parar();
        assertNull(reservarViagem(empresaC.geral, loginPassageiro, tokenPassageiro, itinerarios.get(0)));

        List<wal.Evento> eventos;
        try (Wal wal = new Wal(empresaC.walPath)) {
            eventos = wal.recuperar();
        }
        String txId = eventos.stream()
                .filter(evento -> evento.tipo == wal.TipoEvento.TX_ABORT)
                .reduce((anterior, atual) -> atual)
                .map(evento -> evento.txId)
                .orElseThrow(() -> new AssertionError("A decisão ABORT deveria estar persistida no WAL."));

        assertEquals(1, empresaA.geral.getTrechosData(data).get(0).getLugaresDisponiveis());
        assertEquals("RETRY", empresaC.geral.getStatusTxLocal(txId));

        empresaB.api = new ServidorApi(empresaB.portaHttp, "EMPRESA_B", TOKEN, empresaB.geral);
        empresaB.api.iniciar();

        long deadline = System.currentTimeMillis() + 15_000L;
        while (System.currentTimeMillis() < deadline
                && !"ABORT_CONFIRMADO".equalsIgnoreCase(empresaC.geral.getStatusTxLocal(txId))) {
            Thread.sleep(100L);
        }

        assertEquals("ABORT_CONFIRMADO", empresaC.geral.getStatusTxLocal(txId));
        Trecho trechoB = empresaB.geral.getTrechosData(data).get(0);
        assertEquals(1, trechoB.getLugaresDisponiveis());
        assertFalse("Prepare atrasado não pode reabrir uma transação abortada.",
                empresaB.geral.prepararTxLocal(txId, loginPassageiro, List.of(trechoB), 5_000L));
    }

    @Test
    public void cancelamentoCalculadoNoServidorLiberaTodosOsTrechosAposCommitFinanceiro() throws Exception {
        ServidorNode empresaA = nodes.get(0);
        ServidorNode empresaB = nodes.get(1);
        ServidorNode empresaC = nodes.get(2);
        String data = "2099-12-31";

        assertTrue(cadastrarUsuario(empresaA.geral, "motorista-cancelamento-a", "senha", TipoUser.MOTORISTA));
        String tokenMotoristaA = empresaA.geral.fazerLogin("motorista-cancelamento-a", "senha");
        assertNotNull(empresaA.geral.oferecerCarona(
                tokenMotoristaA, List.of(Cidades.VALENTINE, Cidades.RHODES),
                data, "14:00", 1, true, List.of(10.0)));
        Trecho trechoA = empresaA.geral.getTrechosData(data).get(0);

        assertTrue(cadastrarUsuario(empresaB.geral, "motorista-cancelamento-b", "senha", TipoUser.MOTORISTA));
        String tokenMotoristaB = empresaB.geral.fazerLogin("motorista-cancelamento-b", "senha");
        assertNotNull(empresaB.geral.oferecerCarona(
                tokenMotoristaB, List.of(Cidades.RHODES, Cidades.STRAWBERRY),
                data, "15:00", 1, true, List.of(10.0)));
        Trecho trechoB = empresaB.geral.getTrechosData(data).get(0);

        String login = "passageiro-cancelamento";
        assertTrue(cadastrarUsuario(empresaC.geral, login, "senha", TipoUser.PASSAGEIRO));
        String token = empresaC.geral.fazerLogin(login, "senha");
        List<Itinerario> itinerarios = empresaC.geral.buscarViagens(
                Cidades.VALENTINE, Cidades.STRAWBERRY, data);
        assertFalse(itinerarios.isEmpty());

        String txId = reservarViagem(empresaC.geral, login, token, itinerarios.get(0));
        assertNotNull(txId);
        assertEquals(980.0,
                ((Number) empresaC.geral.consultarCarteiraEReputacao(token).get("saldoDisponivel")).doubleValue(),
                0.0001);
        assertEquals(0, trechoA.getLugaresDisponiveis());
        assertEquals(0, trechoB.getLugaresDisponiveis());

        assertTrue("O cliente não deve escolher se o cancelamento é tardio.",
                cancelarViagem(empresaC.geral, login, token, txId));

        assertEquals(1000.0,
                ((Number) empresaC.geral.consultarCarteiraEReputacao(token).get("saldoDisponivel")).doubleValue(),
                0.0001);
        assertEquals(1, trechoA.getLugaresDisponiveis());
        assertEquals(1, trechoB.getLugaresDisponiveis());
        assertTrue(blockchainCancelado(empresaC.geral.getCadeiaBlockchain(), txId));
        assertFalse(empresaA.geral.confirmarTxLocal(txId));
        assertEquals(1, trechoA.getLugaresDisponiveis());
    }

    @Test
    public void deveReconstituirEstadoDaTxAoReabrirOWal() throws Exception {
        Path tmp = Files.createTempDirectory("vaijunto-recovery-");
        String walPath = tmp.resolve("wal.log").toString();
        KeyPair companyKey = CriptoUtil.gerarParDeChaves();
        Map<String, java.security.PublicKey> roster = Map.of(
                "EMPRESA_A", companyKey.getPublic());

        GegenciarGeral empresa = new GegenciarGeral(new wal.Wal(walPath), "EMPRESA_A", new LinkedHashMap<>(),
                tmp.resolve("ledger.json").toString(), companyKey, roster);
        assertTrue(cadastrarUsuario(empresa, "motorista-recovery", "senha", TipoUser.MOTORISTA));
        String tokenMotorista = empresa.fazerLogin("motorista-recovery", "senha");
        String caronaId = empresa.oferecerCarona(
                tokenMotorista,
                List.of(Cidades.VALENTINE, Cidades.RHODES),
                "2099-12-31",
                "12:00",
                2,
                true,
                List.of(30.0));
        assertNotNull(caronaId);

        assertTrue(cadastrarUsuario(empresa, "passageiro-recovery", "senha", TipoUser.PASSAGEIRO));
        String tokenPassageiro = empresa.fazerLogin("passageiro-recovery", "senha");
        List<Itinerario> itinerarios = empresa.buscarViagens(Cidades.VALENTINE, Cidades.RHODES, "2099-12-31");
        assertFalse(itinerarios.isEmpty());

        String txId = reservarViagem(empresa, "passageiro-recovery", tokenPassageiro, itinerarios.get(0));
        assertNotNull(txId);

        GegenciarGeral reiniciada = new GegenciarGeral(new wal.Wal(walPath), "EMPRESA_A", new LinkedHashMap<>(),
                tmp.resolve("ledger.json").toString(), companyKey, roster);
        String estado = reiniciada.getStatusTxLocal(txId);
        assertTrue("Taxa não recuperada do WAL: " + estado,
                "COMMIT".equalsIgnoreCase(estado)
                        || "COMMIT_CONFIRMADO".equalsIgnoreCase(estado)
                        || "RETRY".equalsIgnoreCase(estado)
                        || "INICIADA".equalsIgnoreCase(estado));
        String tokenReiniciada = reiniciada.fazerLogin("passageiro-recovery", "senha");
        assertTrue(reiniciada.listarReservas(tokenReiniciada).stream()
                .anyMatch(reserva -> reserva.getId().equals(txId)));
    }

    private boolean blockchainCancelado(List<blockchain.Bloco> cadeia, String txId) {
        return cadeia.stream().flatMap(bloco -> bloco.getTransacoes().stream())
                .anyMatch(tx -> tx.getTipo() == blockchain.TipoTransacao.CANCELAMENTO
                        && txId.equals(tx.getIdItinerario()));
    }

    private boolean cadastrarUsuario(GegenciarGeral empresa, String login, String senha, TipoUser tipo) {
        KeyPair carteira = CriptoUtil.gerarParDeChaves();
        boolean cadastrado = empresa.cadastrarUsuario(
                login, senha, tipo, CriptoUtil.chaveParaString(carteira.getPublic()));
        if (cadastrado) {
            carteirasUsuarios.put(login, carteira);
        }
        return cadastrado;
    }

    private String reservarViagem(GegenciarGeral empresa, String login, String token, Itinerario itinerario) {
        return reservarViagem(empresa, login, token, itinerario, criarAutorizacao(login, "RESERVAR"));
    }

    private String reservarViagem(GegenciarGeral empresa, String login, String token,
                                  Itinerario itinerario, DTORequest autorizacao) {
        autorizacao.setDestinatariosAutorizados(rateioAutorizado(empresa, itinerario));
        autorizacao.setTimestampPartida(itinerario.getTimestampPartida());
        autorizacao.setEmpresaRecebedora(itinerario.getEmpresaRecebedora());
        Map<String, Map<String, Double>> empresas = new java.util.TreeMap<>();
        itinerario.getTrechos().stream()
                .sorted(java.util.Comparator.comparing(Trecho::getTrechoId))
                .forEach(trecho -> empresas.computeIfAbsent(trecho.getChavePublicaEmpresa(),
                        k -> new java.util.TreeMap<>()).merge(
                                trecho.getChavePublicaMotorista(), trecho.getPreco(), Double::sum));
        autorizacao.setRateioPorEmpresa(empresas);
        autorizacao.setLogin(login);
        autorizacao.setTrechosAutorizados(itinerario.getTrechos().stream()
                .map(Trecho::getTrechoId).sorted().toList());
        autorizacao.setAssinatura(CriptoUtil.assinar(
                autorizacao.getDadosParaAssinatura(), carteirasUsuarios.get(login).getPrivate()));
        empresa.iniciarAutorizacaoUsuario(autorizacao);
        try {
            return empresa.reservarViagem(token, itinerario);
        } finally {
            empresa.limparAutorizacaoUsuario();
        }
    }

    private Map<String, Double> rateioAutorizado(GegenciarGeral empresa, Itinerario itinerario) {
        Map<String, Double> rateio = new java.util.TreeMap<>();
        itinerario.getTrechos().stream()
                .sorted(java.util.Comparator.comparing(Trecho::getTrechoId))
                .forEach(trecho -> {
                    String chave = trecho.getChavePublicaMotorista();
                    if (chave == null) {
                        chave = empresa.getChavePublicaUsuario(trecho.getMotorista());
                    }
                    if (chave != null) {
                        rateio.put(chave, rateio.getOrDefault(chave, 0.0) + trecho.getPreco());
                    }
                });
        return rateio;
    }

    private boolean cancelarViagem(GegenciarGeral empresa, String login, String token, String idReserva) {
        DTORequest autorizacao = criarAutorizacao(login, "CANCELAR_RESERVA");
        autorizacao.setIdReserva(idReserva);
        autorizacao.setAssinatura(CriptoUtil.assinar(
                autorizacao.getDadosParaAssinatura(), carteirasUsuarios.get(login).getPrivate()));
        empresa.iniciarAutorizacaoUsuario(autorizacao);
        try {
            return empresa.cancelarViagem(token, idReserva);
        } finally {
            empresa.limparAutorizacaoUsuario();
        }
    }

    private DTORequest criarAutorizacao(String login, String acao) {
        DTORequest autorizacao = new DTORequest();
        autorizacao.setAcao(acao);
        autorizacao.setNonce(UUID.randomUUID().toString());
        autorizacao.setAssinatura(CriptoUtil.assinar(
                autorizacao.getDadosParaAssinatura(), carteirasUsuarios.get(login).getPrivate()));
        return autorizacao;
    }

    private ServidorNode novoNo(String empresaId, Map<String, String> peers) throws IOException {
        int portaHttp = acharPortaLivre();
        Path dataDir = Files.createTempDirectory("vaijunto-test-" + empresaId.toLowerCase());
        String walPath = dataDir.resolve("wal.log").toString();
        return new ServidorNode(empresaId, portaHttp, walPath, peers, null, null, null, null);
    }

    private int acharPortaLivre() throws IOException {
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static final class ServidorNode {
        final String empresaId;
        final int portaHttp;
        final String baseUrl;
        final String walPath;
        final Map<String, String> peers;
        GegenciarGeral geral;
        ServidorApi api;
        MonitorPeers monitor;

        ServidorNode(String empresaId, int portaHttp, String walPath, Map<String, String> peers,
                     GegenciarGeral geral, ServidorApi api, MonitorPeers monitor, String baseUrl) {
            this.empresaId = empresaId;
            this.portaHttp = portaHttp;
            this.walPath = walPath;
            this.peers = peers;
            this.geral = geral;
            this.api = api;
            this.monitor = monitor;
            this.baseUrl = "http://127.0.0.1:" + portaHttp;
        }
    }
}
