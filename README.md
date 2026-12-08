# VaiJunto — caronas compartilhadas com blockchain

O VaiJunto é um protótipo acadêmico de compartilhamento de caronas entre empresas. Um passageiro pode pesquisar itinerários com trechos de empresas diferentes, reservar vagas e pagar usando créditos simulados. Cada empresa mantém seu servidor e uma cópia do ledger do consórcio.

Este README descreve o código atual seguindo os 11 itens do barema. O projeto é uma **demonstração**, não uma solução financeira ou de segurança pronta para produção. Onde o barema solicita uma capacidade não totalmente implementada, a limitação é indicada explicitamente.

## Tecnologias e requisitos

- **Java 21**, Maven e JavaFX 21 para o cliente gráfico.
- **Java 21**, Maven e Gson para os servidores e o protocolo JSON.
- **Docker e Docker Compose** para executar os três servidores em contêineres na mesma máquina.
- **OpenSSL** e `base64` para provisionar as chaves das empresas; os scripts fornecidos são voltados a Linux.
- Ambiente gráfico para abrir o cliente JavaFX e portas TCP/HTTP livres.
- Rede entre as máquinas, caso os servidores sejam distribuídos pelo laboratório. Nesse caso, cada máquina precisa alcançar os endereços e as portas HTTP dos outros nós.

Os créditos são apenas uma simulação: não há moeda real nem integração com instituição financeira.

## Estrutura do repositório

```text
.
├── vaijunto-client/
│   ├── pom.xml
│   ├── rodar-simulador.sh            # simulador de passageiros, não é a interface gráfica
│   └── src/main/java/
│       ├── client/                   # conexão TCP e carteira local
│       ├── com/vaijunto/ui/          # telas JavaFX
│       ├── model/ e network/         # modelos e mensagens do cliente
│       ├── sessao/ e util/           # sessão e tarefas assíncronas
│       └── simulador/                # geração de carga
└── vaijunto-server/
    ├── pom.xml, Dockerfile e docker-compose.lab.yml
    ├── provision-consorcio-keys.sh   # identidades das empresas
    ├── rodar-consorcio-docker.sh     # três nós Docker na mesma máquina
    ├── rodar-consorcio-local.sh      # três processos Java locais
    ├── src/main/java/
    │   ├── api/                      # comunicação HTTP entre empresas
    │   ├── blockchain/               # blocos, consenso, estado e conciliação
    │   ├── config/ e crypto/         # configuração e criptografia
    │   ├── controller/ e model/      # regras de negócio, grafo e reservas
    │   ├── network/ e server/        # mensagens e atendimento TCP
    │   └── wal/                      # registro e recuperação de eventos locais
    └── src/test/java/                # testes do servidor
```

O repositório tem dois projetos Maven independentes; não há `pom.xml` na raiz. Os diretórios `target/`, dados do laboratório e carteiras são gerados durante a execução.

## Execução local

### 1. Iniciar os servidores com Docker

Na raiz do repositório:

```bash
cd vaijunto-server
./rodar-consorcio-docker.sh
```

O script provisiona as chaves em `data-lab/`, constrói a imagem e inicia os três contêineres. O provisionamento preserva chaves privadas existentes e falha caso encontre uma identidade inconsistente. **Não apague nem substitua as chaves e dados existentes sem um backup:** eles identificam os nós e seus históricos.

Confira os serviços:

```bash
docker compose -f docker-compose.lab.yml ps
curl http://localhost:7070/api/v1/saude
curl http://localhost:7071/api/v1/saude
curl http://localhost:7072/api/v1/saude
```

| Empresa | Cliente TCP | API HTTP entre nós |
|---|---:|---:|
| A | 8080 | 7070 |
| B | 8081 | 7071 |
| C | 8082 | 7072 |

Para acompanhar mensagens de um nó:

```bash
docker compose -f docker-compose.lab.yml logs -f empresa-b
```

Para parar os serviços sem apagar seus dados:

```bash
docker compose -f docker-compose.lab.yml stop
```

### Alternativa: servidores sem Docker

Com Java, Maven e OpenSSL instalados:

```bash
cd vaijunto-server
mvn package -DskipTests
./provision-consorcio-keys.sh data
./rodar-consorcio-local.sh
```

