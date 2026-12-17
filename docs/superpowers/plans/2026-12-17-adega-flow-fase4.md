# Adega Flow — Fase 4 (telas do dono da adega) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** O dono da adega usa no celular as abas Pedidos, Cardápio, Clientes e Adega e a folha do pedido, como desenhadas em `docs/design/2026-12-adega/01, 02, 03, 06`, tudo lendo e gravando nos repositórios Room da Fase 2.

**Architecture:** A casca atual ganha um **modo** (`AppMode.BARBEARIA` | `AppMode.ADEGA`). O app instalado (`AppEntry`) abre em `ADEGA`; os testes antigos de tela continuam abrindo em `BARBEARIA` (padrão), então as ~8,8 mil linhas de teste da agenda seguem verdes até a Fase 5 apagar a agenda. Toda regra que mexe com dinheiro, texto de mensagem, estado do pedido e trava do Pix vive em funções PURAS em `adega/ui/*Presentation*.kt` testadas em JUnit puro; as telas Compose só desenham o modelo e chamam os repositórios. Nada de esquema novo.

**Tech Stack:** Kotlin 2 / Jetpack Compose (BOM 2024.12.01, material3, material-icons-extended) / Room 2.6.1 / JUnit 4 / Robolectric 4.14 (só testes de tela).

**Spec:** `docs/superpowers/specs/2026-12-17-adega-flow-design.md` (D4, D7, D8, §7-bis.3, §8), `docs/adega/arquitetura-tecnica.md` §4 e §5 (linha da Fase 4), `docs/adega/roteiro-conversa.md` §4–5 (textos exatos), contrato do domínio no topo de `docs/superpowers/plans/2026-12-17-adega-flow-fase2.md`. Telas aprovadas: `docs/design/2026-12-adega/01-pedidos.png`, `02-cardapio.png`, `03-adega.png`, `06-pedido-aberto.png` (04/05 são a conversa: Fase 3).

## Global Constraints

- **NÃO mudar o esquema do banco** (nenhuma entidade, coluna, DAO com SQL novo de escrita em tabela nova, versão). Faltou algo → parar e avisar a sessão-mãe.
- **NÃO tocar** `adega/conversation/*` (Fase 3) nem `adega/domain/*`; em `adega/data/*` só o que a Task 2b define (consulta só-leitura + APAGAR do MANUAL_NOTIFY).
- Dinheiro: sempre `Long` centavos; somar com `Cents.plus/sum`; nunca `Double`/`Float`. Exibição `R$ 1.284,90` (pt-BR, milhar com ponto, centavos com vírgula). No cartão escuro e nos chips de resumo, `,00` some (`R$ 1.284`), mas **centavos diferentes de zero nunca somem** (`R$ 1.284,90`).
- Caixa do dia: `CashierDay.businessDate(now, zone)` + `summarizeOrders(...)` da Fase 2 (vira às **06:00**; soma só aceito, saiu e entregue). Nenhuma soma de caixa fora dessas funções.
- Estado do pedido só muda por `OrderRepository.moveStatus` (nunca `updateOrder` direto); `Unchanged` é sucesso silencioso; `NotAllowed`/`NotFound` viram aviso.
- "Avisar cliente": grava `ManualNotifyEcho.record(db, conversationId, texto)` ANTES de abrir o WhatsApp Business (`com.whatsapp.w4b`), com o MESMO texto que vai pré-preenchido.
- Herança da Fase 2: **"Cliente novo paga Pix antes" (`newNumberPixFirst`) nunca fica ligado sem Pix aceito com chave** (`settings.accepts(PIX)`).
- Estilo de mensagem v1 = só "com emojis"/"sem emojis" (§7-bis.5), gravado em `conversation_preferences.stylePresetId` (`"PADRAO"` = com, `"ENXUTO"` = sem; também `styleEmojis` = true/false). É o que a Fase 3 lê (`ConversationStyles.usesDecorativeEmojis`).
- Cor e tokens: `BarberTheme` (já é vinho `#8E2A3B` desde a Fase 0). Interruptor ligado verde (`BarberColors.Ok`), como nos PNG.
- Testes de regra: JUnit puro, sem `@RunWith`. Testes de tela: Robolectric `@Config(sdk = [34])` herdando `ShellHarness`, **poucos** (memória: `forkEvery = 25`, heap 2 GB). Rodar em `C:\wt\af4` com `JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=C:\rt`, só com > 2 GB livres.
- Textos para o dono em português simples; sem jargão na tela.
- Commits na branch `adega-f4-curta` (worktree `C:\wt\af4`); sem push; sem merge na `main`.

## Review Focus

1. **Pedido aberto de ontem às 23h, olhado hoje às 06:10:** some do caixa (virou o dia) mas CONTINUA na fila até alguém aceitar/entregar/cancelar. → Task 2 (`buildOrdersBoard`) teste `open order from previous business day stays in queue but not in cashier`.
2. **Toque duplo em "Aceitar"/"Entregue"** (ou dois aparelhos): o segundo toque devolve `Unchanged` e não mostra erro nem muda nada. → Task 3 teste `double tap accept is silent`.
3. **Desligar o Pix ou apagar a chave com "Cliente novo paga Pix antes" ligado:** a trava desliga junto (senão cliente novo nunca consegue pedir) e o dono é avisado. → Task 2 (`applyPixGuard`) testes + Task 5 teste de tela.
4. **Pedido sem telefone conhecido ou de cliente apagado (LGPD, `conversationId == null`):** "Avisar cliente" abre o compartilhamento do WhatsApp Business sem `wa.me`; sem conversa não grava eco e não quebra. → Task 2 (`waMeDigits`) + Task 3 teste.
5. **Preço digitado "6,5", "6.50", "R$ 1.000,00", "abc", "-3", "99999999,99"** no cardápio, taxa e mínimo: aceita os três primeiros como 650 / 650 / 100000, recusa o resto sem gravar. → Task 2 (`parseBrlCents`) teste.

