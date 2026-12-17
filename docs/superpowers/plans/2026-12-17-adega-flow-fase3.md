# Adega Flow — Fase 3 (motor de conversa de pedido) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** O robô da adega conversa e fecha pedido de ponta a ponta (cadastro, cardápio, carrinho, casco, endereço/📍, pagamento/troco, revisão, confirmação, STATUS, APAGAR, mídia, loja), testado em JUnit e demonstrável na tela "Testar o robô".

**Architecture:** Camadas finas e testáveis: `OrderStateMachine` (pura, decide), `OrderReplyFormatter` (pura, textos exatos do roteiro nos 2 estilos), `OrderConversationState` (carrinho + passo, serializado em JSON), `OrderTurnRunner` (carrega estado, monta o contexto pelos repositórios da Fase 2, roda a máquina, executa efeitos) e `OrderConversationCoordinator` (Room: evento de entrada, rajada, outbox `reply:`/`confirm:`; implementa a porta da Fase 1). A tela "Testar o robô" usa o MESMO `OrderTurnRunner` com repositórios em memória e o cardápio de exemplo — nunca toca o banco real.

**Tech Stack:** Kotlin 2 / Room 2.6.1 / org.json (Android; `testImplementation("org.json:json:20240303")` para JUnit puro) / Compose / JUnit 4 / Robolectric 4.14 (só coordenador Room e processador).

**Spec:** `docs/superpowers/specs/2026-12-17-adega-flow-design.md` (D2, D3, D4, D5, §7-bis, §8), `docs/adega/roteiro-conversa.md` (§1 estados e prioridade das regras globais, §2 TEXTOS EXATOS, §3 três conversas), `docs/adega/arquitetura-tecnica.md` §3 (onde diverge do desenho, vale o desenho: `0` = menu principal; 2 estilos). Contrato do domínio: topo de `docs/superpowers/plans/2026-12-17-adega-flow-fase2.md` (SHA `7082251`, já no histórico desta branch). Porta da Fase 1: `docs/superpowers/plans/2026-12-17-adega-flow-fase1.md` Task 3 (branch `claude/adega-fase1-porta-fina-094a06` / `adega-f1-curta`).

## Global Constraints

- Pacote novo: `com.barberflow.app.adega.conversation` (main e test). Nada da agenda é alterado, exceto o botão de entrada da tela na Task 7.
- **Esquema do banco congelado** (dona: Fase 2): nenhuma entidade, coluna, índice, versão ou migração. O estado do carrinho vai em `conversation_menus` (linha da conversa, `kind = "ORDER_STATE"`, `itemsJson` = JSON do estado) e o passo em `conversation_sessions.step`. A Fase 5 move para `stateJson` ao selar o banco v1.
- Dinheiro: só `Long` centavos com `Cents.plus/times/sum`; nunca `Double`. Exibição `R$ 1.234,56` (`Brl.format`).
- O robô nunca diz "pagamento confirmado"; o bloco Pix sempre diz que a loja confere no banco.
- `0`, `menu`, `reiniciar` = menu principal (D3). `loja`, `atendente`, `falar com a loja`, `falar com atendente` funcionam em qualquer passo e mandam UMA frase curta (`handoff_human`) antes de silenciar.
- Estilos: só "com emojis" e "sem emojis" (§7-bis). `withEmojis = ConversationStyles.usesDecorativeEmojis(conversation_preferences.stylePresetId)`. Teclas `0️⃣..🔟` ficam nos dois.
- Menor de idade vale só na sessão (`minorThisSession` no estado); nada gravado no cadastro.
- Texto livre só em `ASK_NAME`, `QUANTITY`, `ADDRESS_TEXT`, `ADDRESS_LOCATION_COMPLEMENT`, `CHANGE`.
- Testes de regra/texto em JUnit puro (sem `@RunWith`). Robolectric (sdk 28) só para Room/processador/Compose, banco em memória ou `.db` de nome curto, rodando em `C:\wt\af3`.
- Gradle: um build por vez nesta frente (RAM curta; teto de 3 frentes pesadas no PC). Sem push, sem merge em `main`, sem instalar APK.

## Decisões tomadas aqui (desvios do roteiro, todos medidos contra o contrato)

1. **`{{last_item_short}}` = nome do produto** (`Heineken`, `Gelo filtrado`, `Skol Litrão`). O roteiro abreviava à mão ("Heineken fardo", "Gelo 5 kg"); o contrato não tem nome curto e criar um seria esquema. A Task 4 ajusta essas 2 linhas no roteiro com nota de rodapé.
2. **Bloco Pix sem titular**: `💸 *Chave Pix:* {{pix_key}}` (sem "(Adega do Zé Ltda)"). `StoreSettings` não tem titular; usar o nome da loja como titular seria afirmar algo falso sobre a conta. Nota no roteiro (Task 4). Ponto de encaixe para a Fase 4/5 se o dono pedir o campo.
3. **Passo `HANDOFF` em vez de `HUMAN`**: o processador cancela toda outbox quando `step == "HUMAN"`, o que mataria a frase de despedida. O motor grava `HANDOFF`, manda a frase, marca `AttentionReason.HUMAN` e fica em silêncio sozinho nos turnos seguintes (devolvendo a despedida ainda pendente para reenvio). O mesmo vale para o 3º erro seguido (`loop_breaker_handoff`, atenção `LOOP`).
4. **Linha do cardápio** = `"${product.name} ${variant.label}"` + `" · gelada"`/`" · natural"` (nada para `NONE`) + `" — R$ x"` + `" (casco)"` se a embalagem tem casco. O cardápio de exemplo usa `Heineken` + `350 ml (fardo c/ 12)`, `Gelo filtrado` + `5 kg` etc.
5. **APAGAR com pedido em andamento**: segue §8 do desenho (apaga o cadastro, a entrega atual segue) e não o bloqueio da arquitetura §3.7.
6. **Formas de pagamento**: só as aceitas (`settings.accepts`) aparecem, numeradas em sequência; com as 3 aceitas o texto é idêntico ao roteiro.
7. **📍 fora dos passos de endereço**: guarda `hasLocationPin` e responde `location_noted` (texto novo, Task 2) com as opções do passo atual.

## Pontos de encaixe (peças de outras fases ainda não prontas)

