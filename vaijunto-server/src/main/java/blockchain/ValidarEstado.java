package blockchain;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.math.BigDecimal;

public class ValidarEstado {
    //Estado reconstruido a partir de blocos confirmados
    private final Map<String, Double> saldosDisponiveis = new HashMap<>();
    private final Map<String, EscrowRegistro> escrowsAtivos = new HashMap<>();
    private final Set<String> itinerariosFinalizados = new HashSet<>();
    private final Set<String> itinerariosCancelados = new HashSet<>();
    private final Set<String> avaliações = new HashSet<>();
    private final Map<String, List<Integer>> notasUsuarios = new HashMap<>();
    private final Map<String, List<String>> ocorrenciasUsuarios = new HashMap<>();
    private final Set<String> emissoresAutorizados = new HashSet<>();
    private final Map<String, EscrowRegistro> escrowsPreparados = new HashMap<>();
    private final Set<String> idsTransacoes = new HashSet<>();
    private final Set<String> carteirasComCreditoInicial = new HashSet<>();
    private boolean politicaEmissaoAtivada;

    public ValidarEstado() {
    }

    public ValidarEstado(Set<String> emissoresAutorizados) {
        if (emissoresAutorizados != null) {
            this.emissoresAutorizados.addAll(emissoresAutorizados);
        }
    }

    private ValidarEstado(ValidarEstado origem) {
        emissoresAutorizados.addAll(origem.emissoresAutorizados);
        saldosDisponiveis.putAll(origem.saldosDisponiveis);
        escrowsAtivos.putAll(copiarEscrows(origem.escrowsAtivos));
        escrowsPreparados.putAll(copiarEscrows(origem.escrowsPreparados));
        itinerariosFinalizados.addAll(origem.itinerariosFinalizados);
        itinerariosCancelados.addAll(origem.itinerariosCancelados);
        avaliações.addAll(origem.avaliações);
        origem.notasUsuarios.forEach((usuario, notas) -> notasUsuarios.put(usuario, new ArrayList<>(notas)));
        origem.ocorrenciasUsuarios.forEach((usuario, ocorrencias) ->
                ocorrenciasUsuarios.put(usuario, new ArrayList<>(ocorrencias)));
        idsTransacoes.addAll(origem.idsTransacoes);
        carteirasComCreditoInicial.addAll(origem.carteirasComCreditoInicial);
        politicaEmissaoAtivada = origem.politicaEmissaoAtivada;
    }

    //estrutura auxiliar interna para controlar o dinheiro de cada itinerarrio
    public static class EscrowRegistro {
        public String passageiro;
        public Double valorTotal;
        public Map<String, Double> divisaoMotoristas; // chavePubMotorista -> valor do trecho
        public long timestampViagem; //usado para regras de cancelamento
        public String empresaRecebedora;
        public Map<String, Map<String, Double>> rateioPorEmpresa;
        
        public EscrowRegistro(String passageiro, double valorTotal, Map<String, Double> divisaoMotoristas, long timestampViagem){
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
        itinerariosCancelados.clear();
        avaliações.clear();
        notasUsuarios.clear();
        ocorrenciasUsuarios.clear();
        idsTransacoes.clear();
        carteirasComCreditoInicial.clear();
        politicaEmissaoAtivada = false;

        for (Bloco bloco : cadeia){
            for (Transacao tx : bloco.getTransacoes()){
                aplicarTransacaoNoEstado(tx);
            }
        }
        escrowsPreparados.keySet().removeIf(escrowsAtivos::containsKey);
    }

    public synchronized ValidarEstado copiar() {
        return new ValidarEstado(this);
    }

