package blockchain;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Type;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import crypto.CriptoUtil;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

public class Blockchain {
    private List<Bloco> cadeia;
    private final ValidarEstado validarEstado;
    private final String caminhoArquivo;
    private final Gson gson;
    private final Map<String, PublicKey> chavesEmpresasConsorcio; //idEmpresa -> PublicKey
    private final Set<String> emissoresAutorizados;
    private boolean ledgerCorrompido;

    public Blockchain(String caminhoArquivo, Map<String, PublicKey> chavesEmpresasConsorcio) {
        this.caminhoArquivo = caminhoArquivo;
        this.chavesEmpresasConsorcio = chavesEmpresasConsorcio;
        Set<String> emissores = new HashSet<>();
        for (PublicKey chave : chavesEmpresasConsorcio.values()) {
            emissores.add(CriptoUtil.chaveParaString(chave));
        }
        this.emissoresAutorizados = emissores;
        this.validarEstado = new ValidarEstado(emissores);
        this.gson = new GsonBuilder().setPrettyPrinting().create();
        this.cadeia = new ArrayList<>();

        carregarOuInicializar();
    }

// Cria o Bloco Gênesis idêntico para todas as empresas do consórcio
    private Bloco criarBlocoGenesis(){
        return new Bloco(0, new ArrayList<>(), "00000000000000000000000000000000", "GENESIS");
    }

    private synchronized void carregarOuInicializar(){
        File arquivo = new File(caminhoArquivo);
        if(arquivo.exists()){
            try {
                String json = Files.readString(Paths.get(caminhoArquivo), StandardCharsets.UTF_8);
                Type listType = new TypeToken<ArrayList<Bloco>>() {}.getType();
                List<Bloco> carregada = gson.fromJson(json, listType);
                if (carregada != null && !carregada.isEmpty() && isCadeiaValida(carregada)){
                    this.cadeia = carregada;
                    this.validarEstado.reconstruirEstado(this.cadeia);
                    System.out.println("[BLOCKCHAIN] Cadeia carregada com sucesso. Blocos: " + cadeia.size());
                    return;
                }
                ledgerCorrompido = true;
                System.err.println("[BLOCKCHAIN] ALERTA: Cadeia local inválida ou adulterada! Aguardando sincronização com uma cadeia válida.");
            } catch (Exception e){
                ledgerCorrompido = true;
                System.err.println("[BLOCKCHAIN] Erro ao ler arquivo do ledger: " + e.getMessage());
            }
        }
        this.cadeia.clear();
        this.cadeia.add(criarBlocoGenesis());
        if (!ledgerCorrompido) {
            salvarEmDisco();
        }
    }

    public synchronized Bloco getUltimoBLoco(){
        return copiarBloco(cadeia.get(cadeia.size()-1));
    }

    public synchronized List<Bloco> getCadeia(){
        return Collections.unmodifiableList(copiarCadeia(cadeia));
    }

    public ValidarEstado getValidarEstado(){
        return validarEstado;
    }

    public synchronized PublicKey getChaveEmpresa(String empresaId) {
        return chavesEmpresasConsorcio.get(empresaId);
    }

    public synchronized int getQuorumMinimo() {
        return chavesEmpresasConsorcio.size() / 2 + 1;
    }

    public synchronized boolean validarCertificadoQuorum(Bloco bloco) {
        if (bloco == null || bloco.getVotosQuorum().isEmpty()) {
            return false;
        }
        Set<String> empresasVotantes = new HashSet<>();
        for (VotoBloco voto : bloco.getVotosQuorum()) {
            if (voto == null || empresasVotantes.contains(voto.getEmpresaId())) {
                return false;
            }
            PublicKey chave = chavesEmpresasConsorcio.get(voto.getEmpresaId());
            if (chave == null || !voto.validar(chave, bloco.getHashAtual())) {
                return false;
            }
            empresasVotantes.add(voto.getEmpresaId());
        }
        return empresasVotantes.contains(bloco.getEmpresaPropositora())
                && empresasVotantes.size() >= getQuorumMinimo();
    }

    //Valida um bloco candidato antess de votar nele ou adiciona-lo à cadeia
    public synchronized boolean validarNovoBloco(Bloco novoBloco){
        if (ledgerCorrompido || novoBloco == null || !isCadeiaValida(cadeia)) {
            return false;
        }
        Bloco ultimo = getUltimoBLoco();
        if (!blocoEstruturalValido(novoBloco, ultimo.getIndice() + 1, ultimo.getHashAtual())
                || novoBloco.getTransacoes().isEmpty()) {
            return false;
        }
        for (Transacao tx : novoBloco.getTransacoes()) {
            if (tx == null || (tx.getTipo() == TipoTransacao.ESCROW_LOCK
                    && (tx.getEmpresaRecebedora() == null || tx.getAssinaturaEmpresa() == null
                            || tx.getRateioPorEmpresa() == null || tx.getTrechosAutorizados() == null))
                    || (tx.getTipo() == TipoTransacao.DEPOSITO
                            && !Transacao.EMISSAO_INICIAL_SIMULADA.equals(tx.getPoliticaEmissao()))) {
                return false;
            }
        }
        ValidarEstado estadoCandidato = validarEstado.copiar();
        return validarTransacoes(novoBloco, estadoCandidato);
    }

