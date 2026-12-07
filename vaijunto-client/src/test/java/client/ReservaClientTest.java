package client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

import network.DTORequest;
import network.DTOResponse;
import network.JsonUtil;

public class ReservaClientTest {
    @Test
    public void assinaOsIdsDosTrechosRecebidosNaBusca() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(256);
        KeyPair carteira = generator.generateKeyPair();
        try (ServerSocket server = new ServerSocket(0);
             var executor = Executors.newSingleThreadExecutor()) {
            var pedido = executor.submit(() -> {
                try (Socket socket = server.accept();
                     BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream()));
                     PrintWriter out = new PrintWriter(socket.getOutputStream(), true)) {
                    in.readLine();
                    out.println(JsonUtil.paraJson(new DTOResponse<>(true, "login")));
                    in.readLine();
                    Map<String, Object> trecho = Map.of(
                            "empresaId", "EMPRESA_B", "caronaId", "carona-1",
                            "cidadeOrigem", "VALENTINE", "cidadeDestino", "RHODES",
                            "chavePublicaMotorista", "motorista", "chavePublicaEmpresa", "empresa",
                            "preco", 20.0);
                    out.println(JsonUtil.paraJson(new DTOResponse<>(true, "busca",
                            List.of(Map.of("trechos", List.of(trecho), "timestampPartida", 100L,
                                    "empresaRecebedora", "empresa")))));
                    DTORequest reserva = JsonUtil.paraObject(in.readLine(), DTORequest.class);
                    out.println(JsonUtil.paraJson(new DTOResponse<>(true, "reservada")));
                    return reserva;
                }
            });
            try (VaiJuntoClient client = new VaiJuntoClient("127.0.0.1", server.getLocalPort())) {
                client.setWalletKeyPair(carteira);
                assertTrue(client.login("alice", "senha", "chave").isSucesso());
                assertTrue(client.buscarViagens("VALENTINE", "RHODES", "2099-12-31").isSucesso());
                assertTrue(client.reservar(0, "token").isSucesso());
            }
            DTORequest reserva = pedido.get(5, TimeUnit.SECONDS);
            assertEquals("alice", reserva.getLogin());
            assertEquals(List.of("EMPRESA_B:carona-1:VALENTINE>RHODES"), reserva.getTrechosAutorizados());
            Signature assinatura = Signature.getInstance("SHA256withECDSA");
            assinatura.initVerify(carteira.getPublic());
            assinatura.update(reserva.getDadosParaAssinatura().getBytes(StandardCharsets.UTF_8));
            assertTrue(assinatura.verify(Base64.getDecoder().decode(reserva.getAssinatura())));
        }
    }
}
