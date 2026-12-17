# Adega Flow — Fase 2 (banco e domínio de pedido) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

## ESTADO 17/12 tarde (retomada depois do reinício)

- Tarefas 1–5 feitas e testadas. Tarefa 4 = `f5e3beb` (patch do Gemini revisado linha a linha e aplicado; 69 testes `adega.*` verdes, inclusive as 16 da Tarefa 4).
- Tarefa 6: revisão Opus APROVADO no `6dfd5ef`; `diretor` CORRIGE (A, B, C) → resolvidos em `7696dc2` + notas; falta suíte inteira, re-revisão e re-conferência no SHA final.
- Equipe: Claude 1 (Tarefa 1) + revisores Opus / Gemini 3 (T2+T5, T3, T4).

## CONTRATO PUBLICADO (para as Fases 3 e 4)

**SHA do contrato: `7082251`** (branch `claude/adega-fase2-dominio-4d6a97`; Tarefa 1 = `f83b31d` + `7082251`).
Pacote `com.barberflow.app.adega.domain`, Kotlin puro (sem Room, sem Android). Arquivos em
`android-app/src/main/java/com/barberflow/app/adega/domain/`:

| Arquivo | Tipos e assinaturas |
|---|---|
| `Money.kt` | `object Cents { MAX = 100_000_000L; plus(a,b); times(unit, qty: Int); sum(Iterable<Long>); isValid(v) }` — `addExact`/`multiplyExact` |
| `Catalog.kt` | `enum Temperature { COLD, NATURAL, NONE }` · `Category(id, name, sortOrder=0, active=true)` · `Product(id, categoryId, name, description="", isCombo=false, isAlcoholic=false, temperatureApplies=true, inStock=true, active=true, sortOrder=0)` · `ProductVariant(id, productId, label, naturalPriceCents: Long?, coldPriceCents: Long?, naturalInStock=true, coldInStock=true, hasReturnableDeposit=false, depositPriceCents=0L, active=true, sortOrder=0)` · `MenuOffer(category, product, variant, temperature, unitPriceCents) { depositUnitCents }` · `CatalogSnapshot(categories, products, variants) { category(id); product(id); variant(id); offer(productId, variantId, temperature): MenuOffer?; offers(includeAlcohol=true); offersInCategory(categoryId, includeAlcohol=true); visibleCategories(includeAlcohol=true) }` |
| `Store.kt` | `enum PaymentMethod { PIX, CARD, CASH }` · `StoreSettings(storeName="", isOpen=false, useSchedule=false, alcoholCutoffEnabled=false, alcoholStartMinute=480, alcoholEndMinute=1380, minOrderCents=0, estimatedDeliveryMinMinutes=30, estimatedDeliveryMaxMinutes=45, acceptPix=true, acceptCardOnDelivery=true, acceptCash=true, pixKey="", pixHolderName="", newNumberPixFirst=false, maxOpenOrdersPerClient=2, maxUnitsPerItem=50, inactiveClientRetentionDays=180) { accepts(method); estimatedDeliveryLabel }` · `StoreHours(id, dayOfWeek 1..7, openMinute, closeMinute) { crossesMidnight }` · `Neighborhood(id, name, deliveryFeeCents, sortOrder=0, active=true)` · `enum StoreClosedReason { MANUALLY_CLOSED, OUTSIDE_HOURS }` · `StoreStatus(open, closedReason, alcoholAllowed, nextOpeningAt: ZonedDateTime?)` |
| `Order.kt` | `enum OrderStatus { NEW, ACCEPTED, OUT_FOR_DELIVERY, DELIVERED, CANCELLED; isOpen; countsInCashier; canMoveTo(next) }` · `Order(...)` congelado `{ changeDueCents }` · `OrderItem(...)` · `OrderWithItems(order, items)` · `OrderDraftItem(productId, variantId, temperature, quantity, expectedUnitPriceCents)` · `OrderDraft(orderKey, clientId, conversationId?, items, customerBringsDeposit?, neighborhoodId, deliveryAddress, deliveryReference="", hasLocationPin=false, paymentMethod, cashChangeForCents?=null, expectedTotalCents)` · `sealed OrderRejection` (UnknownClient, InvalidDraft(field), EmptyCart, TooManyLines, StoreClosed(reason), TooManyOpenOrders, NeighborhoodUnavailable, InvalidQuantity, ItemUnavailable, PriceChanged, AgeNotConfirmed, AlcoholCutoff, DepositAnswerMissing, AmountOverflow, BelowMinimum, PaymentNotAccepted, PixPrepayRequired, InsufficientCash, TotalChanged, OrderKeyConflict) · `sealed CreateOrderResult { Created; AlreadyCreated; Rejected }` · `sealed StatusChangeResult { Moved; Unchanged; NotFound; NotAllowed }` |
| `Customer.kt` | `CustomerProfile(clientId, name, phone, nameConfirmed, savedAddress?, savedReference?, savedNeighborhoodId?, age18ConfirmedAt?, lgpdNoticeShownAt?, createdAt, lastOrderAt?, anonymizedAt?)` · `enum AttentionReason { MEDIA, PIX_RECEIPT, LOCATION, LOOP, HUMAN, QUOTA }` |
| `Repositories.kt` | `sealed EraseResult { Erased(anonymizedOrders, openOrdersKept); NotFound }` · `CatalogRepository`, `StoreRepository`, `OrderRepository` (`createOrder(draft, now)`, `moveStatus(orderId, to, now, cancelReason=null)`, `observeOrdersSince`, `ordersBetween`, `order`, `openOrdersForClient`, `lastOrderForClient`), `CustomerRepository` (`profile`, `isNewCustomer`, `confirmAge18`, `markLgpdNoticeShown`, `setDetectedPhone`, `markAttention`, `clearAttention`, `eraseClient(clientId, now): EraseResult`) |

