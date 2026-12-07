package blockchain;

import api.ClienteConsorcio;
import api.MonitorPeers;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.lang.reflect.Type;
import java.security.PrivateKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import wal.Evento;
import wal.Wal;

public class ConsensoService {

    private final String idEmpresaLocal;
    private final PrivateKey chavePrivadaEmpresa;
    private final Blockchain blockchain;
    private volatile MonitorPeers monitorPeers;
    private final ClienteConsorcio clienteConsorcio;
    private final Map<String, String> peers;
    private final Wal wal;
    private final Map<Integer, String> votosEmitidos;
    private final Gson gson;
    private final Object travaPropostas = new Object();

    public ConsensoService(String idEmpresaLocal, PrivateKey chavePrivadaEmpresa,
                           Blockchain blockchain, MonitorPeers monitorPeers,
                           ClienteConsorcio clienteConsorcio, Map<String, String> peers,
                           Wal wal, Map<Integer, String> votosEmitidos) {
        this.idEmpresaLocal = idEmpresaLocal;
        this.chavePrivadaEmpresa = chavePrivadaEmpresa;
        this.blockchain = blockchain;
        this.monitorPeers = monitorPeers;
        this.clienteConsorcio = clienteConsorcio;
        this.peers = peers == null ? Map.of() : new HashMap<>(peers);
        this.wal = wal;
        this.votosEmitidos = votosEmitidos;
        this.gson = new Gson();
    }

    /**
     * Submete uma nova transação ao consórcio:
     * 1. Valida localmente
     * 2. Cria um bloco candidato assinado por esta empresa
     * 3. Coleta votos de aprovação dos peers online (Quórum > 50%)
     * 4. Se aprovado, envia ordem de COMMIT para toda a rede e grava localmente
     */
    public void setMonitorPeers(MonitorPeers monitorPeers) {
        this.monitorPeers = monitorPeers;
    }

    public boolean proporEConfirmarTransacao(Transacao tx) {
        synchronized (travaPropostas) {
            return proporTransacaoSerializada(tx);
        }
    }

    private boolean proporTransacaoSerializada(Transacao tx) {
        // Garante que estamos sincronizados com a rede antes de propor
        sincronizarComRede();

        if (!blockchain.getValidarEstado().validarTransacao(tx)) {
            System.err.println("[CONSENSO] Transação rejeitada na validação local: " + tx.getTipo());
            return false;
        }

        Bloco ultimo = blockchain.getUltimoBLoco();
        Bloco candidato = new Bloco(
                ultimo.getIndice() + 1,
                Collections.singletonList(tx),
                ultimo.getHashAtual(),
                idEmpresaLocal
        );
        candidato.assinarBloco(chavePrivadaEmpresa);

        List<VotoBloco> votos = new ArrayList<>();
        VotoBloco votoLocal = registrarEVotar(candidato);
        if (votoLocal == null) {
            return false;
        }
        votos.add(votoLocal);

        String jsonCandidato = gson.toJson(candidato);
        for (Map.Entry<String, String> peer : peers.entrySet()) {
            if (idEmpresaLocal.equals(peer.getKey())) {
                continue;
            }
            VotoBloco voto = clienteConsorcio.solicitarVotoBloco(peer.getValue(), jsonCandidato);
            if (voto != null && peer.getKey().equals(voto.getEmpresaId())
                    && voto.validar(blocoChave(peer.getKey()), candidato.getHashAtual())) {
                votos.add(voto);
            }
        }

        candidato.definirVotosQuorum(votos);
        boolean atingiuQuorum = blockchain.validarCertificadoQuorum(candidato);
        if (atingiuQuorum) {
            boolean salvoLocal = blockchain.adicionarBlocoConfirmado(candidato);
            if (salvoLocal) {
                String jsonConfirmado = gson.toJson(candidato);
                for (Map.Entry<String, String> peer : peers.entrySet()) {
                    if (idEmpresaLocal.equals(peer.getKey())) {
                        continue;
                    }
                    if (!clienteConsorcio.enviarCommitBloco(peer.getValue(), jsonConfirmado)) {
                        System.err.println("[CONSENSO] Commit do bloco #" + candidato.getIndice()
                                + " não confirmado por " + peer.getKey() + ".");
                    }
                }
                System.out.println("[CONSENSO] Bloco #" + candidato.getIndice()
                        + " CONFIRMADO (" + votos.size() + "/" + (peers.size() + 1) + " votos).");
                return true;
            }
        }

        System.err.println("[CONSENSO] Bloco rejeitado por falta de quórum (" + votos.size()
                + "/" + (peers.size() + 1) + " votos; mínimo " + blockchain.getQuorumMinimo() + ").");
        return false;
    }

