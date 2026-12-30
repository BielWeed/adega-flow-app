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

## Procurar é flexível, decidir é exato (regra do dono, 29/12)
- Procura (menu, categorias, produtos, embalagens, temperatura, carrinho): aceita erro de escrita, parecido e relacionado.
- Decisão (18 anos, quantidade, entrega ou retirada, casco, pagamento, troco, apagar dados): só o número ou a palavra exata que já valia. A comparação de nomes não é chamada nessas telas (`ClearYesTest`).
- Exceção: no resumo do pedido e no "é esse?" de um produto só, um "sim" claro vale o `1`. Lista fechada em `ClearYes.kt` (sim, ok, confirmo, pode, beleza, 👍 e erros óbvios de "confirmar"), só quando é a mensagem inteira. "Pode ser", "ok, mas...", "sim?" e "sim, só troca a cerveja" repetem as opções.
- **O "sim" só confirma o que o cliente acabou de receber.** O resumo tem de ser a última mensagem que saiu (contando status, "não entendi", resposta a áudio e o "Avisar cliente" da loja), e a resposta tem de ser mais nova que o envio dele. Fora disso o resumo aparece de novo e o próximo "ok" confirma; três seguidos encerram, contra outro robô. O `1` não muda.
- A hora do envio fica em `nextAttemptAt` da linha `SENT` da fila, que não tem próxima tentativa: o banco não muda.
- O "sim" também passa pelas travas do `1`: preço ou estoque que mudou.
- "Sim", "lata" ou o mesmo nome nas telas de embalagem e temperatura não escolhem: a pergunta volta. Nome desconhecido ali avisa que não achou e mantém a tela, sem contar erro.
- Saudação junto do pedido ("boa noite, tem cerveja?") sai da busca. Sozinha, tem resposta própria desde a 0.4.61 (`roteiro-conversa.md`).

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
2. Só palavra inteira igual (ou da mesma família) é acerto forte; começo de palavra não vale ("coca" não é "Cocada"). Palavras coladas ou separadas são a mesma coisa ("cocacola", "x bacon"). Letra trocada, a mais, a menos ou invertida é acerto fraco: 1 em palavra de 5 a 7 letras, 2 em palavra de 8 ou mais. Palavra de até 4 letras com erro é no máximo `Maybe`.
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
- `NameSimilarity.kt`: Kotlin puro, sem Android, sem Room, sem tipo da Adega. Só a linha do pacote muda ao copiar.
  - `data class NameEntry(id, name, group, extraTexts = emptyList())`: `group` é o tipo como a loja escreveu ("Cervejas", "Pastéis"); `extraTexts` são descrição, opções e o que mais o app quiser.
  - `findByName(text, entries, ignoredWords, detailWords, equivalents: List<Set<String>> = emptyList()): NameMatch`. `equivalents`: grupos de palavras ou expressões que o próprio app declara iguais. `ignoredWords`: apoio ("quero", "uma"). `detailWords`: embalagem ou tamanho, ignorada se não fizer parte do nome que casou.
  - `NameMatch`: `Clear(id, exact)` (`exact = false` quando houve erro de escrita ou só o gênero muda, "Adriana" para "Adriano": o app deve perguntar), `Several(ids)`, `Maybe(ids)`, `Type(ids, group)`, `Related(ids)`, `None`. Ids em ordem. A seção "Tipo de produto" vale aqui, com `group` no lugar da categoria.
  - Não sabe o que está em falta nem quanto custa. Mesmo nome em grupos diferentes é `Several` (quem mostra escreve o grupo ao lado).
- `NameSimilarityCases.kt` (pasta de testes): só a tabela (texto, lista, esperado). `NameSimilarityTest.kt` roda a tabela.
- `ProductNameSearch.kt`: adaptador da Adega (monta as entradas, palavras de bebida e embalagens da loja; não declara equivalente para "sem álcool"). Sem campo novo no cadastro (dono, 29/12): a busca lê nome, categoria e a descrição que já existir. Hoje nenhuma tela da Adega preenche a descrição, então na prática valem nome e categoria.

### Relacionados (regra do dono, 29/12: não precisa ser o nome exato)
- `Related`: a palavra não decide pelo nome nem pelo tipo, mas está em `extraTexts`, é da mesma família de uma palavra do item ou é equivalente declarada. Quem mostra lista direto, sem "você quis dizer?".
- Mesma família = palavra inteira que só muda gênero ou número (vegetariano, vegetariana, vegetarianos), com 5+ letras antes da terminação. Plurais em ão (pão/pães, limão/limões) contam. Pedaço solto não casa: "carne" não acha "encarnado", "uva" não acha "chuva".
- Erro de escrita só vale para nome e tipo, nunca para `extraTexts`.
- Com várias palavras, o item precisa ter todas. Se nenhum tiver todas, cai em `Maybe` com os que têm a primeira, nunca em certeza.
- **"Sem X" é uma expressão só.** Só casa com item em que a loja escreveu "sem X" (ou equivalente declarado pelo app). Sem nenhum assim: `None`, mesmo com outras palavras acertando ("cerveja sem álcool" nunca cai na lista de todas as cervejas; "sem glúten" nunca é deduzido). "sem" nunca é palavra de apoio, e "sem X" não aceita erro de escrita em aproximação com outra palavra.
- **"Sem X e Y" nega os dois** ("ou", "nem" e vírgula também). Na dúvida nega, porque pode ser alergia: melhor não achar do que oferecer errado.
- "Sem X" escrito na embalagem ("Sem gás 500 ml") ou na categoria ("Cervejas sem álcool") vale como escrito pela loja. Categoria de vários assuntos ou "com e sem álcool" não garante nada.
- Outro gênero acha junto ("vegetariana" traz o hambúrguer vegetariano). Só um nome escrito inteiro tira o outro ("Adriana" não traz Adriano).
- **Negação.** Num texto, a palavra não conta se antes dela, no mesmo trecho (até ponto, vírgula, ponto e vírgula, parêntese, "mas" ou fim), houver "não", "nem", "nunca", "sem", "exceto" ou "livre de": "não é vegetariano" não é vegetariano, "sem frango" não é frango. Para um pedido "sem X" vale o contrário: precisa haver "sem X" no texto, e "não é sem X" anula. Na dúvida, não casa.
- Achou pelo nome em alguns e só pela descrição em outros: `Related`, com os do nome primeiro. Nome inteiro igual ao que foi escrito continua `Clear`.
- Ordem quando mais de uma regra serve: nome exato, tipo, relacionado, dúvida.