**Acréscimos depois da revisão Opus do contrato (commit seguinte ao 2fe8618; nada publicado mudou):** `EraseResult` + `CustomerRepository.eraseClient` (APAGAR inteiro), `StoreSettings.pixHolderName`, `OrderRules.quote` (única conta do total, para PAYMENT/CHANGE/REVIEW), telefone do pedido = `profile.phone` ou `detectedPhone` do binding, ordem do cardápio por `Collator` pt-BR.

Ainda por vir nesta fase (assinaturas fixadas abaixo, nas Tarefas 2 e 5): `StoreAvailability.evaluate`,
`OrderRules.quote`, `OrderRules.price`, `CashierDay`, `summarizeOrders`. Implementações Room (Tarefa 4): `OrderStore`,
`RoomCatalogRepository`, `RoomStoreRepository`, `RoomCustomerRepository`.

---

**Goal:** Catálogo, loja, horário, pedido e resumo do dia da adega, com banco Room 13→14 ao lado da agenda e testados.

**Architecture:** As regras de dinheiro e de aceite vivem em funções PURAS (`OrderRules`, `StoreAvailability`, `summarizeOrders`) testadas em JUnit puro. O `OrderStore` só carrega o retrato do banco, chama `OrderRules.price` e grava tudo numa `withTransaction`. Tabelas novas entram por `MIGRATION_13_14`, sem tocar nas da agenda (caminho B: a agenda sai e o banco v1 é selado só na Fase 5).

**Tech Stack:** Kotlin 2 / Room 2.6.1 (KSP) / kotlinx-coroutines / JUnit 4 / Robolectric 4.14 (só onde precisa de banco).

**Spec:** `docs/superpowers/specs/2026-12-17-adega-flow-design.md` (D4, D5, D6, §7-bis, §8) e `docs/adega/arquitetura-tecnica.md` §2 (onde diverge da D4, vale a D4).

## Global Constraints

- Dinheiro: sempre `Long` centavos, `Cents.plus/times/sum` (Math.addExact); nada acima de `Cents.MAX` (R$ 1.000.000,00); nunca `Double`.
- Preço, taxa e casco congelados no pedido na confirmação; nada é gravado quando o pedido é recusado.
- `orderKey` = `orders.id`: repetir a mesma confirmação nunca cria segundo pedido nem gasta número.
- Caixa do dia vira às **06:00** hora local; soma só `ACCEPTED`, `OUT_FOR_DELIVERY`, `DELIVERED`.
- Turno com `closeMinute < openMinute` fecha no dia seguinte (15:00–03:00).
- Limites iniciais: 2 pedidos em andamento por cliente, 50 unidades por item, 30 linhas por pedido.
- "Cliente novo" = nenhum pedido `DELIVERED`. `newNumberPixFirst` vem desligado.
- Fuso: `bot_settings.timezone` (padrão `America/Sao_Paulo`).
- Banco: versão 14 por `MIGRATION_13_14`, aditiva; tabelas da agenda intocadas. A tabela `local_audit_events` já é da agenda: os eventos de pedido vão em **`order_events`** (Fase 5 decide o nome no v1).
- Testes de regra em JUnit puro (sem `@RunWith`). Robolectric só para Room, banco **em memória** ou nome de `.db` curto (CANTOPEN no Windows); rodar em `C:\wt\af2`.
- Nada de push, nada de merge em `main`, nada da Fase 3.

