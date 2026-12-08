package com.vaijunto.ui;

import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Spinner;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import network.DTOResponse;
import sessao.SessaoUsuario;
import util.ClienteTask;

/** Interface para saldo, operações financeiras, reputação e auditoria do ledger. */
public final class PainelLedgerView extends VBox {
    private final SessaoUsuario sessao;
    private final Label carteira = new Label("Saldo e reputação não carregados.");
    private final Label status = new Label();
    private final TextField idItinerario = new TextField();
    private final TextField chaveAlvo = new TextField();
    private final Spinner<Integer> nota = new Spinner<>(1, 5, 5);
    private final TextField descricao = new TextField();
    private final TextField filtroAuditoria = new TextField();
    private final TextField mesConciliacao = new TextField();
    private final TextArea resultadoAuditoria = new TextArea();

    public PainelLedgerView(SessaoUsuario sessao) {
        this.sessao = sessao;
        montarLayout();
        consultarCarteira();
    }

    private void montarLayout() {
        setSpacing(8);
        setPadding(new Insets(10, 0, 0, 0));
        Label titulo = new Label("Saldo, viagem e blockchain");
        titulo.setStyle("-fx-font-size: 16px; -fx-font-weight: bold;");
        carteira.setWrapText(true);
        carteira.setMaxWidth(Double.MAX_VALUE);

        Button atualizarCarteira = new Button("Atualizar saldo e reputação");
        atualizarCarteira.setOnAction(event -> consultarCarteira());

        idItinerario.setPromptText("ID da reserva/itinerário");
        chaveAlvo.setPromptText("Carteira pública do motorista/usuário");
        descricao.setPromptText("Comentário ou motivo");
        Button concluir = new Button("Declarar conclusão e liberar pagamento");
        concluir.setOnAction(event -> concluirViagem());
        Button avaliar = new Button("Registrar avaliação");
        avaliar.setOnAction(event -> avaliar());
        Button ocorrencia = new Button("Registrar ocorrência");
        ocorrencia.setOnAction(event -> registrarOcorrencia());

        GridPane operacoes = new GridPane();
        operacoes.setHgap(8);
        operacoes.setVgap(8);
        operacoes.add(new Label("Itinerário:"), 0, 0);
        operacoes.add(idItinerario, 1, 0, 2, 1);
        operacoes.add(new Label("Alvo:"), 0, 1);
        operacoes.add(chaveAlvo, 1, 1, 2, 1);
        operacoes.add(new Label("Nota:"), 0, 2);
        operacoes.add(nota, 1, 2);
        operacoes.add(descricao, 2, 2);
        operacoes.add(concluir, 0, 3, 3, 1);
        operacoes.add(new HBox(8, avaliar, ocorrencia), 0, 4, 3, 1);

        filtroAuditoria.setPromptText("ID do itinerário ou carteira pública");
        Button auditar = new Button("Consultar histórico do ledger");
        auditar.setOnAction(event -> auditar());
        resultadoAuditoria.setEditable(false);
        resultadoAuditoria.setWrapText(true);
        resultadoAuditoria.setPrefRowCount(5);
        resultadoAuditoria.setPromptText("As transações encontradas serão exibidas aqui.");
        mesConciliacao.setPromptText("AAAA-MM (UTC)");
        Button conciliar = new Button("Conciliar mês");
        conciliar.setOnAction(event -> conciliarMes());

        getChildren().addAll(titulo, carteira, atualizarCarteira, operacoes,
                new Label("Auditoria de transações:"), new HBox(8, filtroAuditoria, auditar),
                new HBox(8, mesConciliacao, conciliar),
                resultadoAuditoria, status);
    }

    public void setIdItinerario(String id) {
        if (id != null && !id.isBlank()) {
            idItinerario.setText(id);
        }
    }

    public void setAlvoMotorista(String login, String chavePublica) {
        if (chavePublica != null && !chavePublica.isBlank()) {
            chaveAlvo.setText(chavePublica);
            status.setText("Alvo selecionado: " + (login == null ? "motorista" : login));
        } else {
            chaveAlvo.clear();
            status.setText("A carteira pública deste motorista não foi recebida pelo servidor.");
        }
    }

    private void consultarCarteira() {
        executar("Consultando carteira...", () ->
                sessao.getClient().consultarCarteira(sessao.getToken()), resposta -> {
                    if (!resposta.isSucesso() || !(resposta.getDados() instanceof Map<?, ?> dados)) {
                        status.setText(resposta.getMensagem());
                        return;
                    }
                    carteira.setText("Disponível: " + moeda(dados.get("saldoDisponivel"))
                            + " | Bloqueado: " + moeda(dados.get("saldoBloqueado"))
                            + " | Nota média: " + texto(dados.get("notaMedia"))
                            + "\nOcorrências registradas: " + FormatacaoLedger.ocorrencias(dados.get("ocorrencias")));
                    status.setText(resposta.getMensagem());
                });
    }

    private void concluirViagem() {
        String id = idItinerario.getText().trim();
        if (id.isBlank()) {
            status.setText("Informe o ID da reserva/itinerário.");
            return;
        }
        executar("Concluindo viagem e liberando o pagamento...", () ->
                sessao.getClient().concluirViagem(sessao.getToken(), id), resposta -> {
                    status.setText(resposta.getMensagem());
                    if (resposta.isSucesso()) {
                        auditarFiltro(id);
                        consultarCarteira();
                    }
                });
    }

