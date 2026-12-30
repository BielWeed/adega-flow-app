<!-- Proposta técnica escrita pelo Gemini 4 Neon em 17/12/2026. Conferido pelo Claude no código: cliente criado com phone = "" (OperationalMessageProcessor), identidade só por hash wa:<sha256> (OperationalNotificationParser), isRobotEcho só reconhece SENT/UNCERTAIN/CANCELLED de confirmação, shortcut @lid nos testes do parser. -->
# Proposta Técnica de Arquitetura — Adega Flow (v1)

Baseada na leitura direta do código do Barber Flow nesta cópia e subordinada integralmente ao escopo aprovado em [decisao-socio-2026-12-17.md](docs/adega/decisao-socio-2026-12-17.md).

---

## 1. Estratégia de transformação: (A) vs (B) e recomendação

### Diagnóstico do acoplamento real
Hoje as travas anti-banimento vivem em [WhatsAppNotificationService.kt](android-app/src/main/java/com/barberflow/app/messaging/WhatsAppNotificationService.kt), [OperationalNotificationParser.kt](android-app/src/main/java/com/barberflow/app/messaging/OperationalNotificationParser.kt), [OperationalAndroidAdapter.kt](android-app/src/main/java/com/barberflow/app/messaging/OperationalAndroidAdapter.kt), [MessagingSettings.kt](android-app/src/main/java/com/barberflow/app/messaging/MessagingSettings.kt), [ReplyPacing.kt](android-app/src/main/java/com/barberflow/app/messaging/ReplyPacing.kt), [OutboxDispatcher.kt](android-app/src/main/java/com/barberflow/app/conversation/OutboxDispatcher.kt) e [OperationalMessageProcessor.kt](android-app/src/main/java/com/barberflow/app/messaging/OperationalMessageProcessor.kt).

