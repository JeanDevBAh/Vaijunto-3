package blockchain;

public enum TipoTransacao {
    DEPOSITO,         //Add tokens a carteira do user
    ESCROW_LOCK,      //Trava creditos do passageiro na confirmação da reserva
    ESCROW_RELEASE,   //Libera os creditos retidos aos motoristas na conclusão
    CANCELAMENTO,     //Aplica regras de estorno e multa acordadas pelo consorcio
    AVALIACAO,        //Registra nota de 1 a 5 e comentario vinculado a um itinerario
    OCORRENCIA        //Registra no-show, cancelamento tardio ou denuncia
}
