# VaiJunto 2.0: Consórcio Distribuído de Caronas Compartilhadas

O **VaiJunto 2.0** é uma solução distribuída e descentralizada em consórcio *peer-to-peer* (P2P) para o compartilhamento de caronas intermunicipais. O sistema permite a cooperação entre diferentes plataformas/empresas de caronas sem a necessidade de um servidor centralizador ou banco de dados compartilhado.

Cada empresa opera sua própria aplicação de servidor, gerenciando exclusivamente a sua base de usuários e o estoque de vagas dos seus trechos. A montagem e a reserva de itinerários multi-empresas ocorrem por meio de rotas REST inter-servidores e de um protocolo de transação distribuída de duas fases (*Two-Phase Commit*, 2PC).

---

## 🚀 Arquitetura do Sistema

```
+-------------------+           +-------------------+
|  Cliente (JavaFX) |           |  Cliente (JavaFX) |
+---------+---------+           +---------+---------+
          | Socket TCP                    | Socket TCP
          v                               v
+---------+---------+   REST API   +---------+---------+
| Servidor Empresa A | <=========> | Servidor Empresa B |
+---------+---------+  (HTTP/JSON) +---------+---------+
          | WAL                            | WAL
          v                                v
    [ wal.log ]                      [ wal.log ]

```

### Componentes Chave:

* **`vaijunto-client`**: Aplicação cliente (GUI JavaFX e simulador headless). Conecta-se exclusivamente ao servidor TCP da sua empresa de origem.
* **`vaijunto-server`**: Nó autônomo do consórcio. Contém os serviços de negócio, barramento TCP local para clientes, API REST para *peers*, motor de busca em grafo, gerenciador de locks e log de persistência WAL.

---

## 🛠️ Principais Recursos Distribuídos

1. **Busca Distribuída em Tempo Real (`Grafo.java`)**:
   * Algoritmo DFS (Busca em Profundidade) que combina trechos de caronas locais com trechos descobertos via chamadas REST (`GET /api/caronas/origem-destino`) nos *peers* ativos.

2. **Atomicidade Distribuída: Protocolo 2PC (`ReservaService.java` & `ClienteConsorcio.java`)**:
   * **Fase 1 (Prepare)**: Reserva temporariamente os assentos em todos os servidores participantes e retém o saldo do passageiro no estado financeiro local.
   * **Decisão de Commit**: Após todos os participantes prepararem, o consórcio confirma `ESCROW_LOCK` na blockchain. Esse bloco é a decisão durável de commit do 2PC e converte a retenção temporária em saldo bloqueado.
   * **Verificação no participante**: O commit só efetiva uma preparação correspondente ao passageiro e aos IDs de todos os trechos locais autorizados na assinatura da carteira, após validar o `ESCROW_LOCK` e seu certificado na cadeia. Se o lock não estiver disponível, o nó tenta sincronizar com os peers e recusa o commit enquanto não houver prova válida. Um itinerário cancelado não pode ser confirmado; uma repetição após release permanece idempotente.
   * **Fase 2 (Commit / Rollback)**: Com a decisão registrada, efetiva os assentos e grava a reserva no WAL. Se alguma preparação falhar antes do lock, registra `ABORT` antes de liberar os recursos e envia a decisão a todos os participantes, inclusive àqueles cujo prepare expirou ou teve resposta perdida. Notificações de commit/abort para peers indisponíveis são persistidas no WAL e repetidas após o retorno do peer ou a recuperação do coordenador.
   * **Certificado de consenso**: Cada membro assina seu voto para o hash do bloco; a maioria do consórcio configurado é verificada localmente antes de aceitar o commit e também ao carregar/sincronizar a cadeia. Cada nó persiste seu voto por altura para não votar em dois hashes concorrentes.
   * **Cancelamento da reserva**: O servidor calcula o prazo pelo horário de partida do primeiro trecho. Os assentos entram em prepare nos participantes, e só são liberados depois que o cancelamento financeiro está confirmado na blockchain; o resultado e as tentativas pendentes são recuperados do WAL.

