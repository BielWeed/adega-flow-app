# Pedir pelo nome do produto (0.4.56): desenho

Pedido do dono (29/12/2026): o cliente escreve o nome do produto ou vê o catálogo. Só nome de produto; conversa livre continua fora.

## Conversa
- **Sem tela nova para perguntar.** A tela de categorias passa a perguntar "O que você deseja?" e aceita as duas respostas: o nome ou o número da categoria. O carrinho ("Mais alguma coisa?") e a lista de produtos também aceitam nome. Nas demais telas (quantidade, endereço, pagamento, resumo) nome não é procurado.
- **Número é sempre opção do menu.** Só quando a tela não tem aquele número ele é procurado como marca ("51"), e o resultado sempre pergunta.
- **Escolher na lista é a confirmação.** "Você quis dizer *Stella Artois*?" já traz as embalagens com preço e a saída para o catálogo. Produto de uma opção só: `1` sim, `2` ver o catálogo. Nada entra no carrinho sem número e quantidade.

| Resultado | O que o cliente vê |
|---|---|
| `Clear` | "Você quis dizer *X*?" + embalagens com preço + ver o catálogo |
| `Clear`, sem nada à venda | "*X* está em falta agora." + até 3 parecidos à venda da mesma categoria + ver o catálogo |
| `Several` (nome certo, vários produtos) | "Temos mais de um. Qual você quer?" + lista + ver o catálogo |
| `Maybe` (só lembra) | "Não entendi bem. É uma dessas opções?" + até 5 + ver o catálogo |
| `CategoryMatch` ("cerveja") | a lista daquela categoria |
| `None` | "Não achei esse produto." + a tela de categorias |

- O texto do cliente nunca é repetido na resposta.
- Menor de idade e bebida alcoólica, ou horário sem venda de álcool: não mostra o produto; diz o motivo e mostra o que pode ser vendido.
- Busca sem resultado não conta como "resposta errada" das três, mas tem teto próprio; texto igual repetido conta como hoje (proteção contra robô).
- O carrinho nunca muda por causa de uma busca.

## Semelhança (tudo no aparelho, sem IA)
1. Tira acento, maiúscula e pontuação; ignora palavras de apoio (quero, uma, tem, me vê, gelada, natural, lata, fardo, caixa, unidade, garrafa, ml, tamanhos).
2. Palavra igual, ou começo da palavra com 4+ letras, é acerto forte. Letra trocada, a mais, a menos ou invertida é acerto fraco: 1 em palavra de 5 a 7 letras, 2 em palavra de 8 ou mais. Palavra de até 4 letras com erro é no máximo `Maybe`.
3. `Clear` exige um só produto vencedor e nenhum outro perto. Na dúvida, pergunta.

## Lista de nomes
Catálogo do teste: Heineken; Heineken Long Neck; Brahma; Skol; Sol; Stella Artois; Budweiser; Corona; Original; Bohemia; Cachaça 51; Whisky Red Label; Vodka Smirnoff; Coca-Cola; Água tônica; Gelo filtrado; Gelo de coco; Carvão; Amendoim. Categorias: Cervejas; Destilados; Refrigerantes; Gelo e Carvão; Petiscos.

| Escrito | Esperado |
|---|---|
| stella artois · STELLA ARTOIS · Stella Arton · stela artois · stella · quero uma stella gelada | `Clear` Stella Artois |
| brama · Brahma! · brhama | `Clear` Brahma |
| budwaiser · budweizer · budweisser | `Clear` Budweiser |
| smirnof · vodka · vodca smirnoff | `Clear` Vodka Smirnoff |
| coca · coca cola · cocacola · coca-cola lata | `Clear` Coca-Cola |
| red label · uisque red label | `Clear` Whisky Red Label |
| agua tonica · carvao · amendoin | `Clear` o produto |
| skol · sol | `Clear` só o de nome igual |
| heineken long neck | `Clear` Heineken Long Neck |
| heineken · heinekem · eineken | `Several` os dois Heineken |
| gelo | `Several` Gelo filtrado e Gelo de coco |
| 51 · cachaca 51 | `Clear` Cachaça 51 |
| estela · scol · corna | `Maybe`, com o produto certo na lista, nunca `Clear` |
| cerveja · cervejas · refrigerante | `CategoryMatch` |

**Não podem casar (`None`):** oi · bom dia · boa noite · obrigado · sim · não · pix · dinheiro · rua das flores 120 · centro · quanto custa a entrega · cadê meu pedido · blz · kkkk · aaaaaaa · ? · 👍 · texto vazio · só palavras de apoio ("quero uma lata") · 7 · 2024 · https://exemplo.com · texto com mais de 60 letras.
E: "sol" nunca traz Skol como `Clear`; "coco" traz Gelo de coco e nunca Coca-Cola; "corda" e "copo" nunca são `Clear`.

## Medir
Respostas até fechar, por nome e por menu, com 1, 3 e 6 itens, no mesmo roteiro de `OrderReplyCountTest`.