---

### Task 1: Casca em modo Adega (abas, voltar, rota)

**Files:**
- Modify: `android-app/src/main/java/com/barberflow/app/ui/shell/AppShell.kt` (enum `MainTab` + `AppMode` + parâmetro `tabs` + ícones)
- Modify: `android-app/src/main/java/com/barberflow/app/ui/shell/AppNavigationState.kt` (campo `home`)
- Modify: `android-app/src/main/java/com/barberflow/app/OperationalApp.kt` (parâmetro `mode`, rotas das 3 abas novas, orientação inicial desligada em ADEGA, "concluir" vai para `home`)
- Modify: `android-app/src/main/java/com/barberflow/app/AppEntry.kt:63` (`OperationalApp(db, mode = AppMode.ADEGA)`)
- Create (esqueletos que as Tasks 3–5 substituem): `android-app/src/main/java/com/barberflow/app/adega/ui/PedidosScreen.kt`, `.../adega/ui/CardapioScreen.kt`, `.../adega/ui/AdegaScreen.kt` — cada um só com `TabHeader` (título "Pedidos"/"Cardápio"/"Sua adega")
- Modify: `android-app/src/test/java/com/barberflow/app/ui/ShellHarness.kt` (`ShellTestActivity.mode: AppMode = BARBEARIA`, repassado ao `OperationalApp`, zerado no `setUp`)
- Modify: `android-app/src/test/java/com/barberflow/app/ui/AppNavigationStateTest.kt`
- Test: `android-app/src/test/java/com/barberflow/app/adega/ui/AdegaShellTest.kt`

**Interfaces:**
- Produces:
  - `enum class MainTab(val label: String) { HOJE("Hoje"), AGENDA("Agenda"), CLIENTES("Clientes"), BARBEARIA("Barbearia"), PEDIDOS("Pedidos"), CARDAPIO("Cardápio"), ADEGA("Adega") }`
  - `enum class AppMode(val tabs: List<MainTab>, val home: MainTab) { BARBEARIA(listOf(HOJE, AGENDA, CLIENTES, BARBEARIA), HOJE), ADEGA(listOf(PEDIDOS, CARDAPIO, CLIENTES, ADEGA), PEDIDOS); val initialState: AppNavigationState }` — `ADEGA.initialState = AppNavigationState(Destination.Tab(PEDIDOS), PEDIDOS, home = PEDIDOS)`.
  - `AppShell(state, onStateChange, backBlocked = false, tabs: List<MainTab> = AppMode.BARBEARIA.tabs, content)`.
  - `AppNavigationState(..., home: MainTab = MainTab.HOJE)`; `navigate`/`openBarbearia`/`onBack` preservam `home`; `onBack` de uma aba ≠ `home` vai para `Tab(home)`, da `home` devolve `null`; Instalação volta para `origin`. `encode()` devolve 8 itens (o 8º = `home.name`); `decode` aceita 7 (legado → `home = HOJE`) ou 8.
  - `OperationalApp(db, initialState = null, mode: AppMode = AppMode.BARBEARIA)` (e a sobrecarga interna com `dataFlows` ganha o mesmo `mode`). Em `ADEGA`: estado inicial `mode.initialState` (sem orientação inicial da barbearia), abas `PEDIDOS -> PedidosScreen(db, data, host)`, `CARDAPIO -> CardapioScreen(db, host)`, `ADEGA -> AdegaScreen(db, data, host)`, `CLIENTES -> ClientesScreen(db, data, host)` (a de hoje, sem mudança).
  - Assinaturas fixas das telas (Tasks 3–5 mantêm): `@Composable internal fun PedidosScreen(db: AppDatabase, data: AppData, host: ScreenHost)`, `@Composable internal fun CardapioScreen(db: AppDatabase, host: ScreenHost)`, `@Composable internal fun AdegaScreen(db: AppDatabase, data: AppData, host: ScreenHost)`.
- Ícones da barra: Pedidos `Icons.Outlined.ReceiptLong`, Cardápio `Icons.Outlined.MenuBook`, Clientes `Icons.Outlined.Person`, Adega `Icons.Outlined.Liquor` (garrafa, mais perto do PNG; se não existir no BOM, `WineBar`).

- [ ] **Step 1: Testes que falham** — `AppNavigationStateTest`: `adega back from cardapio goes to pedidos and from pedidos closes` (`AppMode.ADEGA.initialState.navigate(Tab(CARDAPIO)).onBack() == Tab(PEDIDOS)` com `home = PEDIDOS`; `initialState.onBack() == null`), `adega instalacao returns to origin tab` (de ADEGA abre Instalação → volta `Tab(ADEGA)`), `home survives encode decode` (round-trip de todos os destinos com `home = PEDIDOS`), `legacy seven item bundle decodes as barbershop home` (o `encode()` antigo de 7 itens → `home == HOJE`). `AdegaShellTest` (Robolectric, `ShellTestActivity.mode = ADEGA`, `launch(null)`): `adega mode shows the four adega tabs` (mostra "Pedidos", "Cardápio", "Clientes", "Adega"; não mostra "Agenda", "Barbearia"), `adega back from adega tab returns to pedidos`.
- [ ] **Step 2:** `.\gradlew :android-app:testDebugUnitTest --tests "com.barberflow.app.ui.AppNavigationStateTest" --tests "com.barberflow.app.adega.ui.AdegaShellTest"` → FALHA (símbolos não existem).
- [ ] **Step 3:** Implementar conforme Interfaces.
- [ ] **Step 4:** Mesmo comando → PASSA; depois `--tests "com.barberflow.app.ui.*"` → PASSA (a casca da barbearia não mudou).
- [ ] **Step 5:** Commit `Adega Flow Fase 4 / Tarefa 1: casca em modo adega com as quatro abas`.