3. **Exclusão Mútua & Precedência (`CaronaService.java`)**:
   * Controle estrito de concorrência local por travas (`ReentrantLock` / `synchronized`) no nó dono do trecho. A ordenação de chegada no nó validador desempata disputas simultâneas em relógios desincronizados.

4. **Prevenção de Deadlocks Distribuídos**:
   * Ordenação determinística na requisição de recursos e uso de *timeouts* curtos de conexão HTTP em `ClienteConsorcio.java`.

5. **Tolerância a Falhas & Monitoramento (`MonitorPeers.java`)**:
   * *Heartbeat* periódico entre instâncias para detectar nós *down* e desviar rotas indisponíveis.
   * Nós com monitor ativo verificam periodicamente cadeias válidas dos peers e podem recuperar blocos confirmados após retornar.
   * Em três membros, dois votos confirmam um bloco e um voto não basta. Propostas sem quórum ou concorrentes podem, entretanto, deixar votos persistidos que bloqueiam novas propostas naquela altura mesmo após o retorno dos nós. Sincronizar uma cadeia confirmada não resolve todos esses casos; não apague votos do WAL para contornar o problema.

6. **Persistência e Recuperação via WAL (`Wal.java`)**:
   * Registro sequencial em disco (`wal.log`) das decisões, participantes e tentativas pendentes. No *startup*, o servidor reconstrói o estado das transações e retoma as notificações ainda não confirmadas, preservando a decisão terminal de commit ou abort.