    public synchronized boolean prepararEscrow(String txId, String passageiro,
                                                 Map<String, Double> divisaoMotoristas) {
        if (txId == null || txId.isBlank() || passageiro == null || passageiro.isBlank()
                || divisaoMotoristas == null || divisaoMotoristas.isEmpty()
                || escrowsAtivos.containsKey(txId) || itinerariosFinalizados.contains(txId)) {
            return false;
        }

        EscrowRegistro existente = escrowsPreparados.get(txId);
        if (existente != null) {
            return existente.passageiro.equals(passageiro)
                    && existente.divisaoMotoristas.equals(divisaoMotoristas);
        }

        double valorTotal = somarValoresPositivos(divisaoMotoristas);
        if (!Double.isFinite(valorTotal) || valorTotal <= 0) {
            return false;
        }
        double reservado = escrowsPreparados.values().stream()
                .filter(e -> e.passageiro.equals(passageiro))
                .mapToDouble(e -> e.valorTotal)
                .sum();
        double saldo = saldosDisponiveis.getOrDefault(passageiro, 0.0);
        if (saldo - reservado < valorTotal) {
            return false;
        }

        escrowsPreparados.put(txId, new EscrowRegistro(
                passageiro, valorTotal, new HashMap<>(divisaoMotoristas), System.currentTimeMillis()));
        return true;
    }

    public synchronized boolean abortarEscrowPreparado(String txId) {
        if (txId == null || txId.isBlank()) {
            return false;
        }
        escrowsPreparados.remove(txId);
        return true;
    }

