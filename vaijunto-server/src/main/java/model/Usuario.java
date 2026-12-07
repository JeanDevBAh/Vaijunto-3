package model;

import java.util.Objects;
import java.util.UUID;

/**
 * Representa um usuário cadastrado no VaiJunto.
 *
 * Armazena login, senha, identificador, nome, tipo de usuário e par de chaves ECDSA.
 *
 * A senha e a chavePrivada são marcadas como transient para evitar que sejam
 * serializadas nas respostas enviadas pela rede.
 */
public class Usuario {

    private String login;
    private transient String senha;
    private transient String senhaHash;
    private String id;
    private String nome;
    private TipoUser tipoUser;
    private String chavePublica;            // Endereço/carteira global do usuário na rede
    private transient String chavePrivada;  // Usada apenas localmente pelo servidor para assinar transações

    public Usuario(String login, String senha, String id, TipoUser tipoUser) {
        this.login = login;
        this.senha = senha;
        this.id = id;
        this.tipoUser = tipoUser;
    }

    public Usuario(String login, String senha, TipoUser tipo) {
        this(login, senha, UUID.randomUUID().toString(), tipo);
    }

    public boolean validarSenha(String senhaInformada) {
        return senhaHash != null ? crypto.Senhas.verificar(senhaInformada, senhaHash)
                : senha != null && senha.equals(senhaInformada);
    }

    public String getLogin() {
        return login;
    }

    public String getSenha() {
        return senha;
    }

    public String getSenhaHash() {
        return senhaHash;
    }

    public void setSenhaHash(String senhaHash) {
        this.senhaHash = senhaHash;
        this.senha = null;
    }

    public String getId() {
        return id;
    }

    public String getNome() {
        return nome;
    }

    public TipoUser getTipoUser() {
        return tipoUser;
    }

    public void setTipoUser(TipoUser tipoUser) {
        this.tipoUser = tipoUser;
    }

    public String getChavePublica() {
        return chavePublica;
    }

    public void setChavePublica(String chavePublica) {
        this.chavePublica = chavePublica;
    }

    public String getChavePrivada() {
        return chavePrivada;
    }

    public void setChavePrivada(String chavePrivada) {
        this.chavePrivada = chavePrivada;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        Usuario usuario = (Usuario) o;
        return Objects.equals(login, usuario.login);
    }

    @Override
    public int hashCode() {
        return Objects.hash(login);
    }
}