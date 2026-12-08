package controller;


import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import model.Cidades;
import model.Grafo;
import model.Itinerario;
import model.Reserva;
import model.Trecho;
import model.TipoUser;
import model.Usuario;
import wal.Evento;
import wal.Wal;
/**
 * Responsável pela busca de itinerários e pelo gerenciamento das reservas.
 *
 * Consulta o Grafo para localizar caminhos entre cidades e cria reservas
 * associadas aos trechos escolhidos pelo passageiro.
 *
 * A confirmação da reserva é protegida por sincronização e ocorre em duas
 * etapas: primeiro todos os trechos são validados e, somente se houver vaga
 * em todos eles, as alterações são efetivadas.
 *
 * Também realiza cancelamento e listagem das reservas de um passageiro.
 */
public class ReservaService {
    private final Grafo grafo;
    private final Map<String, Reserva> reservas;
    private final Map<String, TxHold> holds = new ConcurrentHashMap<>();
    private final Map<String, CancelamentoHold> cancelamentosPreparados = new ConcurrentHashMap<>();
    private final Map<String, String> cancelamentoPorReserva = new ConcurrentHashMap<>();

    // Null = sem log
    private final Wal wal;

    public ReservaService(Grafo grafo){
        this(grafo, null);
    }

    public ReservaService(Grafo grafo, Wal wal){
        this.grafo = grafo;
        this.reservas = new ConcurrentHashMap<>();
        this.wal = wal;
    }

    private static final class TxHold {
        final String txId;
        final String login;
        final List<Trecho> trechos;
        final long expiraEm;
        final long criadoEm;

        private TxHold(String txId, String login, List<Trecho> trechos, long expiraEm) {
            this.txId = txId;
            this.login = login;
            this.trechos = new ArrayList<>(trechos);
            this.criadoEm = System.currentTimeMillis();
            this.expiraEm = expiraEm;
        }

    }

    private static final class CancelamentoHold {
        final String cancelamentoId;
        final String idReserva;
        final String login;

        private CancelamentoHold(String cancelamentoId, String idReserva, String login) {
            this.cancelamentoId = cancelamentoId;
            this.idReserva = idReserva;
            this.login = login;
        }
    }

    // ---------- replay (NÃO grava no log) ----------

    /** Recria a reserva e volta a ocupar um lugar em cada trecho dela. */
    public void aplicarCriacao(Evento e, CaronaService caronaService, UserService userService) {
        if (reservas.containsKey(e.id)) {
            return;
        }
        abortarTx(e.id);
        List<Trecho> trechos = new ArrayList<>();
        for (Evento.TrechoRef ref : e.trechos) {
            Trecho t = caronaService.buscarTrecho(
                    ref.caronaId, Cidades.valueOf(ref.origem), Cidades.valueOf(ref.destino));
            if (t == null) {
                System.out.println("[RECUPERACAO] Trecho " + ref.origem + "->" + ref.destino
                        + " da carona " + ref.caronaId + " não existe (reserva " + e.id + ").");
                continue;
            }
            trechos.add(t);
        }
        if (trechos.isEmpty()) {
            return;
        }
        Usuario passageiro = userService.buscarPorLogin(e.login);
        if (passageiro == null) {
            passageiro = new Usuario(e.login, null, e.passageiroId, TipoUser.PASSAGEIRO);
        }
        Reserva reserva = new Reserva(e.id, e.passageiroId, e.login, trechos);
        reservas.put(reserva.getId(), reserva);
        for (Trecho t : trechos) {
            t.reservarLugar(passageiro);
        }
    }

    public void aplicarCancelamento(Evento e) {
        Reserva reserva = reservas.get(e.id);
        if (reserva != null) {
            reserva.cancelar();
        }
    }

    public List<Itinerario> buscarViagens(Cidades origem, Cidades destino, String data){
        return grafo.buscarItinerarios(origem, destino, data);
    }