    public synchronized boolean escrowConfirmado(String txId) {
        return encontrarEscrowConfirmado(txId) != null;
    }

    public synchronized boolean isLedgerConfiavel() {
        return !ledgerCorrompido && isCadeiaValida(cadeia);
    }

    public synchronized boolean escrowAutorizaPreparacao(
            String txId, String empresaId, String login, List<String> trechos, boolean jaConfirmada) {
        Transacao lock = encontrarEscrowConfirmado(txId);
        return lock != null && (lock.autorizaPreparacao(empresaId, login, trechos)
                || (jaConfirmada && lock.getTrechosAutorizados() == null));
    }

    private Transacao encontrarEscrowConfirmado(String txId) {
        if (txId == null || txId.isBlank() || !isLedgerConfiavel()
                || validarEstado.isItinerarioCancelado(txId)) return null;
        for (Bloco bloco : cadeia) {
            for (Transacao tx : bloco.getTransacoes()) {
                if (tx.getTipo() == TipoTransacao.ESCROW_LOCK && txId.equals(tx.getIdItinerario())) return tx;
            }
        }
        return null;
    }

    public synchronized boolean adicionarBlocoConfirmado(Bloco bloco){
        if (bloco == null) {
            return false;
        }
        Bloco copia = copiarBloco(bloco);
        if(!validarNovoBloco(copia) || !validarCertificadoQuorum(copia)){
            return false;
        }
        List<Bloco> novaCadeia = new ArrayList<>(cadeia);
        novaCadeia.add(copia);
        try {
            salvarEmDisco(novaCadeia);
        } catch (PersistenciaIndeterminada e) {
            aplicarBlocoEmMemoria(copia, novaCadeia);
            throw e;
        }
        aplicarBlocoEmMemoria(copia, novaCadeia);
        return true;
    }

    private void aplicarBlocoEmMemoria(Bloco copia, List<Bloco> novaCadeia) {
        for (Transacao tx : copia.getTransacoes()){
            validarEstado.aplicarTransacaoNoEstado(tx);
        }
        cadeia = novaCadeia;
    }

    public boolean isCadeiaValida(List<Bloco> cadeiaParaValidar){
        if(cadeiaParaValidar == null || cadeiaParaValidar.isEmpty()
                || !blocoGenesisValido(cadeiaParaValidar.get(0))) {
            return false;
        }
        ValidarEstado estadoTemporario = new ValidarEstado(emissoresAutorizados);
        String hashAnterior = cadeiaParaValidar.get(0).getHashAtual();
        for (int i = 1; i < cadeiaParaValidar.size(); i++) {
            Bloco atual = cadeiaParaValidar.get(i);
            if (!blocoEstruturalValido(atual, i, hashAnterior)
                    || atual.getTransacoes().isEmpty()
                    || !validarCertificadoQuorum(atual)
                    || !validarTransacoes(atual, estadoTemporario)) {
                return false;
            }
            hashAnterior = atual.getHashAtual();
        }
        return true;
    }

    private boolean blocoGenesisValido(Bloco genesis) {
        if (genesis == null) {
            return false;
        }
        try {
            Bloco esperado = criarBlocoGenesis();
            return genesis.getIndice() == 0
                    && genesis.getTimestamp() == 0L
                    && genesis.getTransacoes() != null
                    && genesis.getTransacoes().isEmpty()
                    && genesis.getAssinaturaPropositora() == null
                    && esperado.getHashAnterior().equals(genesis.getHashAnterior())
                    && esperado.getEmpresaPropositora().equals(genesis.getEmpresaPropositora())
                    && esperado.getHashAtual().equals(genesis.getHashAtual())
                    && genesis.getHashAtual().equals(genesis.calcularHash());
        } catch (RuntimeException e) {
            return false;
        }
    }