    public synchronized boolean validarTransacao(Transacao tx){
        if(tx == null || tx.getId() == null || tx.getId().isBlank()
                || idsTransacoes.contains(tx.getId())
                || tx.getTimestamp() < 0 || !destinatariosValidos(tx.getDestinatarios())
                || !tx.isAssinaturaValida()){
            return false; //rejeita imedfiatamente se a assinatura for invalida
        }
        if ((tx.getTipo() != TipoTransacao.ESCROW_LOCK && tx.getRateioPorEmpresa() != null)
                || (tx.getTipo() != TipoTransacao.DEPOSITO && tx.getPoliticaEmissao() != null)
                || (tx.getTipo() != TipoTransacao.ESCROW_RELEASE && tx.getTipo() != TipoTransacao.CANCELAMENTO
                        && tx.getLancamentos() != null)) return false;

        switch (tx.getTipo()) {
            case DEPOSITO:
                // Destinatário recebe tokens (deve haver apenas 1 destinatário com valor > 0)
                if (tx.getDestinatarios().size() != 1) return false;
                double valorDep = tx.getDestinatarios().values().iterator().next();
                if (!Double.isFinite(valorDep) || valorDep <= 0 || tx.getIdItinerario() != null) return false;
                String conta = tx.getDestinatarios().keySet().iterator().next();
                return emissoresAutorizados.contains(tx.getRemetente())
                        && conta != null && !conta.isBlank()
                        && emissaoValida(tx, conta, valorDep)
                        && Double.isFinite(saldosDisponiveis.getOrDefault(conta, 0.0) + valorDep);
                
            case ESCROW_LOCK:
                if (tx.getEmpresaRecebedora() != null
                        && (!emissoresAutorizados.contains(tx.getEmpresaRecebedora())
                                || tx.getAssinaturaEmpresa() == null)) return false;
                if (tx.getRateioPorEmpresa() != null
                        && (tx.getEmpresaRecebedora() == null || !rateioPorEmpresaValido(tx))) return false;
                // Verifica se o itinerário já não foi bloqueado
                if (tx.getIdItinerario() == null || tx.getIdItinerario().isBlank()
                    || escrowsAtivos.containsKey(tx.getIdItinerario())
                    || itinerariosFinalizados.contains(tx.getIdItinerario())){
                    return false;
                }
                // Calcula o valor total do itinerário
                double totalReserva = somarValoresPositivos(tx.getDestinatarios());
                if (!Double.isFinite(totalReserva) || totalReserva <= 0) return false;

                EscrowRegistro preparado = escrowsPreparados.get(tx.getIdItinerario());
                if (preparado != null && (!preparado.passageiro.equals(tx.getRemetente())
                        || !preparado.divisaoMotoristas.equals(tx.getDestinatarios()))) {
                    return false;
                }
                if (tx.getDestinatarios().containsKey(tx.getRemetente())) {
                    return false;
                }

                // Impede gasto duplo: passageiro precisa ter saldo livre suficiente
                double saldoAtual = saldosDisponiveis.getOrDefault(tx.getRemetente(), 0.0);
                double outrosEscrowsPreparados = escrowsPreparados.entrySet().stream()
                        .filter(e -> !e.getKey().equals(tx.getIdItinerario()))
                        .filter(e -> e.getValue().passageiro.equals(tx.getRemetente()))
                        .mapToDouble(e -> e.getValue().valorTotal)
                        .sum();
                return saldoAtual - outrosEscrowsPreparados >= totalReserva;

            case ESCROW_RELEASE:
                EscrowRegistro escrow = escrowsAtivos.get(tx.getIdItinerario());
                if (escrow == null || !escrow.passageiro.equals(tx.getRemetente())
                        || escrow.timestampViagem == Long.MAX_VALUE
                        || tx.getTimestamp() < escrow.timestampViagem
                        || System.currentTimeMillis() < escrow.timestampViagem) return false;

                // Garante que todos os motoristas do itinerário recebam exatamente suas partes (split atômico)
                return java.util.Objects.equals(tx.getEmpresaRecebedora(), escrow.empresaRecebedora)
                        && tx.getDestinatarios().equals(escrow.divisaoMotoristas)
                        && lancamentosValidos(tx, escrow)
                        && pagamentosSemOverflow(tx.getDestinatarios());
            case CANCELAMENTO:
                EscrowRegistro escrowCancelado = escrowsAtivos.get(tx.getIdItinerario());
                return escrowCancelado != null
                        && escrowCancelado.passageiro.equals(tx.getRemetente())
                        && java.util.Objects.equals(tx.getEmpresaRecebedora(), escrowCancelado.empresaRecebedora)
                        && validarRateioCancelamento(tx, escrowCancelado)
                        && lancamentosValidos(tx, escrowCancelado)
                        && pagamentosSemOverflow(tx.getDestinatarios());
            case AVALIACAO:
                if (tx.getIdItinerario() == null || tx.getIdItinerario().isBlank()
                        || tx.getNota() == null || tx.getNota() < 1 || tx.getNota() > 5
                        || tx.getDestinatarios().size() != 1) return false;
                String avaliado = tx.getDestinatarios().keySet().iterator().next();
                if (avaliado == null || avaliado.isBlank() || avaliado.equals(tx.getRemetente())) return false;
                if (!valorZero(tx.getDestinatarios().get(avaliado))) return false;

                //Regra: Só avalia se o itinerario foi concluido/cancelado e não avaliou anteriormente
                String chaveUnica = tx.getRemetente() + "|" + avaliado + "|" + tx.getIdItinerario();
                return itinerariosFinalizados.contains(tx.getIdItinerario()) && !avaliações.contains(chaveUnica);

            case OCORRENCIA:
                if (tx.getDestinatarios().size() != 1 || tx.getIdItinerario() == null
                        || tx.getIdItinerario().isBlank()) return false;
                String denunciado = tx.getDestinatarios().keySet().iterator().next();
                if (denunciado == null || denunciado.isBlank()
                        || !valorZero(tx.getDestinatarios().get(denunciado))) return false;
                //exige que o itinerario exista ativo ou finalizado
                return escrowsAtivos.containsKey(tx.getIdItinerario()) || itinerariosFinalizados.contains(tx.getIdItinerario());
        
            default:
                return false;
        }
    }