### Task 2: Regras puras das telas (dinheiro, fila, caixa, textos, trava do Pix)

Toca dinheiro e estado do pedido → **revisão Opus obrigatória**.

**Files:**
- Create: `android-app/src/main/java/com/barberflow/app/adega/ui/AdegaMoney.kt`
- Create: `android-app/src/main/java/com/barberflow/app/adega/ui/OrderPresentation.kt`
- Create: `android-app/src/main/java/com/barberflow/app/adega/ui/OrderMessages.kt`
- Create: `android-app/src/main/java/com/barberflow/app/adega/ui/StorePresentation.kt`
- Test: `android-app/src/test/java/com/barberflow/app/adega/ui/AdegaMoneyTest.kt`, `OrderPresentationTest.kt`, `OrderMessagesTest.kt`, `StorePresentationTest.kt` (JUnit puro)

**Interfaces:**
- Consumes: Fase 2 — `Cents`, `Order`, `OrderItem`, `OrderWithItems`, `OrderStatus`, `PaymentMethod`, `Temperature`, `CatalogSnapshot`, `Product`, `ProductVariant`, `StoreSettings`, `StoreHours`, `Neighborhood`, `StoreStatus`, `CashierDay`, `summarizeOrders`, `OrdersTodaySummary`.
- Produces:
  - `object AdegaMoney { fun format(cents: Long): String /* "R$ 1.284,90", "R$ 0,00", "-R$ 5,00" nunca acontece: negativo lança */; fun formatShort(cents: Long): String /* sem ",00" quando inteiro */; fun parseBrlCents(raw: String): Long? /* aceita "6,5" "6,50" "6.50" "R$ 1.000,00" "1000"; null se vazio, letra, negativo, > Cents.MAX ou > 2 casas */; fun inputText(cents: Long): String /* "6,50" para pôr no campo */ }`
  - `enum class OrderBadge(val text: String) { NEW_CUSTOMER("CLIENTE NOVO"), CHECK_ID("CONFERIR DOCUMENTO"), BOTTLE_EXCHANGE("TROCAR CASCO"), PIX_CHECK("PIX — CONFERIR NO BANCO"), LOCATION("LOCALIZAÇÃO NA CONVERSA") }`
  - `enum class OrderAction { ACCEPT, REJECT, DISPATCH, DELIVER, CANCEL, NOTIFY_CUSTOMER, SEND_TO_COURIER }`
  - `data class OrderCardModel(val orderId: String, val header: String /* "#24 · 21:38 · há 2 min" */, val statusLabel: String /* "NOVO" | "ACEITO" | "SAIU PARA ENTREGA" | "ENTREGUE" | "CANCELADO" */, val customerName: String, val itemLines: List<String> /* "1× Heineken 350 ml · fardo c/ 12 · gelada" */, val addressLine: String /* "Jardim América · Rua das Flores, 120 — portão azul" */, val paymentChip: String /* "Dinheiro · troco p/ R$ 100" | "Pix" | "Cartão" | "Dinheiro" */, val badges: List<OrderBadge>, val totalText: String, val actions: List<OrderAction>)`
  - `fun orderCardModel(order: OrderWithItems, nowEpochMs: Long, zone: ZoneId): OrderCardModel` — ações por status: NEW → [REJECT, ACCEPT]; ACCEPTED → [DISPATCH, SEND_TO_COURIER, CANCEL]; OUT_FOR_DELIVERY → [DELIVER, NOTIFY_CUSTOMER, SEND_TO_COURIER, CANCEL]; DELIVERED/CANCELLED → []. ("Avisar cliente" só depois de "Saiu": o texto diz "saiu para entrega".) "há N min" só até 59 min; depois some.
  - `data class OrderSheetModel(val card: OrderCardModel, val steps: List<Pair<String, StepState>> /* Novo, Aceito, Saiu, Entregue */, val lines: List<Pair<String, String>> /* item → "R$ 69,90", "Entrega Jardim América" → taxa, "Casco (2)" → valor só se > 0 */, val totalText: String, val addressBlock: String, val paymentLine: String /* roteiro §4.1 payment_owner_line */, val documentWarning: String?, val primaryAction: OrderAction?)`; `enum class StepState { DONE, CURRENT, TODO }`; `fun orderSheetModel(order: OrderWithItems, nowEpochMs: Long, zone: ZoneId): OrderSheetModel`. `paymentLine`: Pix `"Pix — CONFERIR NO BANCO ANTES DE SAIR"`; cartão `"Cartão na maquininha (levar maquininha)"`; dinheiro sem troco `"Dinheiro (sem troco)"`; com troco `"Dinheiro · levar troco de R$ 10,10"` (o valor = `order.changeDueCents`). `documentWarning` = `"CONFERIR DOCUMENTO com foto na entrega: tem bebida alcoólica."` se `containsAlcohol`. Pedido CANCELADO: steps todos TODO e `primaryAction = null`.
  - `data class CashierCardModel(val orderCount: Int, val totalText: String, val breakdown: String /* "Pix R$ 612 · Cartão R$ 430 · Dinheiro R$ 242" */)`
  - `data class OrdersBoard(val cashier: CashierCardModel, val newCount: Int, val queue: List<OrderWithItems> /* em andamento: NEW (mais antigo primeiro), depois ACCEPTED, depois OUT_FOR_DELIVERY */, val closedToday: List<OrderWithItems> /* entregues e cancelados do dia de caixa, mais novos primeiro */)`
  - `fun ordersBoardFrom(nowEpochMs: Long, zone: ZoneId): Long` = `CashierDay.window(businessDate(now)).fromEpochMs` (início do dia de caixa). A fila vem de `OrderStore.observeOpenOrders()` (Task 2b), sem janela; `buildOrdersBoard` recebe a UNIÃO (sem repetir id) dos abertos com os do dia de caixa.
  - `fun buildOrdersBoard(orders: List<OrderWithItems>, nowEpochMs: Long, zone: ZoneId): OrdersBoard` — o caixa vem SÓ de `summarizeOrders(orders.map { it.order }, CashierDay.businessDate(now, zone), zone)` (`orderCount = cashierOrderCount`, total = `cashierTotalCents`, quebra na ordem Pix · Cartão · Dinheiro com `formatShort`).
  - `object OrderMessages { fun courierText(order: OrderWithItems, withEmojis: Boolean, zone: ZoneId): String; fun customerDispatchText(order: OrderWithItems, withEmojis: Boolean): String; fun waMeDigits(phone: String): String? }` — textos EXATOS do `roteiro-conversa.md` §4.2 e §5, linhas condicionais removidas sem deixar linha em branco dupla; `bottle_qty` = soma das quantidades dos itens com `hasReturnableDepositSnapshot && customerBringsDeposit == true`, `bottle_word` = "casco"/"cascos"; `{{name}}` = primeiro nome de `customerNameSnapshot` (vazio → frase sem ", nome"); itens sem preço `• 1x Heineken 350 ml (fardo c/ 12) · gelada` (temperatura NONE sem sufixo). `waMeDigits`: só dígitos; 10–11 dígitos ganham `55`; aceita 12–15; resto null.
  - `fun applyPixGuard(before: StoreSettings, after: StoreSettings): PixGuardResult` com `data class PixGuardResult(val settings: StoreSettings, val notice: String?)` — se `after.newNumberPixFirst && !after.accepts(PIX)`: se a trava acabou de ser LIGADA (`!before.newNumberPixFirst`) → devolve `before` + `"Para exigir Pix antes, ligue o Pix e cadastre a chave."`; se o Pix/chave acabou de sair → devolve `after.copy(newNumberPixFirst = false)` + `"Cliente novo paga Pix antes foi desligado: sem Pix não dá para exigir."`. Senão `after`, `null`.
  - `fun hoursLabel(useSchedule: Boolean, hours: List<StoreHours>): String` ("Sem horário" se `!useSchedule` ou vazio; "17h às 2h" se todos os turnos iguais; "17h30 às 2h" com minutos; senão "N turnos"); `fun neighborhoodsLabel(list: List<Neighborhood>): String` (ativos: "8 bairros · R$ 5 a 12", "1 bairro · R$ 7", "Nenhum bairro"); `fun alcoholLabel(s: StoreSettings): String` ("Desligado" | "22h às 8h"); `fun deliveryTimeLabel(s)` = `s.estimatedDeliveryLabel`; `fun productPriceLine(product: Product, variants: List<ProductVariant>): String` (uma variação: `"R$ 9,99"`; várias: `"Lata R$ 6,50 · Fardo 12 R$ 69,90"`; preço = natural, senão gelada; gelada diferente da natural acrescenta `" (gelada R$ 6,90)"`; casco `" · sem casco para trocar + R$ 8"`; combo `" · preço fechado"`); `fun productSubtitle(product, variants): String` ("Gelada ou natural" | "Retornável · gelada ou natural" | "Combo" | "Só natural" | "" ).

