# Pedir pelo nome do produto (0.4.56): desenho

Pedido do dono (29/12/2026): o cliente escreve o nome do produto ou vê o catálogo. Só nome de produto; conversa livre continua fora.

## Conversa
- **Escrever não é opção numerada (ajuste do dono, 29/12).** O menu principal pergunta "O que você deseja?", troca "1 Fazer pedido" por "1 Ver produtos", mantém 2, 3 e 4, e termina com "Ou só escreva o produto que você quer, que a gente verifica." Não existe passo "buscar por nome".
- Cliente novo continua indo direto para as categorias depois da idade; a tela traz o mesmo convite. Categorias, lista de produtos e carrinho também aceitam o nome: é a mesma função e quem já entrou não precisa voltar. Nas demais telas (quantidade, endereço, pagamento, resumo) nome não é procurado.
- Nome no menu principal passa pelas mesmas travas do "1" (pedido em andamento de número novo).
- **Número é sempre opção do menu.** Só quando a tela não tem aquele número ele é procurado como marca ("51"), e o resultado sempre pergunta.
- **Escolher na lista é a confirmação.** "Você quis dizer *Stella Artois*?" já traz as embalagens com preço e a saída para o catálogo. Produto de uma opção só: `1` sim, `2` ver o catálogo. Nada entra no carrinho sem número e quantidade.

| Resultado | O que o cliente vê |
|---|---|
| `Clear` | "Você quis dizer *X*?" + embalagens com preço + ver o catálogo |
| `Clear`, sem nada à venda | "*X* está em falta agora." + até 3 parecidos à venda da mesma categoria + ver o catálogo |
| `Several` (nome certo, vários produtos) | "Temos mais de um. Qual você quer?" + lista + ver o catálogo |
| `Maybe` (só lembra) | "Não entendi bem. É uma dessas opções?" + até 5 + ver o catálogo |
| `Type` ("cerveja", "serveja") | direto a lista numerada do que há à venda daquele tipo, com "Ver mais", sem "você quis dizer?" |
| `Type`, sem nada à venda | "Estamos sem *Cervejas* agora." + ver produtos |
| `None` | "Não achei esse produto." + a tela de categorias |

- O texto do cliente nunca é repetido na resposta.
- Menor de idade e bebida alcoólica, ou horário sem venda de álcool: não mostra o produto; diz o motivo e mostra o que pode ser vendido.
- Busca sem resultado não conta como "resposta errada" das três, mas tem teto próprio; texto igual repetido conta como hoje (proteção contra robô).
- O carrinho nunca muda por causa de uma busca.

## Tipo de produto
O nome da categoria é da loja e pode juntar assuntos ("Refrigerantes e Águas"). As palavras dela, sem "e", "de", "com", são os tipos.
- Categoria de um assunto só ("Cervejas"): todos os produtos dela, mais os de outra categoria com a palavra no nome ("gin": a categoria Gin e o Combo Gin).
- Categoria de vários assuntos: se algum produto tem a palavra no nome, só esses ("água", "carvão"), e a lista termina com a saída para a categoria inteira, porque pode haver água sem "água" no nome. Se nenhum tem ("refrigerante"), a categoria inteira.
- Tipo aceita singular, plural e erro fraco em palavra de 5+ letras ("serveja"). Nome de produto exato vence tipo com erro.
- Um produto só no tipo ("carvão"): segue como `Clear`.
- "cerveja lata", "stella long neck": a palavra de embalagem é ignorada (mostra as cervejas; mostra a Stella com todas as embalagens). Filtrar pela embalagem fica para depois.
- As listas de busca usam a mesma tela e paginação de produtos, com uma categoria de busca no lugar da categoria da loja (`categoryId = "busca:" + palavras reconhecidas`), refeita do catálogo a cada página. O formato salvo não muda.

## Semelhança (tudo no aparelho, sem IA)
1. Tira acento, maiúscula e pontuação; ignora palavras de apoio (quero, uma, tem, me vê, gelada, natural, lata, fardo, caixa, unidade, garrafa, ml, tamanhos) e palavras que aparecem nas embalagens da loja, a não ser que façam parte do nome de um produto que casou.
2. Palavra igual, ou começo da palavra com 4+ letras, é acerto forte. Letra trocada, a mais, a menos ou invertida é acerto fraco: 1 em palavra de 5 a 7 letras, 2 em palavra de 8 ou mais. Palavra de até 4 letras com erro é no máximo `Maybe`.
3. `Clear` exige um só produto vencedor e nenhum outro perto. Na dúvida, pergunta.

## Lista de nomes
Catálogo do teste: Heineken; Heineken Long Neck; Brahma; Skol; Sol; Stella Artois; Budweiser; Corona; Original; Bohemia; Cachaça 51; Whisky Red Label; Vodka Smirnoff; Coca-Cola; Água tônica; Gelo filtrado; Gelo de coco; Carvão; Amendoim. Categorias: Cervejas; Destilados; Refrigerantes e Águas; Gelo e Carvão; Petiscos.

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
| gelo | os dois gelos, sem o Carvão |
| 51 · cachaca 51 | `Clear` Cachaça 51 |
| estela · scol · corna | `Maybe`, com o produto certo na lista, nunca `Clear` |
| stella long neck | `Clear` Stella Artois |
| cerveja · cervejas · serveja · servejas · CERVEJA! · quero cerveja · cerveja lata | `Type` com todas as de Cervejas |
| refrigerante · refrigerantes · refrigerente | `Type` com a categoria inteira de Refrigerantes e Águas |
| água · agua · aguas | só os que têm água no nome, não a Coca-Cola |
| carvão · carvao | `Clear` Carvão, sem os gelos |
| gin (com categoria "Gin" e produto "Combo Gin + Energético" em outra) | `Type` com os dois casos |
| petisco · petiscos | `Type` com Petiscos |

**Não podem casar (`None`):** oi · bom dia · boa noite · obrigado · sim · não · pix · dinheiro · rua das flores 120 · centro · quanto custa a entrega · cadê meu pedido · blz · kkkk · aaaaaaa · ? · 👍 · texto vazio · só palavras de apoio ("quero uma lata") · 7 · 2024 · https://exemplo.com · texto com mais de 60 letras.
Também não viram tipo: certeza · serviço · veja · cereja · gela · pet · "e" · "de".
E: "sol" nunca traz Skol como `Clear`; "coco" traz Gelo de coco e nunca Coca-Cola; "corda" e "copo" nunca são `Clear`.

## Dois arquivos
Rango, Barber e Salão vão copiar a comparação (pedido do dono, 29/12).
- `NameSimilarity.kt` + `NameSimilarityTest.kt`: só texto e nomes. Acento, plural, erro de escrita, nota de semelhança e o corte entre certeza, dúvida e nada. Recebe as palavras de apoio de quem chama. Não importa nada do app além do pacote; não conhece produto, categoria, embalagem, estoque, preço, carrinho nem bebida.
- `ProductNameSearch.kt`: o que é da Adega (tipo pela categoria, embalagens, palavras de apoio de bebida), usando o primeiro.

## Medir
Respostas até fechar, por nome e por menu, com 1, 3 e 6 itens, cliente novo e conhecido, no mesmo roteiro de `OrderReplyCountTest`.