    /**
     * Chamado quando OUTRO peer propõe um bloco e pede o voto deste servidor.
     */
    public boolean avaliarPropostaDePeer(Bloco blocoCandidato) {
        return votarPropostaDePeer(blocoCandidato) != null;
    }

    public VotoBloco votarPropostaDePeer(Bloco blocoCandidato) {
        // Verifica se a cadeia local não foi adulterada antes de votar
        if (!blockchain.isCadeiaValida(blockchain.getCadeia())) {
            System.err.println("[CONSENSO] Cadeia local corrompida! Tentando recuperar antes de votar...");
            sincronizarComRede();
        }
        if (!blockchain.validarNovoBloco(blocoCandidato)) {
            return null;
        }
        return registrarEVotar(blocoCandidato);
    }

    /**
     * Chamado quando OUTRO peer avisa que o bloco atingiu quórum e deve ser commitado.
     */
    public boolean receberCommitDePeer(Bloco blocoConfirmado) {
        if (!blockchain.validarCertificadoQuorum(blocoConfirmado)) {
            return false;
        }
        boolean adicionado = blockchain.adicionarBlocoConfirmado(blocoConfirmado);
        if (!adicionado) {
            // Se falhou (ex: este nó estava atrasado), busca a cadeia completa da rede
            sincronizarComRede();
        }
        return adicionado;
    }

    /**
     * Consulta os peers online e adota a maior cadeia criptograficamente válida.
     * Rejeita automaticamente cadeias de nós que tiveram o arquivo adulterado!
     */
    public boolean sincronizarComRede() {
        return sincronizarComPeers(getPeersAtivosSeguros());
    }

    public void sincronizarComTodosPeers() {
        sincronizarComPeers(new java.util.HashSet<>(peers.values()));
    }

    private boolean sincronizarComPeers(Set<String> peersAtivos) {
        Type listType = new TypeToken<List<Bloco>>() {}.getType();
        boolean atualizada = false;

        for (String urlPeer : peersAtivos) {
            try {
                String jsonCadeia = clienteConsorcio.buscarCadeiaPeer(urlPeer);
                if (jsonCadeia != null && !jsonCadeia.isEmpty()) {
                    List<Bloco> cadeiaPeer = gson.fromJson(jsonCadeia, listType);
                    if (blockchain.substituirCadeiaSeValida(cadeiaPeer)) {
                        System.out.println("[SINCRONIZACAO] Cadeia atualizada a partir de " + urlPeer + ". Total blocos: " + cadeiaPeer.size());
                        atualizada = true;
                    }
                }
            } catch (com.google.gson.JsonParseException e) {
                System.err.println("[SINCRONIZACAO] Cadeia inválida recebida de " + urlPeer + ": " + e.getMessage());
            }
        }
        return atualizada;
    }

    private Set<String> getPeersAtivosSeguros() {
        MonitorPeers monitor = monitorPeers;
        if (monitor == null) {
            return Collections.emptySet();
        }
        Set<String> peers = monitor.getPeersAtivos();
        return peers != null ? peers : Collections.emptySet();
    }

    private VotoBloco registrarEVotar(Bloco bloco) {
        synchronized (votosEmitidos) {
            if (bloco == null || !blockchain.validarNovoBloco(bloco)) {
                return null;
            }
            int indice = bloco.getIndice();
            String hash = bloco.getHashAtual();
            String hashExistente = votosEmitidos.get(indice);
            if (hashExistente != null && !hashExistente.equals(hash)) {
                return null;
            }
            if (hashExistente == null) {
                if (wal != null) {
                    wal.adicionar(Evento.blocoVotoRegistrado(indice, hash));
                }
                votosEmitidos.put(indice, hash);
            }
            return VotoBloco.assinar(idEmpresaLocal, hash, chavePrivadaEmpresa);
        }
    }

    private java.security.PublicKey blocoChave(String empresaId) {
        return blockchain.getChaveEmpresa(empresaId);
    }
}