## Review Focus

1. Pedido à 01:30 de sábado numa loja 15:00–03:00 de sexta: aceito; domingo 15:00–03:00 cobre segunda 02:00 (dia 7 → 1). → Tarefa 2.
2. Preço trocado pelo dono entre a revisão e o "1 Confirmar": recusa `PriceChanged` e não grava nada. → Tarefas 2 e 4.
3. Mesma confirmação repetida depois que a loja fechou ou o preço mudou: devolve o pedido já gravado (`AlreadyCreated`), sem revalidar. → Tarefa 4.
4. Pedido das 05:59 conta no caixa da véspera; o das 06:00 conta no dia novo; pedido NEW e CANCELLED ficam fora do total. → Tarefa 5.
5. Aparelho com banco v13 cheio (clientes, conversas, agenda): a migração mantém tudo, clientes antigos ganham `createdAt = 0` e campos novos nulos. → Tarefa 3.

---

### Task 1: Contrato do domínio (FEITA — `f83b31d`, `7082251`)

Arquivos do quadro acima + `android-app/src/test/java/com/barberflow/app/adega/domain/DomainContractTest.kt` (9 testes verdes).

### Task 2: StoreAvailability e OrderRules (regras puras) (FEITA — `83fd40a`, junto com a Task 5)

**Files:**
- Create: `android-app/src/main/java/com/barberflow/app/adega/domain/StoreAvailability.kt`
- Create: `android-app/src/main/java/com/barberflow/app/adega/domain/OrderRules.kt`
- Test: `android-app/src/test/java/com/barberflow/app/adega/domain/StoreAvailabilityTest.kt`, `.../OrderRulesTest.kt`

**Interfaces:**
- Consumes: Tarefa 1.
- Produces:
  - `object StoreAvailability { fun evaluate(settings: StoreSettings, hours: List<StoreHours>, now: Instant, zone: ZoneId): StoreStatus; fun isWithinHours(hours: List<StoreHours>, local: LocalDateTime): Boolean; fun alcoholAllowed(settings: StoreSettings, local: LocalTime): Boolean }`
  - `data class OrderRuleInput(val draft: OrderDraft, val catalog: CatalogSnapshot, val settings: StoreSettings, val storeStatus: StoreStatus, val neighborhood: Neighborhood?, val customer: CustomerProfile?, val isNewCustomer: Boolean, val openOrdersForClient: Int)`
  - `data class PricedLine(val offer: MenuOffer, val quantity: Int, val lineTotalCents: Long, val depositLineTotalCents: Long)`
  - `sealed interface PricingOutcome { data class Priced(val lines: List<PricedLine>, val neighborhood: Neighborhood, val subtotalCents: Long, val depositTotalCents: Long, val deliveryFeeCents: Long, val totalCents: Long, val containsAlcohol: Boolean, val needsBottleExchange: Boolean, val pixPrepayRequired: Boolean); data class Rejected(val reason: OrderRejection) }`
  - `data class OrderQuote(val lines: List<PricedLine>, val subtotalCents: Long, val depositTotalCents: Long, val deliveryFeeCents: Long, val totalCents: Long, val containsAlcohol: Boolean, val needsBottleExchange: Boolean)`
  - `object OrderRules { const val MAX_LINES = 30; const val MAX_KEY_CHARS = 64; const val MAX_TEXT_CHARS = 240; fun quote(lines: List<Pair<MenuOffer, Int>>, customerBringsDeposit: Boolean?, deliveryFeeCents: Long): OrderQuote?; fun price(input: OrderRuleInput): PricingOutcome }` — `quote` devolve null em estouro (ArithmeticException ou valor > `Cents.MAX`); é a ÚNICA fórmula do total e `price` a usa.