    private void avaliar() {
        String id = idItinerario.getText().trim();
        String alvo = chaveAlvo.getText().trim();
        if (id.isBlank() || alvo.isBlank()) {
            status.setText("Selecione um motorista ou informe o itinerário e a carteira pública.");
            return;
        }
        executar("Registrando avaliação...", () -> sessao.getClient().avaliar(
                sessao.getToken(), alvo, id, nota.getValue(), descricao.getText()), resposta -> {
                    status.setText(resposta.getMensagem());
                    if (resposta.isSucesso()) {
                        auditarFiltro(id);
                    }
                });
    }

    private void registrarOcorrencia() {
        String id = idItinerario.getText().trim();
        String alvo = chaveAlvo.getText().trim();
        String motivo = descricao.getText().trim();
        if (id.isBlank() || alvo.isBlank() || motivo.isBlank()) {
            status.setText("Itinerário, carteira pública e motivo são obrigatórios.");
            return;
        }
        executar("Registrando ocorrência...", () -> sessao.getClient().registrarOcorrencia(
                sessao.getToken(), alvo, id, motivo), resposta -> {
                    status.setText(resposta.getMensagem());
                    if (resposta.isSucesso()) {
                        auditarFiltro(id);
                    }
                });
    }

    private void auditar() {
        String filtro = filtroAuditoria.getText().trim();
        if (filtro.isBlank()) {
            status.setText("Informe o ID do itinerário ou a carteira pública para consultar.");
            return;
        }
        auditarFiltro(filtro);
    }

    private void auditarFiltro(String filtro) {
        executar("Consultando histórico...", () ->
                sessao.getClient().auditarLedger(filtro), resposta -> {
                    if (!resposta.isSucesso()) {
                        resultadoAuditoria.clear();
                        status.setText(resposta.getMensagem());
                        return;
                    }
                    resultadoAuditoria.setText(formatarTransacoes(resposta.getDados()));
                    filtroAuditoria.setText(filtro);
                    status.setText(resposta.getMensagem());
                });
    }

    private void conciliarMes() {
        String mes = mesConciliacao.getText().trim();
        if (mes.isBlank()) {
            status.setText("Informe o mês no formato AAAA-MM.");
            return;
        }
        executar("Conciliando o ledger...", () -> sessao.getClient().conciliarMes(mes), resposta -> {
            if (!resposta.isSucesso()) {
                resultadoAuditoria.clear();
                status.setText(resposta.getMensagem());
                return;
            }
            try {
                resultadoAuditoria.setText(FormatacaoLedger.conciliacao(resposta.getDados()));
            } catch (IllegalArgumentException erro) {
                resultadoAuditoria.clear();
                status.setText(erro.getMessage());
                return;
            }
            if (resposta.getDados() instanceof Map<?, ?> dados && Boolean.FALSE.equals(dados.get("completo"))) {
                status.setText("Conciliação incompleta: há transações antigas sem rateio por empresa.");
            } else {
                status.setText(resposta.getMensagem());
            }
        });
    }

    private void executar(String andamento,
                          java.util.concurrent.Callable<DTOResponse<?>> chamada,
                          java.util.function.Consumer<DTOResponse<?>> aoConcluir) {
        status.setText(andamento);
        ClienteTask.<DTOResponse<?>>executar(chamada, aoConcluir, erro ->
                status.setText("Erro de conexão: "
                        + (erro.getMessage() == null ? erro.getClass().getSimpleName() : erro.getMessage())));
    }

    private static String formatarTransacoes(Object dados) {
        if (!(dados instanceof List<?> transacoes) || transacoes.isEmpty()) {
            return "Nenhuma transação encontrada.";
        }
        StringBuilder texto = new StringBuilder();
        for (Object item : transacoes) {
            if (!(item instanceof Map<?, ?> transacao)) {
                texto.append(item).append('\n');
                continue;
            }
            texto.append("Tipo: ").append(texto(transacao.get("tipo")))
                    .append(" | Data: ").append(data(transacao.get("timestamp")))
                    .append('\n').append("Itinerário: ").append(texto(transacao.get("idItinerario")))
                    .append(" | Nota: ").append(texto(transacao.get("nota")))
                    .append('\n').append("Descrição: ").append(texto(transacao.get("descricao")))
                    .append('\n').append("Remetente: ").append(texto(transacao.get("remetente")))
                    .append('\n').append("Destinatários: ").append(texto(transacao.get("destinatarios")))
                    .append("\n\n");
        }
        return texto.toString();
    }

    private static String data(Object timestamp) {
        if (timestamp instanceof Number numero) {
            return java.time.Instant.ofEpochMilli(numero.longValue())
                    .atZone(java.time.ZoneId.systemDefault())
                    .toLocalDateTime().toString().replace('T', ' ');
        }
        return texto(timestamp);
    }

    private static String moeda(Object valor) {
        if (valor instanceof Number numero) {
            return NumberFormat.getCurrencyInstance(Locale.forLanguageTag("pt-BR"))
                    .format(numero.doubleValue());
        }
        return texto(valor);
    }

    private static String texto(Object valor) {
        return valor == null ? "-" : String.valueOf(valor);
    }
}
