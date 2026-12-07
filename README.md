# VaiJunto — Problema 3: consórcio com blockchain

O VaiJunto conecta empresas de caronas em um consórcio. No Problema 3, os
servidores das empresas mantêm cópias de um ledger distribuído para registrar
créditos, pagamentos e reputação. O cliente JavaFX acessa uma empresa, enquanto
os servidores trocam informações entre si.

Este README descreve a **implementação atual**, organizado pelos 11 pontos do
barema. Trata-se de um protótipo acadêmico: algumas garantias exigidas pelo
barema ainda não estão completas, especialmente a proteção das chaves e a
transferência de identidade entre empresas. Não utilize dados reais nem exponha
o sistema à internet.

## Requisitos para execução

- JDK 21 ou superior e Maven 3.8 ou superior para execução local.
- Docker e Docker Compose para executar os servidores em contêineres.
- Ambiente gráfico Linux para o cliente JavaFX. O `pom.xml` do cliente usa
  dependências JavaFX com classifier `linux`.
- Portas TCP 8080–8082 e HTTP 7070–7072 disponíveis para os exemplos locais.
- Acesso à rede para baixar as dependências Maven e as imagens Docker na
  primeira compilação.

## Estrutura do repositório

```text
.
├── README.md
├── vaijunto-server/
│   ├── pom.xml
│   ├── Dockerfile
│   ├── docker-compose.lab.yml       # três empresas na mesma máquina
│   ├── docker-compose.prod.yml      # configuração com imagem a ser definida
│   ├── rodar-consorcio-local.sh     # três processos Java locais
│   ├── rodar-consorcio-docker.sh    # inicialização do Compose de laboratório
│   ├── src/main/java/
│   │   ├── api/                     # HTTP entre empresas e monitoramento
│   │   ├── blockchain/              # blocos, transações, consenso e estado
│   │   ├── config/                  # variáveis de configuração do nó
│   │   ├── controller/              # usuários, reservas e integração do ledger
│   │   ├── crypto/                  # hashes, assinaturas e senhas
│   │   ├── model/                   # usuários, caronas, trechos e itinerários
│   │   ├── network/                 # mensagens JSON do protocolo TCP
│   │   ├── server/                  # servidor TCP e tratamento dos clientes
│   │   └── wal/                     # eventos e log de recuperação
│   └── src/test/java/com/vaijunto/  # testes de unidade e integração
└── vaijunto-client/
    ├── pom.xml
    ├── Dockerfile
    ├── rodar-simulador.sh
    └── src/main/java/
        ├── client/                  # comunicação TCP com o servidor
        ├── com/vaijunto/ui/         # telas JavaFX e painel do ledger
        ├── model/ e network/        # tipos e mensagens do cliente
        ├── sessao/ e util/          # sessão e tarefas da interface
        └── simulador/               # simulador de passageiros
```

## Pontos do barema

### 1. Arquitetura e plataforma

Cada empresa opera um servidor que reúne os serviços de caronas, uma API HTTP
entre empresas e uma cópia local da blockchain. O cliente se comunica com sua
empresa por TCP/JSON; os servidores se comunicam por HTTP/JSON.

```text
Cliente JavaFX -- TCP --> Empresa A <-- HTTP --> Empresa B
                              ^                     ^
                              |       HTTP          |
                              +---- Empresa C ------+
                              cada empresa: WAL + ledger local
```

A blockchain é uma **implementação própria** em Java, escolhida para
demonstrar os mecanismos de blocos, assinaturas e votação sem um framework de
ledger externo. A rede é **permissionada**: os IDs dos participantes são
configurados em cada servidor e as rotas interempresas usam um token
compartilhado. Gson é usado na serialização JSON; a criptografia usa APIs do
JDK. HTTP e o token compartilhado não protegem contra espionagem da rede ou
participantes maliciosos: execute somente em uma rede isolada e confiável.

### 2. Consenso e disponibilidade

