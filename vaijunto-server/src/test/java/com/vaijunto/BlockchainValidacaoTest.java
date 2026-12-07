package com.vaijunto;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

import blockchain.Bloco;
import blockchain.Blockchain;
import blockchain.TipoTransacao;
import blockchain.Transacao;
import blockchain.ValidarEstado;
import blockchain.VotoBloco;
import com.google.gson.Gson;
import crypto.CriptoUtil;

public class BlockchainValidacaoTest {

    @Test
    public void validaBloqueioReleaseECancelamentoComRateiosPermitidos() {
        KeyPair empresa = CriptoUtil.gerarParDeChaves();
        KeyPair passageiro = CriptoUtil.gerarParDeChaves();
        KeyPair motoristaA = CriptoUtil.gerarParDeChaves();
        KeyPair motoristaB = CriptoUtil.gerarParDeChaves();
        KeyPair outroUsuario = CriptoUtil.gerarParDeChaves();
        String empresaKey = chave(empresa);
        String passageiroKey = chave(passageiro);
        String motoristaAKey = chave(motoristaA);
        String motoristaBKey = chave(motoristaB);
        String outroUsuarioKey = chave(outroUsuario);
        ValidarEstado estado = new ValidarEstado(Set.of(empresaKey));

        aplicarDeposito(estado, empresa, passageiroKey, 100.0);
        Map<String, Double> divisao = Map.of(motoristaAKey, 40.0, motoristaBKey, 60.0);
        Transacao lock = transacao(TipoTransacao.ESCROW_LOCK, passageiro, divisao, "viagem-release");
        assertTrue(estado.validarTransacao(lock));
        estado.aplicarTransacaoNoEstado(lock);

        Transacao releaseDeOutro = transacao(TipoTransacao.ESCROW_RELEASE, outroUsuario, divisao, "viagem-release");
        assertFalse(estado.validarTransacao(releaseDeOutro));
        Transacao releaseComRateioAlterado = transacao(
                TipoTransacao.ESCROW_RELEASE, passageiro, Map.of(motoristaAKey, 39.0, motoristaBKey, 61.0),
                "viagem-release");
        assertFalse(estado.validarTransacao(releaseComRateioAlterado));

        Transacao release = transacao(TipoTransacao.ESCROW_RELEASE, passageiro, divisao, "viagem-release");
        assertTrue(estado.validarTransacao(release));
        estado.aplicarTransacaoNoEstado(release);
        assertFalse(estado.validarTransacao(release));

        aplicarDeposito(estado, empresa, passageiroKey, 100.0);
        Transacao lockCancel = transacao(TipoTransacao.ESCROW_LOCK, passageiro, divisao, "viagem-cancel");
        assertTrue(estado.validarTransacao(lockCancel));
        estado.aplicarTransacaoNoEstado(lockCancel);

        Transacao cancelamentoArbitrario = transacao(
                TipoTransacao.CANCELAMENTO, passageiro, Map.of(passageiroKey, 150.0), "viagem-cancel");
        assertFalse(estado.validarTransacao(cancelamentoArbitrario));
        Transacao cancelamentoDeOutro = transacao(
                TipoTransacao.CANCELAMENTO, outroUsuario, Map.of(passageiroKey, 100.0), "viagem-cancel");
        assertFalse(estado.validarTransacao(cancelamentoDeOutro));

        Transacao cancelamentoNoPrazo = transacao(
                TipoTransacao.CANCELAMENTO, passageiro, Map.of(passageiroKey, 100.0), "viagem-cancel");
        assertTrue(estado.validarTransacao(cancelamentoNoPrazo));
        estado.aplicarTransacaoNoEstado(cancelamentoNoPrazo);

        aplicarDeposito(estado, empresa, passageiroKey, 100.0);
        Transacao lockTardio = new Transacao(
                TipoTransacao.ESCROW_LOCK, chave(passageiro), divisao, "viagem-tardia", null, "teste");
        lockTardio.setInicioViagemEm(System.currentTimeMillis() - 1_000L);
        lockTardio.assinarTransacao(passageiro.getPrivate());
        assertTrue(estado.validarTransacao(lockTardio));
        estado.aplicarTransacaoNoEstado(lockTardio);
        Map<String, Double> rateioTardio = Map.of(
                passageiroKey, 70.0, motoristaAKey, 12.0, motoristaBKey, 18.0);
        Transacao cancelamentoTardio = transacao(
                TipoTransacao.CANCELAMENTO, passageiro, rateioTardio, "viagem-tardia");
        assertTrue(estado.validarTransacao(cancelamentoTardio));
        estado.aplicarTransacaoNoEstado(cancelamentoTardio);
        assertFalse(estado.validarTransacao(cancelamentoTardio));
    }

