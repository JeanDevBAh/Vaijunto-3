package blockchain;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

public class Blockchain {
    private List<Bloco> cadeia;
    private final ValidarEstado validarEstado;
    private final String caminhoArquivo;
    private final Gson gson;
    private final Map<String, PublicKey> chavesEmpresasConsorcio; //idEmpresa -> PublicKey

    public Blockchain(String caminhoArquivo, Map<String, PublicKey> chavesEmpresasConsorcio) {
        this.caminhoArquivo = caminhoArquivo;
        this.chavesEmpresasConsorcio = chavesEmpresasConsorcio;
        this.validarEstado = new ValidarEstado();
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
                } else {
                    System.err.println("[BLOCKCHAIN] ALERTA: Cadeia local inválida ou adulterada! Reinicializando vazia para sincronizar.");
                }
            } catch (Exception e){
                System.err.println("[BLOCKCHAIN] Erro ao ler arquivo do ledger: " + e.getMessage());
            }
        }
        this.cadeia.clear();
        this.cadeia.add(criarBlocoGenesis());
        salvarEmDisco();
    }

    public synchronized Bloco getUltimoBLoco(){
        return cadeia.get(cadeia.size()-1);
    }

    public synchronized List<Bloco> getCadeia(){
        return Collections.unmodifiableList(new ArrayList<>(cadeia));
    }

    public ValidarEstado getValidarEstado(){
        return validarEstado;
    }

    //Valida um bloco candidato antess de votar nele ou adiciona-lo à cadeia
    public synchronized boolean validarNovoBloco(Bloco novoBloco){
        Bloco ultimo = getUltimoBLoco();
// 1. Índice deve ser sequencial
        if(novoBloco.getIndice() != ultimo.getIndice() +1) return false;
// 2. Hash anterior deve apontar exatamente para o último bloco local
        if ( !novoBloco.getHashAnterior().equals(ultimo.getHashAtual())) return false;
// 3. Recalcula o hash para garantir que não houve alteração nos dados
        if (!novoBloco.getHashAtual().equals(novoBloco.calcularHash())) return false;
// 4. Verifica se a empresa propositora pertence ao consórcio e assinou o bloco
        PublicKey pubEmpresa = chavesEmpresasConsorcio.get(novoBloco.getEmpresaPropositora());
        if (pubEmpresa == null || !novoBloco.isAssinaturaBlocoValida(pubEmpresa)) return false;
// 5. Valida cada transação do bloco contra as regras de negócio (saldo, escrow, reputação)
        for (Transacao tx: novoBloco.getTransacoes()){
            if(!validarEstado.validarTransacao(tx)) return false;
        }

        return true;
    }

    public synchronized boolean adicionarBlocoConfirmado(Bloco bloco){
        if(!validarNovoBloco(bloco)){
            return false;
        }
        for (Transacao tx : bloco.getTransacoes()){
            validarEstado.aplicarTransacaoNoEstado(tx);
        }
        cadeia.add(bloco);
        salvarEmDisco();
        return true;
    }

    public boolean isCadeiaValida(List<Bloco> cadeiaParaValidar){
        if(cadeiaParaValidar == null || cadeiaParaValidar.isEmpty()) return false;

        //Verifica se o bvloco Genesis bate
        Bloco genesisEsperado = criarBlocoGenesis();
        if (!cadeiaParaValidar.get(0).getHashAtual().equals(genesisEsperado.getHashAtual())) return false;

        //Verifica o encadeamento criptografico de todos os blocos subsequentres
        for(int i = 1; i < cadeiaParaValidar.size(); i++){
            Bloco atual = cadeiaParaValidar.get(i);
            Bloco anterior = cadeiaParaValidar.get(i-1);

            if(!atual.getHashAtual().equals(atual.calcularHash())) return false;// O conteúdo deste bloco foi adulterado

            if(!atual.getHashAnterior().equals(anterior.getHashAtual())) return false;// O elo com o bloco anterior foi quebrado

            PublicKey pubEmpresa = chavesEmpresasConsorcio.get(atual.getAssinaturaPropositora());
            if (pubEmpresa != null && !atual.isAssinaturaBlocoValida(pubEmpresa)) return false;// Assinatura do nó propositor inválida
        }
        return true;
    }
// Substitui a cadeia local por uma cadeia maior e válida recebida da rede (sincronização/recuperação)
    public synchronized boolean substituirCadeiaSeValida(List<Bloco> novaCadeia){
        if(novaCadeia.size() > this.cadeia.size() && isCadeiaValida(novaCadeia)){
            ValidarEstado validarTemp = new ValidarEstado();
            for(int i = 1; i< novaCadeia.size(); i++){
                for(Transacao tx: novaCadeia.get(i).getTransacoes()){
                    if(!validarTemp.validarTransacao(tx)){
                        return false;// Alguma transação viola as regras de negócio
                    }
                    validarTemp.aplicarTransacaoNoEstado(tx);
                }
            }
            this.cadeia = new ArrayList<>(novaCadeia);
            this.validarEstado.reconstruirEstado(this.cadeia);
            salvarEmDisco();
            return true;
        }
        return false;
    }

    // Método auxiliar para o endpoint de Auditoria exigido no Problema 3
    public synchronized List<Transacao> auditarPorItinerarioOuUsuario(String filtro){
        List<Transacao> resultado = new ArrayList<>();
        for (Bloco b : cadeia) {
            for (Transacao tx : b.getTransacoes()){
                boolean bateItinerario = filtro.equals(tx.getIdItinerario());
                boolean bateRemetente = filtro.equals(tx.getRemetente());
                boolean bateDestinatario = tx.getDestinatarios().containsKey(filtro);
                if (bateItinerario || bateRemetente || bateDestinatario){
                    resultado.add(tx);
                }
            }
        }
        return resultado;
    }

    private void salvarEmDisco() {
        try (Writer writer = new OutputStreamWriter(new FileOutputStream(caminhoArquivo), StandardCharsets.UTF_8)) {
            gson.toJson(this.cadeia, writer);
        } catch (IOException e) {
            System.err.println("[BLOCKCHAIN] Erro ao salvar ledger em disco: " + e.getMessage());
        }
    }
}