Regras que o teste não deixa escolher:
- `evaluate`: `!isOpen` → fechada `MANUALLY_CLOSED`, `nextOpeningAt = null`. `useSchedule && !isWithinHours` → `OUTSIDE_HOURS`, `nextOpeningAt` = início do turno mais próximo estritamente depois de `now` nos próximos 7 dias (null se não há turno). `alcoholAllowed` é calculado sempre, aberta ou não.
- `isWithinHours`: turno normal = mesmo dia e `open <= m < close`; turno que vira = (dia do turno e `m >= open`) ou (dia seguinte, com 7→1, e `m < close`).
- `alcoholAllowed`: sem corte → true; com corte, `start <= m < end`, ou, se `end < start`, `m >= start || m < end`.
- `price` checa NESTA ordem e devolve a primeira recusa: `UnknownClient` (perfil nulo, de outro id ou `anonymizedAt != null`) → `InvalidDraft("orderKey")` (vazia ou > 64) → `InvalidDraft("deliveryAddress")` (vazio após trim ou > 240) → `InvalidDraft("deliveryReference")` (> 240) → `InvalidDraft("cashChangeForCents")` (não nulo fora de CASH, ou negativo) → `EmptyCart` → `TooManyLines` → `StoreClosed(reason)` → `TooManyOpenOrders` (`open >= max`) → `NeighborhoodUnavailable` (nulo, inativo ou id diferente) → por linha, na ordem: `InvalidQuantity` (fora de `1..maxUnitsPerItem`), `ItemUnavailable` (`catalog.offer == null`), `PriceChanged` (`expectedUnitPriceCents != offer.unitPriceCents`) → `AgeNotConfirmed` (tem álcool e `customer.age18ConfirmedAt == null`) → `AlcoholCutoff` (tem álcool e `!storeStatus.alcoholAllowed`) → `DepositAnswerMissing` (linha com casco e `customerBringsDeposit == null`) → `AmountOverflow` (`ArithmeticException` ou qualquer valor > `Cents.MAX`) → `BelowMinimum` (subtotal dos produtos < mínimo; casco e taxa não contam) → `PaymentNotAccepted` (`!settings.accepts`) → `PixPrepayRequired` (`newNumberPixFirst && isNewCustomer && método != PIX`) → `InsufficientCash` (`cashChangeForCents != null && <= total`) → `TotalChanged` (`expectedTotalCents != total`).
- Casco: `depositLineTotalCents = depositUnit × qty` só se `customerBringsDeposit == false`; `needsBottleExchange` = há linha com casco e `customerBringsDeposit == true`. Sem linha com casco, a resposta do casco é ignorada.
- `pixPrepayRequired` no `Priced` = `newNumberPixFirst && isNewCustomer` (o método já é PIX nesse caso).

- [ ] **Step 1: Testes que falham** — `OrderRulesTest` também: `quote matches price total` e `quote returns null on overflow`. `StoreAvailabilityTest`: `friday overnight shift covers saturday 1h30` (sexta=5, 900–180; sábado 01:30 → aberta), `sunday overnight shift wraps to monday` (dia 7, 900–180; segunda 02:00 → aberta; segunda 03:00 → fechada), `manual switch closes even inside hours` (`MANUALLY_CLOSED`, `nextOpeningAt` nulo), `outside hours reports next opening` (sexta 12:00 com turno sexta 15:00 → `nextOpeningAt` = sexta 15:00 mesmo dia), `without schedule only the switch matters`, `alcohol window crossing midnight` (start 1080, end 120: 23:00 sim, 01:59 sim, 02:00 não, 17:59 não), `no cutoff always allows alcohol`. `OrderRulesTest` (catálogo do roteiro: Heineken fardo gelada 6490 / natural 5990, Skol litrão gelada 1090 casco 500, gelo 5 kg 1200 sem temperatura; bairro Centro taxa 700; mínimo 3000): `priced order freezes lines fee deposit and total` (1 fardo gelada + 1 gelo, sem casco, Pix → subtotal 7690, taxa 700, total 8390), `deposit charged only when customer has no bottle` (2 litrões, `false` → casco 1000, `needsBottleExchange` false; `true` → casco 0, `needsBottleExchange` true), um teste por recusa da lista acima com o valor esperado no objeto (ex.: `PriceChanged(..., 6490, 6990)`, `BelowMinimum(1200, 3000)`, `InsufficientCash(8390, 8390)`), `first failing rule wins` (loja fechada E preço mudado → `StoreClosed`), `overflowing quantity price is refused not wrapped` (preço `Cents.MAX`, qtd 2 → `AmountOverflow`).
- [ ] **Step 2:** `./gradlew :android-app:testDebugUnitTest --tests "com.barberflow.app.adega.domain.*"` → FALHA (símbolos não existem).
- [ ] **Step 3:** Implementar `StoreAvailability` e `OrderRules` com as assinaturas acima.
- [ ] **Step 4:** Mesmo comando → PASSA.
- [ ] **Step 5:** Commit `Adega Flow Fase 2 / Tarefa 2: regras puras de loja aberta e de preco do pedido`.