| Peça | Onde entra | Enquanto não existe |
|---|---|---|
| `MediaKind` (Fase 1, commit `3555800` em `adega-f1-curta`) | `messaging/MediaKind.kt` | cópia BYTE A BYTE do arquivo da Fase 1 (merge sem conflito) |
| `InboundTurn`, `InboundTurnResult`, `InboundConversationCoordinator`, `InboundConversationEngine` (Fase 1 Task 3) | `messaging/InboundConversationCoordinator.kt` | dublê com as assinaturas do plano da Fase 1, SEM `AgendaInboundEngine`; no merge, ficar com a versão da Fase 1 |
| Processador roteando pela porta (Fase 1 Task 3) | Task 6 | Task 6 só roda depois de trazer `adega-f1-curta` com a Task 3 |
| `StoreAvailability.evaluate` (Fase 2 Task 2) | `StoreStatusProvider` (Task 5) | testes injetam o status; a fiação de produção (Fase 5) usa `evaluate` |
| `OrderStore` + `Room*Repository` (Fase 2 Task 4) | construtor do `OrderConversationCoordinator` | repositórios em memória (Task 5) |
| Apagar dados no banco (pedidos + colunas novas de `clients`) | `OrderCustomerWrites.erase` | implementação em memória; a Room fica para a fiação da Fase 5 sobre os DAOs da Fase 2 |

## Review Focus

1. Cliente manda "Rua B, 45" e "portão azul" em dois balões do mesmo lote, antes de a pergunta do pagamento sair: o endereço vira "Rua B, 45, portão azul" e o pagamento é perguntado uma vez só. → Task 5.
2. Dono muda o preço da Heineken entre a revisão e o "1": o robô NÃO confirma; mostra o resumo novo com o preço novo e pede o "1" de novo. → Task 3.
3. O mesmo "1 Confirmar" chega duas vezes (notificação repetida): um pedido só, uma confirmação só. → Tasks 3 e 5.
4. Cliente que respondeu "não tenho 18" manda `0` e volta ao cardápio: continua sem ver álcool até a conversa expirar. → Task 3.
5. Figurinha três vezes seguidas: duas respostas curtas e, na terceira, a frase de passagem para a loja e silêncio (sem ping-pong). → Tasks 3 e 6.

---

### Task 1: Estado da conversa e carrinho (`OrderConversationState`)

**Files:**
- Create: `android-app/src/main/java/com/barberflow/app/adega/conversation/OrderConversationState.kt`
- Create: `android-app/src/main/java/com/barberflow/app/adega/conversation/OrderStateCodec.kt`
- Modify: `android-app/build.gradle.kts` (`testImplementation("org.json:json:20240303")`)
- Test: `android-app/src/test/java/com/barberflow/app/adega/conversation/OrderStateCodecTest.kt`

**Interfaces:**
- Consumes: `Temperature`, `PaymentMethod`, `Cents` (contrato).
- Produces:
  - `enum class OrderStep { START, ASK_NAME, ASK_AGE_18, MAIN_MENU, CATEGORY, PRODUCT, CART, QUANTITY, RETURNABLE_BOTTLE, REPEAT_ADDRESS, ADDRESS_CHOICE, NEIGHBORHOOD, ADDRESS_TEXT, ADDRESS_LOCATION_COMPLEMENT, PAYMENT, CHANGE, REVIEW, COMPLETE, LGPD_CONFIRM, HANDOFF; val acceptsFreeText: Boolean }`
  - `data class CartLine(productId, variantId, temperature: Temperature, quantity: Int, unitPriceCents: Long, productName: String, variantLabel: String, isAlcoholic: Boolean, hasReturnableDeposit: Boolean, depositUnitCents: Long) { val label: String /* "Heineken 350 ml (fardo c/ 12) · gelada" */; val labelWithoutTemperature: String; val lineTotalCents: Long }`
  - `data class OrderConversationState(step = START, orderKey: String, cart: List<CartLine> = emptyList(), menu: List<String> = emptyList() /* token por número: "cat:<id>", "offer:<p>|<v>|<T>", "nb:<id>", "pay:<METHOD>", "more", "prev" */, page: Int = 0, categoryId: String? = null, minorThisSession = false, customerBringsDeposit: Boolean? = null, neighborhoodId: String? = null, address: String? = null, hasLocationPin = false, addressLocked = false, paymentMethod: PaymentMethod? = null, cashChangeForCents: Long? = null, invalidCount = 0, mediaCount = 0, firstContact = false, handoffOutboxId: String? = null, version = 1)` com `subtotalCents`, `depositCents` (só se `customerBringsDeposit == false`), `bottleQuantity`, `containsAlcohol`.
  - `object OrderStateCodec { fun encode(state): String; fun decode(json: String?, newOrderKey: () -> String): OrderConversationState }` — `decode` nunca lança: JSON nulo, quebrado, `version` diferente ou valor inválido → `OrderConversationState(orderKey = newOrderKey())`.
- `CartLine.init`: `quantity in 1..999`, preços `Cents.isValid`; máximo 30 linhas no estado.

- [ ] **Step 1: Testes que falham** — `round trip keeps every field` (estado com 2 linhas, casco, 📍, CASH com troco 10000, menu com 3 tokens, `minorThisSession = true`), `broken json starts fresh` (`"{"`, `null`, `"{\"version\":99}"`, linha com `quantity = 0`), `cart line label formats temperature` (COLD → `"Heineken 350 ml (fardo c/ 12) · gelada"`, NATURAL → `· natural`, NONE → `"Gelo filtrado 5 kg"`), `deposit counted only without bottle` (3 litrões casco 500: `customerBringsDeposit=false` → 1500; `true`/`null` → 0), `free text steps` (exatamente os 5 da Global Constraints).
- [ ] **Step 2:** `.\gradlew.bat :android-app:testDebugUnitTest --tests "com.barberflow.app.adega.conversation.OrderStateCodecTest"` → FALHA (não compila).
- [ ] **Step 3:** Implementar com `org.json.JSONObject/JSONArray`.
- [ ] **Step 4:** Mesmo comando → PASSA.
- [ ] **Step 5:** Commit `Adega Flow F3 / T1: estado da conversa e carrinho em JSON`.

### Task 2: Textos do robô (`OrderReplyFormatter`)

**Files:**
- Create: `android-app/src/main/java/com/barberflow/app/adega/conversation/OrderReply.kt` (modelo semântico)
- Create: `android-app/src/main/java/com/barberflow/app/adega/conversation/OrderReplyFormatter.kt`
- Create: `android-app/src/main/java/com/barberflow/app/adega/conversation/Brl.kt`
- Test: `android-app/src/test/java/com/barberflow/app/adega/conversation/OrderReplyFormatterTest.kt`

