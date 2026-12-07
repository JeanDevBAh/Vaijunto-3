package controller;

import crypto.CriptoUtil;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import model.TipoUser;
import model.Usuario;
import wal.Evento;
import wal.Wal;

public class UserService {
    
    private final Map<String, Usuario> usuarios;
    private final Map<String, Usuario> ativos;
    private final Wal wal;

    public UserService() {
        this(null);
    }

    public UserService(Wal wal) {
        this.usuarios = new ConcurrentHashMap<>();
        this.ativos = new ConcurrentHashMap<>();
        this.wal = wal;
    }

    // ---------- replay (usado só na recuperação; NÃO grava no log) ----------

    public void aplicarCadastro(Evento e) {
        if (e.chavePublica == null || e.chavePublica.isBlank()) {
            throw new IllegalStateException(
                    "Cadastro antigo sem chave pública; arquive o WAL antigo e crie um ledger novo.");
        }
        TipoUser tipo = e.tipoUser == null ? null : TipoUser.valueOf(e.tipoUser);
        Usuario u = new Usuario(e.login, e.senha, e.usuarioId, tipo);
        u.setChavePublica(e.chavePublica);
        usuarios.put(e.login, u);
    }

    public void aplicarMudancaTipo(Evento e) {
        Usuario u = usuarios.get(e.login);
        if (u != null) {
            u.setTipoUser(TipoUser.valueOf(e.tipoUser));
        }
    }

    public Usuario buscarPorLogin(String login) {
        return login == null ? null : usuarios.get(login);
    }

    public java.util.List<Usuario> listarUsuarios() {
        return java.util.List.copyOf(usuarios.values());
    }

    // ---------- operações normais: validar -> registrar no log -> aplicar ----------

    public synchronized boolean cadastrarUsuario(String login, String senha, TipoUser tipo, String chavePublica) {
        if (usuarios.containsKey(login)) {
            return false;
        }
        if (login == null || login.isBlank() || senha == null || senha.isBlank()
                || tipo == null || chavePublica == null || chavePublica.isBlank()) {
            return false;
        }
        try {
            CriptoUtil.stringParaChavePublica(chavePublica);
        } catch (RuntimeException e) {
            return false;
        }
        Usuario newUser = new Usuario(login, senha, tipo); // o id (UUID) é gerado aqui
        newUser.setChavePublica(chavePublica);
        if (wal != null) {
            wal.adicionar(Evento.usuarioCadastrado(newUser));
        }
        usuarios.put(login, newUser);
        return true;
    }

    public String fazerLogin(String login, String senha) {
        Usuario user = usuarios.get(login);
        if (user != null && user.getSenha().equals(senha)) {
            String token = UUID.randomUUID().toString();
            this.ativos.put(token, user);
            return token;
        }
        return null;
    }

    public Usuario validarSessao(String token) {
        if (token == null) {
            return null; 
        }
        return ativos.get(token);
    }

    public boolean logout(String token) {
        if (token == null) { return false; }
        Usuario removido = ativos.remove(token);
        return removido != null;
    }

    public synchronized boolean mudaTipoUser(String token, TipoUser tiponovo) {
        Usuario user = ativos.get(token);
        if (user != null && tiponovo != null) {
            if (wal != null) {
                wal.adicionar(Evento.usuarioTipoAlterado(user.getLogin(), tiponovo.name()));
            }
            user.setTipoUser(tiponovo);
            return true;
        }
        return false;
    }
}