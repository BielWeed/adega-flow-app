# Estoque acabando · pedido em etapas · cadastro mais fácil — desenho

**Data:** 18/12/2026.

**Status:** as regras foram decididas pelo `socio` e o dono aprovou os 4 pontos dele: *"Aprovo os 4"*. As telas ainda dependem do mockup (abaixo).

**Pedidos do dono no celular real, em 18/12, nas palavras dele:**
1. *"ter o botão assim, ó, o estoque está acabando. Aí o pessoal ativa e bota assim a quantidade que ainda tem (...) o bot entender para quando parar"*.
2. *"nesse negócio de fardo, gelado, natural, deveria ser uma pergunta secundária (...) seleciona a cerveja, pergunta quantas, um fardo (...) quente ou gelado e mostra a diferença de preço"*.
3. *"na hora de cadastrar também tem que ser mais fácil"*.

## Por quê
- O robô continua vendendo a última garrafa enquanto a dona está ocupada no balcão.
- A lista do WhatsApp mostra produto × embalagem × temperatura em linhas separadas. No cardápio de teste isso dá 122 linhas para 50 produtos: o cliente se perde e desiste.
- Cadastrar 50 a 150 produtos digitando tudo é lento.

## Decisões (aprovadas)

### 1. Estoque acabando
- **O que é:** uma contagem regressiva opcional por EMBALAGEM. Não é um estoque completo.
- **Na tela:** um switch "Estoque acabando", desligado por padrão. Ligado, ele mostra "Quantas ainda tem?" com botões − e + e um campo numérico.
- **Gelada e natural:** dividem o mesmo número.
- **Fardo:** tem número próprio, sem conversão para latas.
- **Quando baixa:** na confirmação do pedido, na MESMA transação que grava o pedido (`OrderStore`). Nunca no aceite nem na entrega.
- **Cancelamento:** devolve as unidades SÓ se o pedido foi criado depois da última vez que a dona digitou o número. Se não houver como saber, não devolve.
- **No zero:**
  - a embalagem some da oferta do robô, como no "em falta" de hoje;
  - se todas as embalagens zerarem, o produto some;
  - no app aparece **"Esgotado"** em vermelho;
  - com a contagem ligada e acima de zero, a linha do cardápio mostra **"Restam N"**.
- **"Em falta":** continua independente e vence. O zero NÃO marca "em falta" sozinho.
- **Carrinho:**
  - o carrinho não reserva unidades;
  - pedido acima do disponível → "Só temos *N*. Quantas você quer?" (não corta sozinho);
  - quando a quantidade está sendo perguntada e a contagem está ligada, o robô mostra "(restam N)" — aprovado pelo dono;
  - corrida na confirmação → aviso no padrão do `PriceChangedConfirm`, com o resumo novo e "1 Confirmar / 2 Mudar";
  - se o que sobrou é zero → o item sai pelo caminho que já existe para item indisponível (`OrderCheckout` ~1679-1763);
  - o pedido gravado nunca difere do que o cliente viu.
- **Aviso à dona:** a notificação do pedido que zerou a contagem ganha a linha "‹produto› ‹embalagem› acabou — o robô parou de vender".
- **Fica FORA:**
  - conversão fardo↔lata;
  - baixa por venda de balcão, inclusive "−1 rápido";
  - entrada de mercadoria, histórico e relatório;
  - alerta de estoque baixo;
  - reserva;
  - casco;
  - sugestão de outra marca.

### 2. Pedido em etapas no WhatsApp
- **Lista da categoria:** UMA linha por produto, com "a partir de R$ X" quando há vários preços ou o preço exato quando há um só.
- **Ordem (aprovada):** embalagem → gelada/natural → quantidade. Diverge do que o dono falou; foi explicada a ele e aprovada.
- **Pula a pergunta que tem uma resposta só:**
  - uma embalagem só → não pergunta embalagem;
  - produto sem temperatura ou com um preço só → não pergunta temperatura;
  - gelada em falta → não pergunta, mas AVISA: "Agora só temos *natural* — R$ X cada. Quantas?";
  - a quantidade é sempre perguntada.
- **Preços:** cheios, lado a lado:
  - na pergunta da embalagem: "1️⃣ Lata — a partir de R$ 4,90";
  - na pergunta da temperatura: "*Heineken · Fardo com 12* — 1️⃣ Gelada R$ 64,90 · 2️⃣ Natural R$ 59,90";
  - na pergunta da quantidade: "R$ 64,90 cada".
- **Custo aceito pelo dono:** o pedido de cerveja passa de 8-10 para 12-14 mensagens. No pico (teto `MAX_HOURLY_REPLIES = 300` na época; 600 desde 24/12), a capacidade cai de ~30 para ~22 pedidos por hora.
- **Compatibilidade:**
  - o estado da conversa é salvo com `version`, e `OrderStateCodec.decodeStrict` (linha 57) REJEITA versão diferente → os campos novos entram OPCIONAIS, SEM subir a `CURRENT_VERSION`;
  - menu salvo no formato velho: o número digitado é respeitado do jeito velho (aquela linha exata, quantidade 1);
  - carrinho (`CartLine`), resumo e gravação não mudam; o fluxo novo termina na mesma `CartLine`.