**Interfaces:**
- Consumes: `CartLine` (Task 1).
- Produces:
  - `object Brl { fun format(cents: Long): String }` — `6490 → "R$ 64,90"`, `123456 → "R$ 1.234,56"`, `0 → "R$ 0,00"`.
  - `sealed interface OrderReply` com UMA classe por chave de texto do roteiro §2, nomes em camelCase da chave (`AskName(storeName)`, `NameInvalid`, `AskAge18(name)`, `MinorRestricted(categories)`, `MinorNoItems`, `MainMenu(name, expired: Boolean)`, `ChooseCategory(storeName, categories, firstContactName: String?, alcoholCutoff: String?)`, `ChooseProduct(categoryName, offers: List<OfferLine>, outOfStockItem: String?)`, `CartSummary(feedback, cart, minOrderMissingCents, minOrderCents, categoriesFrom4, removedItems: List<String> /* repeat_partial / out_of_stock / cutoff */ , variant: CartVariant)`, `CartEmptied(removedItem, categories)`, `AskQuantity(itemLabel)`, `QuantityInvalid`, `QuantityTooHigh(max)`, `MinOrderNotMet(...)`, `RepeatLastOrder(cart, savedAddress, neighborhood, feeCents)`, `RepeatNoHistory(categories)`, `AskBottleReturn(quantity, items, totalCents)`, `AddressChoice(savedAddress, neighborhood, feeCents)`, `ChooseNeighborhood(neighborhoods, afterLocation: Boolean)`, `AskAddressText(neighborhood)`, `AddressInvalid`, `LocationReceivedAskComplement`, `LocationNoted(currentOptions: String)`, `ChoosePayment(totalCents, methods: List<PaymentMethod>, pixOnlyNewClient: Boolean)`, `AskChange(totalCents)`, `ChangeTooLow(typedCents, totalCents, suggestedCents)`, `ChangeInvalid`, `Review(...)`, `PriceChangedConfirm(changedItems, review: Review)`, `OrderConfirmed(orderNumber, name, ... , pixKey: String?)`, `StoreClosed(openingHours: String)`, `AlcoholCutoffMidOrder(cutoff, removed, next: OrderReply?)`, `OpenOrdersLimit(max)`, `OrderStatusReply(orderNumber, status, paymentMethod, totalCents, eta, deliveredAt: String?, resumeHint: Boolean)`, `OrderStatusNone`, `MediaNotSupported(currentOptions)`, `MediaPixReceipt(orderNumber)`, `LgpdConfirm`, `LgpdDeleted(openOrderNumber: Int?)`, `HandoffHuman(storeName)`, `InvalidInput(currentOptions)`, `LoopBreakerHandoff(storeName)`). O executor fixa os campos exatos; a Task 3 consome estes nomes.
  - `class OrderReplyFormatter(private val withEmojis: Boolean) { fun format(reply: OrderReply): String; fun options(reply: OrderReply): String /* o "{{current_prompt_options}}" do passo: opções + rodapé, sem cabeçalho */ }`
- Regras de montagem: blocos unidos por `"\n\n"` pulando blocos vazios; linha opcional vazia some inteira (sem deixar linha em branco dupla); só `*negrito*`; `withEmojis = false` remove os emojis decorativos listados no roteiro (`🍻 🛒 🔄 📍 💳 💵 📋 ✅ 💸 🕒 ⚠️ 📦 👋 💟`) e mantém `0️⃣..🔟`. Textos "(idêntico)" no roteiro são iguais nos dois estilos. `ask_age_18` usa a versão "padrão recomendado, só negrito". Nomes de cliente e loja entram literais (nunca reinterpretados como `{{...}}`).
- Textos novos desta fase (não estão no roteiro):
  - `location_noted`: `📍 *Localização recebida!* Vou usar na hora do endereço.\n\n{{current_prompt_options}}`
  - `{{resume_hint}}` do STATUS com carrinho aberto: `Seu carrinho continua salvo: responda com o *número* da opção para continuar ou *0* para o menu.`
  - `{{opening_hours}}`: todos os dias com o mesmo turno → `todos os dias, das 15:00 às 03:00`; senão `seg 15:00–03:00 · sex 15:00–03:00 …` (dias ISO, abreviados `seg ter qua qui sex sáb dom`); sem turnos → linha some.
  - Recusa inesperada (`InvalidDraft`, `EmptyCart` etc.) usa `HandoffHuman`.

- [ ] **Step 1: Testes que falham** — um teste por chave do roteiro §2 com o texto EXATO copiado do roteiro (valores do exemplo: Adega do Zé, Lucas, R$ 64,90…) nos dois estilos quando o roteiro dá dois; `optional lines vanish without double blank` (`Review` sem casco/troco/álcool), `brl formats thousands`, `name with braces is literal` (`"{{total}}"` como nome aparece literal), `keycaps stay without emojis` (`ChooseNeighborhood` sem emojis contém `1️⃣` e não contém `📍`).
- [ ] **Step 2:** `--tests "com.barberflow.app.adega.conversation.OrderReplyFormatterTest"` → FALHA.
- [ ] **Step 3:** Implementar.
- [ ] **Step 4:** Mesmo comando → PASSA.
- [ ] **Step 5:** Commit `Adega Flow F3 / T2: textos do robo nos estilos com e sem emojis`.

### Task 3: Máquina de estados pura (`OrderStateMachine`)

**Files:**
- Create: `android-app/src/main/java/com/barberflow/app/adega/conversation/OrderTurnContext.kt`
- Create: `android-app/src/main/java/com/barberflow/app/adega/conversation/OrderStateMachine.kt` (regras globais, cadastro, menu, cardápio, carrinho, STATUS, APAGAR, mídia)
- Create: `android-app/src/main/java/com/barberflow/app/adega/conversation/OrderCheckout.kt` (casco, endereço/📍, bairro, pagamento/troco, revisão, repetir, resultado do pedido)
- Create: `android-app/src/main/java/com/barberflow/app/adega/conversation/OrderInputParsing.kt` (normalização, comandos, quantidade, troco, nome)
- Test: `android-app/src/test/java/com/barberflow/app/adega/conversation/OrderStateMachineTest.kt`, `.../OrderCheckoutTest.kt`, `.../OrderInputParsingTest.kt`