- [ ] **Step 1: Testes que falham** (valores do roteiro e do PNG):
  - `AdegaMoneyTest`: `format groups thousands` (128490 → "R$ 1.284,90"; 0 → "R$ 0,00"), `short drops only zero cents` (128400 → "R$ 1.284"; 128490 → "R$ 1.284,90"), `parse accepts brazilian forms` ("6,5"→650, "6,50"→650, "6.50"→650, "R$ 1.000,00"→100000, "1000"→100000), `parse refuses garbage` ("", "abc", "-3", "6,555", "99999999,99" (> MAX) → null).
  - `OrderPresentationTest` (pedido #24 do PNG: Heineken fardo gelada 6990 + Gelo 1400, Jardim América taxa 600, total 8990, dinheiro troco para 10000, cliente novo, álcool): `card shows png lines` (header "#24 · 21:38 · há 2 min" com now = 21:40 em America/Sao_Paulo; itemLines[0] = "1× Heineken 350 ml · fardo c/ 12 · gelada"; paymentChip "Dinheiro · troco p/ R$ 100"; badges [NEW_CUSTOMER, CHECK_ID]; totalText "R$ 89,90"), `actions follow status` (as 4 listas acima), `sheet payment line shows change due` ("Dinheiro · levar troco de R$ 10,10"), `pix order asks to check bank`, `cashier counts only accepted out and delivered` (NEW de R$ 50 e CANCELLED de R$ 70 fora; ACCEPTED pix 6120 + OUT cartão 4300 + DELIVERED dinheiro 2420 → orderCount 3, "R$ 128,40", breakdown "Pix R$ 61,20 · Cartão R$ 43 · Dinheiro R$ 24,20"), `open order from previous business day stays in queue but not in cashier` (NEW criado 23:00 de ontem, now = 06:10 → na `queue`, fora do caixa), `queue orders new oldest first then accepted then out`, `closed today excludes yesterday`.
  - `OrderMessagesTest`: `courier text matches roteiro example` (pedido #14 do Lucas do roteiro §4.2, com emojis: texto inteiro igual ao exemplo preenchido, total 9190, troco para 10000 → "levar R$ 8,10 de troco"), `courier text without emojis has no emoji`, `customer text with bottle and document lines` (2 litrões trazendo casco → "Deixe *2 cascos* separado(s)…"), `customer text drops empty lines`, `wa me digits` ("(34) 99999-0000" → "5534999990000"; "+55 34 99999-0000" → "5534999990000"; "" e "123" → null; "90873639526453@lid" → null).
  - `StorePresentationTest`: `turning on pix first without key is refused` (before off, after on com `pixKey=""` → devolve before + aviso), `removing pix key turns pix first off` (before on com chave, after chave "" → `newNumberPixFirst=false` + aviso), `pix first with key is kept`, `hours label` (todos 17:00–02:00 → "17h às 2h"), `neighborhoods label` (taxas 500..1200 → "8 bairros · R$ 5 a 12"), `alcohol label off`, `price line matches png` (Heineken lata 650 + fardo 6990 → "Lata R$ 6,50 · Fardo 12 R$ 69,90"; Brahma litrão 999 casco 800 → "R$ 9,99 · sem casco para trocar + R$ 8").
- [ ] **Step 2:** `.\gradlew :android-app:testDebugUnitTest --tests "com.barberflow.app.adega.ui.*Test" -x lint` (exceto `AdegaShellTest`) → FALHA.
- [ ] **Step 3:** Implementar as assinaturas acima. Hora/data com `java.time` no `zone` recebido; nada lê o relógio dentro das funções.
- [ ] **Step 4:** Mesmo comando → PASSA.
- [ ] **Step 5:** Commit `Adega Flow Fase 4 / Tarefa 2: regras das telas (dinheiro, fila, caixa, textos e trava do Pix)`.

### Task 2b: Duas consultas em `adega/data` pedidas pela crítica do desenho (fila completa e APAGAR)

Dado de cliente → **revisão Opus**. Não é esquema: nenhuma tabela/coluna/versão muda.

**Files:**
- Modify: `android-app/src/main/java/com/barberflow/app/adega/data/AdegaDaos.kt` (`OrderDao.openOrdersFlow()`; consulta do `outbox` usada pelo APAGAR passa a incluir `'MANUAL_NOTIFY'` entre os estados cujo `body` vira "")
- Modify: `android-app/src/main/java/com/barberflow/app/adega/data/OrderStore.kt` (`fun observeOpenOrders(): Flow<List<Order>>`, método da classe, FORA da interface `OrderRepository`)
- Test: `android-app/src/test/java/com/barberflow/app/adega/data/OpenOrdersAndEraseNotifyTest.kt`

**Interfaces:**
- Produces: `OrderDao.openOrdersFlow(): Flow<List<OrderEntity>>` = `SELECT * FROM orders WHERE status IN ('NEW','ACCEPTED','OUT_FOR_DELIVERY') ORDER BY createdAt ASC, orderNumber ASC`; `OrderStore.observeOpenOrders()`.

- [ ] **Step 1: Testes que falham**: `open orders include a ten day old order` (NEW de 10 dias atrás aparece; DELIVERED não), `erase clears manual notify text of the client conversation` (`ManualNotifyEcho.record` na conversa do cliente → depois de `eraseClient` o `body` é ""; MANUAL_NOTIFY de outra conversa intacto; PENDING intacto).
- [ ] **Step 2–4:** rodar → falha; implementar; `--tests "com.barberflow.app.adega.*"` → passa.
- [ ] **Step 5:** Commit `Adega Flow Fase 4 / Tarefa 2b: fila le todos os pedidos abertos e APAGAR limpa o texto do Avisar cliente`.

### Task 3: Aba Pedidos e folha do pedido (01 e 06)

Toca estado do pedido e o eco do robô → **revisão Opus obrigatória**.

**Files:**
- Modify (substitui o esqueleto): `android-app/src/main/java/com/barberflow/app/adega/ui/PedidosScreen.kt`
- Create: `android-app/src/main/java/com/barberflow/app/adega/ui/OrderDetailSheet.kt`
- Create: `android-app/src/main/java/com/barberflow/app/adega/ui/OrderLaunchers.kt`
- Test: `android-app/src/test/java/com/barberflow/app/adega/ui/PedidosScreenTest.kt` (Robolectric, `ShellHarness`, `mode = ADEGA`)

**Interfaces:**
- Consumes: Task 1 (assinatura `PedidosScreen`), Task 2 (`buildOrdersBoard`, `ordersBoardFrom`, `orderCardModel`, `orderSheetModel`, `OrderMessages`, `AdegaMoney`), Fase 2 (`OrderStore(db)`, `RoomStoreRepository(db)`), Fase 1 (`ManualNotifyEcho.record(db, conversationId, body)`), `rememberRobotStatus(db)` (`messaging/RobotStatus.kt:190`), `StoreAvailability.evaluate`.
- Produces: `internal suspend fun notifyCustomer(context: Context, db: AppDatabase, order: OrderWithItems, withEmojis: Boolean): NotifyOutcome` e `internal fun shareWithCourier(context: Context, text: String)` em `OrderLaunchers.kt`; `enum class NotifyOutcome { OPENED_CHAT, OPENED_SHARE, WHATSAPP_MISSING }`.

Tela (fiel ao `01-pedidos.png`): `TabHeader(overline = "QUINTA, 17 DE DEZEMBRO", title = "Boa noite"/"Bom dia"/"Boa tarde", Instalação)`; linha de chips "● Robô atendendo" (verde; desligado → "Robô parado", toque abre `Destination.RoboGuia`) e "● Loja aberta" / "Loja fechada" / "Fora do horário" (toque alterna `setOpen` por `host.execute`); cartão escuro `BarberColors.DarkCard` com "PEDIDOS HOJE" / "VENDIDO" / quebra; "Novos · N" + "Ver todos" (alterna mostrar `closedToday` abaixo da fila); cartões: NEW com borda vinho, chip "CLIENTE NOVO" rosa, chips amarelo "CONFERIR DOCUMENTO" e cinza do pagamento, total grande + botões "Recusar" (contorno) e "Aceitar" (vinho); demais com status colorido no cabeçalho e, se saiu, botão rosa "Avisar cliente no WhatsApp". Toque no cartão abre `OrderDetailSheet` (`06-pedido-aberto.png`): `ModalBottomSheet` com etapas Novo/Aceito/Saiu/Entregue (feita = verde com ✓, atual = vinho, futura = bege), caixa cinza das linhas e total, endereço, linha de pagamento ocre, aviso amarelo do documento, botão primário vinho (Aceitar / Saiu para entrega / Entregue), "Mandar ao entregador" (contorno) e "Avisar cliente" (rosa), e "Cancelar pedido" como texto discreto com diálogo de confirmação ("Cancelar o pedido #24? O cliente não é avisado sozinho."). "Recusar" = cancelar com `cancelReason = "Recusado pela loja"`, também com confirmação. Leitura: `OrderStore.observeOpenOrders()` + `OrderStore.observeOrdersSince(ordersBoardFrom(now, zone))` (Flow chaveado pelo DIA de caixa, não pelo relógio), unidos por id; itens por `order(id)` só dos cartões visíveis; relógio atualizado a cada 30 s só com a tela RESUMED (padrão do `HojeScreen`). Link: `https://wa.me/<d>?text=` + `Uri.encode(texto)`. Estilo do texto (emojis) = `ConversationStyles.usesDecorativeEmojis(prefs.stylePresetId)`.

`notifyCustomer`: monta `customerDispatchText`; se `order.conversationId != null`, grava o eco (falha ao gravar → segue abrindo e o host mostra aviso "Mande o texto sem mudar nada, senão o robô pausa esta conversa."); com `waMeDigits(customerPhoneSnapshot)` → `ACTION_VIEW https://wa.me/<d>?text=<encode>` com `setPackage("com.whatsapp.w4b")`; sem número → `ACTION_SEND text/plain` com `setPackage("com.whatsapp.w4b")`; `ActivityNotFoundException` nos dois → `WHATSAPP_MISSING` (aviso "WhatsApp Business não encontrado neste celular."). `shareWithCourier`: `Intent.createChooser(ACTION_SEND text/plain, "Mandar ao entregador")`, sem pacote fixo.

- [ ] **Step 1: Testes que falham** (`PedidosScreenTest`, banco em memória com catálogo/bairro/cliente e pedidos criados por `OrderStore.createOrder` + `moveStatus`, relógio fixo): `shows cashier and new order card` ("PEDIDOS HOJE", total do caixa, "#1", "CLIENTE NOVO", "Aceitar"), `accept moves order to accepted` (toque "Aceitar" → `order(id).status == ACCEPTED`), `double tap accept is silent` (moveStatus ACCEPTED antes do toque → nada de aviso de erro), `reject asks confirmation and cancels with reason`, `notify customer records echo and opens whatsapp business` (pedido OUT_FOR_DELIVERY com telefone "34999990000": após "Avisar cliente no WhatsApp" há 1 linha `outbox` com `state = "MANUAL_NOTIFY"`, `conversationId` do pedido e `body` = `OrderMessages.customerDispatchText(...)`; `shadowOf(activity).nextStartedActivity` tem `package = "com.whatsapp.w4b"` e `data` começando com `https://wa.me/5534999990000`), `notify without phone and conversation shares without echo` (pedido de cliente apagado: zero linhas `MANUAL_NOTIFY`, intent `ACTION_SEND`).
- [ ] **Step 2:** `.\gradlew :android-app:testDebugUnitTest --tests "com.barberflow.app.adega.ui.PedidosScreenTest"` → FALHA.
- [ ] **Step 3:** Implementar.
- [ ] **Step 4:** Mesmo comando → PASSA; `:android-app:compileDebugKotlin` limpo.
- [ ] **Step 5:** Commit `Adega Flow Fase 4 / Tarefa 3: aba Pedidos, folha do pedido e Avisar cliente com eco`.

### Task 4: Aba Cardápio (02)

**Files:**
- Modify (substitui o esqueleto): `android-app/src/main/java/com/barberflow/app/adega/ui/CardapioScreen.kt`
- Create: `android-app/src/main/java/com/barberflow/app/adega/ui/ProductEditSheet.kt` (produto + variações)
- Create: `android-app/src/main/java/com/barberflow/app/adega/ui/CategoryEditSheet.kt`
- Test: `android-app/src/test/java/com/barberflow/app/adega/ui/CardapioScreenTest.kt`

**Interfaces:**
- Consumes: Task 1 (`CardapioScreen(db, host)`), Task 2 (`productPriceLine`, `productSubtitle`, `AdegaMoney.parseBrlCents/inputText/format`), Fase 2 (`RoomCatalogRepository(db)`: `observeCatalog`, `saveCategory`, `saveProduct`, `saveVariant`, `setProductInStock`, `setVariantInStock`).

Tela (fiel ao `02-cardapio.png`): overline `"N PRODUTOS · M EM FALTA"` (ativos; "em falta" = `!inStock`), título "Cardápio", campo "Buscar bebida, gelo, combo…" (busca sem acento/maiúscula em nome do produto, em todas as categorias), chips de categoria rolando na horizontal (selecionado preto `BarberColors.ChipSelected`) + chip "+ Categoria"; cartão com as linhas: nome, `productPriceLine`, `productSubtitle`, interruptor verde = `inStock` (toque grava `setProductInStock` na hora); em falta = linha bege, texto cinza e `"EM FALTA — o robô não oferece"` vermelho. Botão flutuante vinho "+ Produto". Toque na linha abre `ProductEditSheet`: nome, categoria, "Tem álcool (+18)", "Combo", "Vende gelada/natural" (`temperatureApplies`), lista de embalagens (rótulo, preço natural, preço gelada — vazio = não vende assim, "em falta natural/gelada", "Retornável" + preço do casco) com "+ Embalagem" e "Tirar do cardápio" (`active = false`, sem apagar). Salvar valida: nome 1..80, ao menos 1 embalagem ativa com algum preço, preços por `parseBrlCents`; erro mostra a frase no campo e NÃO grava. IDs novos = `UUID.randomUUID().toString()`. Categoria: nome + "Mostrar no cardápio" (`active`) + ordem.

- [ ] **Step 1: Testes que falham**: `shows count and out of stock line` (3 produtos, 1 em falta → "3 PRODUTOS · 1 EM FALTA", "EM FALTA — o robô não oferece"), `switch marks product out of stock` (toque no interruptor → `snapshot().product(id).inStock == false`), `new product with two packages is saved` (preencher "Heineken 350 ml", "Lata" 6,50 natural / 6,90 gelada, "Fardo 12" 69,90 → 1 produto, 2 variações com 650/690 e 6990/null), `invalid price is refused without saving` ("abc" → aviso, nada gravado), `search finds across categories ignoring accents` ("agua" acha "Água 500 ml").
- [ ] **Step 2:** `--tests "com.barberflow.app.adega.ui.CardapioScreenTest"` → FALHA.
- [ ] **Step 3:** Implementar.
- [ ] **Step 4:** → PASSA; `compileDebugKotlin` limpo.
- [ ] **Step 5:** Commit `Adega Flow Fase 4 / Tarefa 4: aba Cardapio com em falta num toque e precos por embalagem`.

### Task 5: Aba Adega — entrega, pagamento, horário, Pix e estilo (03)

Toca a trava do Pix e regras que valem dinheiro (mínimo, taxa) → entra na revisão Opus final.

**Files:**
- Modify (substitui o esqueleto): `android-app/src/main/java/com/barberflow/app/adega/ui/AdegaScreen.kt`
- Create: `android-app/src/main/java/com/barberflow/app/adega/ui/AdegaSettingsSheets.kt` (folhas: bairros, mínimo, prazo, Pix, horário, álcool, nome da adega)
- Test: `android-app/src/test/java/com/barberflow/app/adega/ui/AdegaScreenTest.kt`

**Interfaces:**
- Consumes: Task 1 (`AdegaScreen(db, data, host)`), Task 2 (`applyPixGuard`, `hoursLabel`, `neighborhoodsLabel`, `alcoholLabel`, `AdegaMoney`), Fase 2 (`RoomStoreRepository(db)`: `observeSettings`, `saveSettings`, `observeHours`, `saveHours`, `deleteHours`, `observeNeighborhoods`, `saveNeighborhood`), `normalizePixKey`/`describePixKey` (`mensagens/PixKey.kt`), `db.dao().conversationPreferences()/saveConversationPreferences()`.

Tela (fiel ao `03-adega.png`): overline = nome da adega em caixa alta (vazio → "SUA ADEGA"), título "Sua adega". **ENTREGA**: "Bairros e taxas" (`neighborhoodsLabel`, abre lista com "+ Bairro"; cada bairro: nome, taxa, "Atende este bairro" = `active`; "Retirar na loja" é só um bairro de taxa 0), "Pedido mínimo" (`formatShort`, "Sem mínimo" se 0), "Tempo de entrega" ("30 a 45 min"; mín ≤ máx, 1..600). **PAGAMENTO**: "Pix com a chave da loja" (interruptor; ligar sem chave abre a folha do Pix; toque na linha abre a folha: chave validada por `normalizePixKey`, mostra `describePixKey`, e "Nome do titular" ≤ 60), "Cartão na maquininha", "Dinheiro com troco". **HORÁRIO E SEGURANÇA**: "Horário de funcionamento" (`hoursLabel`; folha: "Seguir horário" = `useSchedule` + turnos por dia da semana com abrir/fechar em HH:MM, fechar < abrir = vira a meia-noite, "+ Turno", remover), "Parar álcool a partir de" (`alcoholLabel`; folha: ligar + início/fim), "Cliente novo paga Pix antes" (interruptor). Abaixo, fora do PNG (escopo do pedido): **LOJA E MENSAGENS**: "Nome da adega" (≤ 60) e "Mensagens com emojis" (interruptor; grava `stylePresetId` "PADRAO"/"ENXUTO" e `styleEmojis`, criando a linha padrão se não houver). TODA gravação de `StoreSettings` passa por `applyPixGuard(atual, novo)`; o `notice` vira aviso do host; gravar por `host.execute`.

- [ ] **Step 1: Testes que falham**: `shows png rows with stored values` (8 bairros 500..1200, mínimo 3000, turnos 17h–2h → "8 bairros · R$ 5 a 12", "R$ 30", "30 a 45 min", "17h às 2h", "Desligado"), `pix first cannot be turned on without key` (toque → continua desligado, aviso "Para exigir Pix antes…"), `turning pix off also turns pix first off` (com chave e trava ligadas, desligar Pix → banco com `acceptPix=false` e `newNumberPixFirst=false`), `pix key with holder is saved normalized` ("(34) 99999-0000" + "José da Silva" → chave normalizada e titular gravados), `emoji switch writes enxuto preset` (desligar → `conversationPreferences().stylePresetId == "ENXUTO"` e `styleEmojis == false`), `overnight shift is saved` (sexta 17:00–02:00 → `StoreHours(dayOfWeek=5, 1020, 120)`).
- [ ] **Step 2:** `--tests "com.barberflow.app.adega.ui.AdegaScreenTest"` → FALHA.
- [ ] **Step 3:** Implementar.
- [ ] **Step 4:** → PASSA; `compileDebugKotlin` limpo.
- [ ] **Step 5:** Commit `Adega Flow Fase 4 / Tarefa 5: aba Adega com bairros, pagamento, horario, Pix e estilo`.

### Task 6: Fotos de prova no emulador, lado a lado com os PNG

**Files:** Create: `docs/design/2026-12-adega/fase4-prova/` (`01-pedidos-app.png`, `02-cardapio-app.png`, `03-adega-app.png`, `06-pedido-aberto-app.png`, `lado-a-lado.png`) + `LEIA.md` (o que bate, o que difere e por quê).

- [ ] **Step 1:** Memória livre > 2 GB; `.\gradlew :android-app:assembleDebug`; subir o emulador, instalar `com.adegaflow.app`.
- [ ] **Step 2:** Popular os dados de exemplo do PNG (Ana Paula, Heineken, Jardim América…) pelo próprio app (Cardápio/Adega) ou por `adb shell run-as com.adegaflow.app` + SQL só no emulador — sem teste instrumentado (custa RAM) e sem dado real.
- [ ] **Step 3:** `adb exec-out screencap -p` das 4 telas; montar `lado-a-lado.png`; anotar diferenças no `LEIA.md`.
- [ ] **Step 4:** Fechar o emulador (`adb emu kill`) e conferir que o processo saiu.
- [ ] **Step 5:** Commit `Adega Flow Fase 4 / Tarefa 6: fotos das telas no emulador ao lado do desenho`.

### Task 7: Suíte inteira e revisão Opus no SHA final

- [ ] **Step 1:** Em `C:\wt\af4`, com > 2 GB livres: `.\gradlew :android-app:testDebugUnitTest :android-app:compileDebugKotlin` (suíte inteira: a casca da barbearia continua viva) → colar o fim da saída com `BUILD SUCCESSFUL` e o SHA.
- [ ] **Step 2:** `revisor` (Opus) sobre `4a85277..<SHA>`: dinheiro (formatação, caixa, troco), estado do pedido (ações por status, toque duplo, cancelar), eco `MANUAL_NOTIFY` (texto igual ao enviado), trava do Pix, ausência de mudança de esquema. Achado que bloqueia volta ao executor; re-revisão no SHA novo.

### Task 8: Conferência do conjunto (`diretor`)

- [ ] **Step 1:** `diretor` com o pedido original da sessão-mãe (palavras do Gabriel: "faz tudo em paralelo"; escopo e "Pronto quando"), esta lista de tarefas, SHAs, saída da suíte, fotos e veredito Opus → `SEGUE`.

## Fica para depois (anotado, fora do escopo pedido)

- Aba **Clientes** da adega (último pedido no lugar de "Veio/Volta", endereço, 18+, Apagar dados): hoje mostra a tela da barbearia sem mudança.
- Orientação inicial da adega (hoje desligada no modo adega; Instalação continua com Ativação/Robô/Bateria).
- "Bloquear número" (trote) na folha do pedido.
- Itens da Instalação ainda com texto de barbearia ("Mensagens do robô" com 4 estilos, "Histórico e lembretes") — Fase 5.
- (Recado da sessão-mãe, 17/12) `WhatsAppNotificationService.kt:211` ainda usa `!media`: não afeta nenhuma tela desta fase → Fase 5.
- (Recado da sessão-mãe) mídia chega como `unrecognizedInput` e `normalizePhone` roda sobre o nome do contato com 10–11 dígitos: só anotado; o `customerPhoneSnapshot` que a Task 3 usa para o `wa.me` pode, por isso, vir de um nome numérico — `waMeDigits` só aceita o formato, não prova que é o número certo.
- (Fase 3, recado da sessão-mãe) um envio "incerto" é contado como "enviado", e o resumo reaberto perde o destaque "preço atualizado". As duas coisas são da conversa/messaging, que esta fase não pode tocar → Fase 5.
- O caixa conta o pedido pela hora em que foi **criado** (regra da Fase 2): um pedido feito às 23h e entregue depois das 06h fica no caixa do dia anterior. É decisão de produto, para confirmar com o dono.
- (Revisão Opus final) Nenhum teste prova que o cartão do caixa some quando a leitura falha. "Novos · 0" continua aparecendo durante a falha ou o carregamento (não é dinheiro; o cartão de erro aparece logo abaixo).
- O aviso "Não foi possível carregar os pedidos." não some sozinho na virada das 06:00; basta um toque em "Tentar de novo".
- "Remover embalagem" (que vira `active=false` na mesma transação) não tem teste próprio. O revisor leu a lógica e a julgou limpa.
- `formatClockTime` está duplicado entre `OrderPresentation` e `OrderMessages`.
- "Testar o robô" na aba Adega usa o cardápio de exemplo da Fase 3 (`SampleCatalog`), não o que o dono cadastrou. O próprio diálogo avisa disso.
- A aba Pedidos só recebe pedido real quando o motor da adega for ligado ao WhatsApp (Fase 5).
- Diferenças em relação aos PNG, decididas: "Avisar cliente" fica desligado com o pedido Aceito (só depois de "Saiu"); o pedido mínimo aparece como "R$ 30" em vez de "R$ 30,00".
