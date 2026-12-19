# Teste grátis de 7 dias — etapa 1 (app + gerador do PC)

Aprovado pelo dono em 19/12/2026 ("Aprovo"), sobre a decisão do sócio. Vale igual para Adega Flow,
Barber Flow e Salão em Dia; cada app porta na sua sessão. Este documento é a fonte das três.

## Por quê
Hoje só existe o código PERMANENTE. O dono quer dar um teste grátis, gerado por ele, para a pessoa
ver o robô trabalhando antes de pagar, e quer saber quem testou e quem comprou.

## O que muda para quem usa

**Dono (gerador do PC, `license-tool` + .bat):**
- O .bat pergunta "1 - Permanente (venda)" ou "2 - Teste grátis (7 dias)".
- Teste = token `plan:"trial"`, `status:"trialing"`, `expiresAt = issuedAt + 7 dias`, preso ao aparelho,
  com a MESMA chave/kid do permanente. Linha de comando: `gerar --teste [--dias N] <código>`; N de 1 a 30,
  padrão 7.
- `registro.csv` ganha as colunas `tipo` (`permanente`|`teste`) e `vence` (ISO ou vazio), NO FIM da linha.
  Arquivo antigo com 5 colunas continua sendo lido e recebendo linhas (não reescrever o cabeçalho antigo).
- Se o aparelho já tem um `teste` no registro, o gerador AVISA ("este aparelho já fez teste em dd/mm/aaaa")
  e gera mesmo assim. Nunca bloqueia.

**Cliente (app):**
- Ativação aceita código permanente OU de teste ainda válido.
- **Durante o teste**: faixa fixa no topo do painel: "Teste grátis: termina sábado, 27/12" (dia da semana e
  data, fuso America/Sao_Paulo). Faltando 2 dias ou menos, a faixa fica em destaque, e sai UMA notificação
  "Seu teste grátis termina <dia>" (pelo canal de avisos que o app já tem; no máximo uma por teste).
- **Teste vencido**: NADA se apaga e nada fica só-leitura. Só o robô do WhatsApp para (a porta é a mesma
  de hoje: `automationAllowed`). O painel mostra: "Seu teste acabou. Seus dados estão salvos. O atendimento
  automático parou. Para continuar, fale com a gente." + o botão que já existe de enviar o código do
  aparelho pelo WhatsApp. (Texto final e número do botão são do dono: até ele decidir, fica este texto e o
  botão de compartilhar que já existe.)
- **Vira compra**: colar o permanente na mesma tela substitui o teste. Tudo continua.
- **Um código de teste NUNCA substitui um permanente já ativo**: a tela responde "Este aparelho já está
  ativado para sempre; o código de teste não é necessário" e mantém o permanente.
- Código de teste já vencido colado: "Este código de teste já venceu. Peça um novo para quem te vendeu."
  e nada é gravado.

## Relógio
- Guardar o maior instante já visto (`maiorAgoraVisto`), persistido junto da ativação, atualizado ao
  ler a ativação. Para o teste, "agora" = max(relógio do celular, maiorAgoraVisto). Atrasar o relógio não
  devolve dias. Não fazer mais que isso (código é público).
- O permanente continua sem depender do relógio (comportamento atual, `ACTIVATION_CLOCK`).
- O vencimento tem de ser reavaliado com o tempo: o robô consulta `automationAllowed` a cada atendimento;
  o cache não pode prender um teste "válido" depois do vencimento.

## Compatibilidade (bem maior: não travar quem já comprou)
- Códigos permanentes já emitidos continuam valendo, byte a byte.
- O formato do token não muda: o `LicenseVerifier` já aceita `trial` com `expiresAt`. Não alterar o verifier.
- Versão antiga do app que receber um código de teste: recusa como inválido (já é assim). Aceitável.
- `ActivationResult`/`ActivationProblem`: valores novos só no FIM dos enums.

## Fora desta etapa
App de ativação no celular do dono (etapa 2) e chave do celular nos apps (etapa 3).

## Prova exigida
TDD. Testes de: emissão de teste (campos, 7 dias, --dias fora de 1..30 recusa); registro com colunas novas
e arquivo antigo de 5 colunas; aviso de teste repetido; app aceita teste válido; recusa vencido; teste não
substitui permanente; permanente substitui teste; relógio atrasado não devolve dias; vencimento sem
reiniciar o app derruba `automationAllowed`; faixa mostra data certa no fuso; tela de vencido com dados
acessíveis. Controles negativos nos pontos de trava. Suíte inteira no CI do GitHub.