7. **Validação Financeira e Integridade da Blockchain (`ValidarEstado.java` & `Blockchain.java`)**:
   * A emissão é simulada e sem lastro: uma única emissão inicial de 1.000 créditos por chave pública de carteira, assinada pela empresa; depósitos adicionais estão desabilitados. A regra não impede uma pessoa de criar várias carteiras.
   * Sem quórum, o cadastro permanece e o crédito fica pendente. O servidor tenta emiti-lo novamente, mas a limitação de consenso acima pode impedir a confirmação mesmo após o retorno dos nós.
   * Emissões iniciais antigas reconhecidas são preservadas, assim como depósitos legados anteriores à ativação da nova política. Todos os nós devem ser atualizados conjuntamente: versões anteriores não impõem a política.
   * O bloqueio verifica saldo, unicidade do itinerário, assinatura e divisão; o release exige autorização do passageiro e repassa exatamente os valores bloqueados; o cancelamento exige autorização e calcula o rateio pelo horário de partida: antes dele, 100% de estorno; a partir dele, 70% ao passageiro e 30% aos motoristas.
   * Nas novas reservas, passageiro e empresa de cadastro autorizam a empresa recebedora e o rateio por empresa dos motoristas. O release registra, no mesmo bloco, lançamentos do escrow para a empresa e da empresa para todos os motoristas; o cancelamento inclui também eventual estorno ao passageiro. Os efeitos são aplicados atomicamente, sem saldo intermediário disponível na empresa.
   * A conciliação mensal agrupa os repasses confirmados por empresa recebedora e empresa dos motoristas, detalha itinerários, cancelamentos, estornos e lançamentos, e informa hashes/alturas dos blocos. O mês usa o horário de confirmação do bloco em UTC. Consulte pelo botão **Conciliar mês** no painel do cliente ou pela ação TCP `CONCILIAR_MES` com `data` no formato `AAAA-MM`. Compare relatórios de nós sincronizados para verificar que usam o mesmo `hashCadeia`.
   * O horário do bloco é informado pelo nó proponente e não é uma fonte de tempo confiável independente; a atribuição ao mês pode ser incorreta se seu relógio estiver errado ou for manipulado. Os saldos e preços ainda usam `double`, portanto permanece necessária uma migração para unidades monetárias exatas.
   * Conforme o modelo escolhido, a empresa do passageiro paga diretamente os motoristas: a conciliação é informativa e não cria uma segunda dívida ou liquidação em tokens entre empresas. A associação de um motorista à empresa é aquela autorizada na reserva, não uma prova independente de cadastro na empresa do motorista.
   * Reservas antigas sem rateio por empresa continuam verificáveis e podem ser concluídas/canceladas segundo suas regras anteriores. Seus movimentos aparecem com `semRateio: true`, e o relatório com `completo: false`: não é possível determinar os totais por empresa desses registros.
   * Ledgers antigos continuam verificáveis, mas novas propostas de reserva precisam da autorização da empresa e do rateio por empresa. Atualize todos os nós e clientes em conjunto; versões anteriores não impõem essas regras em propostas ou assinaturas.
   * Novas reservas também exigem os IDs dos trechos e um hash do login com o nonce na autorização assinada. Esse hash não garante sigilo do login contra adivinhação. Reservas antigas já confirmadas e o histórico são preservados; prepares antigos ainda pendentes, sem essa prova assinada, ficam bloqueados e exigem tratamento operacional, sem confirmação automática. Atualize simultaneamente todos os servidores e clientes: nós antigos não aplicam esta proteção.
   * A autenticação interservidores ainda usa token compartilhado; protegê-lo e substituir o valor de desenvolvimento continua necessário. A validação do commit não impede solicitações de prepare abusivas por quem possui o token.
   * A consulta de commit usa a cadeia local, sincronizando quando o lock não está nela. Um nó isolado pode desconhecer um cancelamento confirmado em outra parte da rede; a expiração do prepare também não é uma prova distribuída de ausência de decisão. A coordenação entre expiração, cancelamento e commit ainda precisa ser fortalecida para garantir atomicidade sob partições e concorrência.
   * Blocos são gravados em arquivo temporário, sincronizados e substituídos atomicamente antes da confirmação em memória. Em caso de erro de persistência, o nó interrompe novas confirmações e deve ser reiniciado após a investigação; a operação pode ter resultado incerto caso a falha ocorra após a substituição do arquivo.
   * A cadeia inteira é revalidada desde o gênesis: índices, hashes, encadeamento, assinaturas, identificadores únicos e regras financeiras. Ledgers inválidos ficam preservados para diagnóstico, não aceitam novos blocos e só são substituídos após sincronização com uma cadeia válida.
   * Os testes cobrem assinatura/hash alterados, blocos com índice ou elo inválido, transações financeiramente inválidas e recuperação de ledger adulterado.

---

# 🌐 Especificação da API REST do Consórcio (VaiJunto 2.0)

A API REST do **VaiJunto 2.0** permite a comunicação inter-servidores (*peer-to-peer*) entre as empresas do consórcio. Ela é utilizada para a descoberta distribuída de itinerários, sincronização de dados e execução do protocolo transacional **Two-Phase Commit (2PC)**.

---

## 🛠️ Informações Gerais

- **Prefixo Base:** `/api/v1`
- **Formato de Dados:** JSON (`application/json; charset=utf-8`)
- **Autenticação Inter-Servidores:** As rotas transacionais exigem o cabeçalho HTTP de segurança:
  - `X-Consorcio-Token: <seu_token_de_consorcio>`
- **Porta HTTP Padrão:** Configurável por nó (ex.: `7070`, `7071`, `7072`).

---

## 📋 Resumo dos Endpoints

