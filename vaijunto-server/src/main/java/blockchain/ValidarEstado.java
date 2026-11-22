package blockchain;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class ValidarEstado {
    //Estado reconstruido a partir de blocos confirmados
    private final Map<String, Double> saldosDisponiveis = new HashMap<>();
    private final Map<String, EscrowRegistro> escrowsAtivos = new HashMap<>();
    private final Set<String> itinerariosFinalizados = new HashSet<>();
    private final Set<String> avaliações = new HashSet<>();
    private final Map<String, List<Integer>> notasUsuarios = new HashMap<>();
    private final Map<String, List<String>> ocorrenciasUsuarios = new HashMap<>();

    //estrutura auxiliar interna para controlar o dinheiro de cada itinerarrio
    public static class EscrowRegistro {
        public String passageiro;
        public Double valorTotal;
        public Map<String, Double> divisaoMotoristas; // chavePubMotorista -> valor do trecho
        public long timestampViagem; //usado para regras de cancelamento
        
        public EscrowRegistro(String passageiro, double valorTotal, Map<String, Double> divisaoMotoritas, long timestampViagem){
            this.passageiro = passageiro;
            this.valorTotal = valorTotal;
            this.divisaoMotoristas = divisaoMotoristas;
            this.timestampViagem = timestampViagem;
        }
    }

    //Reconstroi o estado varrendo a blockchain do bloco 0 até o ultimo
    public synchronized void reconstruirEstado(List<Bloco> cadeia){
        saldosDisponiveis.clear();
        escrowsAtivos.clear();
        itinerariosFinalizados.clear();
        avaliações.clear();
        notasUsuarios.clear();
        ocorrenciasUsuarios.clear();

        for (Bloco bloco : cadeia){
            for (Transacao tx : bloco.getTransacoes()){
                aplicarTransacaoNoEstado(tx);
            }
        }
    }

    public synchronized boolean validarTransacao(Transacao tx){
        if(tx == null || !tx.isAssinaturaValida()){
            return false; //rejeita imedfiatamente se a assinatura for invalida
        }

        switch (tx.getTipo()) {
            case DEPOSITO:
                // Destinatário recebe tokens (deve haver apenas 1 destinatário com valor > 0)
                if (tx.getDestinatarios().size() != 1) return false;
                double valorDep = tx.getDestinatarios().values().iterator().next();
                return valorDep > 0;
                
            case ESCROW_LOCK:
                // Verifica se o itinerário já não foi bloqueado
                if (tx.getIdItinerario() == null || escrowsAtivos.containsKey(tx.getIdItinerario())
                    || itinerariosFinalizados.contains(tx.getIdItinerario())){
                    return false;
                }
                // Calcula o valor total do itinerário
                double totalReserva = tx.getDestinatarios().values().stream().mapToDouble(Double::doubleValue).sum();
                if (totalReserva <= 0) return false;

                // Impede gasto duplo: passageiro precisa ter saldo livre suficiente
                double saldoAtual = saldosDisponiveis.getOrDefault(tx.getRemetente(), 0.0);
                return saldoAtual >= totalReserva;

            case ESCROW_RELEASE:
                EscrowRegistro escrow = escrowsAtivos.get(tx.getIdItinerario());
                if (escrow == null) return false;

                // Garante que todos os motoristas do itinerário recebam exatamente suas partes (split atômico)
                return tx.getDestinatarios().equals(escrow.divisaoMotoristas);
            case CANCELAMENTO:
                // Só cancela se houver um escrow ativo
                return escrowsAtivos.containsKey(tx.getIdItinerario());
            case AVALIAÇÂO:
                if (tx.getNota() == null || tx.getNota() < 1 || tx.getNota() > 5) return false;
                if (tx.getDestinatarios().size() != 1) return false;
                String avaliado = tx.getDestinatarios().keySet().iterator().next();
                if (avaliado.equals(tx.getRemetente())) return false; //Não pode autoavaliar

                //Regra: Só avalia se o itinerario foi concluido/cancelado e não avaliou anteriormente
                String chaveUnica = tx.getRemetente() + "|" + avaliado + "|" + tx.getIdItinerario();
                return itinerariosFinalizados.contains(tx.getIdItinerario()) && !avaliações.contains(chaveUnica);

            case OCORENCIA:
                if (tx.getDestinatarios().size() != 1 || tx.getIdItinerario() == null) return false;
                //exige que o itinerario exista ativo ou finalizado
                return escrowsAtivos.containsKey(tx.getIdItinerario()) || itinerariosFinalizados.contains(tx.getIdItinerario());
        
            default:
                return false;
        }
    }

    public synchronized void aplicarTransacaoNoEstado(Transacao tx) {
            switch (tx.getTipo()) {
                case DEPOSITO:
                    tx.getDestinatarios().forEach((conta, valor) ->
                            saldosDisponiveis.put(conta, saldosDisponiveis.getOrDefault(conta, 0.0) + valor));
                    break;

                case ESCROW_LOCK:
                    double totalBloqueado = tx.getDestinatarios().values().stream().mapToDouble(Double::doubleValue).sum();
                    // Deduz do saldo livre do passageiro e retém no escrow
                    saldosDisponiveis.put(tx.getRemetente(), saldosDisponiveis.getOrDefault(tx.getRemetente(), 0.0) - totalBloqueado);
                    escrowsAtivos.put(tx.getIdItinerario(), new EscrowRegistro(
                            tx.getRemetente(), totalBloqueado, new HashMap<>(tx.getDestinatarios()), tx.getTimestamp()
                    ));
                    break;

                case ESCROW_RELEASE:
                    EscrowRegistro reg = escrowsAtivos.remove(tx.getIdItinerario());
                    if (reg != null) {
                        // Distribui o valor para cada motorista envolvido nos trechos
                        reg.divisaoMotoristas.forEach((motorista, valorTrecho) ->
                                saldosDisponiveis.put(motorista, saldosDisponiveis.getOrDefault(motorista, 0.0) + valorTrecho));
                        itinerariosFinalizados.add(tx.getIdItinerario());
                    }
                    break;

                case CANCELAMENTO:
                    EscrowRegistro regCancel = escrowsAtivos.remove(tx.getIdItinerario());
                    if (regCancel != null) {
                        // Os destinatários da transação de cancelamento já contêm o rateio acordado (estorno passageiro + eventual multa motoristas)
                        tx.getDestinatarios().forEach((conta, valor) ->
                                saldosDisponiveis.put(conta, saldosDisponiveis.getOrDefault(conta, 0.0) + valor));
                        itinerariosFinalizados.add(tx.getIdItinerario());
                    }
                    break;

                case AVALIAÇÂO:
                    String avaliado = tx.getDestinatarios().keySet().iterator().next();
                    avaliações.add(tx.getRemetente() + "|" + avaliado + "|" + tx.getIdItinerario());
                    notasUsuarios.computeIfAbsent(avaliado, k -> new ArrayList<>()).add(tx.getNota());
                    break;

                case OCORENCIA:
                    String denunciado = tx.getDestinatarios().keySet().iterator().next();
                    ocorrenciasUsuarios.computeIfAbsent(denunciado, k -> new ArrayList<>())
                            .add("[" + tx.getIdItinerario() + "] " + tx.getDescricao());
                    break;
            }
        }
   
    // Métodos de consulta rápida para a API e Interface
    public synchronized double getSaldoDisponivel(String chavePublica) {
        return saldosDisponiveis.getOrDefault(chavePublica, 0.0);
    }

    public synchronized double getSaldoBloqueado(String chavePublica) {
        return escrowsAtivos.values().stream()
                .filter(e -> e.passageiro.equals(chavePublica))
                .mapToDouble(e -> e.valorTotal)
                .sum();
    }

    public synchronized double getMediaReputacao(String chavePublica) {
        List<Integer> notas = notasUsuarios.get(chavePublica);
        if (notas == null || notas.isEmpty()) return 5.0; // Nota inicial padrão
        return notas.stream().mapToInt(Integer::intValue).average().orElse(5.0);
    }

    public synchronized List<String> getOcorrencias(String chavePublica) {
        return new ArrayList<>(ocorrenciasUsuarios.getOrDefault(chavePublica, Collections.emptyList()));
    }

    public synchronized EscrowRegistro getEscrowAtivo(String idItinerario) {
        return escrowsAtivos.get(idItinerario);
    }
    
}