### Task 3: Banco 14 — entidades, DAOs e MIGRATION_13_14 (FEITA — `9403f13`, `cf3947d`; main trazida em `443204f`)

**Files:**
- Create: `android-app/src/main/java/com/barberflow/app/adega/data/AdegaEntities.kt` (entidades + mapeadores `toDomain()`/`toEntity()`)
- Create: `android-app/src/main/java/com/barberflow/app/adega/data/AdegaDaos.kt` (`CatalogDao`, `StoreDao`, `OrderDao`, `AdegaCustomerDao`)
- Modify: `android-app/src/main/java/com/barberflow/app/data/AppDatabase.kt` (`ClientEntity`, `MessagingBindingEntity`, `@Database` version 14 + entidades + DAOs, `MIGRATION_13_14`, `open()`)
- Modify: `android-app/src/main/java/com/barberflow/app/LocalDataTransfer.kt:60` (`MAX_SUPPORTED_SCHEMA_VERSION = 14L`)
- Modify: os 9 testes de migração que usam `MIGRATION_12_13` (acrescentar `MIGRATION_13_14` e trocar o `assertEquals(13, ...version)` por 14)
- Create: `android-app/schemas/com.barberflow.app.data.AppDatabase/14.json` (gerado pelo build)
- Test: `android-app/src/test/java/com/barberflow/app/adega/data/AdegaMigrationTest.kt`

**Interfaces:**
- Consumes: Tarefa 1.
- Produces: `AppDatabase.catalog(): CatalogDao`, `store(): StoreDao`, `orders(): OrderDao`, `adegaCustomers(): AdegaCustomerDao`; `AppDatabase.MIGRATION_13_14`; entidades `CategoryEntity`, `ProductEntity`, `ProductVariantEntity`, `NeighborhoodEntity`, `StoreSettingsEntity` (com `nextOrderNumber: Int = 1`), `StoreHoursEntity`, `OrderEntity`, `OrderItemEntity`, `OrderEventEntity`; enums gravados pelo `name`.

Esquema (tipos Room; booleanos INTEGER; enums TEXT):
- `categories(id PK, name, sortOrder, active)`, índice `(active, sortOrder)`.
- `products(id PK, categoryId FK→categories RESTRICT, name, description, isCombo, isAlcoholic, temperatureApplies, inStock, active, sortOrder)`, índice `categoryId`.
- `product_variants(id PK, productId FK→products CASCADE, label, naturalPriceCents INTEGER NULL, coldPriceCents INTEGER NULL, naturalInStock, coldInStock, hasReturnableDeposit, depositPriceCents, active, sortOrder)`, índice `productId`.
- `neighborhoods(id PK, name, deliveryFeeCents, sortOrder, active)`, índice `(active, sortOrder)`.
- `store_settings(singleton PK =1, todos os campos de StoreSettings — inclusive `pixHolderName` —, nextOrderNumber)`.
- `store_hours(id PK, dayOfWeek, openMinute, closeMinute)`, índice `dayOfWeek`.
- `orders(...)` = campos de `Order` (enums como TEXT), sem FK; `UNIQUE(orderNumber)`, índices `(status, createdAt)`, `createdAt`, `(clientId, createdAt)`.
- `order_items(...)` = campos de `OrderItem`, FK `orderId`→orders CASCADE, índice `orderId`.
- `order_events(id PK, kind, orderId NULL, occurredAt)`, índices `orderId`, `occurredAt`; `kind` ∈ ORDER_CREATED, ORDER_ACCEPTED, ORDER_DISPATCHED, ORDER_DELIVERED, ORDER_CANCELLED, CLIENT_ERASED.
- `clients` + `savedAddress TEXT`, `savedReference TEXT`, `savedNeighborhoodId TEXT`, `age18ConfirmedAt INTEGER`, `lgpdNoticeShownAt INTEGER`, `createdAt INTEGER NOT NULL DEFAULT 0`, `lastOrderAt INTEGER`, `anonymizedAt INTEGER` (todos com default no `@ColumnInfo` quando NOT NULL).
- `messaging_bindings` + `detectedPhone TEXT`, `attentionReason TEXT`, `attentionAt INTEGER`.

