# Decisão do sócio — Adega Flow (17/12/2026)

Parecer do `socio` com base nas três pesquisas desta pasta. Duas decisões continuam com o Gabriel:
pôr o nome num produto que fere uma regra escrita do WhatsApp, e o preço final.

## 1. Bebida alcoólica no WhatsApp: SEGUIR (opção a)
- A regra do WhatsApp que proíbe já vale hoje para toda adega que vende na mão. O robô herda esse
  risco e não cria um novo. O risco que o robô acrescenta é o da automação, o mesmo já aceito no
  Barber Flow.
- **O robô roda SEMPRE num chip só dele.** O número antigo da adega fica com atendimento humano,
  como reserva ("segundo fornecedor homologado"). Se o robô cair, a adega perde um chip de uns
  R$ 15, não a clientela. A licença continua valendo no mesmo celular com outro chip.
- Travas: só responde quem escreveu primeiro; nunca manda promoção; nunca usa o catálogo do
  WhatsApp; pergunta a maioridade; todo pedido com álcool sai com "CONFERIR DOCUMENTO"; aviso
  honesto e por escrito na venda.
- Perderam:
  - (b) página de pedido: sem servidor não resolve; com servidor, um endereço único derruba todas
    as adegas de uma vez. Volta na v2 por velocidade.
  - (c) trocar para gás/água: perde a ideia e o mercado. Mesmo assim o motor fica "catálogo +
    carrinho + entrega", sem amarrar em bebida.
  - (d) produto genérico: perde o que é feito para adega.

## 2. Escopo
**Achado que molda o escopo:** o freio de segurança é de 300 respostas por hora no total e 30 por
hora por conversa (`MessagingSettings.kt:403-405`). Com uns 10 envios por pedido, dá cerca de 30
pedidos por hora (esse teto vem dos 300 globais). Por isso: pedido em poucas mensagens, e o alvo é a
**adega pequena** (69% são MEI).

> **Atualização 17/12/2026, 23h:** no celular real o robô calou no meio de um pedido, porque o freio
> por conversa (12 por minuto, 30 por hora) veio da barbearia. Passou para **20 por minuto e 90 por
> hora** por conversa; os 300 globais não mudaram, então o teto de ~30 pedidos por hora no total
> continua o mesmo.

> **Atualização 24/12/2026:** contando de verdade, um pedido de 3 itens gasta 20 a 22 respostas, não 10.
> Então os 300 globais davam uns 13 pedidos por hora. Com o sim do dono, o total da loja passou para
> **600 por hora** (uns 27 pedidos). Por conversa, o teto é de 20 por minuto e 120 por hora.

**Versão 1**
- Cardápio por categoria, com preço. Embalagem com preço próprio (unidade, fardo, caixa) e
  gelado/natural. Combos entram como produto de preço fixo.
- Casco: pergunta única "tem casco para trocar?" + preço do casco; o pedido sai com "TROCAR CASCO".
- Carrinho: adicionar, "mais alguma coisa?", tirar o último item, fechar.
- Repetir o último pedido num toque.
- Endereço em texto com referência, ou "mesmo endereço da última vez". O bairro sai de uma lista e
  define a taxa. Há pedido mínimo.
- Pagamento:
  - Pix com a chave da loja (o pedido avisa "conferir no banco antes de sair");
  - cartão na maquininha;
  - dinheiro com "troco para quanto".
- Maioridade: uma pergunta por cliente, com a data guardada. "CONFERIR DOCUMENTO" em todo pedido
  com álcool.
- "Em falta" num toque: o item some do cardápio.
- Trote: cliente novo aparece marcado no pedido; dá para bloquear o número. A opção "número novo
  paga Pix antes" vem DESLIGADA.
- Botão "loja aberta/fechada"; horário de funcionamento; "sem bebida alcoólica depois de tal hora"
  (opcional, para a lei da cidade).
- Fila de pedidos: novo → aceito → saiu → entregue. Tem "Compartilhar com o entregador".
- "Saiu para entrega": o botão "Avisar cliente" abre a conversa com a frase pronta. A confirmação
  já diz o prazo estimado. "STATUS" enviado pelo cliente é respondido pelo robô.
- Áudio, foto e figurinha: resposta curta + aviso ao dono (hoje o robô fica em silêncio).
- Localização 📍: aceita como "mandou localização, ver na conversa" + pede número e referência.
- "0 = falar com a loja" sempre.
- LGPD: aviso de uma linha + comando APAGAR.
- Resumo do dia por forma de pagamento.
- Alarme quando o robô para (já existe).

**Versão 2:**
- página de pedido (se o chat passar de ~2 min por pedido ou a adega bater no freio);
- sugestão de outra marca;
- pedido de balcão lançado à mão;
- impressora térmica;
- horários separados de atendimento e de entrega;
- estoque de casco.

**Nunca:**
- cigarro, vape ou narguilé com tabaco;
- disparo de promoção;
- catálogo nativo do WhatsApp;
- conferência automática de Pix;
- taxa por quilômetro com mapa;
- fiado pelo robô.

## 3. Preço (o valor final é do Gabriel)
Venda única: R$ 597 no Pix ou 12x pelo Mercado Pago, com os juros pagos pelo cliente. As 3
primeiras adegas pagam R$ 397 como piloto. Para comparar: o robô do AdegaApp custa R$ 190/mês, e a
Renthus cobra R$ 497 de implantação mais R$ 197/mês.

## 4. Nome: **Adega Flow**
Faz família com o Barber Flow, não tem "bot" nem "Zap", e não achamos colisão. A marca no INPI não
foi consultada. Subtítulo: "seus pedidos de bebida anotados sozinhos".

## 5. Riscos, em ordem
1. Perder o número: o app fere duas regras do WhatsApp, a do álcool e a da automação. O chip
   separado limita o estrago.
2. O freio de ~30 pedidos por hora: vender para adega pequena.
3. Falta provar que a adega compra app por arquivo com pagamento único, e que o cliente fecha
   pedido por menu numerado. Para isso serve o piloto de 3 adegas.
4. Menor de idade: o ECA Digital veda autodeclaração. A proteção real é conferir o documento na
   entrega. O app não pode prometer conformidade legal.
5. Uma atualização do WhatsApp pode quebrar a leitura das mensagens. A falha é graciosa e o
   alarme avisa.
6. Golpes: Pix falso e trote.
7. Instalação por arquivo: aparece o aviso do Play Protect.

**Rumo do sócio:** antes da parte cara (trocar o motor de agenda por carrinho), mostrar uma
conversa de demonstração a 3–5 adegas e tentar fechar as 3 licenças de piloto.