| Escrito | Itens | Esperado |
|---|---|---|
| vegetariano · vegetariana · vegetarianos | Pizza vegetariana; Lasanha (descrição "massa vegetariana"); Pizza calabresa | os dois primeiros |
| zero | Coca-Cola Zero; Heineken Zero; Coca-Cola | os dois com zero |
| sem álcool · sem alcool · cerveja sem álcool | Heineken; Itaipava sem álcool (Cervejas) | `Clear` ou lista só com Itaipava |
| sem álcool | Heineken; Heineken Zero | `None` (não deduz que zero é sem álcool; a tela não garante nem nega) |
| sem álcool · não alcoólica · livre de álcool · s/ álcool | Skol; Heineken 0,0% | `Clear` Heineken 0,0% (o "0,0%" está escrito) |
| sem glúten · sem gluten | Pão de queijo; Bolo | `None` |
| vinho seco | Vinho tinto seco; Vinho tinto suave; Gin seco | `Clear` Vinho tinto seco |
| energético · energeticos | Monster (Energéticos); Combo Gin + Energético (Combos) | os dois |

Casos de comida na mesma tabela: Pão de queijo, Suco de laranja, Suco de uva, Coca-Cola, X-bacon, X-salada, Bife acebolado com arroz e feijão, Carne (Pastéis), Carne (Esfirras).
- pao · pão: `Clear` Pão de queijo. suco · sucos: os dois sucos. coca: `Clear`.
- x-bacon · x bacon · xbacon · xis bacon: X-bacon (o "xis" pode ser `Maybe`), nunca X-salada como `Clear`.
- bife · bife acebolado · bife acebolado com arroz: `Clear` do bife. "arroz" e "feijão" não são `Clear` de um prato que só os acompanha: `Maybe`.
- carne: `Several` com as duas. pastel · pasteis · pastéis: `Type` Pastéis. esfiha · esfirra: `Type` ou `Maybe` de Esfirras.
- mão · são · chão não casam com pão; "soco" e "cota" nunca são `Clear`.

Casos mandados pelo Rango (na mesma tabela):
- vegetariano: Pizza vegetariana e Panqueca (descrição "recheio vegetariano"). Não: Margherita, Salada verde, Hambúrguer vegano, descrição "não é vegetariano" ou "não vegetariano". vegano não acha Pizza vegetariana.
- frango: Filé de frango, Frango grelhado e, depois, Panqueca ("recheio de frango"). Não: descrição "sem frango".
- parmejiana: `Clear(exact = false)` Parmegiana de frango. portugesa: `Clear(exact = false)` Portuguesa.
- sem glúten: não acha "contém glúten", "pode conter glúten", "não é sem glúten". sem lactose: não acha "sem açúcar" nem "zero lactose". sem cebola: não acha Bife acebolado nem Anéis de cebola.
- coca não acha Cocada; pastel não acha Pasta ao molho; bolo não acha Bolonhesa; suco não acha Sucupira; mel não acha Melancia.
- Fora do arquivo comum: "vegetal" com descrição "frito em óleo vegetal" casa, porque é a palavra inteira. Quem chama tira a expressão da descrição.

## Medir
Respostas até fechar, por nome e por menu, com 1, 3 e 6 itens, cliente novo e conhecido, no mesmo roteiro de `OrderReplyCountTest`.

## Opção escrita na pergunta de embalagem e temperatura (0.4.59)

Código: `WrittenChoice.kt`; casos: `WrittenChoiceTest.kt`. Vale só nas telas de embalagem e temperatura, e só quando o texto não é um número.

- As palavras são comparadas apenas com as opções do produto da tela. Todas têm de combinar com a opção.
- Sobrou uma: segue para a quantidade, e a tela diz qual foi entendida. Sobrou mais de uma: mostra só essas. Nenhuma: repete a lista.
- Palavra de embalagem, tamanho ou temperatura nunca troca de produto, nem com uma letra errada. Escrever o nome de outro produto continua sendo uma busca.
- "Lata" é a lata, não o "Fardo c/ 12 latas". Número sozinho é sempre o número da lista.
- A quantidade só vai junto quando está colada na embalagem ("2 fardos gelados"). Se o número também está num rótulo, há dois números, é igual ao número da linha ou passa do estoque, o robô pergunta.
- "Não", "ou" e parecidos na frase: repete a pergunta.
- Palavra de nome na frase: só vale para a tela se for o nome inteiro deste produto e de mais nenhum, ou se a busca só achar ele. "Água com gás" na tela da "Água sem gás" é outro pedido.
- "3 latas" nunca vira três fardos de latas, e pergunta ("tem 2 fardos?") ou mensagem repetida não soma no carrinho.
