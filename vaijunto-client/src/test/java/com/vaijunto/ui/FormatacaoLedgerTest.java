package com.vaijunto.ui;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.Test;

public class FormatacaoLedgerTest {
    @Test
    public void exibeDescricoesDasOcorrenciasSemIdentificadores() {
        String texto = FormatacaoLedger.reputacao(Map.of(
                "notaMedia", 3.5, "quantidadeAvaliacoes", 2,
                "ocorrencias", List.of("[d6d337fa-1234] Atraso", "[e3e222a0-1234] Veículo sujo")));
        assertTrue(texto.contains("3,5/5 (2 avaliações)"));
        assertTrue(texto.contains("Atraso"));
        assertTrue(texto.contains("Veículo sujo"));
        assertFalse(texto.contains("d6d337fa"));
        assertTrue(FormatacaoLedger.reputacao(Map.of("notaMedia", 5.0,
                "quantidadeAvaliacoes", 0, "ocorrencias", List.of())).contains("nota inicial, sem avaliações"));
    }

    @Test
    public void formataTotaisMovimentosEPeriodoVazio() {
        String chave = "identificador-longo-da-carteira-motorista";
        Map<String, Object> parcela = Map.of("motorista", chave, "empresaMotorista", "empresa-B", "valor", 25.0);
        Map<String, Object> movimento = Map.of("tipo", "ESCROW_RELEASE", "confirmadoEm", 0L,
                "idItinerario", "reserva-1", "estorno", 0.0, "semRateio", false, "parcelas", List.of(parcela));
        Map<String, Object> total = Map.of("empresaRecebedora", "empresa-A", "empresaMotorista", "empresa-B",
                "valorRepassado", 25.0);
        String texto = FormatacaoLedger.conciliacao(Map.of("mes", "2026-12", "completo", true,
                "movimentos", List.of(movimento), "totais", List.of(total)));
        assertTrue(texto.contains("2026-12 (UTC)"));
        assertTrue(texto.contains("empresa-A"));
        assertTrue(texto.contains("empresa-B"));
        assertTrue(texto.contains("25,00"));
        assertTrue(texto.contains("Pagamento"));
        assertTrue(texto.contains("reserva-1"));
        assertFalse(texto.contains(chave));

        String vazio = FormatacaoLedger.conciliacao(Map.of("mes", "2026-11", "completo", false,
                "movimentos", List.of(), "totais", List.of()));
        assertTrue(vazio.contains("Dados incompletos"));
        assertTrue(vazio.contains("Nenhum repasse"));
        assertTrue(vazio.contains("Nenhum pagamento ou cancelamento"));
    }
}
