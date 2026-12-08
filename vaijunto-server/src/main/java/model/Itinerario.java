package model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
/**
 * Representa um caminho completo entre a origem e o destino do passageiro.
 *
 * Um itinerário é formado por um ou mais trechos, que podem pertencer a
 * caronas de motoristas diferentes.
 *
 * A classe calcula o preço total somando o preço de todos os trechos e oferece
 * informações como origem, destino, data e quantidade de conexões.
 */
public class Itinerario {
    private final List<Trecho> trechos;
    private final double precoTotal;
    private final Long timestampPartida;
    private String empresaRecebedora;
    private Map<String, Map<String, Object>> reputacaoMotoristas = Map.of();

    public Itinerario(List<Trecho> trechos) {
        if (trechos == null || trechos.isEmpty()) {
            throw new IllegalArgumentException("Um itinerário deve conter pelo menos um trecho.");
        }
        this.trechos = new ArrayList<>(trechos);
        this.precoTotal = calcularPrecoTotal();
        this.timestampPartida = calcularTimestampPartida();
    }

    private Long calcularTimestampPartida() {
        Trecho primeiroTrecho = trechos.get(0);
        try {
            if (primeiroTrecho.getData() == null || primeiroTrecho.getHora() == null) {
                return null;
            }
            return LocalDateTime.of(
                    LocalDate.parse(primeiroTrecho.getData()),
                    LocalTime.parse(primeiroTrecho.getHora()))
                    .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        } catch (DateTimeParseException erro) {
            return null;
        }
    }

    
    private double calcularPrecoTotal() {
        double total = 0.0;
        for (Trecho t : this.trechos) {
            total += t.getPreco();
        }
        return total;
    }

    public Cidades getOrigem() {
        return trechos.get(0).getCidadeOrigem();
    }

    public Cidades getDestino() {
        return trechos.get(trechos.size() - 1).getCidadeDestino();
    }

    public String getData() {
        return trechos.get(0).getData();
    }

    public int getQuantidadeParadas() {
        return trechos.size() - 1; // 1 trecho = 0 paradas (direto), 2 trechos = 1 conexão
    }

    public List<Trecho> getTrechos() {
        return Collections.unmodifiableList(trechos);
    }

    public Long getTimestampPartida() {
        return timestampPartida;
    }

    public String getEmpresaRecebedora() {
        return empresaRecebedora;
    }

    public void setEmpresaRecebedora(String empresaRecebedora) {
        this.empresaRecebedora = empresaRecebedora;
    }

    public Map<String, Map<String, Object>> getReputacaoMotoristas() {
        return reputacaoMotoristas;
    }

    public void setReputacaoMotoristas(Map<String, Map<String, Object>> reputacaoMotoristas) {
        this.reputacaoMotoristas = Map.copyOf(reputacaoMotoristas);
    }

    public double getPrecoTotal() {
        return precoTotal;
    }

    @Override
    public String toString() {
        return "Itinerario de " + getOrigem() + " ate " + getDestino() + 
               " | Data: " + getData() + 
               " | Conexoes: " + getQuantidadeParadas() + 
               " | Total: R$ " + String.format("%.2f", precoTotal);
    }
}