O servidor proponente valida a transação, cria um bloco ligado ao último bloco
local, assina-o e solicita votos às demais empresas. A confirmação exige
assinaturas válidas de uma **maioria das empresas configuradas**, incluindo o
voto local; a cadeia confirmada determina a ordem das transações.

Com três empresas configuradas, o quórum é de duas: em princípio, uma empresa
pode estar indisponível e ainda haver quórum. Isso não garante que toda reserva
possa prosseguir: uma reserva que precise de um trecho da empresa indisponível
também depende da participação dela no 2PC. Votos já gravados para uma altura
podem impedir o progresso após uma proposta sem quórum.

O monitor identifica peers disponíveis. Ao voltar, o nó recupera seu WAL e
tenta sincronizar o ledger com os peers, inclusive periodicamente. Uma cadeia
recebida só é adotada se for maior e passar pela validação. Os testes cobrem
um retorno de peer, mas não isolam a retentativa periódica nem substituem uma
demonstração de recuperação em máquinas distintas.

### 3. Imutabilidade e adulteração

Cada bloco inclui o hash do bloco anterior e seu próprio hash SHA-256. A
validação verifica a ligação entre blocos, hashes, assinaturas, certificado de
quórum e regras das transações. Uma alteração não acompanhada das informações
criptográficas válidas é detectada; uma cadeia inválida não substitui uma
cadeia válida.