**Interfaces:**
- Consumes: Tasks 1–2; contrato (`CatalogSnapshot.offers/offer/visibleCategories/offersInCategory`, `StoreSettings`, `StoreStatus`, `StoreHours`, `Neighborhood`, `CustomerProfile`, `Order`, `OrderWithItems`, `OrderDraft`, `OrderDraftItem`, `OrderRejection`, `CreateOrderResult`, `AttentionReason`); `MediaKind` (porta, Task 5 cria o dublê — nesta task criar já `messaging/MediaKind.kt` copiado de `adega-f1-curta`).
- Produces:
  - `data class OrderInput(val text: String, val mediaKind: MediaKind = MediaKind.TEXT)`
  - `data class OrderTurnContext(catalog, settings, storeStatus: StoreStatus, hours: List<StoreHours>, neighborhoods: List<Neighborhood>, customer: CustomerProfile, isNewCustomer: Boolean, openOrders: List<Order>, lastOrder: OrderWithItems?, now: Long, zone: ZoneId, timedOut: Boolean, pendingPromptUnsent: Boolean)`
  - `sealed interface OrderEffect { data class ConfirmName(name); data object ConfirmAge18; data object MarkLgpdNoticeShown; data class MarkAttention(reason: AttentionReason); data object EraseCustomer }`
  - `sealed interface OrderDecision { data class Reply(next: OrderConversationState, reply: OrderReply?, effects: List<OrderEffect> = emptyList(), unrecognizedInput: Boolean = false, isConfirmation: Boolean = false, orderId: String? = null); data class PlaceOrder(state: OrderConversationState, draft: OrderDraft) }`
  - `class OrderStateMachine(newOrderKey: () -> String) { fun handle(state, input, ctx): OrderDecision; fun afterOrder(state, draft, result: CreateOrderResult, ctx): OrderDecision.Reply; fun resumed(state): OrderConversationState /* HANDOFF → START, novo orderKey */ }`
  - `internal fun parseQuantity(text): Int?`, `parseCashChange(text): CashAnswer` (`NoChange` | `Amount(cents)` | `Invalid`), `parseOrderClientName(text): String?` (reusa `parseClientName` + recusa prefixos `pedido pedir cardapio cerveja bebida status apagar loja entrega pix`), `normalizeCommand(text): String`.
- Regras (as que o teste não deixa escolher):
  - Prioridade global = roteiro §1 linhas 3–10, nesta ordem: `HANDOFF` (silêncio: `reply = null`, sem efeito) → APAGAR (`apagar`, `apagar dados`, `apagar meus dados`, `excluir meus dados`) → STATUS (`status`, `meu pedido`, `acompanhar pedido`, `cade meu pedido`; pedido em aberto mais novo de `openOrders`; passo mantido, ou `MAIN_MENU` se `START`/`COMPLETE`) → humano (`loja`, `atendente`, `falar com a loja`, `falar com atendente`, e `4` no `MAIN_MENU`: `HandoffHuman` + `HANDOFF` + `MarkAttention(HUMAN)`) → mídia → `0`/`menu`/`reiniciar` → tempo esgotado → loja fechada → passo atual → inválido.
  - Mídia (`mediaKind != TEXT`): `DELETED` → silêncio. `LOCATION` em `ADDRESS_TEXT` → `hasLocationPin`, `address = "Localização na conversa"`, `ADDRESS_LOCATION_COMPLEMENT`; em `ADDRESS_CHOICE`/`NEIGHBORHOOD` → pin + `ChooseNeighborhood(afterLocation = true)`; noutro passo → pin + `LocationNoted`. `IMAGE`/`IMAGE_WITH_CAPTION`/`DOCUMENT` em `START`/`MAIN_MENU`/`COMPLETE` com pedido PIX em aberto `NEW`/`ACCEPTED` → `MediaPixReceipt` + `MarkAttention(PIX_RECEIPT)`. Resto → `MediaNotSupported(opções do passo)` + `MarkAttention(MEDIA)`; de `START` com cadastro completo o passo vira `MAIN_MENU` (exemplo c); `unrecognizedInput = mediaCount >= 1` no mesmo passo.
  - Erros: `invalidCount` sobe a cada entrada não reconhecida (inclusive mídia repetida) e zera em entrada válida; 1º e 2º → `InvalidInput`/texto específico com `unrecognizedInput = true`; 3º → `LoopBreakerHandoff` + `HANDOFF` + `MarkAttention(LOOP)` com `unrecognizedInput = false`.
  - Primeiro contato (`!customer.nameConfirmed`): primeira mensagem sempre recebe `AskName` + `MarkLgpdNoticeShown` (nunca vira nome); depois nome válido → `ConfirmName` → `AskAge18` (se `age18ConfirmedAt == null`) ou `MainMenu`. `1` em `ASK_AGE_18` → `ConfirmAge18` → loja fechada ? `StoreClosed` : `ChooseCategory(firstContactName = nome)` quando `firstContact`, senão `MainMenu`. `2` → `minorThisSession = true` → `MinorRestricted` (há categoria sem álcool) ou `MinorNoItems` + `START`.
  - Cardápio: `offers(includeAlcohol = !minorThisSession && storeStatus.alcoholAllowed)`; banner `alcoholCutoff` (`HH:mm` de `alcoholEndMinute`) quando o corte escondeu algo. Categorias e produtos paginados por `paginateMenuItems` (`Ver mais`/`Anteriores`). Escolher linha adiciona 1 unidade (soma à linha igual já no carrinho) → `CartSummary("Adicionado: 1x …")`. No `CART`: `1` fechar (abaixo do mínimo → `MinOrderNotMet`), `2` → `QUANTITY`, `3` tira a última linha (vazio → `CartEmptied`), `4..` categorias sem paginação. Linha escolhida que ficou em falta → `ChooseProduct(outOfStockItem = …)`.
  - `QUANTITY`: `1..settings.maxUnitsPerItem` substitui a quantidade da última linha (`Quantidade atualizada: Nx …`); acima → `QuantityTooHigh`; não número → `QuantityInvalid` (conta erro); `voltar` → `CART`.
  - Fechar: casco no carrinho → `RETURNABLE_BOTTLE`; depois endereço salvo com bairro ativo → `ADDRESS_CHOICE`; senão `NEIGHBORHOOD` → `ADDRESS_TEXT` (ou `ADDRESS_LOCATION_COMPLEMENT` com pin) → `PAYMENT` (`pixOnlyNewClient` se `newNumberPixFirst && isNewCustomer`) → `CHANGE` só em "preciso de troco" → `REVIEW`. Endereço: 5..240 chars; complemento 2..200, vira `"Localização na conversa — <texto>"`. Exibição `"<endereço> — <bairro>"`. Troco ≤ total → `ChangeTooLow` sem contar erro na 1ª vez; sugestão = menor de 2000/5000/10000/20000 acima do total, senão total arredondado para cima ao múltiplo de 5000.
  - Repetir (`2` no `MAIN_MENU`): sem `lastOrder` → `RepeatNoHistory`; itens recalculados por `catalog.offer` com o preço de HOJE; os indisponíveis/álcool bloqueado saem (`CartSummary` com `removedItems`); todos OK e endereço salvo → `RepeatLastOrder` (`addressLocked = true` em `1`); sem endereço salvo → `CartSummary("Seu último pedido está no carrinho")`.
  - `REVIEW` `1` → `PlaceOrder(draft)` com `orderKey` do estado, `expectedUnitPriceCents` do carrinho e `expectedTotalCents` mostrado. `afterOrder`: `Created`/`AlreadyCreated` → `OrderConfirmed` + `COMPLETE` + `isConfirmation = true` + `orderId`; `PriceChanged` → atualiza o preço da linha e `PriceChangedConfirm` em `REVIEW`; `ItemUnavailable` → tira a linha, `CartSummary` (item_out_of_stock_confirm) em `CART`; `AlcoholCutoff`/`AgeNotConfirmed` → tira álcool, `AlcoholCutoffMidOrder`; `StoreClosed` → `StoreClosed` + `START`; `TooManyOpenOrders` → `OpenOrdersLimit` + `MAIN_MENU`; `BelowMinimum` → `MinOrderNotMet` + `CART`; `NeighborhoodUnavailable` → `NEIGHBORHOOD`; `PaymentNotAccepted`/`PixPrepayRequired` → `PAYMENT`; `InsufficientCash` → `CHANGE`; `TotalChanged` → `PriceChangedConfirm` com o total novo; qualquer outra → `HandoffHuman` + `HANDOFF` + `MarkAttention(HUMAN)`. NUNCA `OrderConfirmed` sem `Created`/`AlreadyCreated`.
  - `COMPLETE` + nova mensagem comum → `MainMenu`, carrinho limpo, `orderKey` novo. Tempo esgotado fora de `COMPLETE` → limpa e `MainMenu(expired = true)`.
  - APAGAR → `LGPD_CONFIRM`; `1` → `EraseCustomer` + `LgpdDeleted(pedido aberto mais novo)` + `START`; `2` → `MainMenu`.

