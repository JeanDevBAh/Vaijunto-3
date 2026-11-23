package com.vaijunto;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.security.KeyPair;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

import blockchain.TipoTransacao;
import blockchain.Transacao;
import blockchain.ValidarEstado;
import crypto.CriptoUtil;

public class EscrowPreparacaoTest {

    @Test
    public void reservaSaldoDurantePrepareEConverteNoCommit() {
        KeyPair empresa = CriptoUtil.gerarParDeChaves();
        KeyPair passageiro = CriptoUtil.gerarParDeChaves();
        KeyPair motorista = CriptoUtil.gerarParDeChaves();
        String chaveEmpresa = CriptoUtil.chaveParaString(empresa.getPublic());
        String chavePassageiro = CriptoUtil.chaveParaString(passageiro.getPublic());
        String chaveMotorista = CriptoUtil.chaveParaString(motorista.getPublic());
        ValidarEstado estado = new ValidarEstado(Set.of(chaveEmpresa));

        Transacao deposito = new Transacao(
                TipoTransacao.DEPOSITO,
                chaveEmpresa,
                Map.of(chavePassageiro, 100.0),
                null,
                null,
                "crédito de teste");
        deposito.assinarTransacao(empresa.getPrivate());
        assertTrue(estado.validarTransacao(deposito));
        estado.aplicarTransacaoNoEstado(deposito);

        assertTrue(estado.prepararEscrow("tx-1", chavePassageiro, Map.of(chaveMotorista, 80.0)));
        assertEquals(20.0, estado.getSaldoDisponivel(chavePassageiro), 0.0001);
        assertEquals(80.0, estado.getSaldoBloqueado(chavePassageiro), 0.0001);
        assertFalse(estado.prepararEscrow("tx-2", chavePassageiro, Map.of(chaveMotorista, 30.0)));

        Transacao lock = new Transacao(
                TipoTransacao.ESCROW_LOCK,
                chavePassageiro,
                Map.of(chaveMotorista, 80.0),
                "tx-1",
                null,
                "reserva confirmada");
        lock.assinarTransacao(passageiro.getPrivate());
        assertTrue(estado.validarTransacao(lock));
        estado.aplicarTransacaoNoEstado(lock);

        assertEquals(20.0, estado.getSaldoDisponivel(chavePassageiro), 0.0001);
        assertEquals(80.0, estado.getSaldoBloqueado(chavePassageiro), 0.0001);
        assertFalse(estado.prepararEscrow("tx-1", chavePassageiro, Map.of(chaveMotorista, 80.0)));
    }

    @Test
    public void abortarPrepareDevolveSaldoParaOutraTransacao() {
        KeyPair empresa = CriptoUtil.gerarParDeChaves();
        KeyPair passageiro = CriptoUtil.gerarParDeChaves();
        KeyPair motorista = CriptoUtil.gerarParDeChaves();
        String chaveEmpresa = CriptoUtil.chaveParaString(empresa.getPublic());
        String chavePassageiro = CriptoUtil.chaveParaString(passageiro.getPublic());
        String chaveMotorista = CriptoUtil.chaveParaString(motorista.getPublic());
        ValidarEstado estado = new ValidarEstado(Set.of(chaveEmpresa));

        Transacao deposito = new Transacao(
                TipoTransacao.DEPOSITO,
                chaveEmpresa,
                Map.of(chavePassageiro, 100.0),
                null,
                null,
                "crédito de teste");
        deposito.assinarTransacao(empresa.getPrivate());
        estado.aplicarTransacaoNoEstado(deposito);

        assertTrue(estado.prepararEscrow("tx-abortado", chavePassageiro, Map.of(chaveMotorista, 80.0)));
        assertFalse(estado.prepararEscrow("tx-seguinte", chavePassageiro, Map.of(chaveMotorista, 30.0)));
        assertTrue(estado.abortarEscrowPreparado("tx-abortado"));
        assertEquals(100.0, estado.getSaldoDisponivel(chavePassageiro), 0.0001);
        assertEquals(0.0, estado.getSaldoBloqueado(chavePassageiro), 0.0001);
        assertTrue(estado.prepararEscrow("tx-seguinte", chavePassageiro, Map.of(chaveMotorista, 30.0)));
    }

    @Test
    public void somenteEmpresaAutorizadaPodeEmitirDeposito() {
        KeyPair empresa = CriptoUtil.gerarParDeChaves();
        KeyPair usuario = CriptoUtil.gerarParDeChaves();
        String chaveEmpresa = CriptoUtil.chaveParaString(empresa.getPublic());
        String chaveUsuario = CriptoUtil.chaveParaString(usuario.getPublic());
        ValidarEstado estado = new ValidarEstado(Set.of(chaveEmpresa));

        Transacao deposito = new Transacao(
                TipoTransacao.DEPOSITO,
                chaveUsuario,
                Map.of(chaveUsuario, 100.0),
                null,
                null,
                "emissão não autorizada");
        deposito.assinarTransacao(usuario.getPrivate());

        assertFalse(estado.validarTransacao(deposito));
    }
}