| Método | Endpoint | Descrição | Papel no Consórcio / 2PC | Status Codes |
| :---: | :--- | :--- | :--- | :--- |
| **`GET`** | `/api/v1/saude` | Health-check e identificação do nó | Monitoramento ativo (*Heartbeat*) | `200`, `405` |
| **`GET`** | `/api/v1/trechos` | Consulta trechos com vagas em uma data | Descoberta distribuída em Grafo P2P | `200`, `400`, `405` |
| **`POST`** | `/api/v1/tx/{txId}/prepare` | **Fase 1 do 2PC**: Reserva temporária de assentos | Voto *Prepare* com retenção por TTL | `200`, `400`, `401`, `409` |
| **`POST`** | `/api/v1/tx/{txId}/commit` | **Fase 2 do 2PC**: Efetiva a reserva temporária | *Global Commit* (Efetivação atômica) | `200`, `401`, `409` |
| **`POST`** | `/api/v1/tx/{txId}/abort` | **Fase 2 do 2PC**: Cancela o bloqueio e libera vagas | *Global Abort* (Desfazimento) | `200`, `401`, `409` |

---

## 📖 Detalhamento das Rotas

### 1. Verificação de Saúde (*Heartbeat*)
Verifica a disponibilidade do servidor participante. Utilizado continuamente pelo componente `MonitorPeers`.

- **Endpoint:** `GET /api/v1/saude`
- **Cabeçalhos:** Nenhum obrigatório.
- **Resposta de Sucesso (`200 OK`):**
  ```json
  {
    "empresaId": "EMPRESA_A",
    "status": "OK"
  }
  ```

---

### 2. Consulta de Trechos Locais
Retorna a lista de trechos de caronas que possuem vagas disponíveis na data solicitada, permitindo a montagem do Grafo P2P em tempo real.

- **Endpoint:** `GET /api/v1/trechos?data={data}`
- **Parâmetro de Query:** `data` (obrigatório, formato `YYYY-MM-DD`).
- **Resposta de Sucesso (`200 OK`):**
  ```json
  {
    "empresaId": "EMPRESA_A",
    "data": "2026-11-04",
    "trechos": [
      {
        "caronaId": "550e8400-e29b-41d4-a716-446655440000",
        "trechoId": "550e8400-e29b-41d4-a716-446655440000_VALENTINE_RHODES",
        "empresaId": "EMPRESA_A",
        "origem": "VALENTINE",
        "destino": "RHODES",
        "data": "2026-11-04",
        "preco": 25.0,
        "vagas": 2
      }
    ]
  }
  ```
- **Resposta de Erro (`400 Bad Request`):**
  ```json
  {
    "erro": "Parâmetro obrigatório: data"
  }
  ```

---

### 3. Fase 1 do 2PC: Solicitação de Preparação (*Prepare*)
Solicita a retenção temporária de assentos para uma transação distribuída (`txId`). O nó valida a disponibilidade e decrementa atomicamente as vagas, mantendo um bloqueio temporário (*Hold*) com um tempo limite (*TTL*).

- **Endpoint:** `POST /api/v1/tx/{txId}/prepare`
- **Cabeçalho:** `X-Consorcio-Token: <token>`
- **Corpo da Requisição (JSON):**
  ```json
  {
    "login": "passageiro_123",
    "ttlMs": 10000,
    "trechos": [
      {
        "caronaId": "550e8400-e29b-41d4-a716-446655440000",
        "origem": "VALENTINE",
        "destino": "RHODES"
      }
    ]
  }
  ```
- **Resposta de Sucesso, VOTO_COMMIT (`200 OK`):**
  ```json
  {
    "txId": "7a3b8c9d-1234-5678-90ab-cdef12345678",
    "sucesso": true,
    "estado": "PREPARADA",
    "empresaId": "EMPRESA_A"
  }
  ```
- **Resposta de Conflito, VOTO_ABORT (`409 Conflict`):**
  ```json
  {
    "txId": "7a3b8c9d-1234-5678-90ab-cdef12345678",
    "sucesso": false,
    "estado": "ABORT",
    "empresaId": "EMPRESA_A"
  }
  ```

---

### 4. Fase 2 do 2PC: Confirmação Global (*Commit*)
Efetiva definitivamente a reserva do assento previamente bloqueado no estado `PREPARADA`.
Retorna `409` sem gravar uma nova decisão de commit se faltar escrow certificado compatível com o prepare, se o ledger não puder ser validado ou se a reserva tiver sido cancelada.