- [ ] **Step 1: Testes que falham** — `OrderInputParsingTest`: quantidade (`"3"` → 3, `" 12 "` → 12; `"3 unidades"`, `"tres"`, `"-1"`, `"0"` → null: só dígitos, ≥ 1), troco (`"100"`, `"100,00"`, `"R$ 100"`, `"nota de 50"`, `"troco pra 100"` → valores; `"1"`, `"nao"`, `"sem troco"`, `"exato"` → `NoChange`; `"cem"` → `Invalid`), nome (`"Lucas"` ok; `"quero uma cerveja"`, `"pix"`, `"loja"` → null). `OrderStateMachineTest` (catálogo de exemplo `SampleCatalog` da Task 5 NÃO existe ainda: montar fixture local no teste com os dados do roteiro §3): uma regra global por teste na ordem de prioridade (`apagar beats status`, `loja works in quantity step and sends one handoff`, `zero returns to main menu keeping minor flag`), `handoff is silent afterwards`, `third invalid sends loop breaker and stops`, `sticker three times`, `deleted message is ignored`, `pix receipt only with open pix order`, `minor never sees alcohol`, `alcohol cutoff hides alcoholic categories with banner`, `store closed after age answer`, `first message never becomes the name`, `out of stock item chosen shows refreshed list`. `OrderCheckoutTest`: `bottle question only with deposit items`, `saved address offers reuse`, `location in address text asks complement`, `location before neighborhood asks neighborhood`, `change too low explains without counting error`, `only accepted payment methods listed`, `pix only for new client when switch on`, `review then confirm emits draft with shown total`, `price changed shows new review and never confirms`, `item unavailable removes line`, `already created confirms same order` (mesmo `orderId`), `unexpected rejection hands off`, `repeat uses today price and drops missing`, `repeat without history goes to categories`, `apagar with open order keeps order line`.
- [ ] **Step 2:** `--tests "com.barberflow.app.adega.conversation.*"` → FALHA.
- [ ] **Step 3:** Implementar.
- [ ] **Step 4:** Mesmo comando → PASSA (Tasks 1–3 verdes).
- [ ] **Step 5:** Commit `Adega Flow F3 / T3: maquina de estados do pedido (pura)`.

### Task 4: Execução do turno + as 3 conversas do roteiro como transcrição

**Files:**
- Create: `android-app/src/main/java/com/barberflow/app/adega/conversation/OrderTurnRunner.kt`
- Create: `android-app/src/main/java/com/barberflow/app/adega/conversation/sample/InMemoryAdega.kt` (repositórios e sessão em memória, usados pela tela e pelos testes)
- Create: `android-app/src/main/java/com/barberflow/app/adega/conversation/sample/SampleCatalog.kt` (Adega do Zé do roteiro §3)
- Modify: `docs/adega/roteiro-conversa.md` (decisões 1 e 2: as linhas `Mudar quantidade (…)` e `Chave Pix` dos exemplos, com nota datada)
- Test: `android-app/src/test/java/com/barberflow/app/adega/conversation/RoteiroTranscriptTest.kt`, `.../OrderTurnRunnerTest.kt`

**Interfaces:**
- Consumes: Tasks 1–3; `CatalogRepository`, `StoreRepository`, `OrderRepository`, `CustomerRepository`.
- Produces:
  - `interface OrderSessionStore { suspend fun load(conversationId: String): StoredOrderSession?; suspend fun save(conversationId: String, clientId: String, state: OrderConversationState, now: Long) }` com `data class StoredOrderSession(val clientId: String, val state: OrderConversationState, val updatedAt: Long)`
  - `interface OrderCustomerWrites { suspend fun confirmName(clientId: String, name: String): Boolean; suspend fun erase(clientId: String, conversationId: String, now: Long): Boolean }`
  - `fun interface StoreStatusProvider { suspend fun status(settings: StoreSettings, hours: List<StoreHours>, now: Long, zone: ZoneId): StoreStatus }`
  - `data class OrderTurnOutcome(val step: OrderStep, val reply: String?, val unrecognizedInput: Boolean, val isConfirmation: Boolean, val orderId: String?, val state: OrderConversationState)`
  - `class OrderTurnRunner(catalog, store, orders, customers, writes: OrderCustomerWrites, sessions: OrderSessionStore, storeStatus: StoreStatusProvider, newOrderKey: () -> String = { UUID.randomUUID().toString() }) { suspend fun run(conversationId: String, clientId: String, input: OrderInput, now: Long, withEmojis: Boolean, timeoutMinutes: Int, pendingPromptUnsent: Boolean = false): OrderTurnOutcome; suspend fun resume(conversationId: String, now: Long): Boolean }` — monta o `OrderTurnContext`, roda a máquina, executa `PlaceOrder` com `orders.createOrder(draft, now)` e chama `afterOrder`, executa os efeitos (attention via `customers.markAttention(conversationId, …)`), grava o estado, formata.
  - `InMemoryAdega`: `class InMemoryAdega(nextOrderNumber: Int = 1)` expondo as 4 interfaces do contrato + `OrderCustomerWrites` + `OrderSessionStore`; `createOrder` com idempotência por `orderKey` e totais por `Cents`, recusando com `PriceChanged`/`ItemUnavailable`/`StoreClosed`/`TooManyOpenOrders`/`BelowMinimum` (o suficiente para a tela; a regra completa é `OrderRules` da Fase 2); `setStoreOpen`, `addCustomer(...)`, `addPastOrder(...)`.
  - `object SampleCatalog { fun adegaDoZe(): SampleStore }` — loja "Adega do Zé", mínimo 3000, prazo 30–45, Pix `12.345.678/0001-90`, 5 categorias, os itens e bairros EXATOS do roteiro §3 (Heineken fardo gelada 6490/natural 5990, Brahma fardo gelada 4490, Skol Litrão 1 L gelada 1090 casco 500, Heineken Long Neck 330 ml (un) gelada 750, Gelo filtrado 5 kg 2200, Gelo de coco 1 kg 1200, Carvão 3 kg 1800, Combo Gin + Energético 2 L + Gelo de Coco 8990 alcoólico sem temperatura, Água tônica 1,5 L gelada 900; Centro 500, Vila Nova 700, Jardim América 600, São José 800), loja aberta, sem corte.

