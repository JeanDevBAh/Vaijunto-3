package com.vaijunto;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
import wal.Wal;

public class ConsorcioTransacaoTest {
    private static final String TOKEN = "vaijunto-local-token";
    private final List<ServidorNode> nodes = new ArrayList<>();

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

        a.geral = new GegenciarGeral(new Wal(a.walPath), "EMPRESA_A", peersA,
                Path.of(a.walPath).resolveSibling("ledger.json").toString());
        b.geral = new GegenciarGeral(new Wal(b.walPath), "EMPRESA_B", peersB,
                Path.of(b.walPath).resolveSibling("ledger.json").toString());
        c.geral = new GegenciarGeral(new Wal(c.walPath), "EMPRESA_C", peersC,
                Path.of(c.walPath).resolveSibling("ledger.json").toString());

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
        }
    }

    @Test
    public void deveConfirmarApenasUmUltimoAssentoEmConcorrencia() throws Exception {
        ServidorNode empresaA = nodes.get(0);
        ServidorNode empresaB = nodes.get(1);

        assertTrue(empresaB.geral.cadastrarUsuario("motorista-ultimo-assento", "senha", TipoUser.MOTORISTA));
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
                empresaA.geral.cadastrarUsuario(login, "senha", TipoUser.PASSAGEIRO);
                String token = empresaA.geral.fazerLogin(login, "senha");
                inicio.await();
                return empresaA.geral.reservarViagem(token, itinerarios.get(0));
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
    public void deveSerIdempotenteParaPrepareCommitAbort() throws Exception {
        ServidorNode empresaA = nodes.get(0);

        assertTrue(empresaA.geral.cadastrarUsuario("motorista-idempotente", "senha", TipoUser.MOTORISTA));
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
        assertTrue(empresaA.geral.cadastrarUsuario(login, "senha", TipoUser.PASSAGEIRO));
        String token = empresaA.geral.fazerLogin(login, "senha");
        String txId = empresaA.geral.reservarViagem(token, itinerarios.get(0));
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
    public void saldoInsuficienteAbortaPrepareELiberaAssentos() throws Exception {
        ServidorNode empresaA = nodes.get(0);
        ServidorNode empresaB = nodes.get(1);

        assertTrue(empresaB.geral.cadastrarUsuario("motorista-sem-saldo", "senha", TipoUser.MOTORISTA));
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
        assertTrue(empresaA.geral.cadastrarUsuario(loginPassageiro, "senha", TipoUser.PASSAGEIRO));
        String tokenPassageiro = empresaA.geral.fazerLogin(loginPassageiro, "senha");
        List<Itinerario> itinerarios = empresaA.geral.buscarViagens(
                Cidades.VALENTINE, Cidades.RHODES, "2099-12-31");
        assertFalse(itinerarios.isEmpty());

        assertNull(empresaA.geral.reservarViagem(tokenPassageiro, itinerarios.get(0)));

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

        assertTrue(empresaA.geral.cadastrarUsuario("motorista-rollback-a", "senha", TipoUser.MOTORISTA));
        String tokenMotoristaA = empresaA.geral.fazerLogin("motorista-rollback-a", "senha");
        assertNotNull(empresaA.geral.oferecerCarona(
                tokenMotoristaA, List.of(Cidades.VALENTINE, Cidades.RHODES),
                data, "14:00", 1, true, List.of(10.0)));

        assertTrue(empresaB.geral.cadastrarUsuario("motorista-rollback-b", "senha", TipoUser.MOTORISTA));
        String tokenMotoristaB = empresaB.geral.fazerLogin("motorista-rollback-b", "senha");
        assertNotNull(empresaB.geral.oferecerCarona(
                tokenMotoristaB, List.of(Cidades.RHODES, Cidades.STRAWBERRY),
                data, "15:00", 1, true, List.of(10.0)));

        String loginPassageiro = "passageiro-rollback";
        assertTrue(empresaC.geral.cadastrarUsuario(loginPassageiro, "senha", TipoUser.PASSAGEIRO));
        String tokenPassageiro = empresaC.geral.fazerLogin(loginPassageiro, "senha");
        List<Itinerario> itinerarios = empresaC.geral.buscarViagens(
                Cidades.VALENTINE, Cidades.STRAWBERRY, data);
        assertFalse("Deveria encontrar o itinerário com trechos de A e B.", itinerarios.isEmpty());

        empresaB.api.parar();
        assertNull(empresaC.geral.reservarViagem(tokenPassageiro, itinerarios.get(0)));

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

        assertTrue(empresaA.geral.cadastrarUsuario("motorista-cancelamento-a", "senha", TipoUser.MOTORISTA));
        String tokenMotoristaA = empresaA.geral.fazerLogin("motorista-cancelamento-a", "senha");
        assertNotNull(empresaA.geral.oferecerCarona(
                tokenMotoristaA, List.of(Cidades.VALENTINE, Cidades.RHODES),
                data, "14:00", 1, true, List.of(10.0)));
        Trecho trechoA = empresaA.geral.getTrechosData(data).get(0);

        assertTrue(empresaB.geral.cadastrarUsuario("motorista-cancelamento-b", "senha", TipoUser.MOTORISTA));
        String tokenMotoristaB = empresaB.geral.fazerLogin("motorista-cancelamento-b", "senha");
        assertNotNull(empresaB.geral.oferecerCarona(
                tokenMotoristaB, List.of(Cidades.RHODES, Cidades.STRAWBERRY),
                data, "15:00", 1, true, List.of(10.0)));
        Trecho trechoB = empresaB.geral.getTrechosData(data).get(0);

        String login = "passageiro-cancelamento";
        assertTrue(empresaC.geral.cadastrarUsuario(login, "senha", TipoUser.PASSAGEIRO));
        String token = empresaC.geral.fazerLogin(login, "senha");
        List<Itinerario> itinerarios = empresaC.geral.buscarViagens(
                Cidades.VALENTINE, Cidades.STRAWBERRY, data);
        assertFalse(itinerarios.isEmpty());

        String txId = empresaC.geral.reservarViagem(token, itinerarios.get(0));
        assertNotNull(txId);
        assertEquals(980.0,
                ((Number) empresaC.geral.consultarCarteiraEReputacao(token).get("saldoDisponivel")).doubleValue(),
                0.0001);
        assertEquals(0, trechoA.getLugaresDisponiveis());
        assertEquals(0, trechoB.getLugaresDisponiveis());

        assertTrue("O cliente não deve escolher se o cancelamento é tardio.",
                empresaC.geral.cancelarViagem(token, txId));

        assertEquals(1000.0,
                ((Number) empresaC.geral.consultarCarteiraEReputacao(token).get("saldoDisponivel")).doubleValue(),
                0.0001);
        assertEquals(1, trechoA.getLugaresDisponiveis());
        assertEquals(1, trechoB.getLugaresDisponiveis());
        assertTrue(blockchainCancelado(empresaC.geral.getCadeiaBlockchain(), txId));
    }

    @Test
    public void deveReconstituirEstadoDaTxAoReabrirOWal() throws Exception {
        Path tmp = Files.createTempDirectory("vaijunto-recovery-");
        String walPath = tmp.resolve("wal.log").toString();

        GegenciarGeral empresa = new GegenciarGeral(new wal.Wal(walPath), "EMPRESA_A", new LinkedHashMap<>(),
                tmp.resolve("ledger.json").toString());
        assertTrue(empresa.cadastrarUsuario("motorista-recovery", "senha", TipoUser.MOTORISTA));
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

        assertTrue(empresa.cadastrarUsuario("passageiro-recovery", "senha", TipoUser.PASSAGEIRO));
        String tokenPassageiro = empresa.fazerLogin("passageiro-recovery", "senha");
        List<Itinerario> itinerarios = empresa.buscarViagens(Cidades.VALENTINE, Cidades.RHODES, "2099-12-31");
        assertFalse(itinerarios.isEmpty());

        String txId = empresa.reservarViagem(tokenPassageiro, itinerarios.get(0));
        assertNotNull(txId);

        GegenciarGeral reiniciada = new GegenciarGeral(new wal.Wal(walPath), "EMPRESA_A", new LinkedHashMap<>(),
                tmp.resolve("ledger.json").toString());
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
