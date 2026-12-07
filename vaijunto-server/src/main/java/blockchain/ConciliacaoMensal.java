package blockchain;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public final class ConciliacaoMensal {
    public record Parcela(String empresaMotorista, String motorista, BigDecimal valor) {}
    public record Movimento(String idItinerario, String idTransacao, TipoTransacao tipo,
                            int alturaBloco, String hashBloco, long confirmadoEm,
                            String empresaRecebedora, BigDecimal estorno,
                            List<Lancamento> lancamentos, List<Parcela> parcelas, boolean semRateio) {}
    public record Total(String empresaRecebedora, String empresaMotorista, BigDecimal valorRepassado) {}
    public record Relatorio(String mes, String fuso, int alturaCadeia, String hashCadeia,
                            boolean completo, List<Movimento> movimentos, List<Total> totais) {}

    private ConciliacaoMensal() {}

    public static Relatorio gerar(List<Bloco> cadeia, YearMonth mes) {
        Map<String, Transacao> locks = new HashMap<>();
        List<Movimento> movimentos = new ArrayList<>();
        Map<String, Map<String, BigDecimal>> totais = new TreeMap<>();
        boolean completo = true;
        for (Bloco bloco : cadeia) {
            for (Transacao tx : bloco.getTransacoes()) {
                if (tx.getTipo() == TipoTransacao.ESCROW_LOCK) {
                    locks.put(tx.getIdItinerario(), tx);
                    continue;
                }
                if (tx.getTipo() != TipoTransacao.ESCROW_RELEASE && tx.getTipo() != TipoTransacao.CANCELAMENTO) {
                    continue;
                }
                YearMonth mesBloco = YearMonth.from(Instant.ofEpochMilli(bloco.getTimestamp()).atZone(ZoneOffset.UTC));
                if (!mes.equals(mesBloco)) continue;
                Transacao lock = locks.get(tx.getIdItinerario());
                if (lock == null) throw new IllegalStateException("Pagamento sem reserva no ledger.");
                boolean semRateio = lock.getRateioPorEmpresa() == null || tx.getLancamentos() == null;
                completo &= !semRateio;
                List<Parcela> parcelas = semRateio ? List.of() : distribuir(lock, tx);
                for (Parcela parcela : parcelas) {
                    totais.computeIfAbsent(lock.getEmpresaRecebedora(), k -> new TreeMap<>())
                            .merge(parcela.empresaMotorista(), parcela.valor(), BigDecimal::add);
                }
                BigDecimal estorno = BigDecimal.valueOf(tx.getDestinatarios().getOrDefault(lock.getRemetente(), 0.0));
                movimentos.add(new Movimento(tx.getIdItinerario(), tx.getId(), tx.getTipo(),
                        bloco.getIndice(), bloco.getHashAtual(), bloco.getTimestamp(),
                        lock.getEmpresaRecebedora(), estorno, tx.getLancamentos(), parcelas, semRateio));
            }
        }
        List<Total> resumo = new ArrayList<>();
        totais.forEach((recebedora, empresas) -> empresas.forEach((empresa, valor) ->
                resumo.add(new Total(recebedora, empresa, valor))));
        Bloco ultimo = cadeia.get(cadeia.size() - 1);
        return new Relatorio(mes.toString(), "UTC", ultimo.getIndice(), ultimo.getHashAtual(),
                completo, List.copyOf(movimentos), List.copyOf(resumo));
    }

    private static List<Parcela> distribuir(Transacao lock, Transacao tx) {
        Map<String, Map<String, BigDecimal>> porMotorista = new TreeMap<>();
        lock.getRateioPorEmpresa().forEach((empresa, motoristas) -> motoristas.forEach((motorista, valor) ->
                porMotorista.computeIfAbsent(motorista, k -> new TreeMap<>())
                        .put(empresa, BigDecimal.valueOf(valor))));
        List<Parcela> parcelas = new ArrayList<>();
        porMotorista.forEach((motorista, empresas) -> {
            double pago = tx.getDestinatarios().getOrDefault(motorista, 0.0);
            if (pago <= 0) return;
            BigDecimal valorPago = BigDecimal.valueOf(pago);
            BigDecimal base = empresas.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal restante = valorPago;
            int indice = 0;
            for (Map.Entry<String, BigDecimal> entrada : empresas.entrySet()) {
                indice++;
                BigDecimal valor = indice == empresas.size() ? restante
                        : valorPago.multiply(entrada.getValue()).divide(base, MathContext.DECIMAL128).min(restante);
                restante = restante.subtract(valor);
                parcelas.add(new Parcela(entrada.getKey(), motorista, valor));
            }
        });
        return List.copyOf(parcelas);
    }
}