- **Endpoint:** `POST /api/v1/tx/{txId}/commit`
- **Cabeçalho:** `X-Consorcio-Token: <token>`
- **Corpo da Requisição:** `{}` (JSON vazio).
- **Resposta de Sucesso (`200 OK`):**
  ```json
  {
    "txId": "7a3b8c9d-1234-5678-90ab-cdef12345678",
    "sucesso": true,
    "estado": "COMMIT",
    "empresaId": "EMPRESA_A"
  }
  ```

---

### 5. Fase 2 do 2PC: Cancelamento Global (*Abort / Rollback*)
Cancela a retenção temporária do assento em caso de desistência ou recusa de algum participante, devolvendo a vaga à carona.

- **Endpoint:** `POST /api/v1/tx/{txId}/abort`
- **Cabeçalho:** `X-Consorcio-Token: <token>`
- **Corpo da Requisição:** `{}` (JSON vazio).
- **Resposta de Sucesso (`200 OK`):**
  ```json
  {
    "txId": "7a3b8c9d-1234-5678-90ab-cdef12345678",
    "sucesso": true,
    "estado": "ABORT",
    "empresaId": "EMPRESA_A"
  }
  ```

---

### 6. Reservas distribuídas
Reservas e cancelamentos são processados somente pelo fluxo de transação distribuída e pelo ledger. Os endpoints diretos `/api/v1/reservas` e `/api/v1/reservas/cancelar` foram removidos para impedir personificação de passageiros e cancelamentos fora do fluxo financeiro.

As operações sensíveis são assinadas pela carteira local do passageiro. A assinatura de reserva cobre o rateio dos pagamentos e o horário previsto de partida. Somente o passageiro pode declarar a conclusão e autorizar o release após esse horário; esse critério não comprova chegada física.

---

## 🚦 Códigos de Status HTTP

| Código | Nome | Significado |
| :---: | :--- | :--- |
| **`200`** | `OK` | Requisição processada com sucesso. |
| **`400`** | `Bad Request` | Parâmetros obrigatórios ausentes ou payload JSON malformatado. |
| **`401`** | `Unauthorized` | Token de consórcio (`X-Consorcio-Token`) ausente ou incorreto. |
| **`404`** | `Not Found` | Rota desconhecida ou recurso não encontrado. |
| **`405`** | `Method Not Allowed` | Método HTTP incorreto utilizado na requisição (ex.: usar `POST` em rota `GET`). |
| **`409`** | `Conflict` | Conflito transacional (vagas insuficientes ou erro durante a fase de *prepare*). |

---

## 📂 Estrutura do Repositório

```text
VaiJunto-2/
├── vaijunto-client/                   # Módulo Cliente
│   ├── Dockerfile
│   ├── rodar-simulador.sh             # Script para iniciar simulação de carga
│   └── src/main/java/
│       ├── client/                    # Socket TCP e VaiJuntoClient
│       ├── com/vaijunto/ui/           # Telas JavaFX (Login, Passageiro, Motorista)
│       └── simulador/                 # SimuladorPassageiros (Headless multi-thread)
├── vaijunto-server/                   # Módulo Servidor
│   ├── Dockerfile
│   ├── docker-compose.lab.yml         # Compose para ambiente de testes de laboratório
│   ├── docker-compose.prod.yml        # Compose para ambiente distribuído em produção
│   ├── rodar-consorcio-docker.sh      # Subida automatizada de instâncias Docker
│   ├── rodar-consorcio-local.sh       # Subida de instâncias Java locais para debug
│   └── src/main/java/
│       ├── api/                       # Endpoints Spark/Javalin e Cliente HTTP REST
│       ├── config/                    # Parâmetros e variáveis de ambiente (Config.java)
│       ├── controller/                # Regras de Negócio, 2PC e Locks
│       ├── model/                     # Grafo, Carona, Itinerario, Trecho
│       ├── server/                    # Listener Sockets TCP e ClientHandler
│       └── wal/                       # Eventos, gravador e leitor de Log (WAL)
└── README.md

```