- [ ] **Step 1: Testes que falham** — `RoteiroTranscriptTest` (JUnit puro, `runBlocking`, estilo com emojis): `example a new client cash with change` (cliente novo; nº inicial 14; cada envio #1..#13 comparado com `assertEquals` ao texto do roteiro §3 já ajustado), `example b returning client repeats last order with pix` (Mariana: nome, 18+, endereço "Av. Brasil, 450, ap 32" em Vila Nova, último pedido combo + água tônica; nº 15), `example c audio then litrao with bottle and location` (Rafael: nome e 18+; entrada `MediaKind.AUDIO`, depois `LOCATION`; nº 16). Mais `example a without emojis has no decorative emoji` (mesma conversa, estilo sem emojis: nenhum envio contém `🍻 🛒 📍 💳 💵 📋 ✅`, todos mantêm as teclas). `OrderTurnRunnerTest`: `same confirmation twice creates one order` (2× "1" com o mesmo estado salvo → 1 pedido no repositório), `attention marked for media and handoff`, `resume after handoff answers again`, `timeout clears cart`.
- [ ] **Step 2:** `--tests "com.barberflow.app.adega.conversation.*"` → FALHA.
- [ ] **Step 3:** Implementar runner, memória e cardápio; ajustar o roteiro (decisões 1 e 2).
- [ ] **Step 4:** Mesmo comando → PASSA.
- [ ] **Step 5:** Commit `Adega Flow F3 / T4: turno completo e as 3 conversas do roteiro como transcricao`.

### Task 5: Coordenador Room na porta da Fase 1 (`OrderConversationCoordinator`)

**Files:**
- Create: `android-app/src/main/java/com/barberflow/app/messaging/InboundConversationCoordinator.kt` (DUBLÊ — assinaturas do plano da Fase 1 Task 3, sem `AgendaInboundEngine`; cabeçalho `// DUBLÊ Fase 3: substituir pela versão da Fase 1 no merge`)
- Create: `android-app/src/main/java/com/barberflow/app/adega/conversation/OrderConversationCoordinator.kt`
- Create: `android-app/src/main/java/com/barberflow/app/adega/conversation/RoomOrderSessionStore.kt`
- Test: `android-app/src/test/java/com/barberflow/app/adega/conversation/OrderConversationCoordinatorTest.kt` (Robolectric sdk 28, `Room.inMemoryDatabaseBuilder(...).allowMainThreadQueries()`)

**Interfaces:**
- Consumes: Task 4; `AppDatabase.dao()` (`insertEvent`, `enqueue`, `conversation`, `saveConversation`, `pendingOutboxForConversation`, `outboxForConversation`, `cancelSupersededOutbox`, `conversationPreferences`, `client`, `saveClient`), `AppDatabase.menus()`.
- Produces:
  - `class RoomOrderSessionStore(db: AppDatabase) : OrderSessionStore` — `conversation_sessions` (`step = state.step.name`, `paused = false`, `bookingKey = state.orderKey`, `clientId`, `updatedAt`; campos de agenda nulos) + `conversation_menus` (`kind = "ORDER_STATE"`, `itemsJson = OrderStateCodec.encode`); `load` lê `kind == "ORDER_STATE"` (outro `kind` = estado novo).
  - `class RoomOrderCustomerWrites(db: AppDatabase, eraser: suspend (clientId: String, conversationId: String, now: Long) -> Boolean) : OrderCustomerWrites` — `confirmName` = `dao.saveClient(client.copy(name, nameConfirmed = true))`; `erase` delega (ponto de encaixe Fase 2/5).
  - `class OrderConversationCoordinator(db: AppDatabase, runner: OrderTurnRunner) : InboundConversationCoordinator` e `class OrderInboundEngine(runnerFactory: (AppDatabase) -> OrderTurnRunner) : InboundConversationEngine { handlesMedia(kind) = kind != MediaKind.TEXT && kind != MediaKind.DELETED }`.
- `process(turn, preservePendingPrompt)` numa `db.withTransaction`: `insertEvent` ignorado → `duplicate = true`; prompt pendente (`PENDING`, não `confirm:`) + `preservePendingPrompt`: (a) em `ASK_NAME` sem nenhuma resposta nossa `SENT`/`UNCERTAIN` → engole e devolve o id pendente; (b) **rajada de endereço**: passo `PAYMENT` ou `CHANGE` vindo de endereço digitado/complemento na turno anterior (`state.address != null && !addressLocked`), entrada de texto que não é opção válida do passo → anexa `", <texto>"` ao endereço (até 240), grava estado, devolve o id pendente sem nova resposta; (c) entrada que não é efetiva para o passo → devolve o id pendente; senão `cancelSupersededOutbox` e roda o `runner`. Em `HANDOFF` com a despedida ainda `PENDING` → devolve o id dela. Resposta → `OutboxEntity("reply:$eventId", conversationId, texto, dedup)` com `dedup = "confirm:$eventId|o:$orderId"` quando `isConfirmation`, senão o próprio id. `withEmojis` e `timeoutMinutes` vêm de `conversation_preferences` (padrão quando nula). `detectedPhone` não nulo → `customers.setDetectedPhone`.

- [ ] **Step 1: Testes que falham** — `duplicate event returns duplicate and writes nothing`, `reply goes to reply outbox with plain dedup`, `confirmation uses confirm dedup with order id`, `address burst is joined before payment prompt is sent` (2 turnos "Rua B, 45" e "portão azul" com o 1º prompt ainda `PENDING` → estado `address == "Rua B, 45, portão azul"`, uma única outbox `PENDING` de pagamento), `burst after prompt was sent is an answer` (prompt marcado `SENT` → "portão azul" no PAYMENT conta como inválido), `name burst before first prompt is swallowed`, `handoff farewell stays deliverable` (despedida `PENDING`, nova mensagem → `outboxId` da despedida, `reply == null`), `state survives coordinator restart` (novo coordenador sobre o mesmo banco continua no `CART`), `foreign menu kind starts fresh`, `media kinds handled` (`handlesMedia(DELETED) == false`, `TEXT == false`, os outros 7 `true`).
- [ ] **Step 2:** em `C:\wt\af3`: `--tests "com.barberflow.app.adega.conversation.OrderConversationCoordinatorTest"` → FALHA.
- [ ] **Step 3:** Implementar (e o dublê da porta).
- [ ] **Step 4:** `--tests "com.barberflow.app.adega.conversation.*"` → PASSA.
- [ ] **Step 5:** Commit `Adega Flow F3 / T5: coordenador Room na porta, rajada de endereco e despedida`.

### Task 6: Travas anti-banimento portadas para o motor de pedido

**Pré-requisito:** a Fase 1 Task 3 (porta no processador) commitada em `adega-f1-curta`. Trazer com `git merge adega-f1-curta`; nos conflitos add/add de `messaging/InboundConversationCoordinator.kt` ficar com a versão da Fase 1 (`git checkout --theirs`) e recompilar. Se a Fase 1 ainda não chegou, fazer a Task 7 antes.

**Files:**
- Test: `android-app/src/test/java/com/barberflow/app/adega/conversation/OrderProcessorSafetyTest.kt` (Robolectric; copiar o `setup` de `OperationalMessageProcessorTest` — banco `af3-safety.db`, cliente, binding ligado e retomado, `FakeAdapter` — trocando o motor por `OrderInboundEngine` com `InMemoryAdega` + `SampleCatalog`)
- Modify: só código da Fase 3 se algum teste revelar defeito (nunca o processador)

**Interfaces:**
- Consumes: `OperationalMessageProcessor(..., conversationEngine = OrderInboundEngine(...))` (Fase 1), Task 5.

- [ ] **Step 1: Testes (portados, mesmo nome do original + prefixo `order`)** — eco: `order robot echo does not pause` (resposta enviada volta como `own` → não pausa); pausa manual: `order owner text pauses and robot stays silent`, `order owner media pauses`; rajada: `order burst of three messages answers once` (3 balões no mesmo lote → 1 envio, o último prompt), `order address burst sends payment once`; outbox incerta: `order uncertain outbox is not resent` (linha `UNCERTAIN` → próximo lote não reenvia; o eco dela não pausa); freios: `order conversation minute limit pauses at 12`, `order conversation hourly limit pauses at 30`, `order global hourly limit stops at 300` (com `MessagingSettings` de teste, como no original); mais `order handoff farewell is delivered then silence`, `order sticker loop sends farewell on third` e `order duplicate confirmation notification creates one order` (mesmo evento "1" no REVIEW duas vezes → 1 pedido, 1 envio `confirm:`).
- [ ] **Step 2:** Rodar em `C:\wt\af3`: `--tests "com.barberflow.app.adega.conversation.OrderProcessorSafetyTest"`; corrigir só no código da Fase 3 até passar.
- [ ] **Step 3:** Rodar também `--tests "com.barberflow.app.messaging.*"` → PASSA (nada da agenda quebrou com o merge).
- [ ] **Step 4:** Commit `Adega Flow F3 / T6: travas anti-banimento provadas no motor de pedido`.

### Task 7: Tela "Testar o robô"

**Files:**
- Create: `android-app/src/main/java/com/barberflow/app/adega/conversation/sample/RobotSimulator.kt`
- Create: `android-app/src/main/java/com/barberflow/app/adega/conversation/sample/TestarRoboDialog.kt`
- Modify: `android-app/src/main/java/com/barberflow/app/SettingsPanel.kt` (botão "Testar o robô da adega" ao lado do exemplo de conversa; abre o diálogo)
- Test: `android-app/src/test/java/com/barberflow/app/adega/conversation/RobotSimulatorTest.kt` (JUnit puro), `android-app/src/test/java/com/barberflow/app/adega/conversation/TestarRoboDialogTest.kt` (Robolectric + Compose, como os testes de `ui/`)

**Interfaces:**
- Consumes: `OrderTurnRunner`, `InMemoryAdega`, `SampleCatalog`.
- Produces:
  - `data class SimBubble(val fromClient: Boolean, val text: String)`
  - `class RobotSimulator(clock: () -> Long = System::currentTimeMillis) { val bubbles: StateFlow<List<SimBubble>>; var withEmojis: Boolean; suspend fun send(text: String); suspend fun sendLocation(); suspend fun sendAudio(); suspend fun sendPhoto(); fun restart() /* cliente novo, banco em memória novo */ }` — bolha do cliente para mídia: `📍 Localização`, `🎤 Mensagem de voz`, `📷 Foto`; resposta `null` (silêncio) não cria bolha; depois do HANDOFF mostra a bolha cinza `"(a loja assume a conversa — no WhatsApp real o robô fica em silêncio)"` uma vez.
  - `@Composable fun TestarRoboDialog(onDismiss: () -> Unit)` — tela cheia: lista de bolhas, campo de texto + Enviar, botões 📍 Localização · 🎤 Áudio · 📷 Foto, chave "Com emojis", "Recomeçar". Aviso fixo no topo: `Conversa de teste com o cardápio de exemplo. Nada aqui vira pedido de verdade.`

- [ ] **Step 1: Testes que falham** — `RobotSimulatorTest`: `hello gets name question` (primeira bolha do robô = `AskName` da Adega do Zé), `full example a runs in the simulator` (envia os textos do cliente do exemplo (a); última bolha começa com `✅ *Pedido #1 recebido, Lucas!*`), `location button feeds location kind` (no `ADDRESS_TEXT`, botão 📍 → bolha `📍 *Localização recebida!*…`), `restart clears bubbles and customer`, `emoji switch changes next reply`. `TestarRoboDialogTest`: digitar "Oi" + Enviar mostra o texto "qual é o seu *nome*?"; o aviso "Nada aqui vira pedido de verdade" aparece.
- [ ] **Step 2:** `--tests "com.barberflow.app.adega.conversation.RobotSimulatorTest" --tests "com.barberflow.app.adega.conversation.TestarRoboDialogTest"` em `C:\wt\af3` → FALHA.
- [ ] **Step 3:** Implementar e ligar o botão no `SettingsPanel`.
- [ ] **Step 4:** Mesmo comando + `--tests "com.barberflow.app.ui.*"` → PASSA.
- [ ] **Step 5:** Commit `Adega Flow F3 / T7: tela Testar o robo com cardapio de exemplo`.

### Task 8: Verificação do conjunto, revisão Opus e `diretor`

- [ ] **Step 1:** Em `C:\wt\af3`, no SHA final: `.\gradlew.bat :android-app:testDebugUnitTest --tests "com.barberflow.app.adega.*" --tests "com.barberflow.app.messaging.*" --tests "com.barberflow.app.conversation.*" --tests "com.barberflow.app.ui.*"` e `:android-app:compileDebugKotlin`; colar a saída. Conferir `git diff --stat main -- android-app/src/main/java/com/barberflow/app/data android-app/schemas` = vazio.
- [ ] **Step 2:** `revisor` (Opus) sobre o diff `e9441a3..<SHA final>`: dinheiro (totais, troco, casco, nunca confirmar sem `Created`), idempotência da confirmação, travas anti-ban (despedida, silêncio, rajada, sem resposta fora de hora), textos contra o roteiro. Achado que bloqueia volta ao executor; re-revisão no SHA novo.
- [ ] **Step 3:** `diretor` com o pedido da sessão-mãe, esta lista de tarefas, os SHAs e os pontos de encaixe → `SEGUE`.
- [ ] **Step 4:** Levar a branch curta para a branch da sessão (`git merge --ff-only adega-f3-curta`), bilhete na pasta de notas do grupo com SHAs e pontos de encaixe.

---

## PAUSA 17/12/2026 ~15:10 (reinício do Claude Code) — onde parou

**Feito e testado (branch `adega-f3-curta` em `C:\wt\af3`):** T1 `8568ef9` (estado + codec, 6 testes verdes), T2 `868f748` (formatter, 55 testes verdes), `0505be6` (MediaKind byte a byte da Fase 1). T1+T2 ainda SEM revisor.

**Em voo na hora da pausa (refazer se não tiver resultado):**
- Gemini T3 — pedido `scratchpad/af3/t3.md`, saída `scratchpad/af3/t3.out` (scratchpad = `C:\Users\Gabriel\AppData\Local\Temp\claude\s\462850194884\scratchpad`). Se `t3.out` não terminar com o patch, relançar.
- Revisor sonnet de T1+T2 (fidelidade dos textos ao roteiro §2/§3) — relançar.
- Pedido da T4 já escrito: `scratchpad/af3/t4.md` (o teste de transcrição LÊ o roteiro §3).

**Ao retomar, nesta ordem:**
1. `git merge refs/heads/claude/adega-fase2-dominio-4d6a97` (5 acréscimos ao contrato, abaixo) e, na T5, `git merge adega-f1-curta` (porta real já commitada em `ae7e47c` — sem dublê; `open(db, isBlocked)` chama `isBlocked` antes de qualquer transição).
2. Ajustar T3 (patch do Gemini) e os pedidos T4/T5 aos acréscimos:
   - **APAGAR** chama `CustomerRepository.eraseClient(clientId, now): EraseResult` (`Erased(anonymizedOrders, openOrdersKept)` | `NotFound`). A Fase 3 NÃO apaga por conta própria: `OrderCustomerWrites.erase` sai; `EraseCustomer` vira chamada a `eraseClient`; `LgpdDeleted` usa `openOrdersKept`.
   - **Pix com titular** (`StoreSettings.pixHolderName = ""`): a decisão 2 cai. Texto do roteiro com `({{pix_holder}})`; titular vazio → sem parênteses. Roteiro §3 NÃO muda na linha da chave Pix.
   - **Total** = só `OrderRules.quote(lines, customerBringsDeposit, deliveryFeeCents): OrderQuote?` em PAYMENT, CHANGE e REVIEW (somar por fora → `TotalChanged` na confirmação). `quote == null` → tratar como estouro (passar à loja).
   - `createOrder` grava telefone = `profile.phone` ou `detectedPhone` do binding: o coordenador continua só chamando `setDetectedPhone`.
   - Ordem do cardápio por Collator pt-BR: nenhuma assinatura muda; conferir a ordem esperada nos testes.

**Revisor de T1+T2 voltou antes do reinício: APROVADO** (57 + 6 testes verdes; textos batem com o roteiro; nenhum teste copiou errado). Não relançar. Ressalvas a fechar junto com a T3:
1. `CartSummary`/`MinOrderNotMet` sem `hasMore`/`hasPrevious`: loja com 8+ categorias perde as de trás e o 11 sai `*11.*`. Acrescentar paginação (Ver mais = 4 + tamanho).
2. Troco negativo em `changeLine` quando o preço sobe depois do troco informado: a máquina revalida `cashChangeForCents > total` ao refazer a revisão e volta a `CHANGE`; formatter omite "levar" se ≤ 0.
3. `Review.subtotalCents/totalCents/containsAlcohol` como parâmetros deixam `copy(cart=…)` incoerente → viram calculados (com o total vindo de `OrderRules.quote`, ver acima).
4. `*` em nome de loja/produto/categoria/bairro quebra o negrito → passar por `whatsappBold` (`ConversationReplyFormatter.kt:36`).
Anotados (sem bloquear): singular "1 unidade"/"1 pedido", texto reserva de `PriceChangedConfirm` vazio e título "*Seu carrinho atualizado:*" no CUTOFF são textos novos → entram na nota de desvios.

**Gemini T3 TERMINOU antes do reinício: NÃO relançar.** Patch (7 arquivos: OrderTurnContext, OrderStateMachine, OrderCheckout, OrderInputParsing + 3 testes), ainda NÃO aplicado nem revisado: `C:\Users\Gabriel\gemini-copias\20261217175907-f7ff55\mudancas.patch` → `git -C "C:/wt/af3" apply <patch>`, testar, ajustar aos 5 acréscimos da Fase 2 e às 4 ressalvas, commitar, revisor Opus.

**Ponto de encaixe APAGAR (combinado com a mãe e a Fase 1, 17/12 ~15:45):** a Fase 1 vai pôr na porta `InboundConversationEngine.clientRetired(db, clientId): Boolean` (padrão `false`). Quando devolve `true`, o processador cria cliente provisório novo no INÍCIO do lote seguinte (nunca troca no meio do lote). Ao trazer o SHA final da Fase 1: `OrderInboundEngine` sobrescreve `clientRetired(db, id) = <cliente da adega>(id)?.anonymizedAt != null` (ler o acesso real da Fase 2: `db.adegaCustomers()` ou equivalente) + teste na T6 com banco de verdade: "oi" → APAGAR → nova mensagem nasce com cliente novo (pergunta o nome, pedido fecha). Até lá: cliente anonimizado = primeiro contato; fechar pedido → `UnknownClient` → passa à loja sem mostrar dado (teste `anonymized client is first contact and order goes to store` na T5).