    @Test
    public void regraDeCancelamentoDependeDoHorarioDePartidaAssinado() {
        KeyPair empresa = CriptoUtil.gerarParDeChaves();
        KeyPair passageiro = CriptoUtil.gerarParDeChaves();
        KeyPair motorista = CriptoUtil.gerarParDeChaves();
        String empresaKey = chave(empresa);
        String passageiroKey = chave(passageiro);
        String motoristaKey = chave(motorista);
        ValidarEstado estado = new ValidarEstado(Set.of(empresaKey));
        aplicarDeposito(estado, empresa, passageiroKey, 100.0);

        Transacao lock = new Transacao(TipoTransacao.ESCROW_LOCK, passageiroKey,
                Map.of(motoristaKey, 100.0), "viagem-horario", null, "lock");
        lock.setInicioViagemEm(System.currentTimeMillis() - 1_000L);
        lock.assinarTransacao(passageiro.getPrivate());
        assertTrue(estado.validarTransacao(lock));
        estado.aplicarTransacaoNoEstado(lock);

        Transacao estornoIntegralAposPartida = transacao(
                TipoTransacao.CANCELAMENTO, passageiro, Map.of(passageiroKey, 100.0), "viagem-horario");
        assertFalse(estado.validarTransacao(estornoIntegralAposPartida));
        Transacao estornoTardioCorreto = transacao(
                TipoTransacao.CANCELAMENTO,
                passageiro,
                Map.of(passageiroKey, 70.0, motoristaKey, 30.0),
                "viagem-horario");
        assertTrue(estado.validarTransacao(estornoTardioCorreto));
    }

    @Test
    public void validaTodaACadeiaERejeitaAlteracoesCriptograficasESemanticas() throws IOException {
        Path diretorio = Files.createTempDirectory("blockchain-validacao");
        Path ledger = diretorio.resolve("ledger.json");
        KeyPair empresa = CriptoUtil.gerarParDeChaves();
        KeyPair passageiro = CriptoUtil.gerarParDeChaves();
        String empresaKey = chave(empresa);
        String passageiroKey = chave(passageiro);
        Blockchain blockchain = new Blockchain(ledger.toString(), Map.of("EMPRESA", empresa.getPublic()));
        Bloco genesis = blockchain.getCadeia().get(0);

        Transacao deposito = deposito(empresa, passageiroKey, 100.0);
        Bloco blocoValido = blocoAssinado(1, deposito, genesis.getHashAtual(), empresa);
        List<Bloco> cadeiaValida = List.of(genesis, blocoValido);
        assertTrue(blockchain.isCadeiaValida(cadeiaValida));
        assertTrue(blockchain.adicionarBlocoConfirmado(blocoValido));

        Blockchain reiniciada = new Blockchain(ledger.toString(), Map.of("EMPRESA", empresa.getPublic()));
        assertEquals(2, reiniciada.getCadeia().size());
        assertTrue(reiniciada.isCadeiaValida(reiniciada.getCadeia()));

        Bloco indiceIncorreto = blocoAssinado(2, deposito(empresa, passageiroKey, 1.0),
                genesis.getHashAtual(), empresa);
        assertFalse(blockchain.isCadeiaValida(List.of(genesis, indiceIncorreto)));

        Bloco eloIncorreto = blocoAssinado(1, deposito(empresa, passageiroKey, 1.0), "hash-incorreto", empresa);
        assertFalse(blockchain.isCadeiaValida(List.of(genesis, eloIncorreto)));

        Transacao adulterada = deposito(empresa, passageiroKey, 5.0);
        Bloco blocoAdulterado = blocoAssinado(1, adulterada, genesis.getHashAtual(), empresa);
        adulterada.getDestinatarios().put(passageiroKey, 6.0);
        blocoAdulterado.assinarBloco(empresa.getPrivate());
        assertFalse(blockchain.isCadeiaValida(List.of(genesis, blocoAdulterado)));

        Transacao depositoNegativo = deposito(empresa, passageiroKey, -1.0);
        Bloco blocoSemanticoInvalido = blocoAssinado(1, depositoNegativo, genesis.getHashAtual(), empresa);
        assertFalse(blockchain.isCadeiaValida(List.of(genesis, blocoSemanticoInvalido)));
        assertFalse(blockchain.adicionarBlocoConfirmado(blocoSemanticoInvalido));
        assertEquals(100.0, blockchain.getValidarEstado().getSaldoDisponivel(passageiroKey), 0.0001);

        KeyPair impostor = CriptoUtil.gerarParDeChaves();
        Bloco assinaturaDePropositorInvalida =
                blocoAssinado(1, deposito(empresa, passageiroKey, 1.0), genesis.getHashAtual(), impostor);
        assertFalse(blockchain.isCadeiaValida(List.of(genesis, assinaturaDePropositorInvalida)));

        Bloco blocoRepetido = blocoAssinado(
                2, deposito, blocoValido.getHashAtual(), empresa);
        assertFalse(blockchain.isCadeiaValida(List.of(genesis, blocoValido, blocoRepetido)));

        Bloco genesisAlterado = new Bloco(0, new ArrayList<>(), "hash-incorreto", "GENESIS");
        assertFalse(blockchain.isCadeiaValida(List.of(genesisAlterado)));
        assertFalse(blockchain.isCadeiaValida(null));

        Files.deleteIfExists(ledger);
        Files.deleteIfExists(diretorio);
    }

