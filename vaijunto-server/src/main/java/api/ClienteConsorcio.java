package api;

import blockchain.VotoBloco;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

/**
 * Faz chamadas REST aos OUTROS servidores do consórcio.
 *
 * Toda chamada tem timeout. Se o outro servidor não responder a tempo, estiver
 * fora do ar ou devolver um erro, lança PeerIndisponivelException: a queda de
 * um servidor nunca pode ser tratada como erro fatal pelos demais.
 */
public class ClienteConsorcio {
    public static final Duration TIMEOUT_PADRAO = Duration.ofSeconds(2);
    public static final String HEADER_TOKEN = "X-Consorcio-Token";

    private final HttpClient http;
    private final Duration timeout;
    private final Gson gson = new Gson();
    private final String token;

    public ClienteConsorcio() {
        this(System.getenv().getOrDefault("CONSORCIO_TOKEN", "vaijunto-local-token"), TIMEOUT_PADRAO);
    }

    public ClienteConsorcio(String token) {
        this(token, TIMEOUT_PADRAO);
    }

    public ClienteConsorcio(Duration timeout) {
        this(System.getenv().getOrDefault("CONSORCIO_TOKEN", "vaijunto-local-token"), timeout);
    }

    public ClienteConsorcio(String token, Duration timeout) {
        this.timeout = timeout;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
        this.token = token == null || token.isBlank() ? "vaijunto-local-token" : token;
    }

    /** Devolve o empresaId do outro servidor, ou lança PeerIndisponivelException. */
    public String saude(String urlBase) {
        JsonObject json = gson.fromJson(get(urlBase + ServidorApi.PREFIXO + "/saude"), JsonObject.class);
        return json.get("empresaId").getAsString();
    }

    /** Trechos do outro servidor, na data, que ainda têm vaga. */
    public List<TrechoRef> listarTrechos(String urlBase, String data) {
        String url = urlBase + ServidorApi.PREFIXO + "/trechos?data="
                + URLEncoder.encode(data, StandardCharsets.UTF_8);
        JsonObject json = gson.fromJson(get(url), JsonObject.class);
        List<TrechoRef> lista = new ArrayList<>();
        json.getAsJsonArray("trechos").forEach(e -> lista.add(gson.fromJson(e, TrechoRef.class)));
        return lista;
    }

    /** Confirma uma reserva em um peer para um passageiro do consórcio. */
    public String reservarTrechos(String urlBase, String loginPassageiro, List<TrechoRef> trechos) {
        if (trechos == null || trechos.isEmpty()) {
            throw new PeerIndisponivelException("Lista de trechos vazia para reserva distribuída.");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("passageiroLogin", loginPassageiro);
        payload.put("trechos", trechos);
        String corpo = gson.toJson(payload);
        String url = urlBase + ServidorApi.PREFIXO + "/reservas";
        JsonObject json = gson.fromJson(post(url, corpo), JsonObject.class);
        if (!json.get("sucesso").getAsBoolean()) {
            throw new PeerIndisponivelException(json.has("mensagem")
                    ? json.get("mensagem").getAsString()
                    : "Reserva distribuída recusada pelo peer");
        }
        return json.get("idReserva").getAsString();
    }

    /** Cancela uma reserva distribuída em um peer. */
    public boolean cancelarReserva(String urlBase, String loginPassageiro, String idReserva) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("passageiroLogin", loginPassageiro);
        payload.put("idReserva", idReserva);
        String corpo = gson.toJson(payload);
        String url = urlBase + ServidorApi.PREFIXO + "/reservas/cancelar";
        JsonObject json = gson.fromJson(post(url, corpo), JsonObject.class);
        return json.has("sucesso") && json.get("sucesso").getAsBoolean();
    }

    public boolean prepararCancelamento(String urlBase, String cancelamentoId,
                                        String loginPassageiro, String idReserva) {
        return comandoCancelamento(urlBase, "preparar", cancelamentoId, loginPassageiro, idReserva);
    }

    public boolean confirmarCancelamento(String urlBase, String cancelamentoId,
                                         String loginPassageiro, String idReserva) {
        return comandoCancelamento(urlBase, "confirmar", cancelamentoId, loginPassageiro, idReserva);
    }

    public boolean abortarCancelamento(String urlBase, String cancelamentoId) {
        Map<String, Object> payload = Map.of("cancelamentoId", cancelamentoId);
        JsonObject json = gson.fromJson(post(
                urlBase + ServidorApi.PREFIXO + "/reservas/cancelar/abortar", gson.toJson(payload)), JsonObject.class);
        return json.has("sucesso") && json.get("sucesso").getAsBoolean();
    }

