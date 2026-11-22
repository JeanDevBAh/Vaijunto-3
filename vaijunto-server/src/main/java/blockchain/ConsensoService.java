package blockchain;

import api.ClienteConsorcio;
import api.MonitorPeers;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.lang.reflect.Type;
import java.security.PrivateKey;
import java.util.Collections;
import java.util.List;
import java.util.Set;

public class ConsensoService {

    private final String idEmpresaLocal;
    private final PrivateKey chavePrivadaEmpresa;
    private final Blockchain blockchain;
    private final MonitorPeers monitorPeers;
    private final ClienteConsorcio clienteConsorcio;
    private final Gson gson;

    public ConsensoService(String idEmpresaLocal, PrivateKey chavePrivadaEmpresa,
                           Blockchain blockchain, MonitorPeers monitorPeers,
                           ClienteConsorcio clienteConsorcio) {
        this.idEmpresaLocal = idEmpresaLocal;
        this.chavePrivadaEmpresa = chavePrivadaEmpresa;
        this.blockchain = blockchain;
        this.monitorPeers = monitorPeers;
        this.clienteConsorcio = clienteConsorcio;
        this.gson = new Gson();
    }

    /**
     * Submete uma nova transação ao consórcio:
     * 1. Valida localmente
     * 2. Cria um bloco candidato assinado por esta empresa
     * 3. Coleta votos de aprovação dos peers online (Quórum > 50%)
     * 4. Se aprovado, envia ordem de COMMIT para toda a rede e grava localmente
     */
    public synchronized boolean proporEConfirmarTransacao(Transacao tx) {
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

        // Coleta lista de peers ativos no momento (via MonitorPeers já existente)
        Set<String> peersAtivos = monitorPeers.getPeersAtivos();
        int totalNosAtivos = peersAtivos.size() + 1; // peers + este próprio nó
        int votosAprovacao = 1; // O próprio nó propositor vota SIM

        String jsonBloco = gson.toJson(candidato);

        for (String urlPeer : peersAtivos) {
            try {
                // Envia para /blockchain/votar
                boolean aprovou = clienteConsorcio.enviarVotoBloco(urlPeer, jsonBloco);
                if (aprovou) {
                    votosAprovacao++;
                } else {
                    System.err.println("[CONSENSO] Peer " + urlPeer + " REJEITOU o bloco candidato!");
                }
            } catch (Exception e) {
                System.err.println("[CONSENSO] Peer " + urlPeer + " inacessível durante votação.");
            }
        }

        // Verifica quórum de maioria simples (> 50% dos nós ativos)
        boolean atingiuQuorum = votosAprovacao > (totalNosAtivos / 2.0);

        if (atingiuQuorum) {
            boolean salvoLocal = blockchain.adicionarBlocoConfirmado(candidato);
            if (salvoLocal) {
                // Difunde o bloco aprovado para os demais nós gravarem
                for (String urlPeer : peersAtivos) {
                    try {
                        clienteConsorcio.enviarCommitBloco(urlPeer, jsonBloco);
                    } catch (Exception ignored) {}
                }
                System.out.println("[CONSENSO] Bloco #" + candidato.getIndice() + " CONFIRMADO (" + votosAprovacao + "/" + totalNosAtivos + " votos).");
                return true;
            }
        }

        System.err.println("[CONSENSO] Bloco rejeitado por falta de quórum (" + votosAprovacao + "/" + totalNosAtivos + ").");
        return false;
    }

    /**
     * Chamado quando OUTRO peer propõe um bloco e pede o voto deste servidor.
     */
    public synchronized boolean avaliarPropostaDePeer(Bloco blocoCandidato) {
        // Verifica se a cadeia local não foi adulterada antes de votar
        if (!blockchain.isCadeiaValida(blockchain.getCadeia())) {
            System.err.println("[CONSENSO] Cadeia local corrompida! Tentando recuperar antes de votar...");
            sincronizarComRede();
        }
        return blockchain.validarNovoBloco(blocoCandidato);
    }

    /**
     * Chamado quando OUTRO peer avisa que o bloco atingiu quórum e deve ser commitado.
     */
    public synchronized boolean receberCommitDePeer(Bloco blocoConfirmado) {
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
    public synchronized void sincronizarComRede() {
        Set<String> peersAtivos = monitorPeers.getPeersAtivos();
        Type listType = new TypeToken<List<Bloco>>() {}.getType();

        for (String urlPeer : peersAtivos) {
            try {
                String jsonCadeia = clienteConsorcio.buscarCadeiaPeer(urlPeer);
                if (jsonCadeia != null && !jsonCadeia.isEmpty()) {
                    List<Bloco> cadeiaPeer = gson.fromJson(jsonCadeia, listType);
                    if (blockchain.substituirCadeiaSeValida(cadeiaPeer)) {
                        System.out.println("[SINCRONIZACAO] Cadeia atualizada a partir de " + urlPeer + ". Total blocos: " + cadeiaPeer.size());
                    }
                }
            } catch (Exception e) {
                System.err.println("[SINCRONIZACAO] Falha ao consultar cadeia de " + urlPeer);
            }
        }
    }
}