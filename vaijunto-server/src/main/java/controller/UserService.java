package controller;

import crypto.CriptoUtil;
import crypto.Senhas;
import java.security.KeyPair;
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

    private void atribuirChavesCriptograficas(Usuario u) {
        KeyPair par = CriptoUtil.gerarParDeChavesDeterministico(u.getId() + "|" + u.getLogin());
        u.setChavePublica(CriptoUtil.chaveParaString(par.getPublic()));
        u.setChavePrivada(CriptoUtil.chaveParaString(par.getPrivate()));
    }

    // ---------- replay (usado só na recuperação; NÃO grava no log) ----------

    public void aplicarCadastro(Evento e) {
        TipoUser tipo = e.tipoUser == null ? null : TipoUser.valueOf(e.tipoUser);
        Usuario u = new Usuario(e.login, e.senha, e.usuarioId, tipo);
        if (e.senhaHash != null) {
            u.setSenhaHash(e.senhaHash);
        }
        atribuirChavesCriptograficas(u);
        usuarios.put(e.login, u);
    }

    public void aplicarMudancaTipo(Evento e) {
        Usuario u = usuarios.get(e.login);
        if (u != null) {
            u.setTipoUser(TipoUser.valueOf(e.tipoUser));
        }
    }

    public void aplicarSenhaAtualizada(Evento e) {
        Usuario u = usuarios.get(e.login);
        if (u == null || e.senhaHash == null) {
            throw new IllegalStateException("Evento de senha inválido para usuário " + e.login);
        }
        u.setSenhaHash(e.senhaHash);
    }

    public Usuario buscarPorLogin(String login) {
        return login == null ? null : usuarios.get(login);
    }

    // ---------- operações normais: validar -> registrar no log -> aplicar ----------

    public synchronized boolean cadastrarUsuario(String login, String senha, TipoUser tipo) {
        if (usuarios.containsKey(login)) {
            return false;
        }
        Usuario newUser = new Usuario(login, senha, tipo); // o id (UUID) é gerado aqui
        newUser.setSenhaHash(Senhas.criarHash(senha));
        atribuirChavesCriptograficas(newUser);
        if (wal != null) {
            wal.adicionar(Evento.usuarioCadastrado(newUser));
        }
        usuarios.put(login, newUser);
        return true;
    }

    public synchronized String fazerLogin(String login, String senha) {
        Usuario user = usuarios.get(login);
        if (user != null && user.validarSenha(senha)) {
            if (user.getSenhaHash() == null) {
                String senhaHash = Senhas.criarHash(senha);
                if (wal != null) {
                    wal.adicionar(Evento.usuarioSenhaAtualizada(login, senhaHash));
                }
                user.setSenhaHash(senhaHash);
            }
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