O SQL de `MIGRATION_13_14` é COPIADO dos `createSql` do `14.json` gerado (é isso que a validação do Room compara). A migração é só `CREATE TABLE`/`CREATE INDEX`/`ALTER TABLE ADD COLUMN`: nenhum `DROP`, nenhum `UPDATE` de dado.

DAOs (o que a Tarefa 4 usa): `CatalogDao` — flows e listas de categorias/produtos/variações, `upsert*`, `category/product/variant(id)`, `setProductInStock(id, inStock): Int`, `setVariantNaturalInStock(id, v): Int`, `setVariantColdInStock(id, v): Int`. `StoreDao` — `settings(): StoreSettingsEntity?`, `settingsFlow()`, `upsertSettings`, `setOpen(open): Int`, `incrementOrderNumber(): Int`, turnos e bairros (flow, lista, upsert, por id, delete de turno). `OrderDao` — `insertOrder` (ABORT), `insertItems`, `insertEvent`, `order(id)`, `items(orderId)`, `updateOrder`, `ordersSinceFlow(from)`, `ordersBetween(from, until)`, `openOrdersForClient(clientId)`, `lastNonCancelledOrderForClient(clientId)`, `deliveredCountForClient(clientId)`, `cancelConfirmationsForOrder(clientId, orderId): Int` (mesma forma do `cancelConfirmationsForAppointment` com o marcador `|o:`). `AdegaCustomerDao` — `client(id)`, `rememberDelivery(clientId, address, reference, neighborhoodId, at): Int` (também grava `lastOrderAt`), `confirmAge18(id, at): Int` (só se nulo), `markLgpdNotice(id, at): Int`, `setDetectedPhone(conversationId, phone): Int`, `markAttention(conversationId, reason, at): Int`, `clearAttention(conversationId): Int`.

- [ ] **Step 1: Teste que falha** — `AdegaMigrationTest` (Robolectric, `@Config(sdk = [28])`, nome `af-m14.db`): cria o banco pelo `13.json` (mesmo padrão do `PaymentMigrationTest`), insere 1 cliente, 1 binding, 1 serviço/profissional/agendamento; abre com `MIGRATION_13_14`; afirma versão 14, os dados antigos iguais, `createdAt == 0` e campos novos nulos no cliente, `detectedPhone`/`attentionReason` nulos no binding; insere categoria → produto → variação → pedido → item pelos DAOs e lê de volta; apagar o pedido apaga os itens (CASCADE).
- [ ] **Step 2:** Rodar só esse teste → FALHA.
- [ ] **Step 3:** Entidades, DAOs, `AppDatabase` 14; build gera `14.json`; copiar os `createSql` para `MIGRATION_13_14`.
- [ ] **Step 4:** `--tests "com.barberflow.app.adega.*" --tests "com.barberflow.app.data.*" --tests "com.barberflow.app.LocalDataTransfer*"` → PASSA.
- [ ] **Step 5:** Commit `Adega Flow Fase 2 / Tarefa 3: banco 14 com catalogo, loja e pedido ao lado da agenda`.

### Task 4: OrderStore e repositórios Room (FEITA — `f5e3beb`)

**Files:**
- Create: `android-app/src/main/java/com/barberflow/app/adega/data/OrderStore.kt` (`class OrderStore(db: AppDatabase) : OrderRepository`)
- Create: `android-app/src/main/java/com/barberflow/app/adega/data/RoomAdegaRepositories.kt` (`RoomCatalogRepository`, `RoomStoreRepository`, `RoomCustomerRepository`)
- Test: `android-app/src/test/java/com/barberflow/app/adega/data/OrderStoreTest.kt`, `.../AdegaRepositoriesTest.kt` (Robolectric, `Room.inMemoryDatabaseBuilder(...).allowMainThreadQueries()`)

**Interfaces:**
- Consumes: Tarefas 1, 2 (`OrderRules.price`, `StoreAvailability.evaluate`), 3 (DAOs).
- Produces: as quatro implementações das interfaces de `Repositories.kt`.