    public synchronized void aplicarTransacaoNoEstado(Transacao tx) {
            idsTransacoes.add(tx.getId());
            switch (tx.getTipo()) {
                case DEPOSITO:
                    if ("Crédito inicial ao cadastrar".equals(tx.getDescricao())) {
                        carteirasComCreditoInicial.addAll(tx.getDestinatarios().keySet());
                    }
                    if (tx.getPoliticaEmissao() != null) politicaEmissaoAtivada = true;
                    tx.getDestinatarios().forEach((conta, valor) ->
                            saldosDisponiveis.put(conta, saldosDisponiveis.getOrDefault(conta, 0.0) + valor));
                    break;

                case ESCROW_LOCK:
                    double totalBloqueado = somarValoresPositivos(tx.getDestinatarios());
                    // Deduz do saldo livre do passageiro e retém no escrow
                    saldosDisponiveis.put(tx.getRemetente(), saldosDisponiveis.getOrDefault(tx.getRemetente(), 0.0) - totalBloqueado);
                    escrowsAtivos.put(tx.getIdItinerario(), new EscrowRegistro(
                            tx.getRemetente(), totalBloqueado, new HashMap<>(tx.getDestinatarios()),
                            tx.getInicioViagemEm() == null ? Long.MAX_VALUE : tx.getInicioViagemEm()
                    ));
                    escrowsAtivos.get(tx.getIdItinerario()).empresaRecebedora = tx.getEmpresaRecebedora();
                    escrowsAtivos.get(tx.getIdItinerario()).rateioPorEmpresa = copiarRateio(tx.getRateioPorEmpresa());
                    escrowsPreparados.remove(tx.getIdItinerario());
                    break;

                case ESCROW_RELEASE:
                    EscrowRegistro reg = escrowsAtivos.remove(tx.getIdItinerario());
                    if (reg != null) {
                        aplicarPagamentos(tx, reg);
                        itinerariosFinalizados.add(tx.getIdItinerario());
                    }
                    break;

                case CANCELAMENTO:
                    EscrowRegistro regCancel = escrowsAtivos.remove(tx.getIdItinerario());
                    if (regCancel != null) {
                        escrowsPreparados.remove(tx.getIdItinerario());
                        aplicarPagamentos(tx, regCancel);
                        itinerariosFinalizados.add(tx.getIdItinerario());
                        itinerariosCancelados.add(tx.getIdItinerario());
                    }
                    break;

                case AVALIACAO:
                    String avaliado = tx.getDestinatarios().keySet().iterator().next();
                    avaliações.add(tx.getRemetente() + "|" + avaliado + "|" + tx.getIdItinerario());
                    notasUsuarios.computeIfAbsent(avaliado, k -> new ArrayList<>()).add(tx.getNota());
                    break;

                case OCORRENCIA:
                    String denunciado = tx.getDestinatarios().keySet().iterator().next();
                    ocorrenciasUsuarios.computeIfAbsent(denunciado, k -> new ArrayList<>())
                            .add("[" + tx.getIdItinerario() + "] " + tx.getDescricao());
                    break;
            }
        }
   
    // Métodos de consulta rápida para a API e Interface
    public synchronized double getSaldoDisponivel(String chavePublica) {
        double reservado = escrowsPreparados.values().stream()
                .filter(e -> e.passageiro.equals(chavePublica))
                .mapToDouble(e -> e.valorTotal)
                .sum();
        return saldosDisponiveis.getOrDefault(chavePublica, 0.0) - reservado;
    }

    public synchronized boolean possuiCreditoInicial(String chavePublica) {
        return carteirasComCreditoInicial.contains(chavePublica);
    }

    private boolean emissaoValida(Transacao tx, String conta, double valor) {
        String politica = tx.getPoliticaEmissao();
        if (politica == null) return !politicaEmissaoAtivada;
        return Transacao.EMISSAO_INICIAL_SIMULADA.equals(politica)
                && "Crédito inicial ao cadastrar".equals(tx.getDescricao())
                && Double.compare(valor, 1000.0) == 0
                && tx.getAssinaturaAutorizacao() == null
                && !carteirasComCreditoInicial.contains(conta);
    }

    public synchronized double getSaldoBloqueado(String chavePublica) {
        double bloqueado = escrowsAtivos.values().stream()
                .filter(e -> e.passageiro.equals(chavePublica))
                .mapToDouble(e -> e.valorTotal)
                .sum();
        double preparado = escrowsPreparados.values().stream()
                .filter(e -> e.passageiro.equals(chavePublica))
                .mapToDouble(e -> e.valorTotal)
                .sum();
        return bloqueado + preparado;
    }

    public synchronized double getMediaReputacao(String chavePublica) {
        List<Integer> notas = notasUsuarios.get(chavePublica);
        if (notas == null || notas.isEmpty()) return 5.0; // Nota inicial padrão
        return notas.stream().mapToInt(Integer::intValue).average().orElse(5.0);
    }

