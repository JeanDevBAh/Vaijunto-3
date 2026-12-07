package com.vaijunto;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.Test;

import blockchain.Bloco;
import blockchain.Blockchain;
import blockchain.TipoTransacao;
import blockchain.Transacao;
import blockchain.ValidarEstado;
import blockchain.VotoBloco;
import blockchain.ConciliacaoMensal;
import blockchain.Lancamento;
import com.google.gson.Gson;
import crypto.CriptoUtil;
import network.DTORequest;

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
        Transacao lock = new Transacao(TipoTransacao.ESCROW_LOCK, passageiroKey, divisao,
                "viagem-release", null, "lock");
        lock.setInicioViagemEm(System.currentTimeMillis() - 1_000L);
        lock.assinarTransacao(passageiro.getPrivate());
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
    public void rejeitaReleaseAntesDoHorarioDePartida() {
        KeyPair empresa = CriptoUtil.gerarParDeChaves();
        KeyPair passageiro = CriptoUtil.gerarParDeChaves();
        KeyPair motorista = CriptoUtil.gerarParDeChaves();
        String empresaKey = chave(empresa);
        String passageiroKey = chave(passageiro);
        String motoristaKey = chave(motorista);
        ValidarEstado estado = new ValidarEstado(Set.of(empresaKey));

        aplicarDeposito(estado, empresa, passageiroKey, 100.0);
        long partidaFutura = System.currentTimeMillis() + 60_000L;
        Transacao lock = new Transacao(TipoTransacao.ESCROW_LOCK, passageiroKey,
                Map.of(motoristaKey, 100.0), "viagem-futura", null, "lock");
        lock.setInicioViagemEm(partidaFutura);
        lock.assinarTransacao(passageiro.getPrivate());
        assertTrue(estado.validarTransacao(lock));
        estado.aplicarTransacaoNoEstado(lock);

        Transacao release = transacao(
                TipoTransacao.ESCROW_RELEASE, passageiro, Map.of(motoristaKey, 100.0), "viagem-futura");
        assertFalse(estado.validarTransacao(release));
    }

    @Test
    public void assinaturaDaReservaVinculaRateioEHorarioDePartida() {
        KeyPair passageiro = CriptoUtil.gerarParDeChaves();
        KeyPair motorista = CriptoUtil.gerarParDeChaves();
        String passageiroKey = chave(passageiro);
        String motoristaKey = chave(motorista);
        long partida = System.currentTimeMillis() + 60_000L;

        DTORequest autorizacao = new DTORequest();
        autorizacao.setAcao("RESERVAR");
        autorizacao.setNonce(UUID.randomUUID().toString());
        autorizacao.setDestinatariosAutorizados(Map.of(motoristaKey, 40.0));
        autorizacao.setTimestampPartida(partida);
        autorizacao.setAssinatura(CriptoUtil.assinar(
                autorizacao.getDadosParaAssinatura(), passageiro.getPrivate()));

        Transacao lockCorreto = new Transacao(TipoTransacao.ESCROW_LOCK,
                passageiroKey, Map.of(motoristaKey, 40.0), autorizacao.getNonce(), null, "lock");
        lockCorreto.setInicioViagemEm(partida);
        lockCorreto.assinarOperacao(autorizacao.getDadosParaAssinatura(),
                autorizacao.getAssinatura(), autorizacao.getNonce());
        assertTrue(lockCorreto.isAssinaturaValida());

        Transacao rateioAlterado = new Transacao(TipoTransacao.ESCROW_LOCK,
                passageiroKey, Map.of(motoristaKey, 41.0), autorizacao.getNonce(), null, "lock");
        rateioAlterado.setInicioViagemEm(partida);
        rateioAlterado.assinarOperacao(autorizacao.getDadosParaAssinatura(),
                autorizacao.getAssinatura(), autorizacao.getNonce());
        assertFalse(rateioAlterado.isAssinaturaValida());

        Transacao horarioAlterado = new Transacao(TipoTransacao.ESCROW_LOCK,
                passageiroKey, Map.of(motoristaKey, 40.0), autorizacao.getNonce(), null, "lock");
        horarioAlterado.setInicioViagemEm(partida + 1);
        horarioAlterado.assinarOperacao(autorizacao.getDadosParaAssinatura(),
                autorizacao.getAssinatura(), autorizacao.getNonce());
        assertFalse(horarioAlterado.isAssinaturaValida());
    }

    @Test
    public void empresaAutorizaReservaEIdentificaRateioAtomico() throws IOException {
        KeyPair empresa = CriptoUtil.gerarParDeChaves();
        KeyPair empresaB = CriptoUtil.gerarParDeChaves();
        KeyPair impostor = CriptoUtil.gerarParDeChaves();
        KeyPair passageiro = CriptoUtil.gerarParDeChaves();
        KeyPair motoristaA = CriptoUtil.gerarParDeChaves();
        KeyPair motoristaB = CriptoUtil.gerarParDeChaves();
        String empresaKey = chave(empresa);
        String passageiroKey = chave(passageiro);
        Map<String, Double> rateio = Map.of(chave(motoristaA), 40.0, chave(motoristaB), 60.0);
        long partida = System.currentTimeMillis() - 1_000L;
        ValidarEstado estado = new ValidarEstado(Set.of(empresaKey, chave(empresaB)));
        aplicarDeposito(estado, empresa, passageiroKey, 100.0);

        DTORequest autorizacao = new DTORequest();
        autorizacao.setAcao("RESERVAR");
        autorizacao.setNonce(UUID.randomUUID().toString());
        autorizacao.setDestinatariosAutorizados(rateio);
        autorizacao.setTimestampPartida(partida);
        autorizacao.setEmpresaRecebedora(empresaKey);
        Map<String, Map<String, Double>> rateioEmpresas = Map.of(
                empresaKey, Map.of(chave(motoristaA), 30.0),
                chave(empresaB), Map.of(chave(motoristaA), 10.0, chave(motoristaB), 60.0));
        autorizacao.setRateioPorEmpresa(rateioEmpresas);
        autorizacao.setLogin("passageiro");
        autorizacao.setTrechosAutorizados(List.of("EMPRESA:carona:VALENTINE>RHODES"));
        String assinatura = CriptoUtil.assinar(autorizacao.getDadosParaAssinatura(), passageiro.getPrivate());

        Transacao lock = new Transacao(TipoTransacao.ESCROW_LOCK, passageiroKey, rateio,
                autorizacao.getNonce(), null, "lock");
        lock.setInicioViagemEm(partida);
        lock.setRateioPorEmpresa(rateioEmpresas);
        lock.setTrechosAutorizados(autorizacao.getTrechosAutorizados());
        lock.assinarOperacao(autorizacao.getDadosParaAssinatura(), assinatura, autorizacao.getNonce());
        lock.autorizarEmpresa(empresaKey, impostor.getPrivate());
        assertFalse(estado.validarTransacao(lock));
        lock.autorizarEmpresa(empresaKey, empresa.getPrivate());
        assertTrue(estado.validarTransacao(lock));
        lock.setTrechosAutorizados(List.of("EMPRESA:outra:VALENTINE>RHODES"));
        assertFalse(estado.validarTransacao(lock));
        lock.setTrechosAutorizados(autorizacao.getTrechosAutorizados());
        lock.setEmpresaRecebedora(chave(impostor));
        assertFalse(estado.validarTransacao(lock));
        lock.setEmpresaRecebedora(empresaKey);
        lock.setRateioPorEmpresa(Map.of(empresaKey, rateio));
        assertFalse(estado.validarTransacao(lock));
        lock.setRateioPorEmpresa(rateioEmpresas);
        estado.aplicarTransacaoNoEstado(lock);

        DTORequest confirmacao = new DTORequest();
        confirmacao.setAcao("CONCLUIR_VIAGEM");
        confirmacao.setNonce(UUID.randomUUID().toString());
        confirmacao.setIdItinerario(autorizacao.getNonce());
        Transacao release = new Transacao(TipoTransacao.ESCROW_RELEASE, passageiroKey, rateio,
                autorizacao.getNonce(), null, "repasse");
        release.assinarOperacao(confirmacao.getDadosParaAssinatura(),
                CriptoUtil.assinar(confirmacao.getDadosParaAssinatura(), passageiro.getPrivate()),
                confirmacao.getNonce());
        release.setEmpresaRecebedora(chave(impostor));
        assertFalse(estado.validarTransacao(release));
        release.setEmpresaRecebedora(empresaKey);
        release.setLancamentos(ValidarEstado.criarLancamentos(release, estado.getEscrowAtivo(autorizacao.getNonce())));
        List<Lancamento> corretos = release.getLancamentos();
        assertEquals(3, corretos.size());
        assertEquals(empresaKey, corretos.get(0).destino());
        release.setLancamentos(List.of(corretos.get(0)));
        assertFalse(estado.validarTransacao(release));
        release.setLancamentos(corretos);
        assertTrue(estado.copiar().validarTransacao(release));
        estado.aplicarTransacaoNoEstado(release);
        assertEquals(40.0, estado.getSaldoDisponivel(chave(motoristaA)), 0.0);
        assertEquals(60.0, estado.getSaldoDisponivel(chave(motoristaB)), 0.0);
        assertEquals(0.0, estado.getSaldoDisponivel(empresaKey), 0.0);
        assertFalse(estado.validarTransacao(release));

        Path diretorio = Files.createTempDirectory("blockchain-repasse");
        Path arquivo = diretorio.resolve("ledger.json");
        Map<String, java.security.PublicKey> empresas = Map.of(
                "EMPRESA", empresa.getPublic(), "EMPRESA_B", empresaB.getPublic());
        Blockchain cadeia = new Blockchain(arquivo.toString(), empresas);
        Bloco blocoDeposito = blocoAssinado(1, creditoInicial(empresa, passageiroKey),
                cadeia.getUltimoBLoco().getHashAtual(), empresa);
        adicionarVoto(blocoDeposito, empresa, empresaB);
        assertTrue(cadeia.adicionarBlocoConfirmado(blocoDeposito));
        Bloco blocoLock = blocoAssinado(2, lock, blocoDeposito.getHashAtual(), empresa);
        adicionarVoto(blocoLock, empresa, empresaB);
        assertTrue(cadeia.adicionarBlocoConfirmado(blocoLock));
        assertTrue(cadeia.escrowAutorizaPreparacao(lock.getIdItinerario(), "EMPRESA",
                "passageiro", List.of("EMPRESA:carona:VALENTINE>RHODES"), false));
        assertFalse(cadeia.escrowAutorizaPreparacao(lock.getIdItinerario(), "EMPRESA",
                "outro", List.of("EMPRESA:carona:VALENTINE>RHODES"), false));
        assertFalse(cadeia.escrowAutorizaPreparacao(lock.getIdItinerario(), "EMPRESA",
                "passageiro", List.of("EMPRESA:outra:VALENTINE>RHODES"), false));
        Bloco blocoRelease = blocoAssinado(3, release, blocoLock.getHashAtual(), empresa);
        adicionarVoto(blocoRelease, empresa, empresaB);
        assertTrue(cadeia.adicionarBlocoConfirmado(blocoRelease));
        Blockchain recuperada = new Blockchain(arquivo.toString(), empresas);
        assertEquals(40.0, recuperada.getValidarEstado().getSaldoDisponivel(chave(motoristaA)), 0.0);
        assertEquals(60.0, recuperada.getValidarEstado().getSaldoDisponivel(chave(motoristaB)), 0.0);
        assertEquals(3, recuperada.auditarPorItinerarioOuUsuario(empresaKey).size());
        java.time.YearMonth mes = java.time.YearMonth.from(
                java.time.Instant.ofEpochMilli(blocoRelease.getTimestamp()).atZone(java.time.ZoneOffset.UTC));
        ConciliacaoMensal.Relatorio relatorio = recuperada.conciliarMes(mes);
        assertTrue(relatorio.completo());
        assertEquals(1, relatorio.movimentos().size());
        assertEquals(2, relatorio.totais().size());
        assertEquals(0, relatorio.totais().stream().map(ConciliacaoMensal.Total::valorRepassado)
                .reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add)
                .compareTo(new java.math.BigDecimal("100")));
        assertTrue(relatorio.totais().stream().anyMatch(t -> t.empresaMotorista().equals(chave(empresaB))
                && t.valorRepassado().compareTo(new java.math.BigDecimal("70")) == 0));
        assertTrue(recuperada.conciliarMes(mes.minusMonths(1)).movimentos().isEmpty());
        Files.deleteIfExists(arquivo);
        Files.deleteIfExists(diretorio);
    }

    @Test
    public void novosBlocosRejeitamLockLegadoMasHistoricoContinuaValido() throws IOException {
        Path diretorio = Files.createTempDirectory("blockchain-lock-legado");
        Path ledger = diretorio.resolve("ledger.json");
        KeyPair empresa = CriptoUtil.gerarParDeChaves();
        KeyPair passageiro = CriptoUtil.gerarParDeChaves();
        KeyPair motorista = CriptoUtil.gerarParDeChaves();
        Blockchain blockchain = new Blockchain(ledger.toString(), Map.of("EMPRESA", empresa.getPublic()));
        Bloco genesis = blockchain.getUltimoBLoco();
        Bloco deposito = blocoAssinado(1, creditoInicial(empresa, chave(passageiro)),
                genesis.getHashAtual(), empresa);
        assertTrue(blockchain.adicionarBlocoConfirmado(deposito));
        Transacao lock = new Transacao(TipoTransacao.ESCROW_LOCK, chave(passageiro),
                Map.of(chave(motorista), 100.0), "legado", null, "lock");
        lock.setInicioViagemEm(System.currentTimeMillis() - 10_000);
        lock.assinarTransacao(passageiro.getPrivate());
        Bloco blocoLegado = blocoAssinado(2, lock, deposito.getHashAtual(), empresa);
        assertTrue(blockchain.isCadeiaValida(List.of(genesis, deposito, blocoLegado)));
        assertFalse(blockchain.validarNovoBloco(blocoLegado));
        assertFalse(blockchain.adicionarBlocoConfirmado(blocoLegado));
        Files.writeString(ledger, new Gson().toJson(List.of(genesis, deposito, blocoLegado)));
        Blockchain pendenteLegado = new Blockchain(ledger.toString(), Map.of("EMPRESA", empresa.getPublic()));
        assertFalse(pendenteLegado.escrowAutorizaPreparacao(
                "legado", "EMPRESA", "passageiro", List.of("EMPRESA:carona:VALENTINE>RHODES"), false));
        assertTrue(pendenteLegado.escrowAutorizaPreparacao(
                "legado", "EMPRESA", "passageiro", List.of("EMPRESA:carona:VALENTINE>RHODES"), true));
        Transacao release = transacao(TipoTransacao.ESCROW_RELEASE, passageiro,
                Map.of(chave(motorista), 100.0), "legado");
        Bloco blocoRelease = blocoAssinado(3, release, blocoLegado.getHashAtual(), empresa);
        Files.writeString(ledger, new Gson().toJson(List.of(genesis, deposito, blocoLegado, blocoRelease)));
        Blockchain antigo = new Blockchain(ledger.toString(), Map.of("EMPRESA", empresa.getPublic()));
        java.time.YearMonth mes = java.time.YearMonth.from(
                java.time.Instant.ofEpochMilli(blocoRelease.getTimestamp()).atZone(java.time.ZoneOffset.UTC));
        ConciliacaoMensal.Relatorio parcial = antigo.conciliarMes(mes);
        assertFalse(parcial.completo());
        assertEquals(1, parcial.movimentos().size());
        assertTrue(parcial.movimentos().get(0).semRateio());
        assertTrue(parcial.totais().isEmpty());
        Files.deleteIfExists(ledger);
        Files.deleteIfExists(diretorio);
    }

    @Test
    public void conciliaCancelamentosComEstornoERetencaoSemDuplicarPagamento() throws IOException {
        Path diretorio = Files.createTempDirectory("blockchain-conciliacao");
        Path arquivo = diretorio.resolve("ledger.json");
        KeyPair empresa = CriptoUtil.gerarParDeChaves();
        KeyPair passageiro = CriptoUtil.gerarParDeChaves();
        KeyPair motorista = CriptoUtil.gerarParDeChaves();
        Blockchain cadeia = new Blockchain(arquivo.toString(), Map.of("EMPRESA", empresa.getPublic()));
        Bloco deposito = blocoAssinado(1, creditoInicial(empresa, chave(passageiro)),
                cadeia.getUltimoBLoco().getHashAtual(), empresa);
        assertTrue(cadeia.adicionarBlocoConfirmado(deposito));

        Transacao lockTardio = lockComEmpresa(empresa, passageiro, motorista, System.currentTimeMillis() - 10_000);
        Bloco blocoLockTardio = blocoAssinado(2, lockTardio, deposito.getHashAtual(), empresa);
        assertTrue(cadeia.adicionarBlocoConfirmado(blocoLockTardio));
        Transacao cancelamento = cancelamentoComEmpresa(cadeia, passageiro, lockTardio,
                Map.of(chave(passageiro), 70.0, chave(motorista), 30.0));
        assertEquals(3, cancelamento.getLancamentos().size());
        List<Lancamento> lancamentos = cancelamento.getLancamentos();
        cancelamento.setLancamentos(List.of(lancamentos.get(0), lancamentos.get(1)));
        assertFalse(cadeia.getValidarEstado().validarTransacao(cancelamento));
        cancelamento.setLancamentos(lancamentos);
        Bloco blocoCancelamento = blocoAssinado(3, cancelamento, blocoLockTardio.getHashAtual(), empresa);
        assertTrue(cadeia.adicionarBlocoConfirmado(blocoCancelamento));

        Transacao lockNoPrazo = lockComEmpresa(empresa, passageiro, motorista, System.currentTimeMillis() + 60_000);
        Bloco blocoLockNoPrazo = blocoAssinado(4, lockNoPrazo, blocoCancelamento.getHashAtual(), empresa);
        assertTrue(cadeia.adicionarBlocoConfirmado(blocoLockNoPrazo));
        Transacao cancelamentoNoPrazo = cancelamentoComEmpresa(cadeia, passageiro, lockNoPrazo,
                Map.of(chave(passageiro), 100.0));
        assertEquals(1, cancelamentoNoPrazo.getLancamentos().size());
        Bloco blocoCancelamentoNoPrazo = blocoAssinado(5, cancelamentoNoPrazo, blocoLockNoPrazo.getHashAtual(), empresa);
        assertTrue(cadeia.adicionarBlocoConfirmado(blocoCancelamentoNoPrazo));

        java.time.YearMonth mes = java.time.YearMonth.from(
                java.time.Instant.ofEpochMilli(blocoCancelamento.getTimestamp()).atZone(java.time.ZoneOffset.UTC));
        ConciliacaoMensal.Relatorio relatorio = cadeia.conciliarMes(mes);
        assertTrue(relatorio.completo());
        assertEquals(2, relatorio.movimentos().size());
        assertEquals(1, relatorio.totais().size());
        assertEquals(0, relatorio.totais().get(0).valorRepassado().compareTo(new java.math.BigDecimal("30")));
        assertEquals(0, relatorio.movimentos().stream().map(ConciliacaoMensal.Movimento::estorno)
                .reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add)
                .compareTo(new java.math.BigDecimal("170")));
        assertEquals(970.0, cadeia.getValidarEstado().getSaldoDisponivel(chave(passageiro)), 0.0);
        assertEquals(30.0, cadeia.getValidarEstado().getSaldoDisponivel(chave(motorista)), 0.0);
        assertEquals(0.0, cadeia.getValidarEstado().getSaldoDisponivel(chave(empresa)), 0.0);
        Files.deleteIfExists(arquivo);
        Files.deleteIfExists(diretorio);
    }

    @Test
    public void falhaDePersistenciaNaoConfirmaBlocoNemAlteraSaldo() throws IOException {
        Path diretorio = Files.createTempDirectory("blockchain-falha-escrita");
        Path arquivo = diretorio.resolve("ledger.json");
        Path backup = diretorio.resolve("original.json");
        KeyPair empresa = CriptoUtil.gerarParDeChaves();
        KeyPair passageiro = CriptoUtil.gerarParDeChaves();
        Blockchain cadeia = new Blockchain(arquivo.toString(), Map.of("EMPRESA", empresa.getPublic()));
        Bloco candidato = blocoAssinado(1, creditoInicial(empresa, chave(passageiro)),
                cadeia.getUltimoBLoco().getHashAtual(), empresa);
        Files.move(arquivo, backup);
        Files.createDirectory(arquivo);
        assertThrows(java.io.UncheckedIOException.class, () -> cadeia.adicionarBlocoConfirmado(candidato));
        assertEquals(1, cadeia.getCadeia().size());
        assertEquals(0.0, cadeia.getValidarEstado().getSaldoDisponivel(chave(passageiro)), 0.0);
        assertFalse(cadeia.validarNovoBloco(candidato));
        assertTrue(Files.isRegularFile(backup));
        Files.delete(arquivo);
        Files.delete(backup);
        Files.delete(diretorio);
    }

    @Test
    public void politicaDeEmissaoRejeitaValoresArbitrariosEReemissaoInclusiveAoRevalidar() throws IOException {
        Path diretorio = Files.createTempDirectory("blockchain-emissao");
        Path arquivo = diretorio.resolve("ledger.json");
        KeyPair empresa = CriptoUtil.gerarParDeChaves();
        String carteira = chave(CriptoUtil.gerarParDeChaves());
        Blockchain cadeia = new Blockchain(arquivo.toString(), Map.of("EMPRESA", empresa.getPublic()));
        Bloco genesis = cadeia.getUltimoBLoco();
        Bloco arbitrario = blocoAssinado(1, deposito(empresa, carteira, 25.0), genesis.getHashAtual(), empresa);
        assertFalse(cadeia.adicionarBlocoConfirmado(arbitrario));

        Bloco inicial = blocoAssinado(1, creditoInicial(empresa, carteira), genesis.getHashAtual(), empresa);
        assertTrue(cadeia.adicionarBlocoConfirmado(inicial));
        Bloco duplicado = blocoAssinado(2, creditoInicial(empresa, carteira), inicial.getHashAtual(), empresa);
        assertFalse(cadeia.adicionarBlocoConfirmado(duplicado));
        assertFalse(cadeia.isCadeiaValida(List.of(genesis, inicial, duplicado)));
        Bloco legadoDepois = blocoAssinado(2, deposito(empresa, carteira, 25.0), inicial.getHashAtual(), empresa);
        assertFalse(cadeia.isCadeiaValida(List.of(genesis, inicial, legadoDepois)));
        Transacao alterada = new Transacao(TipoTransacao.DEPOSITO, chave(empresa),
                Map.of(chave(CriptoUtil.gerarParDeChaves()), 2000.0), null, null, "Crédito inicial ao cadastrar");
        alterada.setPoliticaEmissao(Transacao.EMISSAO_INICIAL_SIMULADA);
        alterada.assinarTransacao(empresa.getPrivate());
        assertFalse(cadeia.validarNovoBloco(blocoAssinado(2, alterada, inicial.getHashAtual(), empresa)));
        assertEquals(1000.0, cadeia.getValidarEstado().getSaldoDisponivel(carteira), 0.0);
        Files.deleteIfExists(arquivo);
        Files.deleteIfExists(diretorio);
    }

    private static Transacao lockComEmpresa(KeyPair empresa, KeyPair passageiro, KeyPair motorista, long partida) {
        Map<String, Double> rateio = Map.of(chave(motorista), 100.0);
        Map<String, Map<String, Double>> empresas = Map.of(chave(empresa), rateio);
        DTORequest request = new DTORequest();
        request.setAcao("RESERVAR");
        request.setNonce(UUID.randomUUID().toString());
        request.setDestinatariosAutorizados(rateio);
        request.setTimestampPartida(partida);
        request.setEmpresaRecebedora(chave(empresa));
        request.setRateioPorEmpresa(empresas);
        request.setLogin("passageiro");
        request.setTrechosAutorizados(List.of("EMPRESA:carona:VALENTINE>RHODES"));
        Transacao lock = new Transacao(TipoTransacao.ESCROW_LOCK, chave(passageiro), rateio,
                request.getNonce(), null, "lock");
        lock.setInicioViagemEm(partida);
        lock.setRateioPorEmpresa(empresas);
        lock.setTrechosAutorizados(request.getTrechosAutorizados());
        lock.assinarOperacao(request.getDadosParaAssinatura(),
                CriptoUtil.assinar(request.getDadosParaAssinatura(), passageiro.getPrivate()), request.getNonce());
        lock.autorizarEmpresa(chave(empresa), empresa.getPrivate());
        return lock;
    }

    private static Transacao cancelamentoComEmpresa(Blockchain cadeia, KeyPair passageiro,
                                                   Transacao lock, Map<String, Double> destinatarios) {
        DTORequest request = new DTORequest();
        request.setAcao("CANCELAR_RESERVA");
        request.setNonce(UUID.randomUUID().toString());
        request.setIdReserva(lock.getIdItinerario());
        Transacao cancelamento = new Transacao(TipoTransacao.CANCELAMENTO, chave(passageiro),
                destinatarios, lock.getIdItinerario(), null, "cancelamento");
        cancelamento.setEmpresaRecebedora(lock.getEmpresaRecebedora());
        cancelamento.setLancamentos(ValidarEstado.criarLancamentos(cancelamento,
                cadeia.getValidarEstado().getEscrowAtivo(lock.getIdItinerario())));
        cancelamento.assinarOperacao(request.getDadosParaAssinatura(),
                CriptoUtil.assinar(request.getDadosParaAssinatura(), passageiro.getPrivate()), request.getNonce());
        return cancelamento;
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

        Transacao deposito = creditoInicial(empresa, passageiroKey);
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
        assertEquals(1000.0, blockchain.getValidarEstado().getSaldoDisponivel(passageiroKey), 0.0001);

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
                1, creditoInicial(empresa, passageiroKey), genesis.getHashAtual(), empresa);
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
        Bloco bloco = new Bloco(1, List.of(creditoInicial(empresaA, chave(passageiro))),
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

    private static Transacao creditoInicial(KeyPair empresa, String destinatario) {
        Transacao tx = new Transacao(TipoTransacao.DEPOSITO, chave(empresa),
                Map.of(destinatario, 1000.0), null, null, "Crédito inicial ao cadastrar");
        tx.setPoliticaEmissao(Transacao.EMISSAO_INICIAL_SIMULADA);
        tx.assinarTransacao(empresa.getPrivate());
        return tx;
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

    private static void adicionarVoto(Bloco bloco, KeyPair empresa, KeyPair empresaB) {
        bloco.definirVotosQuorum(List.of(
                VotoBloco.assinar("EMPRESA", bloco.getHashAtual(), empresa.getPrivate()),
                VotoBloco.assinar("EMPRESA_B", bloco.getHashAtual(), empresaB.getPrivate())));
    }

    private static String chave(KeyPair par) {
        return CriptoUtil.chaveParaString(par.getPublic());
    }
}
