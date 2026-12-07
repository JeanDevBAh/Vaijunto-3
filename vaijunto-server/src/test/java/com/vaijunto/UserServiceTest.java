package com.vaijunto;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.Test;

import controller.UserService;
import model.TipoUser;
import model.Usuario;
import wal.Evento;
import wal.TipoEvento;
import wal.Wal;

public class UserServiceTest {
    @Test
    public void loginLegadoAtualizaHashSemInvalidarUsuarioAposReplay() throws Exception {
        Path diretorio = Files.createTempDirectory("usuario-legado");
        Path arquivo = diretorio.resolve("wal.log");
        Usuario antigo = new Usuario("legado", "senha-antiga", "id-legado", TipoUser.PASSAGEIRO);
        try (Wal wal = new Wal(arquivo.toString())) {
            wal.recuperar();
            Evento cadastro = Evento.usuarioCadastrado(antigo);
            wal.adicionar(cadastro);
            UserService usuarios = new UserService(wal);
            usuarios.aplicarCadastro(cadastro);
            assertNull(usuarios.fazerLogin("legado", "incorreta"));
            assertNotNull(usuarios.fazerLogin("legado", "senha-antiga"));
        }
        try (Wal wal = new Wal(arquivo.toString())) {
            List<Evento> eventos = wal.recuperar();
            assertTrue(eventos.stream().anyMatch(e -> e.tipo == TipoEvento.USUARIO_SENHA_ATUALIZADA));
            UserService usuarios = new UserService(wal);
            usuarios.aplicarCadastro(eventos.get(0));
            usuarios.aplicarSenhaAtualizada(eventos.get(1));
            assertNotNull(usuarios.fazerLogin("legado", "senha-antiga"));
            assertNull(usuarios.fazerLogin("legado", "incorreta"));
        }
        Files.delete(arquivo);
        Files.delete(diretorio);
    }
}