    public synchronized Map<String, Object> getReputacao(String chavePublica) {
        return Map.of(
                "notaMedia", getMediaReputacao(chavePublica),
                "quantidadeAvaliacoes", notasUsuarios.getOrDefault(chavePublica, Collections.emptyList()).size(),
                "ocorrencias", getOcorrencias(chavePublica));
    }

    public synchronized List<String> getOcorrencias(String chavePublica) {
        return new ArrayList<>(ocorrenciasUsuarios.getOrDefault(chavePublica, Collections.emptyList()));
    }

    public synchronized EscrowRegistro getEscrowAtivo(String idItinerario) {
        return escrowsAtivos.get(idItinerario);
    }

    public synchronized boolean isItinerarioCancelado(String idItinerario) {
        return idItinerario != null && itinerariosCancelados.contains(idItinerario);
    }

    public synchronized boolean isItinerarioFinalizado(String idItinerario) {
        return idItinerario != null && itinerariosFinalizados.contains(idItinerario);
    }

    private static double somarValoresPositivos(Map<String, Double> valores) {
        if (valores == null || valores.isEmpty()) {
            return Double.NaN;
        }
        double soma = 0;
        for (Map.Entry<String, Double> entrada : valores.entrySet()) {
            Double valor = entrada.getValue();
            if (entrada.getKey() == null || entrada.getKey().isBlank()
                    || valor == null || !Double.isFinite(valor) || valor <= 0) {
                return Double.NaN;
            }
            soma += valor;
        }
        return soma;
    }

    private boolean validarRateioCancelamento(Transacao tx, EscrowRegistro escrow) {
        Map<String, Double> rateio = tx.getDestinatarios();
        if (rateio == null || rateio.isEmpty()) {
            return false;
        }
        for (Map.Entry<String, Double> entrada : rateio.entrySet()) {
            if (entrada.getKey() == null || entrada.getKey().isBlank()
                    || entrada.getValue() == null || !Double.isFinite(entrada.getValue())
                    || entrada.getValue() < 0) {
                return false;
            }
        }
        double reembolso = rateio.getOrDefault(escrow.passageiro, 0.0);
        boolean tardio = tx.getTimestamp() >= escrow.timestampViagem;
        if (!tardio && quaseIgual(reembolso, escrow.valorTotal)) {
            return rateio.size() == 1;
        }
        if (!tardio || !quaseIgual(reembolso, escrow.valorTotal * 0.70)) {
            return false;
        }
        Map<String, Double> esperado = new HashMap<>();
        esperado.put(escrow.passageiro, escrow.valorTotal * 0.70);
        escrow.divisaoMotoristas.forEach((motorista, valor) ->
                esperado.merge(motorista, valor * 0.30, Double::sum));
        if (rateio.size() != esperado.size()) {
            return false;
        }
        for (Map.Entry<String, Double> entrada : esperado.entrySet()) {
            if (!quaseIgual(rateio.getOrDefault(entrada.getKey(), Double.NaN), entrada.getValue())) {
                return false;
            }
        }
        return true;
    }

    private boolean pagamentosSemOverflow(Map<String, Double> pagamentos) {
        for (Map.Entry<String, Double> entrada : pagamentos.entrySet()) {
            if (!Double.isFinite(saldosDisponiveis.getOrDefault(entrada.getKey(), 0.0) + entrada.getValue())) {
                return false;
            }
        }
        return true;
    }

    private static boolean valorZero(Double valor) {
        return valor != null && Double.isFinite(valor) && valor == 0.0;
    }

    private static boolean destinatariosValidos(Map<String, Double> destinatarios) {
        if (destinatarios == null || destinatarios.isEmpty()) {
            return false;
        }
        for (Map.Entry<String, Double> entrada : destinatarios.entrySet()) {
            if (entrada.getKey() == null || entrada.getKey().isBlank()
                    || entrada.getValue() == null || !Double.isFinite(entrada.getValue())) {
                return false;
            }
        }
        return true;
    }

    private static boolean quaseIgual(double atual, double esperado) {
        return Double.isFinite(atual) && Math.abs(atual - esperado) <= Math.max(1e-9, Math.abs(esperado) * 1e-9);
    }