    public String efetuarReserva(Usuario passageiro, Itinerario viagem){
        List<Trecho> trechos = viagem.getTrechos();
        synchronized (this) {
            for (Trecho trecho : trechos) {
                if (passageiro.getLogin().equals(trecho.getMotorista())
                        || trecho.getLugaresDisponiveis() <= 0) {
                    return null;
                }
            }

            Reserva reserva = new Reserva(passageiro.getId(), passageiro.getLogin(), trechos);
            if (wal != null) {
                wal.adicionar(Evento.reservaCriada(reserva));
            }

            for (Trecho trecho : trechos) {
                trecho.reservarLugar(passageiro);
            }

            reservas.put(reserva.getId(), reserva);
            return reserva.getId();
        }
    }

    public boolean prepararTx(String txId, String login, List<Trecho> trechos, long ttlMillis) {
        if (txId == null || txId.isBlank() || trechos == null || trechos.isEmpty()) {
            return false;
        }
        synchronized (this) {
            if (reservas.containsKey(txId)) {
                return correspondePreparacao(txId, login, trechos);
            }
            if (holds.containsKey(txId)) {
                TxHold existente = holds.get(txId);
                return java.util.Objects.equals(existente.login, login)
                        && existente.trechos.stream().map(Trecho::getTrechoId).sorted().toList()
                                .equals(trechos.stream().map(Trecho::getTrechoId).sorted().toList());
            }
            for (Trecho trecho : trechos) {
                if (trecho == null || trecho.getLugaresDisponiveis() <= 0) {
                    return false;
                }
            }
            for (Trecho trecho : trechos) {
                trecho.setLugaresDisponiveis(trecho.getLugaresDisponiveis() - 1);
            }
            holds.put(txId, new TxHold(txId, login, trechos, System.currentTimeMillis() + Math.max(1L, ttlMillis)));
            return true;
        }
    }

    public boolean confirmarTx(String txId) {
        return confirmarTx(txId, true);
    }

    public boolean aplicarConfirmacaoTx(String txId) {
        return confirmarTx(txId, false);
    }

    private boolean confirmarTx(String txId, boolean registrarNoWal) {
        if (txId == null || txId.isBlank()) {
            return false;
        }
        synchronized (this) {
            Reserva reservaExistente = reservas.get(txId);
            if (reservaExistente != null) {
                return reservaExistente.isAtiva();
            }
            TxHold hold = holds.get(txId);
            if (hold == null) {
                return false;
            }
            Reserva reserva = new Reserva(hold.txId, hold.login, hold.login, hold.trechos);
            if (registrarNoWal && wal != null) {
                wal.adicionar(Evento.reservaCriada(reserva));
            }
            Usuario passageiro = new Usuario(hold.login, null, hold.login, TipoUser.PASSAGEIRO);
            for (Trecho trecho : hold.trechos) {
                trecho.registrarPassageiroConfirmado(passageiro);
            }
            holds.remove(txId);
            reservas.put(reserva.getId(), reserva);
            return true;
        }
    }

    public boolean abortarTx(String txId) {
        if (txId == null || txId.isBlank()) {
            return false;
        }
        synchronized (this) {
            if (reservas.containsKey(txId)) {
                return false;
            }
            TxHold hold = holds.remove(txId);
            if (hold == null) {
                return true;
            }
            for (Trecho trecho : hold.trechos) {
                if (trecho != null) {
                    trecho.setLugaresDisponiveis(trecho.getLugaresDisponiveis() + 1);
                }
            }
            return true;
        }
    }

    public boolean existeReservaLocal(String idReserva) {
        if (idReserva == null || idReserva.isBlank()) {
            return false;
        }
        return reservas.values().stream().anyMatch(r -> r.getId().equals(idReserva));
    }

    public record DadosPreparacao(String login, List<String> trechos, boolean confirmada) {}

    public synchronized boolean correspondePreparacao(String txId, String login, List<Trecho> trechos) {
        DadosPreparacao atual = dadosPreparacao(txId);
        return atual != null && java.util.Objects.equals(atual.login(), login)
                && atual.trechos().equals(trechos.stream().map(Trecho::getTrechoId).sorted().toList());
    }

    public synchronized DadosPreparacao dadosPreparacao(String txId) {
        TxHold hold = holds.get(txId);
        if (hold != null) {
            return new DadosPreparacao(hold.login,
                    hold.trechos.stream().map(Trecho::getTrechoId).sorted().toList(), false);
        }
        Reserva reserva = reservas.get(txId);
        if (reserva != null && reserva.isAtiva()) {
            return new DadosPreparacao(reserva.getLoginPassageiro(),
                    reserva.getTrechos().stream().map(Trecho::getTrechoId).sorted().toList(), true);
        }
        return null;
    }