O último comando mantém os processos no terminal e informa seus PIDs; os logs são gravados em `/tmp/vaijunto_empresa_a.log`, `/tmp/vaijunto_empresa_b.log` e `/tmp/vaijunto_empresa_c.log`. Os dados dessa alternativa ficam em `vaijunto-server/data/`, separados dos dados Docker em `data-lab/`. Não inicie simultaneamente as duas alternativas nas mesmas portas.

### 2. Abrir o cliente gráfico

Em outro terminal, a partir da raiz do repositório:

```bash
cd vaijunto-client
mvn javafx:run
```

Por padrão o cliente conecta à empresa A em `127.0.0.1:8080`. Para abrir outro cliente conectado à empresa B:

```bash
cd vaijunto-client
VAIJUNTO_SERVER_PORT=8081 mvn javafx:run
```

Para a empresa C, use a porta `8082`. Se o servidor estiver em outra máquina, a partir de `vaijunto-client/`, informe também `VAIJUNTO_SERVER_HOST` com o endereço acessível:

```bash
VAIJUNTO_SERVER_HOST=192.0.2.10 VAIJUNTO_SERVER_PORT=8081 mvn javafx:run
```

O IP acima é apenas um exemplo e deve ser substituído pelo endereço real. O cliente deve ser iniciado dentro de `vaijunto-client/`.

### 3. Roteiro básico de uso

1. Com os nós disponíveis, abra clientes para as empresas desejadas. Cadastre e entre com um motorista na empresa que oferecerá a carona; cadastre outro usuário como passageiro na empresa de origem dele.
2. No painel do motorista, informe data, hora, vagas, cidades e preço de cada trecho; publique a carona.
3. No painel do passageiro, pesquise origem, destino e data. A busca apresenta os trechos, motoristas, notas e ocorrências disponíveis. Selecione e reserve um itinerário.
4. No painel do motorista, atualize **Minhas caronas**, selecione a carona e consulte os passageiros. O próprio motorista não pode reservar um itinerário que inclua uma carona oferecida por sua carteira.
5. Na aba **Carteira e ledger**, consulte saldo e histórico. Para demonstrar a liberação do pagamento, declare a conclusão usando o ID da reserva depois do horário de partida. Para uma avaliação, selecione o motorista, informe o ID e registre a nota após o itinerário ter sido finalizado ou cancelado.
6. Para a conciliação, informe um mês como `2026-12` e clique em **Conciliar mês**. O relatório considera a data de confirmação dos pagamentos e cancelamentos em UTC; ele é uma consulta e não movimenta saldos.

Cadastros e sessões são locais a cada empresa. Para usar a mesma identidade em outra empresa, é necessário cadastrar nela o mesmo usuário com a **mesma carteira local**; o cliente tenta reutilizar a carteira associada ao login e à senha no dispositivo. A transferência segura dessa carteira entre dispositivos não é automatizada.

## Barema

### 1. Arquitetura e plataforma

O consórcio de exemplo tem três nós: `EMPRESA_A`, `EMPRESA_B` e `EMPRESA_C`. Cada empresa opera seu servidor, que atende clientes por TCP e conversa com os demais servidores por HTTP/JSON. Cada nó guarda seus próprios usuários, caronas, reservas e WAL; também mantém uma cópia local do ledger de transações do consórcio.

```text
Cliente JavaFX ── TCP ──> Empresa A ── HTTP ──> Empresa B
                              │                     │
                              └──── HTTP ────> Empresa C
                         ledger + WAL       ledger + WAL
```

O ledger, os blocos e o consenso foram implementados no próprio projeto, sem framework externo de blockchain. Essa escolha facilita a demonstração dos mecanismos estudados. A rede é **permissionada**: os participantes e suas chaves públicas constam de um roster provisionado; o exemplo usa também um token compartilhado nas rotas internas protegidas.

### 2. Consenso e disponibilidade

Ao propor uma transação, o nó valida a operação, cria um bloco com o hash do bloco anterior e coleta votos assinados dos participantes. Um certificado com **maioria estrita** dos membros do roster é necessário para confirmar o bloco; o proponente o persiste e envia o commit aos peers. Cada nó registra seu voto por altura no WAL e valida o certificado antes de aceitar o bloco.