    private boolean rateioPorEmpresaValido(Transacao tx) {
        Map<String, Map<String, Double>> rateio = tx.getRateioPorEmpresa();
        if (rateio.isEmpty()) return false;
        Map<String, Double> totais = new TreeMap<>();
        for (Map.Entry<String, Map<String, Double>> entrada : rateio.entrySet()) {
            if (!emissoresAutorizados.contains(entrada.getKey())
                    || !Double.isFinite(somarValoresPositivos(entrada.getValue()))) return false;
            entrada.getValue().forEach((motorista, valor) -> totais.merge(motorista, valor, Double::sum));
        }
        if (!totais.keySet().equals(tx.getDestinatarios().keySet())) return false;
        return totais.entrySet().stream().allMatch(e -> quaseIgual(e.getValue(), tx.getDestinatarios().get(e.getKey())));
    }

    public static List<Lancamento> criarLancamentos(Transacao tx, EscrowRegistro escrow) {
        if (escrow.rateioPorEmpresa == null) return null;
        String contaEscrow = "escrow:" + tx.getIdItinerario();
        Map<String, Double> pagamentos = new TreeMap<>(tx.getDestinatarios());
        List<Lancamento> resultado = new ArrayList<>();
        Double estorno = pagamentos.remove(escrow.passageiro);
        if (estorno != null && estorno > 0) {
            resultado.add(new Lancamento(contaEscrow, escrow.passageiro, BigDecimal.valueOf(estorno)));
        }
        BigDecimal total = pagamentos.values().stream().map(BigDecimal::valueOf)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (total.signum() > 0) {
            resultado.add(new Lancamento(contaEscrow, escrow.empresaRecebedora, total));
            pagamentos.forEach((motorista, valor) -> {
                if (valor > 0) resultado.add(new Lancamento(
                        escrow.empresaRecebedora, motorista, BigDecimal.valueOf(valor)));
            });
        }
        return resultado;
    }

    private boolean lancamentosValidos(Transacao tx, EscrowRegistro escrow) {
        return java.util.Objects.equals(tx.getLancamentos(), criarLancamentos(tx, escrow));
    }

    private void aplicarPagamentos(Transacao tx, EscrowRegistro escrow) {
        if (escrow.rateioPorEmpresa == null) {
            tx.getDestinatarios().forEach((conta, valor) ->
                    saldosDisponiveis.put(conta, saldosDisponiveis.getOrDefault(conta, 0.0) + valor));
            return;
        }
        Map<String, BigDecimal> movimentos = new HashMap<>();
        String contaEscrow = "escrow:" + tx.getIdItinerario();
        for (Lancamento lancamento : tx.getLancamentos()) {
            if (!contaEscrow.equals(lancamento.origem())) {
                movimentos.merge(lancamento.origem(), lancamento.valor().negate(), BigDecimal::add);
            }
            movimentos.merge(lancamento.destino(), lancamento.valor(), BigDecimal::add);
        }
        movimentos.forEach((conta, valor) -> {
            if (valor.signum() != 0) {
                saldosDisponiveis.put(conta, saldosDisponiveis.getOrDefault(conta, 0.0) + valor.doubleValue());
            }
        });
    }

    private static Map<String, Map<String, Double>> copiarRateio(Map<String, Map<String, Double>> rateio) {
        if (rateio == null) return null;
        Map<String, Map<String, Double>> copia = new TreeMap<>();
        rateio.forEach((empresa, valores) -> copia.put(empresa, new TreeMap<>(valores)));
        return copia;
    }

    private static Map<String, EscrowRegistro> copiarEscrows(Map<String, EscrowRegistro> escrows) {
        Map<String, EscrowRegistro> copia = new HashMap<>();
        escrows.forEach((id, escrow) -> {
            EscrowRegistro registro = new EscrowRegistro(
                    escrow.passageiro, escrow.valorTotal, new HashMap<>(escrow.divisaoMotoristas), escrow.timestampViagem);
            registro.empresaRecebedora = escrow.empresaRecebedora;
            registro.rateioPorEmpresa = copiarRateio(escrow.rateioPorEmpresa);
            copia.put(id, registro);
        });
        return copia;
    }
    
}