    private boolean blocoEstruturalValido(Bloco bloco, int indiceEsperado, String hashAnteriorEsperado) {
        if (bloco == null || bloco.getIndice() != indiceEsperado
                || bloco.getTransacoes() == null
                || !hashAnteriorEsperado.equals(bloco.getHashAnterior())
                || bloco.getHashAtual() == null) {
            return false;
        }
        try {
            if (!bloco.getHashAtual().equals(bloco.calcularHash())) {
                return false;
            }
            PublicKey chaveEmpresa = chavesEmpresasConsorcio.get(bloco.getEmpresaPropositora());
            return chaveEmpresa != null && bloco.isAssinaturaBlocoValida(chaveEmpresa);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private boolean validarTransacoes(Bloco bloco, ValidarEstado estado) {
        for (Transacao tx : bloco.getTransacoes()) {
            if (!estado.validarTransacao(tx)) {
                return false;
            }
            estado.aplicarTransacaoNoEstado(tx);
        }
        return true;
    }

    private Bloco copiarBloco(Bloco bloco) {
        return gson.fromJson(gson.toJson(bloco), Bloco.class);
    }
// Substitui a cadeia local por uma cadeia maior e válida recebida da rede (sincronização/recuperação)
    public synchronized boolean substituirCadeiaSeValida(List<Bloco> novaCadeia){
    if(novaCadeia != null && novaCadeia.size() > this.cadeia.size()){
        List<Bloco> copia = copiarCadeia(novaCadeia);
        if (!isCadeiaValida(copia)) {
            return false;
        }
        try {
            salvarEmDisco(copia);
        } catch (PersistenciaIndeterminada e) {
            this.cadeia = copia;
            this.validarEstado.reconstruirEstado(this.cadeia);
            throw e;
        }
        this.cadeia = copia;
        this.validarEstado.reconstruirEstado(this.cadeia);
        ledgerCorrompido = false;
            return true;
        }
        return false;
    }

    private List<Bloco> copiarCadeia(List<Bloco> origem) {
        Type listType = new TypeToken<ArrayList<Bloco>>() {}.getType();
        return gson.fromJson(gson.toJson(origem), listType);
    }

    // Método auxiliar para o endpoint de Auditoria exigido no Problema 3
    public synchronized List<Transacao> auditarPorItinerarioOuUsuario(String filtro){
        List<Transacao> resultado = new ArrayList<>();
        for (Bloco b : cadeia) {
            for (Transacao tx : b.getTransacoes()){
                boolean bateItinerario = filtro.equals(tx.getIdItinerario());
                boolean bateRemetente = filtro.equals(tx.getRemetente());
                boolean bateDestinatario = tx.getDestinatarios().containsKey(filtro);
                boolean bateEmpresa = filtro.equals(tx.getEmpresaRecebedora());
                if (bateItinerario || bateRemetente || bateDestinatario || bateEmpresa){
                    resultado.add(tx);
                }
            }
        }
        return resultado;
    }

    public synchronized ConciliacaoMensal.Relatorio conciliarMes(java.time.YearMonth mes) {
        if (mes == null) throw new IllegalArgumentException("Mês obrigatório.");
        if (ledgerCorrompido || !isCadeiaValida(cadeia)) {
            throw new IllegalStateException("Ledger inválido; não é possível gerar conciliação.");
        }
        return ConciliacaoMensal.gerar(copiarCadeia(cadeia), mes);
    }

    private void salvarEmDisco() {
        salvarEmDisco(cadeia);
    }

    private void salvarEmDisco(List<Bloco> cadeiaParaSalvar) {
        Path arquivo = Path.of(caminhoArquivo).toAbsolutePath();
        Path temporario = null;
        boolean substituido = false;
        try {
            temporario = Files.createTempFile(arquivo.getParent(), ".ledger-", ".tmp");
            try (FileChannel canal = FileChannel.open(temporario, StandardOpenOption.WRITE)) {
                ByteBuffer bytes = StandardCharsets.UTF_8.encode(gson.toJson(cadeiaParaSalvar));
                while (bytes.hasRemaining()) canal.write(bytes);
                canal.force(true);
            }
            Files.move(temporario, arquivo, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            substituido = true;
            try (FileChannel diretorio = FileChannel.open(arquivo.getParent(), StandardOpenOption.READ)) {
                diretorio.force(true);
            }
        } catch (IOException e) {
            ledgerCorrompido = true;
            if (substituido) {
                throw new PersistenciaIndeterminada(e);
            }
            throw new UncheckedIOException("Falha ao persistir ledger; confirmação não concluída.", e);
        } finally {
            if (temporario != null) {
                try {
                    Files.deleteIfExists(temporario);
                } catch (IOException e) {
                    System.err.println("[BLOCKCHAIN] Falha ao remover arquivo temporário: " + e.getMessage());
                }
            }

        }
    }

    private static final class PersistenciaIndeterminada extends UncheckedIOException {
        private PersistenciaIndeterminada(IOException causa) {
            super("Ledger substituído, mas sincronização do diretório falhou; resultado incerto.", causa);
        }
    }
}