    @Test
    public void ledgerAdulteradoNaoSubstituiCadeiaValidaNemApagaArquivo() throws IOException {
        Path diretorio = Files.createTempDirectory("blockchain-adulterada");
        Path ledger = diretorio.resolve("ledger.json");
        KeyPair empresa = CriptoUtil.gerarParDeChaves();
        String passageiroKey = chave(CriptoUtil.gerarParDeChaves());
        Map<String, java.security.PublicKey> empresas = Map.of("EMPRESA", empresa.getPublic());
        Blockchain original = new Blockchain(ledger.toString(), empresas);
        Bloco genesis = original.getCadeia().get(0);
        Bloco depositoValido = blocoAssinado(
                1, deposito(empresa, passageiroKey, 50.0), genesis.getHashAtual(), empresa);
        assertTrue(original.adicionarBlocoConfirmado(depositoValido));

        List<Bloco> cadeiaAdulterada = new ArrayList<>(original.getCadeia());
        cadeiaAdulterada.get(1).getTransacoes().get(0).getDestinatarios().put(passageiroKey, 75.0);
        String jsonAdulterado = new Gson().toJson(cadeiaAdulterada);
        Files.writeString(ledger, jsonAdulterado);

        Blockchain recuperacao = new Blockchain(ledger.toString(), empresas);
        assertEquals(1, recuperacao.getCadeia().size());
        assertFalse(recuperacao.isCadeiaValida(cadeiaAdulterada));
        assertEquals(jsonAdulterado, Files.readString(ledger));
        assertFalse(recuperacao.adicionarBlocoConfirmado(
                blocoAssinado(1, deposito(empresa, passageiroKey, 1.0),
                        recuperacao.getUltimoBLoco().getHashAtual(), empresa)));

        assertTrue(recuperacao.substituirCadeiaSeValida(original.getCadeia()));
        assertEquals(2, recuperacao.getCadeia().size());
        assertTrue(recuperacao.isCadeiaValida(recuperacao.getCadeia()));

        Files.deleteIfExists(ledger);
        Files.deleteIfExists(diretorio);
    }

