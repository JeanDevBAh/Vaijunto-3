package api;

import model.Trecho;

public class TrechoRef {
    public String trechoId;
    public String empresaId;
    public String caronaId;
    public String origem;
    public String destino;
    public String data;
    public String hora;
    public double preco;
    public int vagas;
    public String motoristaLogin;        // Identificador do motorista
    public String chavePublicaMotorista; // Carteira na blockchain para receber o repasse

  public static TrechoRef de(Trecho t) {
        TrechoRef r = new TrechoRef();
        r.caronaId = t.getCaronaId();
        r.trechoId = t.getTrechoId();
        r.empresaId = t.getEmpresaId();
        r.origem = t.getCidadeOrigem().getNome();
        r.destino = t.getCidadeDestino().getNome();
        r.data = t.getData();
        r.hora = t.getHora();
        r.preco = t.getPreco();
        r.vagas = t.getLugaresDisponiveis();
        r.motoristaLogin = t.getMotorista(); // Usa o getMotorista() que já existe!
        return r;
    }

    public static TrechoRef de(Trecho t, String chavePublicaMotorista) {
        TrechoRef r = de(t);
        r.chavePublicaMotorista = chavePublicaMotorista;
        return r;
    }
}