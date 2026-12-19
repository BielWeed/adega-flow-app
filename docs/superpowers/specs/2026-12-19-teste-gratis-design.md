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
