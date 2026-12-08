package com.vaijunto.ui;

import java.text.NumberFormat;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class FormatacaoLedger {
    private static final Locale BRASIL = Locale.forLanguageTag("pt-BR");
    private static final DateTimeFormatter DATA_UTC =
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm 'UTC'").withZone(ZoneOffset.UTC);

    private FormatacaoLedger() {}

    static String ocorrencias(Object valor) {
        if (!(valor instanceof List<?> lista)) {
            return "Indisponíveis";
        }
        if (lista.isEmpty()) {
            return "Nenhuma";
        }
        StringBuilder resultado = new StringBuilder();
        for (Object item : lista) {
            String descricao = String.valueOf(item);
            int fimId = descricao.startsWith("[") ? descricao.indexOf("] ") : -1;
            if (fimId >= 0) {
                descricao = descricao.substring(fimId + 2);
            }
            if (!resultado.isEmpty()) {
                resultado.append("\n");
            }
            resultado.append("• ").append(descricao);
        }
        return resultado.toString();
    }

    static String reputacao(Object valor) {
        if (!(valor instanceof Map<?, ?> dados)
                || !(dados.get("notaMedia") instanceof Number nota)
                || !(dados.get("quantidadeAvaliacoes") instanceof Number quantidade)) {
            return "Reputação indisponível";
        }
        int total = quantidade.intValue();
        String avaliacao = total == 0 ? "nota inicial, sem avaliações"
                : total + (total == 1 ? " avaliação" : " avaliações");
        return String.format(BRASIL, "Nota: %.1f/5 (%s)%nOcorrências registradas: %s",
                nota.doubleValue(), avaliacao, ocorrencias(dados.get("ocorrencias")));
    }

    static String conciliacao(Object valor) {
        if (!(valor instanceof Map<?, ?> dados)
                || !(dados.get("movimentos") instanceof List<?> movimentos)
                || !(dados.get("totais") instanceof List<?> totais)) {
            throw new IllegalArgumentException("Resposta de conciliação inválida.");
        }
        StringBuilder resultado = new StringBuilder("Conciliação: ")
                .append(texto(dados.get("mes"))).append(" (UTC)\n")
                .append(Boolean.FALSE.equals(dados.get("completo"))
                        ? "Dados incompletos: há transações antigas sem rateio.\n"
                        : "Dados completos.\n")
                .append("Identificadores de carteiras abreviados.\n\n")
                .append("Totais por empresa:\n");
        if (totais.isEmpty()) {
            resultado.append("Nenhum repasse no período.\n");
        }
        for (Object item : totais) {
            if (!(item instanceof Map<?, ?> total)) {
                throw new IllegalArgumentException("Total de conciliação inválido.");
            }
            resultado.append("• Recebedora ").append(abreviar(total.get("empresaRecebedora")))
                    .append(" → empresa do motorista ").append(abreviar(total.get("empresaMotorista")))
                    .append(": ").append(moeda(total.get("valorRepassado"))).append('\n');
        }
        resultado.append("\nMovimentos:\n");
        if (movimentos.isEmpty()) {
            resultado.append("Nenhum pagamento ou cancelamento no período.");
        }
        for (Object item : movimentos) {
            if (!(item instanceof Map<?, ?> movimento) || !(movimento.get("parcelas") instanceof List<?> parcelas)) {
                throw new IllegalArgumentException("Movimento de conciliação inválido.");
            }
            String tipo = switch (texto(movimento.get("tipo"))) {
                case "ESCROW_RELEASE" -> "Pagamento";
                case "CANCELAMENTO" -> "Cancelamento";
                default -> texto(movimento.get("tipo"));
            };
            Object confirmadoEm = movimento.get("confirmadoEm");
            String data = confirmadoEm instanceof Number numero
                    ? DATA_UTC.format(Instant.ofEpochMilli(numero.longValue())) : "data indisponível";
            resultado.append("\n• ").append(tipo).append(" — ").append(data)
                    .append("\n  Reserva: ").append(texto(movimento.get("idItinerario")))
                    .append("\n  Estorno ao passageiro: ").append(moeda(movimento.get("estorno"))).append('\n');
            if (Boolean.TRUE.equals(movimento.get("semRateio"))) {
                resultado.append("  Rateio por empresa indisponível.\n");
            }
            for (Object parcelaItem : parcelas) {
                if (!(parcelaItem instanceof Map<?, ?> parcela)) {
                    throw new IllegalArgumentException("Parcela de conciliação inválida.");
                }
                resultado.append("  Motorista ").append(abreviar(parcela.get("motorista")))
                        .append(" | empresa ").append(abreviar(parcela.get("empresaMotorista")))
                        .append(": ").append(moeda(parcela.get("valor"))).append('\n');
            }
        }
        return resultado.toString();
    }

    private static String abreviar(Object valor) {
        String texto = texto(valor);
        return texto.length() <= 16 ? texto : texto.substring(0, 6) + "…" + texto.substring(texto.length() - 10);
    }

    private static String moeda(Object valor) {
        return valor instanceof Number numero
                ? NumberFormat.getCurrencyInstance(BRASIL).format(numero.doubleValue()) : "indisponível";
    }

    private static String texto(Object valor) {
        return valor == null ? "indisponível" : String.valueOf(valor);
    }
}