`createOrder(draft, now)` dentro de UMA `db.withTransaction`: (1) `orders.order(draft.orderKey)` existe → mesmo `clientId` e mesmas linhas (productId, variantId, temperatura, quantidade, na ordem) e mesmo método → `AlreadyCreated`; senão `OrderKeyConflict`. Sem revalidar nada. (2) monta o `OrderRuleInput` lendo catálogo, settings (padrão se não há linha; cria a linha padrão), turnos, bairro, perfil, `deliveredCount == 0`, `openOrdersForClient.size`, `StoreAvailability.evaluate(..., Instant.ofEpochMilli(now), zone)`; (3) `Rejected` → retorna sem gravar; (4) `Priced` → número = `nextOrderNumber`, `incrementOrderNumber`, insere `Order` (`id = orderKey`, status NEW, `createdAt = now`, nome/18+ do perfil, telefone = `profile.phone` ou, vazio, o `detectedPhone` do binding de `draft.conversationId` (ou ""), `estimatedDeliveryLabel` da loja, `neighborhoodName` congelado) + itens (`id = "$orderKey:$index"`) + evento `ORDER_CREATED` (`id = "created:$orderKey"`) + `rememberDelivery`. Settings ausente nunca impede gravar o número 1.

`moveStatus`: `NotFound` / `Unchanged` (já está lá) / `NotAllowed` / `Moved` gravando `acceptedAt`, `dispatchedAt`, `deliveredAt` ou `cancelledAt`+`cancelReason` (≤ 240), evento `ORDER_<...>` com id `"<kind>:<orderId>"`; ao cancelar, `cancelConfirmationsForOrder`. Ao fechar (DELIVERED/CANCELLED) pedido de cliente com `anonymizedAt != null`, anonimiza o pedido na mesma transação.

`eraseClient` (`RoomCustomerRepository`): exatamente o KDoc de `CustomerRepository.eraseClient`, numa `withTransaction`; DAO novo em `AdegaCustomerDao`/`OrderDao` conforme precisar.