    private boolean comandoCancelamento(String urlBase, String acao, String cancelamentoId,
                                        String loginPassageiro, String idReserva) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("cancelamentoId", cancelamentoId);
        payload.put("passageiroLogin", loginPassageiro);
        payload.put("idReserva", idReserva);
        String url = urlBase + ServidorApi.PREFIXO + "/reservas/cancelar/" + acao;
        JsonObject json = gson.fromJson(post(url, gson.toJson(payload)), JsonObject.class);
        return json.has("sucesso") && json.get("sucesso").getAsBoolean();
    }

    /** Consulta o estado de uma reserva remota. */
    public String consultarStatusReserva(String urlBase, String idReserva, String loginPassageiro) {
        String url = urlBase + ServidorApi.PREFIXO + "/reservas/estado?idReserva="
                + URLEncoder.encode(idReserva, StandardCharsets.UTF_8)
                + "&login=" + URLEncoder.encode(loginPassageiro, StandardCharsets.UTF_8);
        JsonObject json = gson.fromJson(get(url), JsonObject.class);
        if (json.has("status")) {
            return json.get("status").getAsString();
        }
        return "INEXISTENTE";
    }

    public boolean prepararTx(String urlBase, String txId, String login, List<TrechoRef> trechos, long ttlMs) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("login", login);
        payload.put("ttlMs", ttlMs);
        payload.put("trechos", trechos);
        String url = urlBase + ServidorApi.PREFIXO + "/tx/" + URLEncoder.encode(txId, StandardCharsets.UTF_8) + "/prepare";
        try {
            JsonObject json = gson.fromJson(post(url, gson.toJson(payload)), JsonObject.class);
            return json.has("sucesso") && json.get("sucesso").getAsBoolean();
        } catch (PeerIndisponivelException e) {
            return false;
        }
    }

    public boolean confirmarTx(String urlBase, String txId) {
        String url = urlBase + ServidorApi.PREFIXO + "/tx/" + URLEncoder.encode(txId, StandardCharsets.UTF_8) + "/commit";
        try {
            JsonObject json = gson.fromJson(post(url, "{}"), JsonObject.class);
            return json.has("sucesso") && json.get("sucesso").getAsBoolean();
        } catch (PeerIndisponivelException e) {
            return false;
        }
    }

    public boolean abortarTx(String urlBase, String txId) {
        String url = urlBase + ServidorApi.PREFIXO + "/tx/" + URLEncoder.encode(txId, StandardCharsets.UTF_8) + "/abort";
        try {
            JsonObject json = gson.fromJson(post(url, "{}"), JsonObject.class);
            return json.has("sucesso") && json.get("sucesso").getAsBoolean();
        } catch (PeerIndisponivelException e) {
            return false;
        }
    }

    public String consultarStatusTx(String urlBase, String txId) {
        String url = urlBase + ServidorApi.PREFIXO + "/tx/" + URLEncoder.encode(txId, StandardCharsets.UTF_8) + "/estado";
        try {
            JsonObject json = gson.fromJson(get(url), JsonObject.class);
            return json.has("estado") ? json.get("estado").getAsString() : "DESCONHECIDA";
        } catch (PeerIndisponivelException e) {
            return "DESCONHECIDA";
        }
    }

    private String post(String url, String corpo) {
        HttpRequest requisicao = HttpRequest.newBuilder(URI.create(url))
                .timeout(timeout)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json; charset=utf-8")
                .header(HEADER_TOKEN, token)
                .POST(HttpRequest.BodyPublishers.ofString(corpo, StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> resposta = http.send(requisicao, HttpResponse.BodyHandlers.ofString());
            if (resposta.statusCode() != 200) {
                throw new PeerIndisponivelException("HTTP " + resposta.statusCode() + " em " + url);
            }
            return resposta.body();
        } catch (IOException e) {
            throw new PeerIndisponivelException("Sem resposta de " + url + " (" + e.getClass().getSimpleName() + ")", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PeerIndisponivelException("Interrompido ao chamar " + url, e);
        }
    }

    private String get(String url) {
        HttpRequest requisicao = HttpRequest.newBuilder(URI.create(url))
                .timeout(timeout)
                .header("Accept", "application/json")
                .header(HEADER_TOKEN, token)
                .GET()
                .build();
        try {
            HttpResponse<String> resposta = http.send(requisicao, HttpResponse.BodyHandlers.ofString());
            if (resposta.statusCode() != 200) {
                throw new PeerIndisponivelException("HTTP " + resposta.statusCode() + " em " + url);
            }
            return resposta.body();
        } catch (IOException e) {
            // cobre conexão recusada, servidor fora do ar e timeout
            throw new PeerIndisponivelException("Sem resposta de " + url + " (" + e.getClass().getSimpleName() + ")", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PeerIndisponivelException("Interrompido ao chamar " + url, e);
        }
    }
//BLOCKCHAIN

    // 1. Envia bloco candidato ao peer e obtém voto digitalmente assinado.
    public VotoBloco solicitarVotoBloco(String baseUrl, String jsonBloco) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + ServidorApi.PREFIXO + "/blockchain/votar"))
                    .header(HEADER_TOKEN, token)
                    .header("Content-Type", "application/json; charset=utf-8")
                    .timeout(Duration.ofSeconds(3))
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBloco, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return null;
            }
            JsonObject body = gson.fromJson(response.body(), JsonObject.class);
            return body.has("voto") ? gson.fromJson(body.get("voto"), VotoBloco.class) : null;
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    // 2. Notifica o peer para verificar o certificado de quórum e gravar o bloco.
    public boolean enviarCommitBloco(String baseUrl, String jsonBloco) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + ServidorApi.PREFIXO + "/blockchain/commit"))
                    .header(HEADER_TOKEN, token)
                    .header("Content-Type", "application/json; charset=utf-8")
                    .timeout(Duration.ofSeconds(3))
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBloco, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return false;
            }
            JsonObject body = gson.fromJson(response.body(), JsonObject.class);
            return body.has("sucesso") && body.get("sucesso").getAsBoolean();
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    // 3. Baixa a cadeia completa de um peer para sincronização/auditoria
    public String buscarCadeiaPeer(String baseUrl) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + ServidorApi.PREFIXO + "/blockchain/cadeia"))
                    .header(HEADER_TOKEN, token)
                    .timeout(Duration.ofSeconds(3))
                    .GET()
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                return response.body();
            }
        } catch (Exception ignored) {}
        return null;
    }
}
