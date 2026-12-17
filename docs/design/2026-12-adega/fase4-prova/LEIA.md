# Fase 4 — fotos das telas no emulador, lado a lado com o desenho aprovado

Tiradas em 17/12/2026 num Pixel 3a (API 34) com o APK de depuração `com.adegaflow.app`.
Os dados são inventados (Adega do Zé, Ana Paula, Marcos Silva, Heineken, Jardim América…).
Eles foram gerados por um teste temporário que fica fora do git e depois copiados para o banco do emulador.

`lado-a-lado.png` mostra, em pares, desenho → app: Pedidos, Cardápio, Adega e pedido aberto (aceito).

| Tela | Arquivo do app | Bate com o desenho | Diferenças e por quê |
|---|---|---|---|
| Pedidos | `01-pedidos-app.png`, `01b-pedidos-saiu-app.png` | data, saudação, chips do robô e da loja, caixa escuro (pedidos, vendido, Pix/Cartão/Dinheiro), "Novos · N", "Ver todos", cartão do pedido novo (CLIENTE NOVO, CONFERIR DOCUMENTO, troco, Recusar/Aceitar), "Avisar cliente no WhatsApp" só em "saiu para entrega" | O número do pedido é #5 e não #47 (é a base de exemplo). O robô aparece "parado" porque o emulador não tem acesso às notificações. A conta do caixa foi conferida: 331,78 = 109,98 + 124,90 + 96,90; depois de aceitar, 421,68. |
| Cardápio | `02-cardapio-app.png` | contagem do cabeçalho, busca, categorias, preços por embalagem, casco, "EM FALTA — o robô não oferece", combo de "preço fechado", "+ Produto" | Aparecem a mais o chip "+ Categoria" e "Editar categoria", que o desenho não mostra e o plano pede. A primeira foto saiu com a fileira de categorias presa no fim: era um defeito, foi corrigido e a foto foi refeita. |
| Adega | `03-adega-app.png` | seções Entrega, Pagamento e Horário e segurança, com os mesmos valores (8 bairros · R$ 5 a 12, 30 a 45 min, 17h às 2h, álcool desligado) | O pedido mínimo aparece como "R$ 30" (sem centavos, o mesmo formato curto dos bairros). As linhas são mais altas por causa do tamanho de letra do aparelho. O resto da aba (Pix, estilo das mensagens) fica abaixo da dobra. |
| Pedido aberto | `06-pedido-aberto-app.png` (novo), `06b-pedido-aceito-app.png` (aceito) | trilha Novo › Aceito › Saiu › Entregue, itens com preço, entrega, total, endereço, troco, aviso de documento, "Saiu para entrega", "Mandar ao entregador", "Avisar cliente" | Com o pedido aceito, "Avisar cliente" aparece desligado: decisão registrada, o aviso só vale depois de "Saiu". O total fica numa linha própria. |