- [ ] **Step 1: Testes que falham** — `OrderStoreTest`: `creates order with frozen values and sequential numbers` (2 pedidos → #1 e #2, preço mudado depois não altera o gravado), `same key twice returns the stored order without spending a number` (e também depois de fechar a loja e mudar o preço), `same key with other cart is a conflict`, `rejection writes nothing` (preço mudou → nenhuma linha em orders/order_items/order_events e `nextOrderNumber` igual), `concurrent confirmations of the same key create one order` (2 `async` em `Dispatchers.IO`), `saves customer address after order`, `status queue stamps times and cancel drops pending confirmation` (outbox `confirm:e1|o:<id>` PENDING vira CANCELLED; `confirm:e2|o:outro` fica), `delivered order turns customer into returning customer`, `phone falls back to detected phone of the conversation`, `erase anonymizes closed orders keeps open one until delivered and clears conversation` (pedido entregue anonimizado na hora, valores iguais; pedido aceito mantém endereço e é anonimizado ao entregar; sessão/menu apagados; binding com label "Conversa" e sem telefone; evento CLIENT_ERASED; `createOrder` depois → UnknownClient). `AdegaRepositoriesTest`: estoque por temperatura via `setVariantInStock`, `saveProduct` com categoria inexistente → false, `saveSettings` não mexe no contador, `confirmAge18` não sobrescreve a primeira data, `timeZone` inválido cai em America/Sao_Paulo, `markAttention`/`setDetectedPhone`.
- [ ] **Step 2:** Rodar → FALHA.
- [ ] **Step 3:** Implementar.
- [ ] **Step 4:** `--tests "com.barberflow.app.adega.*"` → PASSA.
- [ ] **Step 5:** Commit `Adega Flow Fase 2 / Tarefa 4: OrderStore transacional e repositorios Room`.

### Task 5: Resumo do dia (caixa às 06:00) (FEITA — `83fd40a`)

**Files:**
- Create: `android-app/src/main/java/com/barberflow/app/adega/domain/OrdersTodaySummary.kt`
- Test: `android-app/src/test/java/com/barberflow/app/adega/domain/OrdersTodaySummaryTest.kt`

**Interfaces:**
- Produces: `object CashierDay { const val TURNOVER_HOUR = 6; fun businessDate(atEpochMs: Long, zone: ZoneId): LocalDate; fun window(date: LocalDate, zone: ZoneId): CashierWindow }` · `data class CashierWindow(val fromEpochMs: Long, val untilEpochMs: Long)` (até exclusivo) · `data class PaymentTotals(val count: Int, val totalCents: Long)` · `data class OrdersTodaySummary(val businessDate: LocalDate, val cashierOrderCount: Int, val cashierTotalCents: Long, val byPayment: Map<PaymentMethod, PaymentTotals>, val newOrderCount: Int, val cancelledCount: Int)` · `fun summarizeOrders(orders: List<Order>, businessDate: LocalDate, zone: ZoneId): OrdersTodaySummary`
- `byPayment` sempre com as 3 formas (zeros inclusos). Só entram pedidos com `createdAt` dentro da janela; o total e `byPayment` somam só `countsInCashier`, com `Cents.plus`.

- [ ] **Step 1: Testes que falham** — `05h59 counts in previous day and 06h00 in the new one`, `only accepted out and delivered enter the cashier` (NEW e CANCELLED só nos contadores próprios), `totals split by payment with zero rows present`, `window is 24h from 06h local` (17/12/2026 → [17/12 06:00, 18/12 06:00) em America/Sao_Paulo).
- [ ] **Step 2–4:** rodar → falha; implementar; rodar → passa.
- [ ] **Step 5:** Commit `Adega Flow Fase 2 / Tarefa 5: resumo do dia por forma de pagamento com caixa as 6h`.

### Task 6: Revisão Opus no SHA final e conferência do conjunto (`diretor`)

- [ ] **Step 1:** Suíte das classes tocadas em `C:\wt\af2` no SHA final: `--tests "com.barberflow.app.adega.*" --tests "com.barberflow.app.data.*" --tests "com.barberflow.app.LocalDataTransfer*"` + `:android-app:compileDebugKotlin`; colar a saída.
- [ ] **Step 2:** `revisor` (Opus) sobre o diff `bf8ec76..<SHA final>`: dinheiro, migração, transação, idempotência. Achado que bloqueia volta ao executor; re-revisão no SHA novo.
- [ ] **Step 3:** `diretor` com o pedido original, esta lista de tarefas e os SHAs → `SEGUE`.

## Herança para as outras fases (revisão Opus de `ff168c2`: APROVADO com ressalva)

Corrigido nesta fase:
- a restauração da cópia de segurança zerava as colunas novas de `clients` e `messaging_bindings` (inclusive `anonymizedAt`), o que "desfazia" o APAGAR — `bcc0766`, teste `AdegaBackupRoundTripTest`;
- (achado A do `diretor`) o APAGAR agora limpa o texto (`body`) das mensagens encerradas da conversa no `outbox` (SENT/FAILED/CANCELLED); PENDING e UNCERTAIN ficam — `7696dc2`, dentro do `eraseClient` (a Fase 3 usa o `eraseClient` como APAGAR inteiro e não escreve o seu);
- (achado B do `diretor`) a consulta da agenda `cancelConfirmationsForAppointment` passou a poupar chaves `|o:` — `7696dc2`. A agenda nunca cria `|o:`, então nada muda para ela.
Teste dos dois: `EraseOutboxAndAgendaCancelTest`. Controle gravado em `controle-7696dc2.log` (os 3 testes novos falham com os arquivos antigos).

Fica para outras fases (nada disso tem dano hoje, porque nenhum código de produção chama OrderStore/eraseClient ainda):
1. **Fase 1 (processador)** — religar a conversa a um cliente NOVO no lote seguinte quando o cliente do binding tem `anonymizedAt != null`. Sem isso, quem apagou os dados nunca mais consegue pedir (`UnknownClient`). Hoje não há código nem teste disso em branch nenhuma.
2. ~~Fase 3 — agenda cancelando `|o:`~~ → resolvido aqui (`7696dc2`).
3. ~~Fase 3 — texto do `outbox` no APAGAR~~ → resolvido aqui (`7696dc2`). Atenção da Fase 1: se ela criar o estado `MANUAL_NOTIFY`, ele NÃO é limpo (a consulta só toca SENT/FAILED/CANCELLED).
4. **Fase 3** — reusar a mesma `orderKey` depois de o cliente mudar endereço/troco/casco devolve o pedido antigo (`matchesExisting` compara só cliente, pagamento e linhas, como o plano pede): a chave tem de mudar quando o resumo muda.
5. **Fase 3** — se o APAGAR chegar a fazer `DELETE` físico do cliente, trocar a condição do `moveStatus` (`OrderStore.kt`) para `client == null || anonymizedAt != null`.
6. **Fase 4 (telas)** — impedir `newNumberPixFirst` ligado sem chave Pix (cliente novo nunca consegue pedir).
7. **Fase 5** — cópia de segurança ainda não leva pedidos, cardápio, loja, bairros e turnos.
