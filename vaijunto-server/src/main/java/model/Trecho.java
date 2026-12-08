package model;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
/**
 * Representa uma parte individual de uma carona entre duas cidades.
 *
 * Cada trecho controla sua origem, destino, data, preço, motorista, número
 * total de lugares, vagas disponíveis e passageiros confirmados.
 *
 * Os métodos de reserva e liberação de lugares são sincronizados para evitar
 * que duas operações concorrentes alterem a quantidade de vagas de forma
 * inconsistente.
 */
public class Trecho {
    private String caronaId;
    private final String empresaId;   // empresa DONA do trecho (só ela decide as vagas)
    private String data;
    private String hora;
    private Cidades cidadeOrigem;
    private Cidades cidadeDestino;
    private String motorista;
    private String chavePublicaMotorista;
    private String chavePublicaEmpresa;
    private final int totalLugares;
    private int lugaresDisponiveis;
    private double preco;
    private List<Usuario> passageiros;

    public Trecho(String caronaId, String empresaId, String data, Cidades cidadeOrigem, Cidades cidadeDestino,
         int totalLugares, double preco, String motorista) {
        this(caronaId, empresaId, data, null, cidadeOrigem, cidadeDestino, totalLugares, preco, motorista);
    }

    public Trecho(String caronaId, String empresaId, String data, String hora,
                  Cidades cidadeOrigem, Cidades cidadeDestino,
                  int totalLugares, double preco, String motorista) {
        this.caronaId = caronaId;
        this.empresaId = empresaId;
        this.data = data;
        this.hora = hora;
        this.cidadeOrigem = cidadeOrigem;
        this.cidadeDestino = cidadeDestino;
        this.totalLugares = totalLugares;
        this.lugaresDisponiveis = totalLugares;
        this.motorista = motorista;
        this.preco = preco;
        this.passageiros = new ArrayList<>();
    }

    public synchronized boolean reservarLugar(Usuario passageiro) {
        if (this.lugaresDisponiveis > 0) {
            this.lugaresDisponiveis--;
            this.passageiros.add(passageiro);
            return true;
        }
        return false;
    }

    public synchronized void registrarPassageiroConfirmado(Usuario passageiro) {
        if (passageiro == null || passageiro.getLogin() == null || passageiro.getLogin().isBlank()) {
            throw new IllegalArgumentException("Passageiro confirmado inválido.");
        }
        boolean jaRegistrado = passageiros.stream()
                .anyMatch(atual -> atual.getLogin().equals(passageiro.getLogin()));
        if (!jaRegistrado) {
            passageiros.add(passageiro);
        }
    }

    // CORREÇÃO: idem, libera a vaga e remove o passageiro atomicamente.
    public synchronized void liberarLugar(String loginPassageiro) {
        if (this.lugaresDisponiveis < this.totalLugares) {
            this.lugaresDisponiveis++;
        }
        this.passageiros.removeIf(usuario -> usuario.getLogin().equals(loginPassageiro));
    }

    public String getCaronaId() {
        return caronaId;
    }

    public String getEmpresaId() {
        return empresaId;
    }

    /**
     * Identificador global do trecho, igual em todos os servidores do consórcio.
     * Exemplo: "EMPRESA_B:3f2a9c...:VALENTINE>RHODES"
     * Serve para o servidor de um passageiro saber a QUEM pedir a vaga.
     *
     * O critério de precedência do último assento é definido pelo dono do trecho:
     * a competição é serializada pelo lock do próprio trecho no servidor dona, sem
     * depender de relógios sincronizados. Quem chega primeiro ao lock ganha; quem
     * perder recebe 409 e aborta a transação.
     */
    public String getTrechoId() {
        return empresaId + ":" + caronaId + ":" + cidadeOrigem.name() + ">" + cidadeDestino.name();
    }

    public void setCaronaId(String caronaId) {
        this.caronaId = caronaId;
    }

    public String getData() {
        return data;
    }

    public void setData(String data) {
        this.data = data;
    }

    public String getHora() {
        return hora;
    }

    public void setHora(String hora) {
        this.hora = hora;
    }

    public Cidades getCidadeOrigem() {
        return cidadeOrigem;
    }

    public void setCidadeOrigem(Cidades cidadeOrigem) {
        this.cidadeOrigem = cidadeOrigem;
    }

    public Cidades getCidadeDestino() {
        return cidadeDestino;
    }

    public void setCidadeDestino(Cidades cidadeDestino) {
        this.cidadeDestino = cidadeDestino;
    }

    public int getTotalLugares() {
        return totalLugares;
    }

    public synchronized int getLugaresDisponiveis() {
        return lugaresDisponiveis;
    }

    public synchronized void setLugaresDisponiveis(int lugaresDisponiveis) {
        this.lugaresDisponiveis = lugaresDisponiveis;
    }

    public double getPreco() {
        return preco;
    }

    public void setPreco(double preco) {
        this.preco = preco;
    }

    public String getMotorista() {
        return motorista;
    }

    public void setMotorista(String motorista) {
        this.motorista = motorista;
    }

    public String getChavePublicaMotorista() {
        return chavePublicaMotorista;
    }

    public void setChavePublicaMotorista(String chavePublicaMotorista) {
        this.chavePublicaMotorista = chavePublicaMotorista;
    }

    public String getChavePublicaEmpresa() {
        return chavePublicaEmpresa;
    }

    public void setChavePublicaEmpresa(String chavePublicaEmpresa) {
        this.chavePublicaEmpresa = chavePublicaEmpresa;
    }

    public synchronized List<Usuario> getPassageiros() {
        return new ArrayList<>(passageiros);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        Trecho trecho = (Trecho) o;
        return Objects.equals(caronaId, trecho.caronaId) &&
               cidadeOrigem == trecho.cidadeOrigem &&
               cidadeDestino == trecho.cidadeDestino &&
               Objects.equals(data, trecho.data);
    }

    @Override
    public int hashCode() {
        return Objects.hash(caronaId, data, cidadeOrigem, cidadeDestino);
    }
}