Com três membros, o quórum é de **2 votos**: em condições normais, um nó pode estar indisponível e os outros dois ainda podem confirmar blocos. Com apenas um nó, não há quórum. Operações envolvendo vagas de uma empresa indisponível também podem falhar mesmo quando os demais nós têm quórum.

O monitor verifica os peers e, quando possível, um nó atrasado busca uma cadeia válida mais longa e retoma notificações pendentes. **Limitação:** propostas concorrentes ou sem quórum podem deixar votos persistidos que impedem novas propostas na mesma altura; o código não garante recuperação automática de todos os bloqueios. Não se trata de um protocolo BFT completo.

### 3. Imutabilidade e adulteração

Cada bloco contém o hash do anterior, o hash do próprio conteúdo, a assinatura da empresa proponente e votos assinados de quórum. Na validação da cadeia, os nós também verificam assinaturas e regras das transações. Alterar um registro confirmado sem atualizar essas provas invalida a cadeia; recalcular somente os hashes não produz assinaturas e votos válidos.

Ao iniciar com um `ledger.json` inválido, o nó registra um alerta, não trata o arquivo como uma cadeia confiável e tenta sincronizar uma cadeia válida dos peers. Cadeias recebidas que não passem na validação são rejeitadas. O [roteiro de adulteração](#adulteração-controlada-de-um-ledger) mostra como observar esse comportamento.

Isso é detecção e rejeição de adulterações segundo as verificações implementadas, não uma garantia absoluta contra comprometimento de chaves ou de uma maioria dos membros.

### 4. Moeda digital e gasto duplo

O ledger usa um **modelo de saldos por chave pública**, reconstruído a partir das transações confirmadas. Uma empresa autorizada propõe a emissão inicial simulada de **1.000 créditos por carteira**, sujeita ao consenso; a mesma chave não recebe novamente esse crédito. Depósitos adicionais solicitados pelo cliente estão desabilitados. Se a emissão não obtiver quórum, pode ficar pendente para nova tentativa.

O estado distingue saldo disponível e valores bloqueados ou preparados em escrow. Antes de aprovar um novo bloqueio, os nós verificam a assinatura, o saldo disponível, os valores já preparados, o ID da transação e as regras do ledger. Assim, tentativas concorrentes não devem comprometer os mesmos créditos duas vezes.

### 5. Pagamento do itinerário

O servidor do passageiro coordena a reserva em duas fases:

1. Ordena e agrupa os trechos por empresa; cada empresa participante prepara temporariamente as suas vagas.
2. Prepara o saldo e propõe um `ESCROW_LOCK` com o valor, o horário e o rateio autorizados pelo passageiro. Após a confirmação por quórum, envia o commit aos participantes; eles conferem o prepare e o escrow certificado antes de confirmar a reserva.
3. Se a preparação falhar antes da decisão financeira, o coordenador tenta abortar e liberar os recursos preparados. Decisões e retentativas pendentes são registradas para recuperação.

O valor de cada trecho compõe a parcela de seu motorista. Depois do horário de partida, o passageiro declara a conclusão, e um `ESCROW_RELEASE` confirmado distribui as parcelas às carteiras correspondentes. A divisão também registra as empresas envolvidas para conciliação.

**Limitações:** a conclusão é uma declaração do passageiro após o horário, não uma prova independente de que a viagem ocorreu. Falhas e partições podem deixar uma decisão ou notificação pendente; o protocolo implementado não garante disponibilidade nem resolução imediata em todos os cenários.

### 6. Regras de cancelamento

O horário da primeira partida integra a autorização da reserva e o escrow. A rede valida o rateio do cancelamento usando o timestamp da transação:

- **Antes da partida:** devolução de 100% ao passageiro.
- **Na partida ou depois:** devolução de 70% ao passageiro e repasse dos 30% restantes aos motoristas, proporcionalmente às parcelas dos trechos.

O cancelamento prepara os participantes, propõe a transação financeira e confirma a liberação das vagas após a decisão. A aplicação usa o relógio do servidor para gerar o timestamp, portanto a demonstração depende de relógios corretamente ajustados. Uma falha de consenso pode deixar o resultado temporariamente indeterminado.

### 7. Reputação

Avaliações e ocorrências são transações associadas à chave pública do usuário avaliado ou denunciado. A nota vai de 1 a 5; a avaliação exige um itinerário finalizado ou cancelado e não permite avaliação repetida pelo mesmo autor ao mesmo alvo no mesmo itinerário. A nota inicial exibida é 5,0 quando ainda não há avaliações.

Uma ocorrência registra uma descrição e o ID de um itinerário ativo ou finalizado. Na busca, o cliente mostra a nota e as descrições das ocorrências dos motoristas; os IDs longos são omitidos da apresentação. O ledger continua guardando o histórico.

**Limitações:** ausência no embarque e cancelamento tardio não geram automaticamente uma ocorrência de reputação; podem ser descritos em uma ocorrência registrada manualmente. A validação atual não comprova de forma completa que quem registrou a ocorrência ou avaliação participou da viagem. A ocorrência é um relato, não uma confirmação independente dos fatos.

A reputação e o saldo seguem a **chave pública**, não o nome da empresa. Para conservá-los ao cadastrar-se em outra empresa, o usuário precisa usar a mesma carteira; o histórico não é transferido automaticamente para uma chave nova.

### 8. Identidade e assinatura

No cadastro, o cliente gera um par de chaves EC para a carteira. A chave privada do usuário fica no dispositivo em `~/.vaijunto/wallets/`, protegida por senha com PBKDF2 e AES-GCM; o servidor recebe a chave pública. O cliente assina as operações protegidas, e o servidor verifica a assinatura contra a chave cadastrada e a sessão. A autorização da reserva vincula, entre outros dados, os trechos, o rateio e o identificador da operação.

As empresas também possuem chaves de assinatura individuais e um roster comum de chaves públicas, usados para blocos e votos. A validação dessas assinaturas e do saldo procura impedir operações assinadas como outra carteira.

**Limitações:** proteger a senha, o dispositivo e as chaves continua sendo responsabilidade dos participantes. O transporte de demonstração usa TCP/HTTP sem TLS; não exponha o ambiente de laboratório a redes não confiáveis. A troca de empresa e a recuperação de carteiras não têm fluxo automatizado de portabilidade.

### 9. Auditoria

Cada nó mantém uma cópia do ledger que recebeu e validou. Na aba **Carteira e ledger**, informe o ID completo do itinerário ou uma chave pública e use **Consultar histórico do ledger**. O filtro retorna transações nas quais o valor corresponde ao itinerário, remetente, destinatário ou empresa recebedora. Um nó sincronizado pode responder mesmo que a empresa originalmente envolvida esteja fora do ar.

A **conciliação mensal** resume pagamentos e cancelamentos por mês UTC, incluindo estornos e repasses entre empresas; uma transação antiga sem dados de rateio pode tornar o relatório incompleto. O relatório não executa transferências.

O histórico auditado é o que foi registrado no ledger daquela cópia. Cadastros, ofertas e eventos locais do WAL não constituem automaticamente um histórico público completo, e um nó isolado pode estar desatualizado.

### 10. Testes

Execute os testes dos dois módulos a partir da raiz:

```bash
mvn -f vaijunto-server/pom.xml test
mvn -f vaijunto-client/pom.xml test
```

Os principais testes do servidor são:

- `BlockchainValidacaoTest`: assinaturas, gasto duplo, saldo, emissão, regras de cancelamento, certificados e rejeição de cadeia adulterada.
- `EscrowPreparacaoTest`: preparação e liberação de saldo e emissão autorizada.
- `ConsorcioTransacaoTest`: reserva e último assento entre empresas, pagamento e conciliação, falha e retorno de nó, cancelamento e recuperação.
- `ConcorrenciaTest`: operações simultâneas e comunicação TCP.
- `EmpresaKeyStoreTest`: carregamento das chaves e roster.

O cliente também possui testes para carteira, autorização da reserva e formatação dos resultados. Esses testes não substituem a execução visual da interface nem comprovam todos os cenários de rede e falhas.

### 11. Emulação em Docker e computadores distintos

O `docker-compose.lab.yml` inicia os três nós **na mesma máquina**, com volumes separados e nomes Docker usados na comunicação interna. Isso permite demonstrar o consórcio localmente, mas **não demonstra por si só a execução em computadores distintos**.

Para um laboratório com uma empresa por máquina, é necessário adaptar a implantação:

1. Garanta comunicação IP entre as máquinas e libere as portas TCP de cliente e HTTP de peer indicadas na tabela. Use uma rede de laboratório confiável.
2. Provisione uma única vez as três identidades e o mesmo roster com `./provision-consorcio-keys.sh data-lab`. Distribua de forma segura para cada máquina somente o diretório da própria empresa, incluindo sua chave privada, sua chave pública e o roster completo. Preserve a permissão `0600` da chave privada. Não gere três rosters independentes nem divulgue as chaves privadas.
3. Construa a imagem em cada máquina com `docker build -t vaijunto-server-lab .`, executado em `vaijunto-server/`. Configure um contêiner por máquina com `EMPRESA_ID`, `PORTA_TCP`, `PORTA_HTTP`, `DATA_DIR=/data`, o mesmo `CONSORCIO_TOKEN` e `PEERS` apontando para os **IPs reais** dos outros computadores, não para `empresa-a`, `empresa-b` ou `empresa-c`.
4. Monte o diretório da identidade de cada empresa em `/data`. Em Linux, uma alternativa é usar `docker run --network host` com as variáveis e o volume apropriados. Confirme os três endpoints `/api/v1/saude`, a conectividade entre nós e a sincronização antes da apresentação.

Por exemplo, na máquina da empresa B, após configurar os endereços reais e posicionar `data-lab/empresa_b`:

```bash
docker run -d --name vaijunto-empresa-b --network host \
  -e EMPRESA_ID=EMPRESA_B -e PORTA_TCP=8081 -e PORTA_HTTP=7071 \
  -e DATA_DIR=/data -e CONSORCIO_TOKEN=vaijunto-local-token \
  -e 'PEERS=EMPRESA_A=http://IP_DA_MAQUINA_A:7070,EMPRESA_C=http://IP_DA_MAQUINA_C:7072' \
  -v "$PWD/data-lab/empresa_b:/data" vaijunto-server-lab
```

Substitua `IP_DA_MAQUINA_A` e `IP_DA_MAQUINA_C`; adapte o comando para A e C com suas portas, diretórios e peers. O exemplo de token é apenas para laboratório. A configuração em computadores distintos precisa ser montada e verificada no ambiente real; ela não é provisionada automaticamente pelo Compose local.

#### Demonstração de falha e retorno

No ambiente Compose local, a partir de `vaijunto-server/`:

```bash
docker compose -f docker-compose.lab.yml stop empresa-b
docker compose -f docker-compose.lab.yml logs --tail=50 empresa-a empresa-c
docker compose -f docker-compose.lab.yml start empresa-b
docker compose -f docker-compose.lab.yml logs -f empresa-b
```

Com B parado, tente uma operação que não precise de vagas de B e observe os votos de A e C. Após o retorno, acompanhe o monitor e a sincronização. A recuperação pode não resolver todos os bloqueios de votos descritos no item 2; apresente o resultado observado, sem assumir sucesso automático.

#### Adulteração controlada de um ledger

Faça este experimento **somente com dados de demonstração e backup**. Antes de começar, gere ao menos uma transação confirmada para que exista um bloco além do gênesis.

1. Pare apenas B: `docker compose -f docker-compose.lab.yml stop empresa-b`.
2. Faça uma cópia de segurança de `data-lab/empresa_b/ledger.json`. Confirme que pode restaurá-la e que tem permissão para editar o arquivo.
3. No arquivo original de B, altere manualmente um caractere de `hashAtual` de um bloco com índice maior que zero, mantendo o JSON válido. Não altere o WAL, as chaves ou os arquivos de A e C.
4. Inicie B com `docker compose -f docker-compose.lab.yml start empresa-b` e acompanhe `docker compose -f docker-compose.lab.yml logs -f empresa-b`. Observe o alerta de cadeia inválida e, se os peers estiverem acessíveis, a tentativa de sincronização.
5. Confira a recuperação e os resultados observados. Se necessário, pare B e restaure o backup; não substitua os dados de outros nós.

Esse procedimento adultera o arquivo local de B para a apresentação. Não prova resistência a todas as formas de ataque e não deve ser executado sobre dados que não possam ser perdidos ou restaurados.