---

## 🛠️ Pré-requisitos

* **Java JDK 21** ou superior
* **Apache Maven 3.8+**
* **Docker & Docker Compose** (opcional, para execução isolada em contêineres)

---

## ⚡ Como Executar

### 1. Execução Local (Modo Desenvolvimento)

Para iniciar os servidores localmente sem Docker (cada um em uma porta diferente):

```bash
cd vaijunto-server
chmod +x rodar-consorcio-local.sh
./rodar-consorcio-local.sh

```

Em seguida, para rodar a aplicação gráfica de um cliente:

```bash
cd vaijunto-client
mvn compile exec:java -Dexec.mainClass="com.vaijunto.App"

```

### 2. Execução via Docker (Modo Consórcio / Emulação do Barema)

Para compilar e subir o ambiente do consórcio com empresas rodando em contêineres isolados:

```bash
cd vaijunto-server
chmod +x rodar-consorcio-docker.sh
./rodar-consorcio-docker.sh

```

Ou diretamente via Docker Compose:

```bash
cd vaijunto-server
./provision-consorcio-keys.sh data-lab
docker-compose -f docker-compose.lab.yml up --build

```

O provisionamento cria uma chave aleatória por empresa e o roster público compartilhado; as chaves privadas ficam nos diretórios persistentes de dados, com permissão restrita. Não copie nem versione `company-private.pk8`. As carteiras de usuários são geradas no cliente e armazenadas cifradas localmente em `~/.vaijunto/wallets`; o servidor recebe somente a chave pública. Para produção, execute `./provision-consorcio-keys.sh data` antes de subir o Compose e proteja os diretórios `data/`.

O estado anterior foi preservado em `archive/legacy-state-2026-12-07/`. O ambiente `data-lab/` atual usa chaves novas e inicia um ledger vazio; não copie WALs antigos para ele, pois cadastros legados não contêm a chave pública da carteira.

---

## 🧪 Testes Automatizados e Simulador de Carga

### Testes Unitários e de Concorrência (JUnit)

No módulo `vaijunto-server`, os testes automatizados cobrem cenários de corrida e falha distribuída:

```bash
cd vaijunto-server
mvn test

```

* **`ConcorrenciaTest.java`**: Simula múltiplas conexões paralelas disputando cadastros e assentos locais.
* **`ConsorcioTransacaoTest.java`**: Valida a atomicidade do protocolo 2PC e retentativas em caso de ausência de resposta REST.

### Simulador Autônomo de Passageiros (Headless)

Para disparar carga em massa simulando usuários simultâneos no consórcio:

```bash
cd vaijunto-client
chmod +x rodar-simulador.sh
./rodar-simulador.sh

```

---

## 🧪 Injeção de Falhas e Demonstração do WAL

Para verificar a tolerância a falhas exigida na apresentação do projeto:

1. **Simular a Queda de uma Empresa**:
```bash
docker stop vaijunto-server-2

```

   * *Comportamento observado*: O `MonitorPeers` dos outros servidores detectará o erro. As buscas de itinerário continuarão funcionando desviando dos trechos da Empresa 2. Se uma transação 2PC falhar antes do `ESCROW_LOCK`, o coordenador registra o abort e libera os recursos locais; a notificação ao peer indisponível fica pendente e é repetida quando ele retornar.

2. **Recuperação e Consistência (WAL)**:
```bash
docker start vaijunto-server-2

```

   * *Comportamento observado*: O nó lê o arquivo `wal.log` no boot, reconstitui prepares e decisões e retoma as tentativas de notificação pendentes. Um prepare atrasado é recusado se o nó já registrou o abort, e uma decisão de commit nunca é revertida.

---