- **Fica FORA:**
  - embalagem e temperatura juntas numa pergunta;
  - botões de quantidade;
  - entender "2 fardo heineken gelada" numa mensagem só;
  - busca;
  - foto.

### 3-bis. Revisão aprovada pelo dono em 18/12 ~18:10 (VENCE o item 3 onde conflitar)
Motivo, nas palavras dele sobre o bloco de embalagens da 0.2.4: "tá muito confusa, sabe? Muito confusa mesmo".
Desenho: `docs/design/2026-12-adega/08-embalagens-simples-e-sugestoes.png`. Ele disse: "Aprovo, pode programar".
- **Tela do produto:** cada embalagem vira UMA LINHA de tabela (nome | Natural | Gelada | ›), com uma linha de aviso
  embaixo do nome ("Restam N" em vinho, "Esgotado"/"Gelada em falta"/"Em falta" em vermelho). Preço de temperatura
  em falta aparece apagado. Sem caixas de preço nem botões de falta na tela do produto. "+ Adicionar embalagem" abre a folha vazia.
- **Folha da embalagem (abre ao tocar na linha):** título = nome da embalagem; "QUAL EMBALAGEM?" com os botões prontos
  + "Outra…" (só "Outra…" mostra o campo de texto livre; rótulo antigo que não bate com nenhum botão abre com "Outra…"
  marcado e o texto preenchido); tabela "Preço | Tem agora" com Natural e Gelada (preço + interruptor "Tem agora", que
  SUBSTITUI os botões "em falta": desligado = em falta); dica "Deixe o preço vazio se não vende essa temperatura";
  bloco "Estoque acabando" (interruptor, − número +, ajuda); "Retornável (casco)" (preço do casco só com ele ligado);
  rodapé "Remover embalagem" (vermelho) e "Pronto". Sem "Vende gelada e natural" desligado: só UMA linha "Preço" + "Tem agora".
- **Nome com sugestões:** ao digitar (a partir de 2 letras, sem acento e sem maiúscula importar) aparece até 6
  sugestões de bebidas comuns de adega, de uma lista FIXA dentro do app (sem internet, custo zero). Tocar preenche o
  NOME, escolhe a categoria existente que combina (se houver; senão deixa como está) e o "Tem álcool". Nunca preenche
  preço. A lista some quando o texto bate exatamente com a escolhida ou quando o campo perde o foco.

### 3. Cadastro mais fácil (`ProductEditSheet`)
- **Ordem dos campos:** Nome → Categoria → Embalagens e preços → (recolhidos) Retornável e Estoque acabando.
- **"Tem álcool":** vem LIGADO em produto novo (aprovado pelo dono). Hoje começa `false` (linha 390).
- **Embalagens prontas:** botões "Unidade", "Lata", "Long neck", "Garrafa", "Fardo 6", "Fardo 12", "Fardo 15" e "Caixa 24". Eles PREENCHEM o texto, e o texto continua editável ("Garrafa 2L").
- **Preços:** dois campos lado a lado, "Natural" e "Gelada". Gelada em branco = não vende gelada.
- **Escondidos até serem ligados:** o preço do casco (aparece com "Retornável") e a quantidade (aparece com "Estoque acabando").
- **"Copiar produto":** duplica embalagens e preços com o nome "‹nome› (cópia)", para trocar só o nome e os preços.
- **Compatibilidade:**
  - rótulos livres antigos ficam como estão;
  - produto cadastrado separado por embalagem continua como duas linhas;
  - backup antigo sem o campo restaura com a contagem desligada.

## Restrições
- **Banco Room v2 → v3:** migração ADITIVA, com colunas novas que aceitam vazio ou têm padrão. É preciso teste de migração v2→v3 com dado real de teste.
- **Backup (`LocalDataTransfer`):** carrega os campos novos; um backup sem eles continua restaurando.
- **Revisão:** Opus no SHA final, porque toca migração, contrato da conversa e pedido gravado.
- **Repositório público:** fixtures inventadas.

## Abordagens consideradas (resumo do `socio`)
- **Estoque:**
  - estoque completo com conversão → perdeu (fica errado no dia 1 por causa da venda de balcão);
  - só um "em falta" mais rápido → perdeu (não para sozinho);
  - reserva de ingresso → perdeu (prende a garrafa num carrinho abandonado);
  - **a contagem do "86" da cozinha → venceu.**
- **Conversa:** a regra do garçom — só pergunta onde há escolha e diz o preço junto com a escolha.

## O que fica para quem constrói
- Nomes de colunas e classes.
- Layout fino das telas, depois do mockup aprovado.
- Divisão em tarefas no plano.