Na inicialização, um ledger inválido é marcado como corrompido, sem sobrescrever
o arquivo original. O nó pode recuperar uma cadeia maior e válida de um peer.
Isso não equivale a proteção completa contra agentes maliciosos: as chaves
atuais são previsíveis, conforme explicado no item 8. Para um roteiro seguro
de demonstração, consulte [Emulação e demonstração](#emulação-e-demonstração).

### 4. Moeda digital e gasto duplo

O saldo é um modelo de contas associado à chave pública do usuário, reconstruído
a partir das transações confirmadas. Depósitos são transações assinadas por uma
empresa autorizada e submetidas ao consenso. O cadastro tenta emitir 1.000
créditos iniciais; a emissão pode falhar se não houver consenso. O usuário
também pode solicitar depósito no painel da carteira.

Antes de propor o bloqueio de uma reserva, o servidor verifica o saldo
disponível e mantém uma preparação temporária de escrow. O ledger valida o
saldo novamente ao aceitar o bloco e rejeita identificadores de transação
repetidos. Há teste de reservas concorrentes no mesmo coordenador; ainda falta
comprovar gasto simultâneo originado por coordenadores diferentes.

### 5. Pagamento do itinerário

1. O coordenador prepara os assentos nas empresas dos trechos usando 2PC.
2. Ele verifica a carteira de cada motorista e prepara o saldo do passageiro.
3. Uma transação `ESCROW_LOCK` confirmada por quórum bloqueia os créditos e
   registra o rateio por carteira; a decisão de commit é enviada aos
   participantes.
4. Antes da confirmação financeira, uma falha provoca abort e liberação das
   preparações; depois da decisão de commit, notificações pendentes são
   reencaminhadas.
5. Ao solicitar a conclusão da viagem, o passageiro responsável assina
   `ESCROW_RELEASE`; após o consenso, cada motorista recebe o valor dos seus
   trechos, inclusive em itinerários entre empresas.

### 6. Regras de cancelamento

O horário de partida do primeiro trecho é convertido para timestamp usando o
fuso do servidor coordenador e registrado no bloqueio. O horário da transação
de cancelamento é comparado com ele:

- **Antes da partida:** devolução de 100% ao passageiro.
- **Na partida ou depois:** devolução de 70% ao passageiro e repasse de 30%
  aos motoristas, proporcionalmente ao rateio dos trechos.

O cancelamento prepara a liberação dos assentos, confirma o rateio financeiro
no ledger e então confirma a liberação nos participantes. Relógios e fusos
devem estar configurados consistentemente; o sistema não fornece uma fonte de
tempo confiável independente. As rotas HTTP antigas de reserva e cancelamento
diretos retornam `410 Gone`; use o fluxo coordenado.

### 7. Reputação

Avaliações e ocorrências são transações vinculadas às chaves públicas dos
usuários e ao identificador do itinerário. A avaliação usa nota de 1 a 5,
exige itinerário finalizado e não permite repetição para o mesmo par de
usuários no mesmo itinerário. Ocorrências podem registrar descrições como
ausência ou denúncia; o painel apresenta a média e a lista de ocorrências.

**Pendente:** não há transferência explícita de conta entre empresas que
preserve a mesma identidade e reputação. Também não se deve interpretar um
registro de ocorrência como comprovação independente do fato relatado.

### 8. Identidade e assinatura

Cada usuário possui um par de chaves de curva elíptica; transações são
assinadas com ECDSA e verificadas pela chave pública. A sessão de login é usada
nas operações de carteira, reserva e reputação. Novas senhas são armazenadas
como hash PBKDF2 com salt; senhas antigas são convertidas após login bem-sucedido.
O histórico antigo do WAL **não é reescrito** e ainda pode conter senhas em
texto: proteja arquivos e backups.

**Limitação crítica:** as chaves privadas de usuários e empresas são
reconstruídas deterministicamente a partir de identificadores. Portanto, a
custódia não é segura e as assinaturas atuais não impedem personificação por
alguém capaz de reproduzi-las. A autorização também não está completa em todos
os caminhos. O histórico antigo não ganha segurança retroativa.

### 9. Auditoria

O painel do cliente consulta transações pelo ID do itinerário ou pela chave
pública do remetente ou destinatário. Cada servidor pode consultar sua própria
cópia do ledger, sem consultar diretamente as empresas dos trechos, desde que
essa cópia esteja íntegra e sincronizada.

A consulta atual é filtrada e não é uma prova independente de que o histórico
está completo; uma cópia atrasada pode omitir transações. Não há demonstração
completa de auditoria independente em todos os cenários do barema.

### 10. Testes

Execute na raiz do repositório:

```bash
mvn -f vaijunto-server/pom.xml clean test
```

- `BlockchainValidacaoTest`: assinaturas, quórum, adulteração, regras
  financeiras e falha de persistência.
- `EscrowPreparacaoTest`: preparação e liberação de saldo.
- `ConsorcioTransacaoTest`: reserva concorrente, pagamento multiempresa,
  cancelamento, falha de quórum e retorno de peer.
- `ConcorrenciaTest`: operações concorrentes de usuários e reservas.
- `UserServiceTest`: login e recuperação de senha legada.

Os testes executam nós simulados localmente; não comprovam, por si só, a
operação em contêineres ou computadores distintos. Permanecem pendentes
cenários como disputa de saldo entre coordenadores independentes e migração de
identidade.

### 11. Emulação

O Compose de laboratório inicia três servidores em contêineres **na mesma
máquina**. A execução em computadores distintos requer endereços de rede reais
e configuração individual dos peers; ela ainda não foi demonstrada neste
projeto. Os passos para ambos os cenários estão abaixo.

## Execução local

Na raiz do repositório, compile primeiro o servidor e inicie os três processos:

```bash
mvn -f vaijunto-server/pom.xml clean package
cd vaijunto-server
bash rodar-consorcio-local.sh
```

O script permanece em execução, imprime os PIDs e grava logs em
`/tmp/vaijunto_empresa_a.log`, `/tmp/vaijunto_empresa_b.log` e
`/tmp/vaijunto_empresa_c.log`. Para encerrar processos que continuem ativos,
use `kill` com os PIDs específicos impressos pelo script. O comando de
empacotamento gera o JAR usado pelo script; após `mvn clean test`, gere-o
novamente antes de iniciar os servidores.

Em outro terminal, a partir da raiz, inicie o cliente:

```bash
cd vaijunto-client
mvn javafx:run
```

Por padrão o cliente acessa `127.0.0.1:8080` (empresa A). Para acessar outra
empresa, defina as variáveis antes de iniciar **outra instância** do cliente:

```bash
VAIJUNTO_SERVER_HOST=127.0.0.1 VAIJUNTO_SERVER_PORT=8081 mvn javafx:run
```

| Empresa | Porta TCP do cliente | Porta HTTP entre servidores |
| --- | ---: | ---: |
| A | 8080 | 7070 |
| B | 8081 | 7071 |
| C | 8082 | 7072 |

Verifique a API de cada empresa com `curl`:

```bash
curl http://localhost:7070/api/v1/saude
curl http://localhost:7071/api/v1/saude
curl http://localhost:7072/api/v1/saude
```

Se houver conexão recusada, confira se o JAR foi gerado, se as portas estão
livres e se os logs mostram a inicialização dos servidores.

## Execução com Docker

Na raiz do repositório:

```bash
cd vaijunto-server
docker compose -f docker-compose.lab.yml up --build -d
docker compose -f docker-compose.lab.yml ps
docker compose -f docker-compose.lab.yml logs -f
```

Os servidores usam as mesmas portas da tabela anterior. Inicie o cliente
JavaFX localmente como descrito acima. Para parar e remover os contêineres:

```bash
docker compose -f docker-compose.lab.yml down
```

Os dados do laboratório ficam em `vaijunto-server/data-lab/empresa_a`,
`empresa_b` e `empresa_c`, montados nos contêineres. O `down` acima não apaga
esses diretórios. Não use dados que precisem ser preservados em testes de
adulteração.

O cliente também possui Dockerfile. Em Linux com sessão X11 e arquivo de
autorização acessíveis, uma opção é executar a partir da raiz:

```bash
docker build -t vaijunto-client:local vaijunto-client
docker run --rm --network host \
  -e DISPLAY -e XAUTHORITY=/tmp/.Xauthority \
  -e VAIJUNTO_SERVER_HOST=127.0.0.1 -e VAIJUNTO_SERVER_PORT=8080 \
  -v /tmp/.X11-unix:/tmp/.X11-unix \
  -v "${XAUTHORITY:-$HOME/.Xauthority}:/tmp/.Xauthority:ro" \
  vaijunto-client:local
```

O acesso ao display depende da configuração X11 do host; `--network host` neste
exemplo é para Linux. Não desative o controle de acesso do servidor gráfico.

O arquivo `docker-compose.prod.yml` usa `seuusuario/vaijunto-server:latest`
como **placeholder**: substitua-o por uma imagem disponível antes de usá-lo.
Ele define volumes nomeados, mas não configura automaticamente uma rede entre
computadores distintos.

## Emulação e demonstração

### Fluxo funcional

1. Com as três empresas disponíveis, cadastre motoristas nos servidores
   correspondentes e publique trechos que se conectem, na mesma data.
2. Cadastre e entre como passageiro, consulte a carteira e busque o itinerário.
   Se necessário, deposite créditos pelo painel.
3. Reserve o itinerário, anote o ID retornado e consulte o saldo bloqueado.
4. Como passageiro, conclua a viagem pelo painel e consulte o ledger pelo ID.
   Consulte também as carteiras dos motoristas. Em outra reserva, experimente
   o cancelamento e compare o rateio com o horário de partida.
5. Após a finalização, registre uma avaliação e consulte a reputação.

### Falha e retorno de um nó no laboratório

Com o Compose de laboratório iniciado em `vaijunto-server`:

```bash
docker compose -f docker-compose.lab.yml stop empresa-b
docker compose -f docker-compose.lab.yml ps
docker compose -f docker-compose.lab.yml start empresa-b
docker compose -f docker-compose.lab.yml logs --tail=100 empresa-b
```

Observe a detecção da falha, os efeitos no quórum e nas reservas que dependem
da empresa B, e a recuperação após seu retorno. Verifique o resultado
efetivamente observado, em vez de presumir que toda operação terá sucesso.

### Adulteração em dados descartáveis

Faça esta demonstração **somente com dados de teste** e após guardar uma cópia
dos arquivos. Primeiro confirme que a cadeia possui blocos além do gênesis e
que os outros nós estão íntegros e sincronizados. Pare a empresa B, edite uma
transação já confirmada em `data-lab/empresa_b/ledger_EMPRESA_B.json` sem
atualizar seu hash e reinicie B com os comandos acima. Examine seus logs para
ver a detecção da cadeia inválida e a tentativa de sincronização.

A recuperação depende de um peer acessível com cadeia maior e válida; não apague
o WAL ou o ledger original para forçar um resultado. Esta demonstração ainda
precisa ser exercitada no ambiente Docker escolhido.

### Empresas em computadores distintos

O Compose fornecido usa nomes DNS de contêineres de uma única rede Docker e
não deve ser copiado sem ajustes para máquinas diferentes. Em cada computador,
compile a imagem do servidor a partir da cópia local do projeto:

```bash
docker build -t vaijunto-server:local vaijunto-server
```

Em uma rede isolada, escolha um ID, portas e diretório de dados por máquina.
Defina em **cada máquina** o mesmo token de laboratório e substitua `IP_A`,
`IP_B` e `IP_C` abaixo pelos IPs reais, acessíveis pelas demais máquinas.
Por exemplo, na máquina A:

```bash
export EMPRESA_ID=EMPRESA_A PORTA_TCP=8080 PORTA_HTTP=7070
export PEERS="EMPRESA_B=http://IP_B:7071,EMPRESA_C=http://IP_C:7072"
export CONSORCIO_TOKEN="escolha-um-token-para-a-rede-isolada"
```

Na máquina B, use `EMPRESA_ID=EMPRESA_B`, portas `8081` e `7071` e
`PEERS="EMPRESA_A=http://IP_A:7070,EMPRESA_C=http://IP_C:7072"`. Na C, use
`EMPRESA_ID=EMPRESA_C`, portas `8082` e `7072` e
`PEERS="EMPRESA_A=http://IP_A:7070,EMPRESA_B=http://IP_B:7071"`. Defina o
mesmo `CONSORCIO_TOKEN` nas três.

Depois de definir essas variáveis em cada máquina, inicie nela um servidor:

```bash
docker run -d --name vaijunto-no \
  -p "$PORTA_TCP:$PORTA_TCP" -p "$PORTA_HTTP:$PORTA_HTTP" \
  -e EMPRESA_ID -e PORTA_TCP -e PORTA_HTTP -e PEERS -e CONSORCIO_TOKEN \
  -e DATA_DIR=/data -v vaijunto-dados:/data \
  vaijunto-server:local
```

O nome do contêiner e o volume acima são locais a cada máquina; confira se não
existem antes de usá-los. Configure firewalls para permitir a comunicação na
rede isolada e teste `/api/v1/saude` a partir dos demais hosts. Configure o
cliente com o IP e a porta TCP da empresa escolhida.

Esse procedimento é uma orientação de configuração, **não uma demonstração
já validada**. HTTP sem TLS, token compartilhado e chaves previsíveis exigem
uma rede isolada, inclusive entre computadores do laboratório.

## Persistência e cuidados com dados

Cada nó grava `wal.log` e `ledger_<EMPRESA_ID>.json` em `DATA_DIR`. O WAL
registra eventos locais e decisões; o ledger registra os blocos confirmados.
O ledger é salvo por arquivo temporário e substituição atômica antes da
atualização em memória. Ao iniciar, se o ledger novo não existir, um arquivo
antigo com o mesmo nome no diretório de execução é copiado para `DATA_DIR`
sem remover o original.

Faça backup antes de atualizar ou testar falhas. Os volumes preservam os dados
novos, mas não recuperam automaticamente arquivos que estavam apenas no
sistema de arquivos de um contêiner anterior: copie-os antes de recriá-lo.