    @Test
    public void certificadoDeBlocoExigeQuorumDeAssinaturasDeMembrosDistintos() throws IOException {
        Path diretorio = Files.createTempDirectory("blockchain-quorum");
        Path ledger = diretorio.resolve("ledger.json");
        KeyPair empresaA = CriptoUtil.gerarParDeChaves();
        KeyPair empresaB = CriptoUtil.gerarParDeChaves();
        KeyPair empresaC = CriptoUtil.gerarParDeChaves();
        KeyPair passageiro = CriptoUtil.gerarParDeChaves();
        Blockchain blockchain = new Blockchain(ledger.toString(), Map.of(
                "A", empresaA.getPublic(), "B", empresaB.getPublic(), "C", empresaC.getPublic()));
        Bloco genesis = blockchain.getUltimoBLoco();
        Bloco bloco = new Bloco(1, List.of(deposito(empresaA, chave(passageiro), 1.0)),
                genesis.getHashAtual(), "A");
        bloco.assinarBloco(empresaA.getPrivate());

        bloco.definirVotosQuorum(List.of(VotoBloco.assinar("A", bloco.getHashAtual(), empresaA.getPrivate())));
        assertFalse(blockchain.validarCertificadoQuorum(bloco));
        assertFalse(blockchain.adicionarBlocoConfirmado(bloco));

        VotoBloco votoB = VotoBloco.assinar("B", bloco.getHashAtual(), empresaB.getPrivate());
        bloco.definirVotosQuorum(List.of(
                VotoBloco.assinar("A", bloco.getHashAtual(), empresaA.getPrivate()), votoB));
        assertTrue(blockchain.validarCertificadoQuorum(bloco));
        assertTrue(blockchain.adicionarBlocoConfirmado(bloco));

        Bloco semCertificado = new Bloco(2, List.of(deposito(empresaA, chave(passageiro), 1.0)),
                bloco.getHashAtual(), "A");
        semCertificado.assinarBloco(empresaA.getPrivate());
        assertFalse(blockchain.adicionarBlocoConfirmado(semCertificado));

        Bloco votosDuplicados = new Bloco(2, semCertificado.getTransacoes(),
                bloco.getHashAtual(), "A");
        votosDuplicados.assinarBloco(empresaA.getPrivate());
        votosDuplicados.definirVotosQuorum(List.of(
                VotoBloco.assinar("A", votosDuplicados.getHashAtual(), empresaA.getPrivate()),
                VotoBloco.assinar("A", votosDuplicados.getHashAtual(), empresaA.getPrivate())));
        assertFalse(blockchain.validarCertificadoQuorum(votosDuplicados));

        Files.deleteIfExists(ledger);
        Files.deleteIfExists(diretorio);
    }

    @Test
    public void falhaAoPersistirNaoConfirmaBlocoEmMemoria() throws IOException {
        Path diretorio = Files.createTempDirectory("blockchain-falha-gravacao");
        Path ledger = diretorio.resolve("ledger.json");
        KeyPair empresa = CriptoUtil.gerarParDeChaves();
        Blockchain blockchain = new Blockchain(ledger.toString(), Map.of("EMPRESA", empresa.getPublic()));
        Bloco genesis = blockchain.getUltimoBLoco();
        Bloco deposito = blocoAssinado(1, deposito(empresa, chave(CriptoUtil.gerarParDeChaves()), 10.0),
                genesis.getHashAtual(), empresa);
        Files.delete(ledger);
        Files.createDirectory(ledger);
        try {
            blockchain.adicionarBlocoConfirmado(deposito);
            throw new AssertionError("A falha de persistência deveria ser informada ao chamador");
        } catch (UncheckedIOException esperado) {
            assertEquals(1, blockchain.getCadeia().size());
        } finally {
            Files.delete(ledger);
            Files.delete(diretorio);
        }
    }

    private static void aplicarDeposito(ValidarEstado estado, KeyPair empresa, String destinatario, double valor) {
        Transacao deposito = deposito(empresa, destinatario, valor);
        assertTrue(estado.validarTransacao(deposito));
        estado.aplicarTransacaoNoEstado(deposito);
    }

    private static Transacao deposito(KeyPair empresa, String destinatario, double valor) {
        Map<String, Double> destinatarios = new LinkedHashMap<>();
        destinatarios.put(destinatario, valor);
        return transacao(TipoTransacao.DEPOSITO, empresa, destinatarios, null);
    }

    private static Transacao transacao(TipoTransacao tipo, KeyPair remetente,
                                       Map<String, Double> destinatarios, String itinerario) {
        Transacao tx = new Transacao(tipo, chave(remetente), destinatarios, itinerario, null, "teste");
        tx.assinarTransacao(remetente.getPrivate());
        return tx;
    }

    private static Bloco blocoAssinado(int indice, Transacao tx, String hashAnterior, KeyPair empresa) {
        Bloco bloco = new Bloco(indice, List.of(tx), hashAnterior, "EMPRESA");
        bloco.assinarBloco(empresa.getPrivate());
        bloco.definirVotosQuorum(List.of(
                VotoBloco.assinar("EMPRESA", bloco.getHashAtual(), empresa.getPrivate())));
        return bloco;
    }

    private static String chave(KeyPair par) {
        return CriptoUtil.chaveParaString(par.getPublic());
    }
}