O único ponto em que o núcleo anti-ban encosta na agenda é:
1. [OperationalMessageProcessor.kt:292-316](android-app/src/main/java/com/barberflow/app/messaging/OperationalMessageProcessor.kt#L292-L316) instancia diretamente `PersistentConversationCoordinator(db, operational = true)` (1.510 linhas, das quais ~80% são regras de agenda, slots e remarcação).
2. [OperationalMessageProcessor.kt:200, 539](android-app/src/main/java/com/barberflow/app/messaging/OperationalMessageProcessor.kt#L200) lê `PersistentConversationCoordinator.CONFIRMATION_DEDUP_PREFIX` (`"confirm:"`) e [AppDatabase.kt:229](android-app/src/main/java/com/barberflow/app/data/AppDatabase.kt#L229) filtra `|a:<appointmentId>`.
3. As 1.996 linhas de [OperationalMessageProcessorTest.kt:45-47](android-app/src/test/java/com/barberflow/app/messaging/OperationalMessageProcessorTest.kt#L45-L47) populam `ServiceEntity` + `ProfessionalEntity` + `WorkingHoursEntity` para exercitar o processador.

### Comparação objetiva

| Critério | Caminho (A): transformar no lugar (`ConversationFlow` dentro do coordenador atual) | Caminho (B): núcleo de robô intacto + coordenador NOVO ao lado, apagando agenda no fim |
|---|---|---|
| **Risco de quebrar travas anti-ban** | **Alto.** Exige mexer ao mesmo tempo em `AppDatabase`, `PersistentConversationCoordinator` e `OperationalMessageProcessor` enquanto perde temporariamente a cobertura de `OperationalMessageProcessorTest` (eco, pausa manual, rollback de snapshot stale, rajada, outbox `UNCERTAIN`). | **Baixo.** Introduz apenas uma porta fina (`InboundConversationCoordinator`) em [OperationalMessageProcessor.kt:292](android-app/src/main/java/com/barberflow/app/messaging/OperationalMessageProcessor.kt#L292). Todas as 1.996 linhas de teste anti-ban continuam verdes enquanto o coordenador novo nasce e ganha sua própria suíte equivalente. |
| **Qualidade da abstração** | Ruim: `PersistentConversationCoordinator` tem `ConversationMode.RESCHEDULE/CANCEL`, `menusOnly` morto ([L191](android-app/src/main/java/com/barberflow/app/conversation/PersistentConversationCoordinator.kt#L191)), `FreeSlotsIndex` e `BookingStore`. Extrair `ConversationFlow` de lá gera abstração artificial para apenas ~200 linhas de infra reaproveitável. | Limpa: extrai só os helpers puros (`parseClientName`, `MenuSnapshot`/`MenuCopy`, `MessageTemplates`, `extractFirstName`/`whatsappBold`) e escreve um `OrderConversationCoordinator` direto, sem herdar conceitos de agenda. |
| **Tamanho do diff** | Um corte monolítico (100+ arquivos quebrando juntos no dia em que as 7 tabelas de agenda saem do `AppDatabase`). | Fatiado em 6 PRs independentes e revisáveis (Fase 0 → Fase 5), cada um com escopo estreito. |
| **Testes perdidos** | ~54 arquivos de teste (agenda + migrations v1..v13 + telas barbearia) morrem no total — **mas ~100 quebram simultaneamente no primeiro corte** até o domínio/UI novos ficarem prontos. | Os mesmos ~54 arquivos saem no final, **mas só depois** que os testes equivalentes de pedido/carrinho/anti-ban/UI já estiverem verdes. ~32 de infra nunca quebram; ~56 são adaptados incrementalmente. |
| **Suíte verde a cada etapa?** | **Não** (ou só com mocks/stubs descartáveis enormes). | **Sim**, `./scripts/check.sh` ([scripts/check.sh:4-6](scripts/check.sh#L4-L6)) fica verde no fim de **todas** as fases. |

### Recomendação: **Caminho (B)**
Manter o núcleo de robô intacto atrás de uma interface fina (`InboundConversationCoordinator`), construir o domínio de pedidos + `OrderConversationCoordinator` + telas Compose da adega ao lado (em DAOs separados dentro do mesmo `AppDatabase`), portar os cenários críticos de `OperationalMessageProcessorTest` para o coordenador novo e, **somente na Fase 5**, virar a chave em `WhatsAppNotificationService`, apagar os arquivos/tabelas/migrations da agenda e selar `adega-flow.db` na `version = 1`.

> **Atenção ao `forkEvery` no CI durante as fases 2–4:** [android-app/build.gradle.kts:206-209](android-app/build.gradle.kts#L206-L209) já usa `maxHeapSize = "2g"` e `forkEvery = 25` porque 779 testes Robolectric estouraram memória em 16/12/2026. Os testes do motor novo (`OrderStateMachine`, parsers de endereço/troco, horários, resumo do dia) devem ser **JUnit puro (sem Robolectric)** para não inflar o tempo do CI ([.github/workflows/ci.yml:19](.github/workflows/ci.yml#L19)) durante a coexistência temporária.

---

## 2. Modelo de dados Room v1 (`adega-flow.db`, `version = 1`, `exportSchema = true`)

Banco nasce limpo na `version = 1`, sem `MIGRATION_1_2..12_13` ([AppDatabase.kt:258-359](android-app/src/main/java/com/barberflow/app/data/AppDatabase.kt#L258-L359)). DAOs separados por responsabilidade (`MessagingDao`, `CatalogDao`, `OrderDao`, `StoreDao`, `ConversationMenuDao`, `MessageTemplateDao`) no lugar do `BarberDao` monolítico ([AppDatabase.kt:150-239](android-app/src/main/java/com/barberflow/app/data/AppDatabase.kt#L150-L239)).

**Regra monetária única:** todo valor monetário é `Long` em **centavos** (`>= 0L`), somado com `Math.addExact` (padrão de [TodaySummary.kt:101-112](android-app/src/main/java/com/barberflow/app/today/TodaySummary.kt#L101-L112)) e exibido via `formatBrl(cents)` ([TodayPresentation.kt:95](android-app/src/main/java/com/barberflow/app/today/TodayPresentation.kt#L95)).

### 2.1 Entidades mantidas / generalizadas (10 tabelas)

| Tabela | Colunas, tipos e chaves | Índices | Alterações frente ao Barber Flow |
|---|---|---|---|
| `inbound_events` | `eventKey: String` (PK), `receivedAt: Long` | `Index("receivedAt")` | Mantida ([AppDatabase.kt:55-56](android-app/src/main/java/com/barberflow/app/data/AppDatabase.kt#L55-L56)) + índice p/ limpeza por idade. |
| `outbox` | `id: String` (PK), `conversationId: String`, `body: String`, `deduplicationKey: String`, `state: String = "PENDING"` (`PENDING`, `UNCERTAIN`, `SENT`, `FAILED`, `CANCELLED`, `MANUAL_NOTIFY`), `attempts: Int = 0`, `nextAttemptAt: Long = 0` | `UNIQUE(deduplicationKey)`, `Index("conversationId")` | Mantida ([AppDatabase.kt:58-59](android-app/src/main/java/com/barberflow/app/data/AppDatabase.kt#L58-L59)); marcador de confirmação muda de `\|a:` para `\|o:` em `cancelConfirmationsForOrder` (substitui [L229](android-app/src/main/java/com/barberflow/app/data/AppDatabase.kt#L229)); estado `MANUAL_NOTIFY` para reconhecimento de eco do botão "Avisar cliente" (ver Seção 4). |
| `messaging_bindings` | `conversationId: String` (PK), `displayLabel: String`, `clientId: String?`, `paused: Boolean`, `lastSeenAt: Long`, `automationSince: Long = 0`, `lastProcessedAt: Long = 0`, `blocked: Boolean = false`, `invalidStreak: Int = 0`, `detectedPhone: String? = null`, `attentionReason: String? = null` (`MEDIA`, `PIX_RECEIPT`, `LOCATION`, `LOOP`, `HUMAN`, `QUOTA`), `attentionAt: Long? = null` | `Index("clientId")`, `Index("lastSeenAt")` | Base de [AppDatabase.kt:94-105](android-app/src/main/java/com/barberflow/app/data/AppDatabase.kt#L94-L105) + telefone oportunista extraído do parser + sinalizador de atenção ao dono (áudio/foto/figurinha). |
| `clients` | `id: String` (PK), `name: String`, `phone: String`, `source: String? = null`, `nameConfirmed: Boolean = true`, `savedAddress: String? = null`, `savedReference: String? = null`, `savedNeighborhoodId: String? = null`, `age18ConfirmedAt: Long? = null`, `lgpdNoticeShownAt: Long? = null`, `createdAt: Long`, `lastOrderAt: Long? = null`, `anonymizedAt: Long? = null` | `Index("phone")`, `Index("lastOrderAt")` | Base de [AppDatabase.kt:117-126](android-app/src/main/java/com/barberflow/app/data/AppDatabase.kt#L117-L126) + endereço salvo + data da confirmação 18+ + controle LGPD (`APAGAR` e retenção). |
| `conversation_menus` | `conversationId: String` (PK), `kind: String`, `itemsJson: String`, `createdAt: Long` | — | Igual a [ConversationMenu.kt:49-50](android-app/src/main/java/com/barberflow/app/conversation/ConversationMenu.kt#L49-L50). `MenuSnapshot` troca `service`/`professional`/`target` por `contextJson: String?`. |
| `message_templates` | `key: String` (PK), `body: String` | — | Igual a [MessageTemplateEntity.kt:10](android-app/src/main/java/com/barberflow/app/data/MessageTemplateEntity.kt#L10). |
| `conversation_metrics` | `source: String` (PK: `simulator`/`operational`), `started: Long = 0`, `completed: Long = 0`, `failed: Long = 0`, `human: Long = 0` | — | Igual a [AppDatabase.kt:88-92](android-app/src/main/java/com/barberflow/app/data/AppDatabase.kt#L88-L92). |
| `bot_settings` | `singleton: Int = 1` (PK), `paused: Boolean = true`, `timezone: String = "America/Sao_Paulo"` | — | Igual a [AppDatabase.kt:61-62](android-app/src/main/java/com/barberflow/app/data/AppDatabase.kt#L61-L62). |
| `conversation_preferences` | `singleton: Int = 1` (PK), `timeoutMinutes: Int = 30`, `greeting: String = "Olá!"`, `invalidInput: String = "Não entendi."`, `metricsConsent: Boolean = false`, `stylePresetId: String = "PADRAO"`, `styleEmojis: Boolean = true`, `styleFormal: Boolean = false`, `styleConcise: Boolean = false` | — | Limpa as colunas mortas `frameStyle`, `frameTitle`, `menusOnly` e move `paymentMode`/`pixKey` ([AppDatabase.kt:67-76](android-app/src/main/java/com/barberflow/app/data/AppDatabase.kt#L67-L76)) para `store_settings`. |
| `conversation_sessions` | `conversationId: String` (PK), `clientId: String`, `step: String`, `stateJson: String = "{}"`, `paused: Boolean = false`, `updatedAt: Long`, `orderKey: String` | `Index("clientId")`, `Index("updatedAt")` | Generalizada de [AppDatabase.kt:142-148](android-app/src/main/java/com/barberflow/app/data/AppDatabase.kt#L142-L148): troca 6 colunas de agenda por `stateJson` (carrinho + rascunho) e `bookingKey` → `orderKey`. |

### 2.2 Entidades novas da Adega (9 tabelas)

Projetadas como **"catálogo + carrinho + entrega"** ([decisao-socio-2026-12-17.md:19-20](docs/adega/decisao-socio-2026-12-17.md#L19-L20)), com atributos de adega opcionais por produto/variação:

1. **`categories`**
   - `id: String` (PK), `name: String`, `sortOrder: Int = 0`, `active: Boolean = true`
   - Índices: `Index("active", "sortOrder")`
2. **`products`** (produtos comuns e **combos como produto de preço fixo**, [decisao-socio:30](docs/adega/decisao-socio-2026-12-17.md#L30))
   - `id: String` (PK)
   - `categoryId: String` (FK → `categories.id`, `onDelete = RESTRICT`)
   - `name: String` (ex.: `"Heineken"`, `"Combo Gin + Energético + Gelo"`)
   - `description: String = ""` (composição do combo ou detalhe curto)
   - `isCombo: Boolean = false`
   - `isAlcoholic: Boolean = false` (dispara gate 18+, selo `"CONFERIR DOCUMENTO"` e corte de horário de álcool)
   - `inStock: Boolean = true` (**"Em falta" num toque**)
   - `active: Boolean = true` (arquivamento lógico, preserva pedidos antigos)
   - `sortOrder: Int = 0`
   - Índices: `Index("categoryId")`, `Index("active", "inStock", "categoryId", "sortOrder")`
3. **`product_variants`** (embalagens com preço próprio + gelado/natural + casco)
   - `id: String` (PK)
   - `productId: String` (FK → `products.id`, `onDelete = CASCADE`)
   - `label: String` (ex.: `"Lata 350ml"`, `"Fardo c/ 12"`, `"Caixa c/ 24"`, `"Combo"`)
   - `priceCents: Long` (`>= 0L`)
   - `coldAvailable: Boolean = true`
   - `naturalAvailable: Boolean = false` *(se apenas uma for `true`, ou ambas `false`, o robô pula a pergunta gelado/natural para poupar mensagens)*
   - `hasReturnableDeposit: Boolean = false` (embalagem usa casco retornável? — fica na variação porque casco de 1 garrafa 600ml ≠ casco de caixa c/ 24)
   - `depositPriceCents: Long = 0L` (`>= 0L`, cobrado por unidade desta variação quando o cliente **não** tem casco para trocar)
   - `inStock: Boolean = true` ("Em falta" fino por embalagem)
   - `active: Boolean = true`
   - `sortOrder: Int = 0`
   - Índices: `Index("productId")`, `Index("productId", "active", "inStock", "sortOrder")`
   - *Combos:* gravam 1 `ProductVariantEntity` padrão (`label = "Combo"`, `priceCents = preço fixo`), fazendo o motor pular a etapa de embalagem automaticamente.
4. **`neighborhoods`** (bairros atendidos + taxa)
   - `id: String` (PK)
   - `name: String`
   - `deliveryFeeCents: Long` (`>= 0L`; `0L` = entrega grátis)
   - `sortOrder: Int = 0`
   - `active: Boolean = true`
   - Índices: `Index("active", "sortOrder")`
5. **`store_settings`** (singleton `singleton = 1` — todas as regras da adega)
   - `singleton: Int = 1` (PK)
   - `storeName: String = ""`
   - `isOpen: Boolean = false` (botão manual **Loja aberta/fechada**)
   - `useSchedule: Boolean = false` (quando `true`, exige `isOpen && dentro de store_hours`)
   - `alcoholCutoffEnabled: Boolean = false` (opcional, lei municipal de venda de álcool)
   - `alcoholStartMinute: Int = 480` (`0..1439`, ex.: 08:00)
   - `alcoholEndMinute: Int = 1380` (`0..1439`, ex.: 23:00; se `alcoholEndMinute <= alcoholStartMinute`, cruza meia-noite)
   - `minOrderCents: Long = 0L` (`>= 0L`, aplicado sobre o subtotal dos produtos)
   - `estimatedDeliveryMinMinutes: Int = 30`
   - `estimatedDeliveryMaxMinutes: Int = 45`
   - `acceptPix: Boolean = true`
   - `acceptCardOnDelivery: Boolean = true`
   - `acceptCash: Boolean = true`
   - `pixKey: String = ""` (validada por [PixKey.kt:23-69](android-app/src/main/java/com/barberflow/app/mensagens/PixKey.kt#L23-L69))
   - `newNumberPixFirst: Boolean = false` (**obrigatório `false` por padrão**, [decisao-socio:43-44](docs/adega/decisao-socio-2026-12-17.md#L43-L44))
   - `maxOpenOrdersPerClient: Int = 2` (substitui o limite fixo de 2 agendamentos em [PersistentConversationCoordinator.kt:970](android-app/src/main/java/com/barberflow/app/conversation/PersistentConversationCoordinator.kt#L970))
   - `inactiveClientRetentionDays: Int = 180` (LGPD)
   - `nextOrderNumber: Int = 1` (contador sequencial `#1, #2, #3...` incrementado na transação do pedido)
6. **`store_hours`** (horário de expediente da loja — suporta turno virando meia-noite, ex.: 15h–03h)
   - `id: String` (PK)
   - `dayOfWeek: Int` (`1..7`, ISO Segunda..Domingo)
   - `openMinute: Int` (`0..1439`)
   - `closeMinute: Int` (`0..1439` — diferentemente de [AppDatabase.kt:131](android-app/src/main/java/com/barberflow/app/data/AppDatabase.kt#L131), `closeMinute <= openMinute` significa fechamento no dia seguinte, cobrindo o turno típico 15h–3h de adega descrito em [pesquisa-mercado:14](docs/adega/pesquisa-mercado-2026-12-17.md#L14)!)
   - Índice: `Index("dayOfWeek")`
7. **`orders`** (substitui `appointments`)
   - `id: String` (PK — recebe `conversation_sessions.orderKey` para idempotência)
   - `orderNumber: Int` (`UNIQUE`)
   - `clientId: String?` (`ON DELETE SET NULL` ou anonimizado no `APAGAR` LGPD sem apagar faturamento)
   - `conversationId: String? = null`
   - `status: String` (`NEW`, `ACCEPTED`, `OUT_FOR_DELIVERY`, `DELIVERED`, `CANCELLED`)
   - `subtotalCents: Long`, `depositTotalCents: Long = 0L`, `deliveryFeeCents: Long = 0L`, `totalCents: Long` *(todos congelados)*
   - `paymentMethod: String` (`PIX`, `CARD`, `CASH`)
   - `cashChangeForCents: Long? = null`
   - `pixPrepayRequired: Boolean = false`
   - `neighborhoodId: String? = null`, `neighborhoodName: String` *(congelado)*
   - `deliveryAddress: String`, `deliveryReference: String = ""`, `hasLocationPin: Boolean = false`
   - `customerNameSnapshot: String`, `customerPhoneSnapshot: String = ""`
   - `isNewCustomer: Boolean = false` (sinal anti-trote congelado)
   - `containsAlcohol: Boolean = false`, `age18ConfirmedAt: Long? = null` (auditoria 18+ e selo `"CONFERIR DOCUMENTO"`)
   - `needsBottleExchange: Boolean = false` (selo `"TROCAR CASCO"`)
   - `estimatedDeliveryLabel: String = ""`
   - `createdAt: Long`, `acceptedAt: Long? = null`, `dispatchedAt: Long? = null`, `deliveredAt: Long? = null`, `cancelledAt: Long? = null`, `cancelReason: String? = null`
   - Índices: `UNIQUE(orderNumber)`, `Index("status", "createdAt")`, `Index("createdAt")`, `Index("clientId", "createdAt")`
8. **`order_items`** (itens com **preço congelado** no momento do pedido)
   - `id: String` (PK)
   - `orderId: String` (FK → `orders.id`, `onDelete = CASCADE`)
   - `productId: String?`, `variantId: String?`
   - `productNameSnapshot: String`, `variantLabelSnapshot: String`
   - `temperature: String` (`COLD`, `NATURAL`, `NONE`)
   - `quantity: Int` (`>= 1`)
   - `unitPriceCents: Long`, `lineTotalCents: Long` *(congelados)*
   - `isAlcoholicSnapshot: Boolean = false`
   - `hasReturnableDepositSnapshot: Boolean = false`
   - `customerBringsDeposit: Boolean? = null`
   - `depositUnitCentsSnapshot: Long = 0L`, `depositLineTotalCents: Long = 0L`
   - Índice: `Index("orderId")`
9. **`local_audit_events`**
   - `id: String` (PK), `kind: String` (`ORDER_CREATED`, `ORDER_ACCEPTED`, `ORDER_DISPATCHED`, `ORDER_DELIVERED`, `ORDER_CANCELLED`, `CLIENT_ERASED`), `orderId: String?`, `occurredAt: Long`
   - Índices: `Index("orderId")`, `Index("occurredAt")`

### 2.3 Onde mora cada regra

| Regra | Onde vive | Por quê |
|---|---|---|
| Anti-ban: 600/h global (300 até 24/12), 120/h chat, 20/min chat (eram 30/12 até 17/12 à noite e 90/h antes do ajuste para pedido grande), 3 falhas → pausa, consentimento, cadência 2,5–6s | `MessagingSettings` (`SharedPreferences` `"messaging_safety"` com `.commit()`) + `ReplyPacing` ([MessagingSettings.kt:403-407](android-app/src/main/java/com/barberflow/app/messaging/MessagingSettings.kt#L403-L407), [ReplyPacing.kt:16-17](android-app/src/main/java/com/barberflow/app/messaging/ReplyPacing.kt#L16-L17)) | Independe de lock/transação Room e sobrevive a crash; já provado no aparelho. |
| Pausa por conversa, bloqueio anti-trote, `invalidStreak`, geração (`automationSince`), eco | `messaging_bindings` + `ConversationBindings` + `OperationalMessageProcessor` | Serializado atomicamente com o dispatch (`deliverIfCurrent`, [ConversationBindings.kt:140-148](android-app/src/main/java/com/barberflow/app/messaging/ConversationBindings.kt#L140-L148)). |
| Loja aberta/fechada, expediente 15h–3h, corte de álcool, pedido mínimo, prazo, formas de pagamento, Pix, `newNumberPixFirst` | `store_settings` + `store_hours` + função pura `StoreAvailability.evaluate(...)` | Uma única fonte lida tanto pelo robô quanto pela UI; revalidada dentro da transação de `OrderStore.createOrder`. |
| Estoque ("Em falta"), variações, preço, gelado/natural, casco, combos | `categories` + `products` + `product_variants` | Cardápio dinâmico; preço e taxas são **revalidados e congelados** em `orders` + `order_items` na confirmação. |
| Maioridade 18+, endereço salvo, LGPD | `clients` + snapshot imutável em `orders` | Permite perguntar 18+ uma vez por cliente, repetir endereço num toque e anonimizar sob `APAGAR` sem destruir o caixa do dia. |

---

## 3. Motor de conversa

### 3.1 Contrato de fronteira (porta fina no `OperationalMessageProcessor`)

Em vez de acoplar [OperationalMessageProcessor.kt:292](android-app/src/main/java/com/barberflow/app/messaging/OperationalMessageProcessor.kt#L292) diretamente a uma classe de agenda, injetamos uma interface:

```kotlin
enum class MediaKind { NONE, LOCATION, AUDIO, IMAGE, STICKER, VIDEO, DOCUMENT, CONTACT, DELETED, OTHER }

data class InboundTurn(
    val eventId: String,
    val conversationId: String,
    val clientId: String,
    val body: String,
    val mediaKind: MediaKind,
    val now: Long,
)

data class TurnOutcome(
    val step: String,
    val paused: Boolean,
    val reply: String? = null,
    val duplicate: Boolean = false,
    val orderId: String? = null,
    val outboxId: String? = null,
    val unrecognizedInput: Boolean = false,
    val handoffReplyOutboxId: String? = null, // permite entregar 1 msg curta ao digitar "0"
    val attentionReason: String? = null,      // grava alerta em messaging_bindings sem pausar
)

interface InboundConversationCoordinator {
    suspend fun process(
        turn: InboundTurn,
        paused: Boolean = false,
        preservePendingPrompt: Boolean = false,
        pauseGate: suspend (String) -> Boolean,
    ): TurnOutcome
}
```

### 3.2 Máquina de estados (`OrderStep`) otimizada para o freio de 600/h e 120/h/chat

Como cada resposta consome cota ([MessagingSettings.kt:786-795](android-app/src/main/java/com/barberflow/app/messaging/MessagingSettings.kt#L786-L795)), o motor **pula automaticamente qualquer etapa com escolha única** (1 categoria, 1 produto na categoria, 1 variação/combo, 1 temperatura, sem casco, endereço repetido, nome e 18+ já confirmados). Na medição de `OrderReplyCountTest` (catálogo com 2 embalagens/temperaturas por item), um pedido limpo consome **10/18/28 envios** (cliente conhecido) ou **12/20/30 envios** (cliente novo) para **1/3/6 itens** — a meta inicial do desenho era 6–10 envios para pedidos de 1 item/diretos (ou 4–5 via "Repetir último pedido").

```
START
 ├─ (!nameConfirmed) ──► ASK_NAME (+ aviso LGPD de 1 linha na 1ª resposta)
 └─ (nameConfirmed)  ──► MAIN_MENU (checa loja aberta/horário antes de tudo)
       ├─ 1 Ver cardápio ──► [AGE_GATE se tem álcool e age18ConfirmedAt == null]
       │                      ──► CATEGORY (pula se 1) ──► PRODUCT ──► VARIANT (pula se 1 / combo)
       │                      ──► TEMPERATURE (pula se só 1 opção) ──► QUANTITY (menu + número digitado)
       │                      ──► CART_MORE
       │                            ├─ 1 Adicionar mais ──► CATEGORY
       │                            ├─ 3 Tirar último item ──► CART_MORE (ou CATEGORY se vazio)
       │                            └─ 2 Fechar pedido (checa pedido mínimo)
       │                                  ──► [CASCO_CHECK: pergunta única se algum item tem casco]
       │                                  ──► [ADDRESS_CHOICE se cliente tem endereço salvo ativo]
       │                                        ├─ 1 Mesmo endereço ──► PAYMENT
       │                                        └─ 2 Outro endereço ──► ADDRESS_TEXT (ou 📍 ──► LOCATION_COMPLEMENT)
       │                                                               ──► NEIGHBORHOOD
       │                                  ──► PAYMENT (força Pix se newNumberPixFirst && cliente novo)
       │                                        └─ Dinheiro ──► CASH_CHANGE
       │                                  ──► ORDER_REVIEW (1 Confirmar pedido · 2 Alterar itens · 3 Alterar pagamento · 4 Alterar endereço · 0 Menu principal)
       │                                        ──► CONFIRMING ──► COMPLETE (grava pedido + envia #N + prazo + Pix)
       ├─ 2 Repetir último pedido (só se houver pedido anterior válido; revalida estoque/preço) ──► CART_MORE / ADDRESS_CHOICE
       ├─ 3 Ver status (ou palavra STATUS em qualquer etapa) ──► responde sem perder carrinho
       └─ 0 Falar com a loja (EM QUALQUER ETAPA) ──► envia aviso curto + HUMAN (pausa conversa)
```

**Mudança crítica na convenção do `0`:** no Barber Flow `"0"` era "Menu principal" ([PersistentConversationCoordinator.kt:302, 459](android-app/src/main/java/com/barberflow/app/conversation/PersistentConversationCoordinator.kt#L302)). Na Adega Flow, `"0"` é **sempre "falar com a loja"** ([decisao-socio:52](docs/adega/decisao-socio-2026-12-17.md#L52)); `"menu"` e `"voltar"` ficam para reiniciar/recuar. **Atenção a [OperationalMessageProcessor.kt:348-356](android-app/src/main/java/com/barberflow/app/messaging/OperationalMessageProcessor.kt#L348-L356):** hoje, quando `finalSession.step == "HUMAN"`, o processador cancela toda outbox pendente (deixando o cliente sem resposta). Para o `0` responder `"Certo! Já avisei a loja, logo te atendem por aqui."` e só então pausar, o processador deve liberar a entrega única de `handoffReplyOutboxId` (se presente) antes de silenciar novos eventos.

### 3.3 Texto livre sem o corta-loop nem `preservePendingPrompt` matarem a conversa

Os dois bloqueios atuais são [PersistentConversationCoordinator.kt:191, 288-299, 400-443](android-app/src/main/java/com/barberflow/app/conversation/PersistentConversationCoordinator.kt#L191) (`menusOnly = true` + `isEffectiveInputForCurrentStep`) e [OperationalMessageProcessor.kt:318-328, 666](android-app/src/main/java/com/barberflow/app/messaging/OperationalMessageProcessor.kt#L318-L328) (`LOOP_BREAKER_LIMIT = 3`).

Solução:
1. `OrderStep.acceptsFreeText()`: retorna `true` em `ASK_NAME`, `ADDRESS_TEXT`, `LOCATION_COMPLEMENT`, `CASH_CHANGE` e `QUANTITY`.
2. `isEffectiveInput(step, menu, text, mediaKind)`:
   - Em etapas `acceptsFreeText()`: retorna `true` para qualquer entrada não vazia, **desde que** a pergunta daquela etapa já tenha saído (`SENT`/`UNCERTAIN`) — exatamente a guarda já existente para `ASK_NAME` em [PersistentConversationCoordinator.kt:202-205](android-app/src/main/java/com/barberflow/app/conversation/PersistentConversationCoordinator.kt#L202-L205). Assim rajadas antes da pergunta não queimam a etapa.
   - Em `ADDRESS_TEXT`: também aceita `mediaKind == LOCATION`.
3. **Validação tolerante que zera `invalidStreak`:**
   - `ADDRESS_TEXT` / `LOCATION_COMPLEMENT`: aceita texto de 5..240 caracteres (sem regex rígida de CEP/rua). Se o cliente mandar endereço dividido em 2 balões no mesmo lote (ex.: `"Rua B, 45"` + `"portão azul"`), o coordenador **concatena** os textos em `ADDRESS_TEXT` enquanto a resposta de `NEIGHBORHOOD` ainda está `PENDING` na outbox, evitando que o 2º balão falhe na escolha de bairro!
   - `CASH_CHANGE`: aceita `"1"`, `"nao"`, `"sem troco"`, `"certo"`, `"exato"`, `"50"`, `"R$ 100"`, `"nota de 50"`, `"troco pra 100"`. Se o valor for menor que `totalCents`, explica (`"O total é R$ 62. Qual nota você vai entregar?"`) **com `unrecognizedInput = false`** na primeira correção de conta, para não acionar o corta-loop por erro aritmético.
   - `QUANTITY`: aceita opções do menu (`1..5`) ou qualquer inteiro `1..50` digitado.

### 3.4 Carrinho no estado serializado (`conversation_sessions.stateJson`)

Serializado com `org.json.JSONObject` (zero dependência nova, mesmo padrão de [ConversationMenu.kt:9-11](android-app/src/main/java/com/barberflow/app/conversation/ConversationMenu.kt#L9-L11)):

```kotlin
data class CartItemDraft(
    val productId: String,
    val variantId: String,
    val productName: String,
    val variantLabel: String,
    val temperature: String,           // COLD | NATURAL | NONE
    val quantity: Int,                 // 1..50
    val unitPriceCents: Long,
    val isAlcoholic: Boolean,
    val hasReturnableDeposit: Boolean,
    val depositUnitCents: Long,
    val catalogRevision: String,       // JSONArray [price, inStock, active, depositPrice, isAlcoholic]
)

data class OrderSessionState(
    val version: Int = 1,
    val cart: List<CartItemDraft> = emptyList(), // máx. 30 linhas
    val pendingCategoryId: String? = null,
    val pendingProductId: String? = null,
    val pendingVariantId: String? = null,
    val pendingTemperature: String? = null,
    val customerBringsDeposit: Boolean? = null,
    val address: String? = null,
    val reference: String = "",
    val hasLocationPin: Boolean = false,
    val neighborhoodId: String? = null,
    val paymentMethod: String? = null,
    val cashChangeForCents: Long? = null,
    val returnStepAfterDeleteCancel: String? = null,
    val mediaHintCountInStep: Int = 0,
)
```

- **Mudança de cardápio no meio da conversa:** tanto em `ORDER_REVIEW` quanto dentro da transação de `OrderStore.createOrder`, cada `CartItemDraft` tem `catalogRevision` comparado ao banco vivo. Se um item ficou `"Em falta"` ou mudou de preço, o pedido **não** fecha silenciosamente: o robô atualiza/remove o item, avisa o cliente e reexibe o resumo para confirmação explícita.

### 3.5 Idempotência (zero pedido duplicado)

Reaproveita o mecanismo em 4 camadas provado no Barber Flow:
1. **`inbound_events`** ([OperationalMessageProcessor.kt:178-183](android-app/src/main/java/com/barberflow/app/messaging/OperationalMessageProcessor.kt#L178-L183)): `eventKey = sha256(conversationId, timestamp, own, body)` bloqueia reprocessamento do mesmo evento de notificação.
2. **`conversation_sessions.orderKey` → `orders.id`**: UUID criado ao iniciar um rascunho de pedido e só renovado após `COMPLETE` ou `menu`/timeout. Dentro de `db.withTransaction`, `OrderStore.createOrder` verifica `dao.order(orderKey)`: se já existe com o mesmo payload, retorna o existente sem duplicar `order_items` nem incrementar `store_settings.nextOrderNumber` (igual a `BookingStore.reserve` em [AppDatabase.kt:502-518](android-app/src/main/java/com/barberflow/app/data/AppDatabase.kt#L502-L518)).
3. **Outbox de confirmação protegida**: `deduplicationKey = "confirm:$eventId|o:$orderId"` (mesmo prefixo `confirm:` de [PersistentConversationCoordinator.kt:1506](android-app/src/main/java/com/barberflow/app/conversation/PersistentConversationCoordinator.kt#L1506)), imune a `cancelSupersededOutbox` ([AppDatabase.kt:227](android-app/src/main/java/com/barberflow/app/data/AppDatabase.kt#L227)). Se o dono cancelar o pedido antes da confirmação sair, `cancelConfirmationsForOrder(clientId, orderId)` cancela o envio pendente.
4. **Rollback atômico em `StaleBatchException`** ([OperationalMessageProcessor.kt:336](android-app/src/main/java/com/barberflow/app/messaging/OperationalMessageProcessor.kt#L336)): se a notificação mudar durante a escrita, rola tudo de volta (`orders`, `order_items`, `inbound_events`, `outbox`).

### 3.6 Tratamento de mídia e localização (`📍`, áudio, foto, figurinha)

Hoje [OperationalNotificationParser.kt:42-54, 108, 149-157](android-app/src/main/java/com/barberflow/app/messaging/OperationalNotificationParser.kt#L42-L54) marca tudo como `media = true` e [OperationalMessageProcessor.kt:167-170](android-app/src/main/java/com/barberflow/app/messaging/OperationalMessageProcessor.kt#L167-L170) descarta silenciosamente.

Novo fluxo:
- `OperationalNotificationParser` preserva `media: Boolean` e adiciona `mediaKind: MediaKind`:
  - `own == true && media == true`: **mantém 100% da trava atual** ([OperationalMessageProcessor.kt:140](android-app/src/main/java/com/barberflow/app/messaging/OperationalMessageProcessor.kt#L140)) — mídia enviada pelo dono continua pausando a conversa como atendimento humano.
  - `DELETED` (`🚫`, `"esta mensagem foi apagada"` etc.): continua **ignorado em silêncio**.
  - `LOCATION` (`📍`): entra no coordenador.
    - Em `ADDRESS_TEXT` / `ADDRESS_CHOICE`: grava `hasLocationPin = true`, `address = "Localização enviada no WhatsApp"`, avança para `LOCATION_COMPLEMENT` e responde: `"Recebi sua localização! 📍 Agora digite o *número* da casa/apto e um *ponto de referência*."` ([decisao-socio:51](docs/adega/decisao-socio-2026-12-17.md#L51)).
    - Em outros passos: registra `hasLocationPin = true` no rascunho (se existir) e orienta a continuar a etapa atual.
  - `AUDIO`, `IMAGE`, `STICKER`, `VIDEO`, `DOCUMENT`:
    - **Caso especial comprovante Pix:** se `step == COMPLETE` e o último pedido recente é `PIX` ainda `NEW`/`ACCEPTED` e veio `IMAGE`/`DOCUMENT`, responde `"Recebi! Avisei a loja para conferir no banco. Para acompanhar, digite *STATUS*."` e marca `messaging_bindings.attentionReason = "PIX_RECEIPT"`.
    - **Demais etapas:** responde curto (`"Não consigo ouvir áudio ou ver foto/figurinha por aqui. Responda com o *número* da opção ou *0* para falar com a loja."`) e marca `messaging_bindings.attentionReason = "MEDIA"` (sobe aviso ao dono em **Pedidos** / **Conversas**, [decisao-socio:50](docs/adega/decisao-socio-2026-12-17.md#L50)).
    - **Anti-loop de mídia:** conta como `unrecognizedInput = true` se repetir mídia na mesma etapa (3 consecutivas → `LOOP_BREAKER_LIMIT` pausa a conversa e entrega para o dono, impedindo ping-pong de figurinhas).

### 3.7 Comandos globais `STATUS` e `APAGAR`

- **`STATUS`** (`"status"`, `"meu pedido"`, `"cade meu pedido"`, `"cadê meu pedido"`):
  - Interceptado antes da etapa atual (inclusive com loja fechada; nunca se `blocked`/`paused`/`HUMAN`). **Não apaga carrinho em andamento** nem soma `invalidStreak`.
  - Lê o pedido mais recente do `clientId` nas últimas 12h e responde o estado real (`NEW` → recebido/aguardando aceitar; `ACCEPTED` → aceito/em preparo + prazo; `OUT_FOR_DELIVERY` → saiu para entrega; `DELIVERED` → entregue; `CANCELLED` → cancelado + digite `0`).
  - Por ser iniciado pelo cliente, chega com `RemoteInput` fresco — resolve a limitação do WhatsApp sem notificação ativa.
- **`APAGAR`** (LGPD — `"apagar"`, `"apagar meus dados"`, `"excluir meus dados"`):
  1. Se houver pedido ativo (`NEW`/`ACCEPTED`/`OUT_FOR_DELIVERY`): bloqueia temporariamente (`"Você tem o pedido #14 em andamento. Assim que terminar a entrega, envie *APAGAR* novamente ou *0* para falar com a loja."`) para não apagar o endereço com o entregador na rua.
  2. Sem pedido ativo: entra em `DELETE_CONFIRM` (`1️⃣ Sim, apagar meus dados` · `2️⃣ Cancelar`).
  3. Ao confirmar `1`, dentro da mesma `db.withTransaction`:
     - Anonimiza `orders` do cliente (`customerNameSnapshot = "Cliente removido"`, `customerPhoneSnapshot = ""`, `deliveryAddress = ""`, `deliveryReference = ""`, `clientId = null`, `conversationId = null`) — **preservando os valores do resumo financeiro do dia**.
     - Apaga `conversation_sessions` e `conversation_menus` da conversa.
     - **Atenção à pegadinha de [OperationalMessageProcessor.kt:617](android-app/src/main/java/com/barberflow/app/messaging/OperationalMessageProcessor.kt#L617):** `evaluateDispatchGate` cancela qualquer outbox se `dao.client(expectedClient) == null`! Portanto, **não** dar `DELETE FROM clients` antes da resposta `"Seus dados foram apagados."` sair. Em vez disso, **anonimizar o registro `clients` na transação** (`name = "Cliente removido"`, `phone = ""`, `savedAddress = null`, `savedReference = null`, `savedNeighborhoodId = null`, `age18ConfirmedAt = null`, `nameConfirmed = false`, `anonymizedAt = now`), limpar `messaging_bindings.displayLabel = "Conversa"` / `detectedPhone = null`, entregar a confirmação, e fazer o `DELETE` físico de `clients` com `anonymizedAt != null` logo após o dispatch (`SENT`) ou no `AppStartup`. Se a pessoa mandar mensagem depois, nasce como cliente novo.

---

## 4. Telas (Compose) e o ponto crítico de "Avisar cliente"

### 4.1 Estrutura de abas e reaproveitamento

Mantém a casca aprovada em [2026-12-16-redesenho-painel-design.md](docs/superpowers/specs/2026-12-16-redesenho-painel-design.md): `AppShell` ([AppShell.kt:65-98](android-app/src/main/java/com/barberflow/app/ui/shell/AppShell.kt#L65-L98)), `AppNavigationState` ([AppNavigationState.kt:14-88](android-app/src/main/java/com/barberflow/app/ui/shell/AppNavigationState.kt#L14-L88)), `TabHeader` + `InstalacaoPill` + `SubHeader` + `ScreenColumn` ([ScreenParts.kt:37-111](android-app/src/main/java/com/barberflow/app/ui/shell/ScreenParts.kt#L37-L111)), `FeedbackBanner` e `AdegaTheme` (nova cor primária sobre os mesmos tokens de tipografia/contraste/cartão escuro `#1B1D20` de [BarberTheme.kt:18-98](android-app/src/main/java/com/barberflow/app/ui/theme/BarberTheme.kt#L18-L98)).

| Destino | O que substitui / reaproveita | Conteúdo v1 |
|---|---|---|
| **Aba 1: Pedidos** (`MainTab.PEDIDOS`) | Substitui `HojeScreen.kt`; reaproveita `TabHeader`, `RobotStatusBanner`, `UpdateAvailableBanner`, `ConversationsAttentionCard`, `SummaryDarkCard` ([HojeScreen.kt:137-176, 519-745](android-app/src/main/java/com/barberflow/app/screens/HojeScreen.kt#L137-L176)) | Chave rápida **Loja aberta / fechada**; cartão escuro com **total de pedidos + faturamento do dia + quebra Pix / Cartão / Dinheiro** ([decisao-socio:54](docs/adega/decisao-socio-2026-12-17.md#L54)); chips de filtro (`Ativos`, `Novos`, `Em entrega`, `Entregues`, `Cancelados`); fila viva com badges (`NOVO`, `DOC +18`, `TROCAR CASCO`, `📍`, `PIX CONFERIR`). Sem FAB de pedido manual (v2, [decisao-socio:60](docs/adega/decisao-socio-2026-12-17.md#L60)). |
| **Aba 2: Cardápio** (`MainTab.CARDAPIO`) | Substitui `AgendaScreen.kt`; reaproveita padrões de lista agrupada, `ModalBottomSheet` e `FormFields.kt` de [BarbeariaScreen.kt:368-755](android-app/src/main/java/com/barberflow/app/screens/BarbeariaScreen.kt#L368-L755) | Chips de categorias (`+ Categoria`); lista de produtos/combos com **switch "Em falta" num toque** direto na linha; folha de edição do produto com variações de embalagem (preço em R$, flags Gelado/Natural, casco + preço do casco, "Em falta" por variação, flag `+18`, flag `Combo`). |
| **Aba 3: Clientes** (`MainTab.CLIENTES`) | **Adapta** [ClientesScreen.kt](android-app/src/main/java/com/barberflow/app/screens/ClientesScreen.kt) e [ClientPresentation.kt](android-app/src/main/java/com/barberflow/app/barbearia/ClientPresentation.kt) (~75% reuso) | Mantém busca, ordenação pt-BR, máscara/duplicidade de telefone e folha; troca "Veio/Volta" por último pedido; folha exibe endereço/bairro salvos, data da confirmação 18+, botão **Bloquear/Desbloquear no WhatsApp** (trote) e **Apagar dados (LGPD)**. |
| **Aba 4: Adega** (`MainTab.ADEGA`) | Substitui `BarbeariaScreen.kt`; reaproveita `SectionHeader`, `Switch` cards, `ModalBottomSheet` e [PixKey.kt](android-app/src/main/java/com/barberflow/app/mensagens/PixKey.kt) | Seções: **Funcionamento** (aberta/fechada, horários 15h–3h, corte opcional de álcool); **Entrega** (bairros com taxa, pedido mínimo, prazo estimado); **Pagamento e proteção** (Pix + chave validada, cartão, dinheiro, e **"Número novo paga Pix antes"** desligado por padrão). |
| **Pílula Instalação** | **Reusa ~90%** de [InstalacaoScreen.kt](android-app/src/main/java/com/barberflow/app/screens/InstalacaoScreen.kt), `instalacao/*`, `activation/*`, `update/*`, `OperationalConversationsPanel.kt`, `SettingsPanel.kt` | Remove `InstallItem.HISTORICO` (lembretes de agenda) e remove a seção antiga de pagamento de `SettingsPanel` (agora na aba `Adega`). Atualiza textos de onboarding/exemplo de conversa para adega. |
| **Folha do Pedido** (`OrderDetailSheet`) | Substitui [RemarcarSheet.kt](android-app/src/main/java/com/barberflow/app/agenda/RemarcarSheet.kt) (mesmo padrão `ModalBottomSheet` seguro com `busy`) | Resumo completo congelado, alertas (`NOVO`, `CONFERIR DOCUMENTO`, `TROCAR CASCO`, `CONFERIR PIX NO BANCO`, `VER LOCALIZAÇÃO`), botão primário **Aceitar → Saiu para entrega → Entregue**, botão **Cancelar** (com confirmação), **Bloquear número**, **Avisar cliente** e **Compartilhar com o entregador**. |

### 4.2 CRÍTICO — "Avisar cliente": o app tem o número do cliente?

**Verificação no código: NÃO.**
1. [OperationalNotificationParser.kt:134-136](android-app/src/main/java/com/barberflow/app/messaging/OperationalNotificationParser.kt#L134-L136) gera apenas um hash opaco `wa:<sha256>` e descarta `shortcutId`, `person.key` e `person.uri`.
2. [OperationalMessageProcessor.kt:278](android-app/src/main/java/com/barberflow/app/messaging/OperationalMessageProcessor.kt#L278) grava explicitamente **`phone = ""`** no `ClientEntity` criado pelo WhatsApp.
3. [AndroidManifest.xml:1-25](android-app/src/main/AndroidManifest.xml#L1-L25) não pede `READ_CONTACTS` (correto por privacidade/LGPD).
4. [OperationalNotificationParserTest.kt:96, 122, 125](android-app/src/test/java/com/barberflow/app/messaging/OperationalNotificationParserTest.kt#L96) mostra a realidade atual do WhatsApp Business:
   - `shortcutId` frequentemente é **`"90873639526453@lid"`** (Linked ID — **NÃO é número de telefone** e **quebra** em `wa.me/`);
   - Para clientes **não salvos na agenda do celular** (o caso predominante no **chip novo/separado** decidido em [decisao-socio:10](docs/adega/decisao-socio-2026-12-17.md#L10)), o WhatsApp Business normalmente envia o número formatado em `person.name` (`"+55 34 9999-0000"`, [L122](android-app/src/test/java/com/barberflow/app/messaging/OperationalNotificationParserTest.kt#L122)) — **porém** hoje o parser não o extrai para `clients.phone`.
   - Para contatos **salvos na agenda** ou quando vier apenas `pushName` (`"Joao Vitor"`, [L95](android-app/src/test/java/com/barberflow/app/messaging/OperationalNotificationParserTest.kt#L95)), **não há número** em `person.name`, e `person.uri` costuma ser `null` ou `content://com.android.contacts/...`.

**Desenho técnico completo para `"Avisar cliente"` (sem quebrar nunca):**
1. **Extração oportunista no `OperationalNotificationParser`** (`detectedPhone: String?` no `OperationalBatch`, **jamais** usado no `identityHash`):
   - Tenta nesta ordem, validando E.164 (`10..15` dígitos, DDI `55` normalizado):
     1. `shortcutId` **apenas** se terminar em `@s.whatsapp.net` (nunca `@lid`).
     2. `person.uri` se começar com `tel:`.
     3. `person.name` (`displayLabel`) se não contiver letras e tiver formato estrito de telefone (`+55 34 99999-0000`).
   - Em `OperationalMessageProcessor`, preenche `clients.phone` se estiver vazio e salva em `messaging_bindings.detectedPhone` + `orders.customerPhoneSnapshot`.
2. **Disparo do botão `"Avisar cliente"` (2 caminhos):**
   - **Com número válido** (em `order.customerPhoneSnapshot` ou `client.phone`):
     ```kotlin
     val uri = Uri.parse("https://wa.me/$e164Digits?text=${Uri.encode(message)}")
     val intent = Intent(Intent.ACTION_VIEW, uri).setPackage("com.whatsapp.w4b")
     ```
     (`<queries><package android:name="com.whatsapp.w4b"/></queries>` já existe em [AndroidManifest.xml:11-13](android-app/src/main/AndroidManifest.xml#L11-L13)).
   - **Sem número conhecido (ou se `wa.me` falhar com `ActivityNotFoundException`):**
     ```kotlin
     val intent = Intent(Intent.ACTION_SEND).apply {
         type = "text/plain"
         putExtra(Intent.EXTRA_TEXT, message)
         setPackage("com.whatsapp.w4b")
     }
     ```
     Abre direto o seletor de conversa do WhatsApp Business com a frase já pronta (a conversa do cliente está no topo; 1 toque) e exibe atalho na folha para salvar o telefone do cliente para as próximas vezes.
3. **Proteção anti-falso-positivo de pausa humana (`isRobotEcho`):**
   - Quando o dono aperta `"Avisar cliente"` e aperta Enviar no WhatsApp Business, a próxima notificação trará essa mensagem como `own = true`. Sem tratamento, [OperationalMessageProcessor.kt:138-153](android-app/src/main/java/com/barberflow/app/messaging/OperationalMessageProcessor.kt#L138-L153) veria `!isRobotEcho` e **pausaria a conversa**!
   - **Correção:** ao acionar `"Avisar cliente"`, gravar o texto pronto na tabela `outbox` com `state = "MANUAL_NOTIFY"` e incluir `row.state == "MANUAL_NOTIFY"` em `isRobotEcho` ([OperationalMessageProcessor.kt:535-540](android-app/src/main/java/com/barberflow/app/messaging/OperationalMessageProcessor.kt#L535-L540)). Se o dono mandar o texto pronto, o robô reconhece e **não pausa**; se o dono digitar outra resposta livre, continua pausando como manda a trava anti-ban.

### 4.3 "Compartilhar com o entregador" (`Intent.ACTION_SEND`)
Usa `Intent.createChooser` (sem `setPackage`, porque o entregador pode estar no WhatsApp pessoal, grupo ou SMS) com `type = "text/plain"` e `EXTRA_TEXT` formatado com: `#N`, nome (+ `Cliente novo`), endereço + referência (+ aviso `Ver localização no WhatsApp` se `hasLocationPin`), lista de itens congelados (embalagem + gelado/natural), `TROCAR CASCO` (se aplicável), `CONFERIR DOCUMENTO (+18)` (se `containsAlcohol`), total, forma de pagamento (`Troco para R$ X — levar R$ Y` / `Levar maquininha` / `Pix — CONFERIR NO BANCO ANTES DE SAIR`) e `"PEDIDO — NÃO É DOCUMENTO FISCAL"`. Inclui botão secundário `"Copiar"` para fallback.

---

## 5. Ordem de construção em fases

> **Nota (17/12, depois da revisão):** a linha da **Fase 0** abaixo foi SUBSTITUÍDA pela decisão D9
> do desenho (`docs/superpowers/specs/2026-12-17-adega-flow-design.md`). O pacote interno continua
> `com.barberflow.*`, `DOMAIN_PREFIX` e nome do banco não mudam na Fase 0, e o resto da identidade
> segue o plano `docs/superpowers/plans/2026-12-17-adega-flow-fase0-identidade.md`. Também valem por
> cima: estilos de mensagem só "com/sem emojis" (Fase 3) e as respostas da §7-bis do desenho.

Cada fase deixa o app compilando e `./scripts/check.sh` 100% verde.

| Fase | Escopo técnico | Entrega visível |
|---|---|---|
| **Fase 0 — Identidade (OBRIGATÓRIA)** | Trocar `applicationId`/`namespace` → `com.adegaflow.app` ([build.gradle.kts:158-161](android-app/build.gradle.kts#L158-L161)), `rootProject.name = "AdegaFlow"` ([settings.gradle.kts:8](settings.gradle.kts#L8)), `versionCode = 1`/`versionName = "0.1.0"`, pacote `com.adegaflow.*` (app, `licensing-core`, `license-tool`), `DeviceCode.DOMAIN_PREFIX = "adega-flow/device/v1\|"` ([DeviceCode.kt:25](licensing-core/src/main/kotlin/com/barberflow/licensing/DeviceCode.kt#L25)), pasta `Documents\AdegaFlow-Licencas` ([Main.kt:30](license-tool/src/main/kotlin/com/barberflow/licensetool/Main.kt#L30)), novas chaves EC P-256 em [licensing-keys.json](android-app/licensing-keys.json), nova URL de update (tirar `BielWeed/bgod` de [build.gradle.kts:62](android-app/build.gradle.kts#L62)) e env vars `ADEGA_FLOW_*`, `AdegaFlowApplication`, `"Adega Flow"`, ícone `ic_adega_flow.xml`, `"adega-flow.db"`, prefs/arquivos `adega-flow-*`, `ACTION_INSTALL_RESULT`, `"teste adega flow"`. | APK debug do **Adega Flow** instala **lado a lado** com o Barber Flow sem sobrescrever nada; licenças e canal de update isolados; CI verde. |
| **Fase 1 — Porta fina + Parser evoluído** | Introduzir `InboundConversationCoordinator` em `OperationalMessageProcessor` (mantendo o coordenador antigo atrás de um adapter). Adicionar `mediaKind: MediaKind` e `detectedPhone: String?` em `OperationalNotificationParser` + `MANUAL_NOTIFY` em `isRobotEcho`. | Infra de mensageria pronta para mídia/localização/telefone sem tocar nenhuma regra de negócio; 100% dos testes existentes verdes + testes novos do parser. |
| **Fase 2 — Banco e domínio de pedidos** | Adicionar as 9 entidades novas + novos campos em `clients`/`messaging_bindings` e DAOs separados (`CatalogDao`, `OrderDao`, `StoreDao`). Implementar `OrderStore` (idempotência por `orderKey`, preço/taxa/casco congelados, status, `nextOrderNumber`), `StoreAvailability` (expediente 15h–3h + corte de álcool) e `OrdersTodaySummary` (resumo por pagamento). | Domínio de adega completo e testado em JUnit puro + testes Room, coexistindo com a agenda sem quebrar nada. |
| **Fase 3 — Motor de conversa da Adega** | Implementar `OrderStateMachine`, `OrderConversationCoordinator` (via `InboundConversationCoordinator`), `OrderCartState` (`stateJson`), `OrderReplyFormatter`, `OrderStyles` (4 estilos sem `✂️`/`💈`), `STATUS`, `APAGAR`, `📍`/mídia, `acceptsFreeText` + rajada de endereço. Portar os testes críticos de `OperationalMessageProcessorTest` para o novo coordenador. | Fluxo completo de conversa validável por transcrições e no simulador (já permite validar a conversa com 3–5 adegas antes das telas, conforme [decisao-socio:95-96](docs/adega/decisao-socio-2026-12-17.md#L95-L96)). |
| **Fase 4 — Telas Compose da Adega** | Criar `AdegaTheme`, `PedidosScreen`, `OrderDetailSheet` (status + Avisar cliente + Compartilhar entregador + Bloquear), `CardapioScreen` ("Em falta" num toque + variações/casco/combos), `AdegaScreen` (loja aberta, horários, corte álcool, bairros/taxas, pagamento/Pix, `newNumberPixFirst`) e adaptar `ClientesScreen`, `SettingsPanel`, `OnboardingPanel`, `AppShell` e `OperationalApp`. | App completo navegável nas 4 abas + Instalação, com testes Compose (`ShellHarness`) verdes. |
| **Fase 5 — Corte da agenda + Banco v1 limpo + Backup v1** | Apontar `WhatsAppNotificationService.kt:309` exclusivamente para `OrderConversationCoordinator`. Remover código/telas/testes de agenda + `OperationsHistoryPanel` + `MessagingPanel` + `LegacyAccountMigration`. Remover 7 tabelas antigas e `MIGRATION_1_2..12_13` de `AppDatabase`, selar `version = 1` em `"adega-flow.db"` com novo `schemas/.../1.json`. Reescrever `LocalDataTransfer` (`"application": "Adega Flow"`, v1) e limpar strings `"agenda"` em `FuncionamentoPresentation`/`RobotStatus`/`InstalacaoLogic`. | Codebase limpa, zero código morto de barbearia, banco v1 selado, exportar/restaurar v1 funcionando, CI verde. |
| **Fase 6 — Validação física no aparelho real** | Executar matriz física no celular com WhatsApp Business real (chip separado) validando os 6 pontos de risco da Seção 6 antes de liberar as 3 licenças piloto. | Evidência física datada aprovando o APK para o piloto. |

---

## 6. Riscos técnicos e medições obrigatórias no aparelho real

1. **Extração de telefone sob `@lid` do WhatsApp Business (CRÍTICO para "Avisar cliente"):**
   - *Risco:* contas novas com `@lid` podem mandar apenas `pushName` em `person.name` em vez do número `"+55 ..."`, fazendo `"Avisar cliente"` cair no fallback `ACTION_SEND`.
   - *Medir no aparelho:* testar notificação real de número novo (não salvo), contato salvo e conta Business; inspecionar `shortcutId`, `person.key`, `person.uri`, `person.name`.
2. **Intent `https://wa.me/<e164>?text=` com `setPackage("com.whatsapp.w4b")` + eco `MANUAL_NOTIFY`:**
   - *Risco:* divergência de resolução de deep-link no Android 14/15/HyperOS ou edição do texto pelo dono quebrando o match de `isRobotEcho` e pausando o chat.
   - *Medir no aparelho:* validar abertura direta da conversa no `com.whatsapp.w4b` (testar `wa.me` vs `api.whatsapp.com/send` vs fallback `ACTION_SEND`) e confirmar se o envio volta no `MessagingStyle` sem pausar a conversa.
3. **Formato real das notificações de `📍` Localização, Áudio, Foto com legenda (comprovante Pix) e Figurinha:**
   - *Risco:* [OperationalNotificationParser.kt:42-54](android-app/src/main/java/com/barberflow/app/messaging/OperationalNotificationParser.kt#L42-L54) reconhece por prefixo emoji/MIME; localização em tempo real ou foto com legenda pode vir com formato diferente dependendo da versão/idioma do WA Business.
   - *Medir no aparelho:* enviar cada tipo de mídia real e verificar `body`, `dataMimeType` e `dataUri` capturados.
4. **Tempo total de fechamento de pedido × `ReplyPacing` (2,5–6s) × freio 120/h/chat e 600/h global:**
   - *Risco:* 10 turnos × ~4,25s de pacing já dão ~43s só de espera; carrinho com 3+ itens pode se aproximar de 2 min (gatilho de v2 em [decisao-socio:58](docs/adega/decisao-socio-2026-12-17.md#L58)) ou estourar 120/h/chat em clientes muito indecisos.
   - *Medir no aparelho:* cronometrar pedido de 1 item, pedido de 3 itens (com casco + troco) e "Repetir último pedido", registrando nº exato de respostas e tempo real.
5. **Rajada de endereço em múltiplos balões:**
   - *Risco:* se o 1º balão já foi respondido antes do 2º chegar (ex.: 5s depois), o 2º balão cai no passo `NEIGHBORHOOD` e conta erro.
   - *Medir no aparelho:* testar envio fragmentado em 2–3 balões com intervalos de 1s, 4s e 8s.
6. **Queda silenciosa do `NotificationListenerService` na MIUI/HyperOS durante operação noturna (15h–03h):**
   - *Risco já documentado* em [PHYSICAL_SESSION_2026-09-19.md:43-44, 62-101](docs/PHYSICAL_SESSION_2026-09-19.md#L43-L44): força-parada ou reboot exigem reconcessão manual do toggle na HyperOS.
   - *Medir no aparelho:* teste de 12h em standby noturno validando alerta visível quando desconecta e sobrevivência com o guia de bateria aplicado.
7. **Confirmação dispensada se o dono estiver com o WhatsApp aberto no mesmo celular:**
   - *Risco:* o pedido grava em `orders`, mas a notificação some antes do `RemoteInput` enviar `"Pedido #14 recebido"`. O alerta `dismissedConfirmationWarnings` ([OperationalMessageProcessor.kt:511-522](android-app/src/main/java/com/barberflow/app/messaging/OperationalMessageProcessor.kt#L511-L522)) precisa ser preservado com texto de pedido (e botão para reenviar via `"Avisar cliente"`!).

---

## 7. Pontos em aberto (suposições feitas)

1. **Rename do pacote Kotlin vs `git cherry-pick` ([ADEGA-LEIA.md:6-7, 14](ADEGA-LEIA.md#L6-L7)):** supus renomear `com.barberflow.*` → `com.adegaflow.*` já na Fase 0 (mais limpo e evita confusão em Manifest/Intent actions), aceitando ajustar `package`/`import` em eventuais *cherry-picks* futuros do Barber Flow.
2. **Repositório do canal de atualização e paleta visual:** supus um novo repositório/URL de manifesto (fora do `BielWeed/bgod`) a definir antes do 1º release e uma nova cor primária em `AdegaTheme` (fora do cobre `#B4532A` da barbearia).
3. **Gelado vs Natural com preço único por variação:** supus que gelado/natural é apenas opção sem acréscimo de preço na v1 (se alguma adega cobrar mais pela bebida gelada, bastaria adicionar `coldExtraCents: Long = 0L` em `product_variants`).
4. **Casco em pergunta única por pedido:** supus que o cliente responde sim/não para o pedido inteiro (se trouxer casco só de parte dos itens, aciona `0 = loja`).
5. **Retirada no balcão pelo robô:** não citada na v1 de [decisao-socio-2026-12-17.md](docs/adega/decisao-socio-2026-12-17.md); supus só entrega na v1 (com contorno simples de cadastrar um bairro `"Retirar na loja"` a R$ 0 se o lojista quiser).
6. **Mensagem curta no `"0 = falar com a loja"`:** supus enviar 1 frase curta (`"Certo! Já avisei a loja..."`) antes de pausar em `HUMAN`, diferente do silêncio imediato do Barber Flow ([OperationalMessageProcessor.kt:348-356](android-app/src/main/java/com/barberflow/app/messaging/OperationalMessageProcessor.kt#L348-L356)).
7. **Definição de "cliente novo" (anti-trote e "número novo paga Pix antes"):** supus cliente sem nenhum pedido com status `DELIVERED` (pedido cancelado não promove a cliente antigo).
8. **Cancelamento de pedido pelo cliente:** supus que após confirmado o cliente **não** cancela sozinho pelo robô (digita `0` para falar com a loja), evitando cancelar pedido já em rota.
9. **Resposta "Não" no gate 18+:** supus bloquear categorias/produtos com `isAlcoholic = true` (permitindo comprar apenas refrigerante/água/gelo se houver) sem gravar `age18ConfirmedAt`.
10. **Notificação sonora local de pedido novo:** supus fora do escopo inicial v1 (para não adicionar permissão `POST_NOTIFICATIONS` no Android 13+ sem aprovação prévia).