## Emendas depois do crítico de desenho (19/12, ~00:30) — VENCEM o texto acima

Decisões técnicas minhas dentro do rumo aprovado; nada muda o que o dono aprovou.

**App**
1. Durante o teste (ativo OU vencido) o campo de colar código continua à vista. O estado não diz
   "Ativado ✓", diz "Teste grátis até <dia>, <data>" ou "Teste grátis acabou". `ActivationView` ganha
   `plan` e `trialExpiresAt` com valor padrão, no FIM dos campos.
2. `activate()` RELÊ o arquivo dentro do mutex (não confia em `state`). Leitura falhou → recusa gravar
   teste (`STORAGE`). Guardado é permanente válido → `ALREADY_PERMANENT`, não grava. Teste por cima de
   teste: aceita só se o novo vence DEPOIS (prorrogação); senão recusa sem gravar.
3. O cache de `view()` vale só até `trialExpiresAt`. `maiorAgoraVisto` vive num `AtomicLong` em memória,
   atualizado a cada `view()`, e NUNCA entra em `State` (view roda sem mutex). Gravação em disco só em
   `initialize`, `activate` e na rodada do vigia — nunca em `view()` (thread da tela).
4. `maiorAgoraVisto` mora em arquivo SEPARADO em `noBackupFilesDir` (`activation-clock.v1`); ilegível =
   ausente; não participa do caminho do permanente; sobrevive a `deactivate()` e a "apagar dados".
   A interface `ActivationStore` não muda.
5. O valor guardado nunca passa do `expiresAt` do teste ativo (teto). A primeira conferência é sempre a
   do permanente com `ACTIVATION_CLOCK`. Teste obrigatório: maior = 2099 e o permanente continua liberando.
6. "Agora" do teste = max(relógio, maiorAgoraVisto, `issuedAt` do token).
7. Enums novos no FIM: `ActivationProblem.TRIAL_EXPIRED`, `ActivationResult.TRIAL_EXPIRED`,
   `ActivationResult.ALREADY_PERMANENT`. Teste de outro aparelho responde "é de outro aparelho"
   (conferir também o plano trial no caminho do `claimedDeviceId`). Vencido x falsificado: verificar com
   now = `issuedAt` declarado, depois comparar `expiresAt` com o agora efetivo.
8. Vigia (`RobotWatchdog`/`RobotAlerts`): com teste vencido o aviso diz "Seu teste grátis acabou", não
   "não está ativado".
9. Lembrete de 2 dias: id de notificação PRÓPRIO (canal pode ser o mesmo), disparado pela rodada do vigia,
   "já avisei" guardado por `licenseId`. Não usar o espaço do `NOTIFICATION_ID 7101`.
10. Faixa: na tela inicial do painel (onde aparece o estado do robô) e na tela de Ativação. Fuso: o do
    negócio (`BusinessTimezone`).

**Gerador do PC**
11. Vencimento = fim do 7º dia (23:59:59 de America/Sao_Paulo) contado do dia da emissão, para o robô não
    parar no meio de um sábado. `--dias N` (1..30) só aceito com `--teste`; `gerar --dias` sem `--teste`
    continua recusado. O `clock` chega até `handleGenerate`; `vence` no registro sai do `expiresAt` do token.
    Ordem dos campos do token inalterada.
12. Aviso de teste repetido e a linha "vence em dd/mm" vão para stderr (o .bat mostra na tela); stdout é
    SÓ o token (o .bat copia stdout para a área de transferência).
13. Leitor do "teste repetido": não depende de cabeçalho, separador, BOM, data nem codificação. Em cada
    linha procura o token (prefixo `eyJhbGciOiJFUzI1NiIs`), decodifica o payload e confere `plan=="trial"`
    e o mesmo `deviceId`; data do aviso = `issuedAt` em São Paulo. Linha a linha, decodificação tolerante,
    teto por linha; qualquer erro (Excel travando) = "não consegui conferir" no stderr e segue. Confere
    ANTES de gravar a linha nova.
14. Menu do .bat sem padrão: Enter vazio ou outra resposta pergunta de novo. Ao gerar teste, o .bat diz
    "o cliente precisa do app na versão 0.2.6 ou mais nova".