    public List<Reserva> listarReservas() {
        return new ArrayList<>(reservas.values());
    }

    public boolean expirarHold(String txId) {
        synchronized (this) {
            TxHold hold = holds.get(txId);
            if (hold == null || System.currentTimeMillis() < hold.expiraEm) {
                return false;
            }
            holds.remove(txId);
            for (Trecho trecho : hold.trechos) {
                if (trecho != null) {
                    trecho.setLugaresDisponiveis(trecho.getLugaresDisponiveis() + 1);
                }
            }
            return true;
        }
    }

    public List<String> listarTxsExpiradas() {
        List<String> expiradas = new ArrayList<>();
        long agora = System.currentTimeMillis();
        for (Map.Entry<String, TxHold> entrada : holds.entrySet()) {
            if (agora >= entrada.getValue().expiraEm) {
                expiradas.add(entrada.getKey());
            }
        }
        return expiradas;
    }

    public String getTxEstado(String txId) {
        if (txId == null || txId.isBlank()) {
            return "DESCONHECIDA";
        }
        if (holds.containsKey(txId)) {
            return "PREPARADA";
        }
        return "DESCONHECIDA";
    }

    public boolean cancelarReserva(String idReserva, String login){
        Reserva reserva = reservas.get(idReserva);
        if (reserva == null) {
            return false;
        }
        synchronized (reserva) {
            if (!reserva.getLoginPassageiro().equals(login)) {
                return false;
            }
            if (!reserva.isAtiva()) {
                return true;
            }
            if (cancelamentoPorReserva.containsKey(idReserva)) {
                return false;
            }
            if (reserva.isAtiva()) {
                if (wal != null) {
                    wal.adicionar(Evento.reservaCancelada(idReserva));
                }
                reserva.cancelar();
                return true;
            }
        }
        return false;
    }

    public synchronized boolean prepararCancelamento(String cancelamentoId, String idReserva, String login) {
        if (cancelamentoId == null || cancelamentoId.isBlank()
                || idReserva == null || idReserva.isBlank()
                || login == null || login.isBlank()) {
            return false;
        }
        CancelamentoHold existente = cancelamentosPreparados.get(cancelamentoId);
        if (existente != null) {
            return existente.idReserva.equals(idReserva) && existente.login.equals(login);
        }
        Reserva reserva = reservas.get(idReserva);
        if (reserva == null || !reserva.isAtiva() || !login.equals(reserva.getLoginPassageiro())
                || cancelamentoPorReserva.containsKey(idReserva)) {
            return false;
        }
        CancelamentoHold hold = new CancelamentoHold(cancelamentoId, idReserva, login);
        cancelamentosPreparados.put(cancelamentoId, hold);
        cancelamentoPorReserva.put(idReserva, cancelamentoId);
        return true;
    }

    public synchronized boolean abortarCancelamento(String cancelamentoId) {
        CancelamentoHold hold = cancelamentosPreparados.remove(cancelamentoId);
        if (hold != null) {
            cancelamentoPorReserva.remove(hold.idReserva, cancelamentoId);
        }
        return true;
    }

    public synchronized boolean confirmarCancelamento(String cancelamentoId, String idReserva, String login) {
        CancelamentoHold hold = cancelamentosPreparados.get(cancelamentoId);
        if (hold != null && (!hold.idReserva.equals(idReserva) || !hold.login.equals(login))) {
            return false;
        }
        Reserva reserva = reservas.get(idReserva);
        if (reserva == null || !login.equals(reserva.getLoginPassageiro())) {
            return false;
        }
        if (reserva.isAtiva()) {
            if (hold == null && cancelamentoPorReserva.containsKey(idReserva)) {
                return false;
            }
            if (wal != null) {
                wal.adicionar(Evento.reservaCancelada(idReserva));
            }
            reserva.cancelar();
        }
        abortarCancelamento(cancelamentoId);
        return true;
    }

    public List<Reserva> listarReservasPorPassageiro(String login) {
        return reservas.values().stream()
                .filter(reserva -> reserva.getLoginPassageiro().equals(login))
                .toList();
    }
}