package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.Cents
import com.barberflow.app.adega.domain.OrderStatus
import com.barberflow.app.adega.domain.PICKUP_ADDRESS
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.adega.domain.StoreHours
import com.barberflow.app.adega.domain.Temperature
import com.barberflow.app.conversation.MenuCopy
import com.barberflow.app.conversation.joinBands
import com.barberflow.app.conversation.joinBlocks
import com.barberflow.app.messaging.MAX_OUTBOUND_BODY_LENGTH
import com.barberflow.app.messaging.truncateWithEllipsis

/** Limite de caracteres por linha exibida nos menus numerados e listas de itens (evita mensagens acima de 4096 com nomes longos). */
internal const val MAX_MENU_LINE_LENGTH = 80
/** Limite de caracteres para listas embutidas em uma frase (cascos e aviso de mudança de preço). */
private const val MAX_INLINE_SUMMARY_LENGTH = 300
/** Folga reservada abaixo de [MAX_OUTBOUND_BODY_LENGTH] para manter resumo e opções intactos no WhatsApp. */
private const val OUTBOUND_SUMMARY_MARGIN = 200
private val MENU_LINE_BREAKS = Regex("[\r\n]+")

/** Aviso de privacidade (LGPD): sai na pergunta do nome e, para quem não passou por ela, na da idade. */
internal const val PRIVACY_NOTICE =
    "Usamos seu nome e endereço só para entregar seus pedidos. Para excluir seus dados, responda *APAGAR*."

/**
 * Formata cada [OrderReply] nos textos exatos do roteiro da adega, nos dois estilos
 * suportados (com emojis decorativos ou sem emojis decorativos, sempre preservando `0️⃣..🔟`).
 * Não acessa banco, relógio ou preferências; entradas de cliente e loja entram literais.
 */
class OrderReplyFormatter(private val withEmojis: Boolean) {

    /** Formata a mensagem completa pronta para envio no WhatsApp. */
    fun format(reply: OrderReply): String = when (reply) {
        is OrderReply.AskName -> joinBlocks(
            "*Oi!* Que bom ter você aqui na *${safe(reply.storeName)}*.${suffix(" 🍻")}",
            PRIVACY_NOTICE,
            "Pra começar, como posso te chamar? Manda só o seu *nome*.",
        )

        OrderReply.NameInvalid -> joinBlocks(
            "*Opa, não peguei seu nome.*",
            "Manda só o seu *nome*?",
        )

        is OrderReply.AskAge18 -> joinBlocks(
            "Prazer, *${safe(reply.name)}*!${suffix(" 🍻")}",
            if (reply.showPrivacyNotice) PRIVACY_NOTICE else "",
            "Para ver bebidas alcoólicas, confirme: você tem *18 anos ou mais*? O documento com foto será conferido na entrega.",
            options(reply),
        )

        is OrderReply.MinorRestricted -> joinBlocks(
            "A venda de bebidas alcoólicas é proibida para menores de 18 anos.",
            "Você pode pedir nossos *itens sem álcool*:",
            options(reply),
        )

        OrderReply.MinorNoItems -> joinBlocks(
            "A venda de bebidas alcoólicas é proibida para menores de 18 anos e no momento não temos itens sem álcool disponíveis.",
            "Se precisar de ajuda, responda *4* para falar com a loja.",
        )

        OrderReply.NoItemsAvailable -> joinBlocks(
            "No momento não temos itens disponíveis no cardápio.",
            "Se precisar de ajuda, responda *4* para falar com a loja.",
        )

        is OrderReply.MainMenu -> {
            val safeName = safe(reply.name)
            val intro = if (reply.expired) {
                "*Oi de novo, $safeName!* Faz um tempinho que a gente não se fala, então começamos do início.${suffix(" 🍻")}"
            } else {
                "*Oi, $safeName!* Que bom te ver por aqui.${suffix(" 🍻")}"
            }
            joinBlocks(intro, "O que você deseja?", options(reply))
        }

        is OrderReply.ChooseCategory -> {
            val firstContactName = reply.firstContactName?.takeIf { it.isNotBlank() }
            val header = if (firstContactName != null) {
                "Tudo certo, *${safe(firstContactName)}*!${suffix(" 🍻")}"
            } else {
                "${prefix("🍻 ")}*Cardápio — ${safe(reply.storeName)}*"
            }
            val cutoff = reply.alcoholCutoff?.takeIf { it.isNotBlank() }?.let {
                "${prefix("⚠️ ")}A venda de bebidas alcoólicas encerrou às *${safe(it)}*. Ainda temos itens sem álcool disponíveis."
            }.orEmpty()
            joinBlocks(header, cutoff, "Escolha uma categoria:", options(reply))
        }

        is OrderReply.ChooseProduct -> {
            val opts = options(reply)
            val header = if (reply.outOfStockItem != null) {
                formatChooseProductOutOfStockHeader(reply.outOfStockItem, opts.length + 2)
            } else {
                "*${safe(reply.categoryName)}*"
            }
            joinBlocks(header, opts)
        }

        is OrderReply.ChooseVariant -> {
            val opts = options(reply)
            val header = if (reply.outOfStockItem != null) {
                formatChooseVariantOutOfStockHeader(reply.outOfStockItem, reply.productName, opts.length + 2)
            } else {
                val question = if (reply.variants.any { it.temperature != null }) "qual você quer?" else "qual embalagem?"
                "*${safe(reply.productName)}* — $question"
            }
            joinBlocks(header, opts)
        }

        is OrderReply.ChooseTemperature -> {
            val title = productVariantHeader(reply.productName, reply.variantLabel)
            joinBlocks("$title\nGelada ou natural?", options(reply))
        }

        is OrderReply.CartSummary -> formatCartSummary(reply)

        is OrderReply.CartEmptied -> {
            val prompt = "Escolha uma categoria para continuar:"
            val opts = options(reply)
            val restLength = prompt.length + opts.length + 4
            joinBlocks(
                formatCartEmptiedHeader(reply.removedItem, restLength),
                prompt,
                opts,
            )
        }

        is OrderReply.AskQuantity -> {
            val stockSuffix = reply.remainingStock?.let { " (restam $it)" }.orEmpty()
            val header = if (reply.unitPriceCents != null) {
                val priceLine = if (reply.onlyNaturalNotice) {
                    "Agora só temos *natural* — ${Brl.format(reply.unitPriceCents)} cada.$stockSuffix"
                } else {
                    "${Brl.format(reply.unitPriceCents)} cada$stockSuffix"
                }
                "*${safe(reply.itemLabel)}*\n$priceLine"
            } else {
                "Quantas unidades de *${safe(reply.itemLabel)}* você quer?$stockSuffix"
            }
            joinBlocks(header, options(reply))
        }

        OrderReply.QuantityInvalid -> joinBlocks(
            "*Opa, não entendi a quantidade.*",
            options(reply),
        )

        is OrderReply.QuantityTooHigh -> {
            val unitWord = if (reply.max == 1) "unidade" else "unidades"
            // Neste passo todo número digitado é QUANTIDADE, então "4" não vira atalho: o caminho é "0" (menu principal) e depois "4".
            joinBlocks(
                "Por aqui o limite é de até *${reply.max} $unitWord* por item. Para quantidades maiores, mande *0* e depois *4* para falar com a loja.",
                options(reply),
            )
        }

        is OrderReply.QuantityAboveStock -> joinBlocks(
            "Só temos *${reply.available}*. Quantas você quer?",
            options(reply),
        )

        is OrderReply.MinOrderNotMet -> formatMinOrderNotMet(reply)

        is OrderReply.RepeatLastOrder -> {
            val subtotalCents = Cents.sum(reply.cart.map { it.lineTotalCents })
            val orderBlock = joinBands(
                "${prefix("🔄 ")}*Seu último pedido:*",
                cartLines(reply.cart),
                "*Subtotal:* ${Brl.format(subtotalCents)}",
            )
            val addressBlock = "*Endereço salvo:* ${reply.savedAddress} — ${reply.neighborhood} (entrega ${Brl.format(reply.feeCents)})"
            joinBlocks(orderBlock, addressBlock, options(reply))
        }

        is OrderReply.RepeatNoHistory -> joinBlocks(
            "Você ainda não pediu por aqui. Bora montar o primeiro!",
            "Escolha uma categoria:",
            options(reply),
        )

        is OrderReply.AskBottleReturn -> {
            val label = if (reply.quantity == 1) "garrafa retornável" else "garrafas retornáveis"
            val title = "${prefix("🔄 ")}*Troca de casco*"
            val opts = options(reply)
            val questionPrefix = "Seu pedido tem *${reply.quantity} $label* ("
            val ask = "Você tem casco para trocar na ${if (reply.isPickup) "retirada" else "entrega"}?"
            val questionSuffix = "). $ask"
            val remainingBudget = MAX_OUTBOUND_BODY_LENGTH - OUTBOUND_SUMMARY_MARGIN -
                title.length - 2 - questionPrefix.length - questionSuffix.length - 2 - opts.length
            val itemsBudget = minOf(MAX_INLINE_SUMMARY_LENGTH, remainingBudget).coerceAtLeast(0)
            val cleanedItems = reply.items
                .map { truncateWithEllipsis(cleanMenuPart(it), MAX_MENU_LINE_LENGTH) }
                .filter { it.isNotBlank() }
            val items = if (cleanedItems.isEmpty() || itemsBudget == 0) {
                ""
            } else {
                summarizeInline(cleanedItems, maxChars = itemsBudget, useAndForLast = false)
            }
            val question = if (items.isEmpty()) {
                "Seu pedido tem *${reply.quantity} $label*. $ask"
            } else {
                "$questionPrefix$items$questionSuffix"
            }
            joinBlocks(title, question, opts)
        }

        is OrderReply.AddressChoice -> joinBlocks(
            "*Endereço de entrega*${suffix(" 📍")}",
            "*Último endereço:* ${reply.savedAddress} — ${reply.neighborhood} (taxa ${Brl.format(reply.feeCents)})",
            options(reply),
        )

        is OrderReply.ChooseNeighborhood -> if (reply.afterLocation) {
            joinBlocks(
                "*Localização recebida!*${suffix(" 📍")}",
                "Antes de seguir, escolha o seu *bairro* para calcular a taxa de entrega:",
                options(reply),
            )
        } else {
            joinBlocks(
                "*Qual é o seu bairro?*${suffix(" 📍")}",
                options(reply),
            )
        }

        is OrderReply.AskAddressText -> joinBlocks(
            if (reply.askNeighborhood) {
                "*Endereço de entrega*${suffix(" 📍")}"
            } else {
                "*Endereço em ${safe(reply.neighborhood)}*${suffix(" 📍")}"
            },
            options(reply),
        )

        OrderReply.AddressInvalid -> joinBlocks(
            "*Opa, faltou um pedaço do endereço.*",
            options(reply),
        )

        OrderReply.LocationReceivedAskComplement -> joinBlocks(
            "*Localização recebida!*${suffix(" 📍")} Ela ficou marcada para o entregador ver aqui na conversa.",
            options(reply),
        )

        is OrderReply.LocationNoted -> joinBlocks(
            "*Localização recebida!*${suffix(" 📍")} " +
                if (reply.markedOrder) "Ela ficou marcada para o entregador ver aqui na conversa." else "Vou usar na hora do endereço.",
            reply.currentOptions,
        )

        is OrderReply.ChoosePayment -> {
            val totalLine = reply.totalCents?.let {
                "*${if (reply.isPickup) "Total" else "Total com entrega"}:* ${Brl.format(it)}"
            }.orEmpty()
            if (reply.pixOnlyNewClient) {
                joinBlocks(
                    "${prefix("💳 ")}*Pagamento — primeiro pedido*",
                    "Para novos clientes, o primeiro pedido é no *Pix* (a chave vai na confirmação e a loja confere no banco " +
                        "antes de ${if (reply.isPickup) "liberar a retirada" else "sair"}).",
                    totalLine,
                    options(reply),
                )
            } else {
                joinBlocks(
                    "${prefix("💳 ")}*Como você vai pagar?*",
                    totalLine,
                    options(reply),
                )
            }
        }

        is OrderReply.AskChange -> joinBlocks(
            "${prefix("💵 ")}*Troco para quanto?*",
            options(reply),
        )

        is OrderReply.ChangeTooLow -> joinBlocks(
            "O valor informado (*${Brl.format(reply.typedCents)}*) é menor ou igual ao total do pedido (*${Brl.format(reply.totalCents)}*).",
            options(reply),
        )

        OrderReply.ChangeInvalid -> joinBlocks(
            "*Opa, não entendi o valor do troco.*",
            options(reply),
        )

        is OrderReply.Review -> joinBlocks(
            "${prefix("📋 ")}*Confira seu pedido antes de confirmar:*",
            reviewBody(reply),
        )

        is OrderReply.PriceChangedConfirm -> {
            val body = reviewBody(reply.review)
            val fallbackHeader = "O valor do pedido foi atualizado. Confira o novo resumo antes de confirmar:"
            val cleanedItems = reply.changedItems
                .map { truncateWithEllipsis(safe(cleanMenuPart(it)), MAX_MENU_LINE_LENGTH) }
                .filter { it.isNotBlank() }
            val header = if (cleanedItems.isNotEmpty()) {
                val headerPrefix = "O preço de *"
                val headerSuffix = "* foi atualizado. Confira o novo resumo antes de confirmar:"
                val remainingBudget = MAX_OUTBOUND_BODY_LENGTH - OUTBOUND_SUMMARY_MARGIN -
                    headerPrefix.length - headerSuffix.length - 2 - body.length
                val itemsBudget = minOf(MAX_INLINE_SUMMARY_LENGTH, remainingBudget)
                if (itemsBudget >= 20) {
                    val summary = summarizeInline(cleanedItems, maxChars = itemsBudget, useAndForLast = true)
                    "$headerPrefix$summary$headerSuffix"
                } else {
                    fallbackHeader
                }
            } else {
                fallbackHeader
            }
            joinBlocks(header, body)
        }

        is OrderReply.StockShortageConfirm -> joinBlocks(
            "Enquanto você confirmava, outro cliente levou algumas. Agora só tem *${reply.available}*.",
            reviewBody(reply.review),
        )

        is OrderReply.OrderConfirmed -> formatOrderConfirmed(reply)

        is OrderReply.StoreClosed -> storeClosedNotice(reply.openingHours)

        is OrderReply.AlcoholCutoffMidOrder -> formatAlcoholCutoffMidOrder(reply)

        is OrderReply.OpenOrdersLimit -> {
            val first = if (reply.orderNumber != null) {
                "Seu pedido *#${reply.orderNumber}* ainda está em andamento."
            } else {
                "Seu pedido anterior ainda está em andamento."
            }
            joinBlocks(
                "$first\nComo é seu primeiro pedido com a gente, o próximo fica liberado assim que este for entregue. Para acrescentar algo, fale com a loja:",
                OPEN_ORDERS_LIMIT_OPTIONS,
            )
        }

        is OrderReply.WithOpenOrderNotice -> joinBlocks(
            "Você já tem o pedido *#${reply.orderNumber}* em andamento. Este será um *pedido separado*, com entrega própria.",
            format(reply.inner),
        )

        is OrderReply.WithSearchNotice -> {
            // A pergunta já diz o produto: o título da tela de dentro repetiria.
            val asksWhich = reply.notice is SearchNotice.Confirm ||
                reply.notice == SearchNotice.Several || reply.notice == SearchNotice.Maybe
            val listOnly = asksWhich && (reply.inner is OrderReply.ChooseProduct || reply.inner is OrderReply.ChooseVariant)
            joinBlocks(searchNoticeText(reply.notice), if (listOnly) options(reply.inner) else format(reply.inner))
        }

        is OrderReply.WithSmallTalk -> when (reply.inner) {
            // Já começam com "Oi": outra linha repetiria o cumprimento.
            is OrderReply.AskName -> format(reply.inner)
            is OrderReply.MainMenu -> if (reply.kind == SmallTalkKind.GREETING) {
                format(reply.inner)
            } else {
                joinBlocks(smallTalkText(reply.kind), "Se quiser mais alguma coisa, é só escolher:", options(reply.inner))
            }
            else -> joinBlocks(smallTalkText(reply.kind), format(reply.inner))
        }

        is OrderReply.OrderStatusReply -> formatOrderStatus(reply)

        OrderReply.OrderStatusNone -> joinBlocks(
            "Não achei nenhum pedido seu em andamento.",
            options(reply),
        )

        is OrderReply.OrderStatusNoneClosed -> joinBlocks(
            "Não achei nenhum pedido seu em andamento.",
            storeClosedNotice(reply.openingHours),
        )

        is OrderReply.MediaNotSupported -> joinBlocks(
            "Opa, eu não consigo ouvir áudio nem abrir foto ou figurinha, mas já avisei a loja.",
            // No menu principal o "4" já fala com a loja; nos passos de lista o número é escolha de item: manda voltar com "0" antes.
            // No cadastro e com a loja fechada o "0" não abre o menu: o aviso não promete esse caminho e só repete a pergunta do passo.
            when {
                reply.mainMenu -> "Para montar seu pedido agora, responda com o *número* da opção abaixo:"
                reply.zeroThenFourReachesStore ->
                    "Para montar seu pedido agora, responda com o *número* da opção abaixo (ou mande *0* e depois *4* para falar com alguém):"
                else -> ""
            },
            reply.currentOptions,
        )

        is OrderReply.MediaPixReceipt -> {
            val track = if (reply.trackByNumber) "responda *3*" else "escreva *STATUS*"
            joinBlocks(
                "Recebi sua imagem!${suffix(" 💸")}",
                "A loja vai conferir o *Pix no banco* antes de liberar o pedido *#${reply.orderNumber}*. Para acompanhar, $track.",
            )
        }

        OrderReply.LgpdConfirm -> joinBlocks(
            "*Apagar seus dados?*",
            "Vamos excluir seu nome, endereço salvo e histórico de atendimento deste aparelho.",
            options(reply),
        )

        is OrderReply.LgpdDeleted -> {
            val openOrderBlock = reply.openOrderNumber?.let {
                "O pedido #$it que já está em andamento segue normalmente até a entrega."
            }.orEmpty()
            joinBlocks(
                "Seus dados foram apagados deste atendimento. Se quiser fazer um novo pedido no futuro, é só mandar uma mensagem por aqui.",
                openOrderBlock,
            )
        }

        is OrderReply.LgpdKept -> joinBlocks(
            "Pronto, não apaguei nada: seus dados continuam guardados.",
            storeClosedNotice(reply.openingHours),
        )

        is OrderReply.HandoffHuman ->
            "Pode deixar! Já avisei a *${safe(reply.storeName)}*. Logo alguém te responde por aqui. " +
                "Se quiser voltar ao atendimento automático, é só mandar o número 0.${suffix(" 👋")}"

        is OrderReply.InvalidInput -> joinBlocks(
            "*Opa, essa eu não entendi.*",
            reply.currentOptions,
        )

        is OrderReply.LoopBreakerHandoff ->
            "Desculpa, não estou conseguindo te entender. Já avisei a *${safe(reply.storeName)}*, e alguém continua com você por aqui."
    }

    /**
     * Retorna apenas o bloco de opções e rodapé do passo (`{{current_prompt_options}}`),
     * sem cabeçalho, para reapresentar em `InvalidInput`, `MediaNotSupported` e `LocationNoted`.
     */
    fun options(reply: OrderReply): String = when (reply) {
        is OrderReply.AskName -> "Pra começar, como posso te chamar? Manda só o seu *nome*."
        OrderReply.NameInvalid -> "Manda só o seu *nome*?"
        is OrderReply.AskAge18 -> joinBlocks(
            "1️⃣ *Sim, tenho 18 anos ou mais*\n2️⃣ *Não, tenho menos de 18*",
            FOOTER_OPTION,
        )

        is OrderReply.MinorRestricted -> joinBlocks(
            numberedLines(reply.categories, hasMore = reply.hasMore, hasPrevious = reply.hasPrevious),
            FOOTER_CATEGORY_WITH_MENU,
        )

        OrderReply.MinorNoItems -> NO_ITEMS_HELP
        OrderReply.NoItemsAvailable -> NO_ITEMS_HELP
        is OrderReply.MainMenu -> MAIN_MENU_OPTIONS
        is OrderReply.ChooseCategory -> joinBlocks(
            numberedLines(reply.categories, hasMore = reply.hasMore, hasPrevious = reply.hasPrevious),
            FOOTER_CATEGORY_WITH_MENU,
        )

        is OrderReply.ChooseProduct -> joinBlocks(
            numberedEntries(
                reply.offers.map(::offerMenuLine),
                hasMore = reply.hasMore,
                hasPrevious = reply.hasPrevious,
                backLabel = when {
                    !reply.hasBack -> null
                    reply.fromSearch -> BACK_TO_PRODUCTS_LABEL
                    else -> BACK_TO_CATEGORIES_LABEL
                },
            ),
            FOOTER_ITEM_WITH_MENU,
        )

        is OrderReply.ChooseVariant -> joinBlocks(
            numberedEntries(
                reply.variants.map(::offerMenuLine),
                hasMore = reply.hasMore,
                hasPrevious = reply.hasPrevious,
                backLabel = if (reply.hasBack) BACK_TO_PRODUCTS_LABEL else null,
            ),
            FOOTER_OPTION_WITH_MENU,
        )

        is OrderReply.ChooseTemperature -> {
            val lines = reply.options.map { opt ->
                val label = when (opt.temperature) {
                    Temperature.COLD -> "Gelada"
                    Temperature.NATURAL, Temperature.NONE -> "Natural"
                }
                MenuLine(label, "— ${Brl.format(opt.unitPriceCents)}")
            }
            val backLabel = when {
                !reply.hasBack -> null
                reply.backToVariants -> BACK_TO_VARIANTS_LABEL
                else -> BACK_TO_PRODUCTS_LABEL
            }
            joinBlocks(
                numberedEntries(lines, backLabel = backLabel),
                FOOTER_OPTION_WITH_MENU,
            )
        }

        is OrderReply.CartSummary -> {
            val actions = joinBands(
                "1️⃣ *Fechar pedido*",
                changeQuantityOption(reply.cart),
                "3️⃣ *Tirar último item*",
            )
            val categoriesBlock = if (reply.categoriesFrom4.isNotEmpty()) {
                joinBands(
                    "*Mais alguma coisa?* Escolha uma categoria ou escreva o nome do produto:",
                    numberedLines(
                        reply.categoriesFrom4,
                        startIndex = 4,
                        hasMore = reply.hasMore,
                        hasPrevious = reply.hasPrevious,
                    ),
                )
            } else {
                ""
            }
            joinBlocks(actions, categoriesBlock, FOOTER_OPTION_WITH_MENU)
        }

        is OrderReply.CartEmptied -> joinBlocks(
            numberedLines(reply.categories, hasMore = reply.hasMore, hasPrevious = reply.hasPrevious),
            FOOTER_CATEGORY_WITH_MENU,
        )

        is OrderReply.AskQuantity -> if (reply.unitPriceCents != null) {
            "Quantos você quer? Manda só o número.\nPra trocar o item, mande *voltar*.\n0️⃣ Menu principal"
        } else {
            "Manda só o *número* da quantidade (ex.: *2*, *3*, *6*).\nPra deixar como está, mande *voltar*.\n0️⃣ Menu principal"
        }

        OrderReply.QuantityInvalid ->
            "Manda só o *número* (ex.: *2*, *3*, *6*).\nSe mudou de ideia, mande *voltar*.\n0️⃣ Menu principal"

        is OrderReply.QuantityTooHigh ->
            "Manda outra quantidade, ou *voltar*."

        is OrderReply.QuantityAboveStock ->
            "Manda o número, ou *voltar*."

        is OrderReply.MinOrderNotMet -> {
            val actions = joinBands(
                changeQuantityOption(reply.cart),
                "3️⃣ *Tirar último item*",
            )
            val categoriesBlock = if (reply.categoriesFrom4.isNotEmpty()) {
                joinBands(
                    "*Adicione mais um item:*",
                    numberedLines(
                        reply.categoriesFrom4,
                        startIndex = 4,
                        hasMore = reply.hasMore,
                        hasPrevious = reply.hasPrevious,
                    ),
                )
            } else {
                ""
            }
            joinBlocks(actions, categoriesBlock, FOOTER_OPTION_WITH_MENU)
        }

        is OrderReply.RepeatLastOrder -> joinBlocks(
            "1️⃣ *Entregar no mesmo endereço*\n2️⃣ *${otherAddressLabel(reply.offersPickup)}*\n3️⃣ *Alterar itens do pedido*",
            FOOTER_OPTION_WITH_MENU,
        )

        is OrderReply.RepeatNoHistory -> joinBlocks(
            numberedLines(reply.categories, hasMore = reply.hasMore, hasPrevious = reply.hasPrevious),
            FOOTER_CATEGORY_WITH_MENU,
        )

        is OrderReply.AskBottleReturn -> {
            val word = bottleWord(reply.quantity)
            joinBlocks(
                "1️⃣ *Sim, tenho ${reply.quantity} $word para trocar*\n2️⃣ *Não tenho casco* (+ ${Brl.format(reply.totalCents)})",
                FOOTER_OPTION_WITH_MENU,
            )
        }

        is OrderReply.AddressChoice -> joinBlocks(
            "1️⃣ *Entregar neste endereço*\n2️⃣ *Informar outro endereço*" +
                if (reply.offersPickup) "\n3️⃣ *Retirar na loja* (sem taxa)" else "",
            FOOTER_OPTION_WITH_MENU,
        )

        is OrderReply.ChooseNeighborhood -> {
            // "Outro bairro" (taxa para o resto da cidade) é a última opção da lista, no mesmo formato dos demais.
            val lines = reply.neighborhoods.map {
                MenuLine(it.name, if (it.isPickup) "— sem taxa" else "— taxa ${Brl.format(it.deliveryFeeCents)}")
            }
            // No fim da lista de bairros todo número digitado é a escolha de um bairro: o caminho até a loja é "0" e depois "4".
            val footer = when {
                reply.afterLocation -> "Responda com o *número* do bairro.\n0️⃣ Menu principal"
                reply.hasCityOption ->
                    "Responda com o *número* do bairro. Se o seu bairro não estiver na lista, " +
                        "procure *Outro bairro* no fim da lista.\n0️⃣ Menu principal"
                else ->
                    "Responda com o *número* do bairro. Se o seu bairro não estiver na lista, " +
                        "mande *0* e depois *4* para falar com a gente.\n0️⃣ Menu principal"
            }
            joinBlocks(
                numberedEntries(lines, hasMore = reply.hasMore, hasPrevious = reply.hasPrevious),
                footer,
            )
        }

        is OrderReply.AskAddressText -> joinBlocks(
            if (reply.askNeighborhood) {
                "Manda *rua, número, bairro e ponto de referência* (ex.: Rua das Flores, 120, Centro, portão azul)."
            } else {
                "Manda *rua, número e ponto de referência* (ex.: Rua das Flores, 120, portão azul)."
            },
            "Se preferir, pode mandar sua *localização* por aqui.\n0️⃣ Menu principal",
        )

        OrderReply.AddressInvalid ->
            "Manda *rua, número e ponto de referência* na mesma mensagem (ou a sua localização).\n0️⃣ Menu principal"

        OrderReply.LocationReceivedAskComplement ->
            "Agora me manda só o *número da casa/prédio* e um *ponto de referência*.\n0️⃣ Menu principal"

        is OrderReply.LocationNoted -> reply.currentOptions

        is OrderReply.ChoosePayment -> if (reply.pixOnlyNewClient) {
            joinBlocks(
                "1️⃣ *Continuar com Pix*",
                "Responda *1* para continuar ou *0* para o menu principal.",
            )
        } else {
            joinBlocks(
                paymentOptionLines(reply.methods),
                FOOTER_OPTION_WITH_MENU,
            )
        }

        is OrderReply.AskChange -> if (reply.totalCents != null) {
            "O total do pedido é *${Brl.format(reply.totalCents)}*. Digite o valor que vai entregar (ex.: *50*, *100*) ou responda *1* se não precisar de troco.\n0️⃣ Menu principal"
        } else {
            "Digite o valor que vai entregar (ex.: *50*, *100*) ou responda *1* se não precisar de troco.\n0️⃣ Menu principal"
        }

        is OrderReply.ChangeTooLow ->
            "Digite um valor maior (ex.: *${Brl.format(reply.suggestedCents)}*) ou responda *1* para pagar sem troco.\n0️⃣ Menu principal"

        OrderReply.ChangeInvalid ->
            "Manda só o valor (ex.: *50*, *100*) ou responda *1* se não precisar de troco.\n0️⃣ Menu principal"

        is OrderReply.Review ->
            "1️⃣ *Confirmar pedido*\n2️⃣ *Alterar itens*\n3️⃣ *Alterar pagamento*\n" +
                "4️⃣ *${if (reply.isPickup) "Trocar para entrega" else "Alterar endereço"}*\n0️⃣ Menu principal"

        is OrderReply.PriceChangedConfirm -> options(reply.review)
        is OrderReply.StockShortageConfirm -> options(reply.review)
        is OrderReply.OrderConfirmed -> TRACK_HINT
        is OrderReply.StoreClosed ->
            "Quando a gente abrir, é só mandar mensagem aqui que eu anoto seu pedido."

        is OrderReply.AlcoholCutoffMidOrder -> reply.next?.let(::options).orEmpty()
        is OrderReply.OpenOrdersLimit -> OPEN_ORDERS_LIMIT_OPTIONS
        is OrderReply.WithOpenOrderNotice -> options(reply.inner)
        is OrderReply.WithSearchNotice -> options(reply.inner)
        is OrderReply.WithSmallTalk -> options(reply.inner)

        is OrderReply.OrderStatusReply -> statusHint(reply)
        OrderReply.OrderStatusNone -> MAIN_MENU_OPTIONS
        is OrderReply.OrderStatusNoneClosed -> ""
        is OrderReply.MediaNotSupported -> reply.currentOptions
        is OrderReply.MediaPixReceipt -> if (reply.trackByNumber) TRACK_HINT else TRACK_HINT_STATUS
        OrderReply.LgpdConfirm -> joinBlocks(
            "1️⃣ *Sim, apagar meus dados*\n2️⃣ *Cancelar*",
            FOOTER_OPTION,
        )

        is OrderReply.LgpdDeleted -> ""
        is OrderReply.LgpdKept -> ""
        is OrderReply.HandoffHuman -> ""
        is OrderReply.InvalidInput -> reply.currentOptions
        is OrderReply.LoopBreakerHandoff -> ""
    }

    private fun formatCartSummary(reply: OrderReply.CartSummary): String {
        val cartTitle = when (reply.variant) {
            CartVariant.NORMAL -> "*Seu carrinho:*"
            CartVariant.REPEAT_PARTIAL -> "*No seu carrinho agora:*"
            CartVariant.OUT_OF_STOCK_CONFIRM, CartVariant.CUTOFF -> "*Seu carrinho atualizado:*"
        }
        val subtotalCents = Cents.sum(reply.cart.map { it.lineTotalCents })
        val cartBlock = joinBands(
            cartTitle,
            cartLines(reply.cart),
            "*Subtotal:* ${Brl.format(subtotalCents)}",
            minOrderNotice(reply.minOrderCents, reply.minOrderMissingCents),
        )
        val opts = options(reply)
        val header = when (reply.variant) {
            CartVariant.NORMAL, CartVariant.CUTOFF ->
                if (reply.feedback.isNotBlank()) "${prefix("🛒 ")}*${safe(reply.feedback)}*" else ""

            CartVariant.REPEAT_PARTIAL -> joinBands(
                "Alguns itens do seu último pedido não estão disponíveis agora, então tirei:",
                bullets(reply.removedItems),
                if (reply.feedback.isNotBlank()) "*${safe(reply.feedback)}*" else "",
            )

            CartVariant.OUT_OF_STOCK_CONFIRM -> {
                val restLength = cartBlock.length + opts.length + 4
                formatOutOfStockConfirmHeader(reply.removedItems, restLength)
            }
        }
        return joinBlocks(header, cartBlock, opts)
    }

    private fun formatChooseProductOutOfStockHeader(outOfStockItem: String, restLength: Int): String {
        val fallback = "Um item acabou agorinha. Olha o que ainda tem:"
        val cleaned = safe(cleanMenuPart(outOfStockItem)).trim()
        if (cleaned.isEmpty()) return fallback
        val headerPrefix = "*"
        val headerSuffix = "* acabou agorinha. Olha o que ainda tem:"
        val remainingBudget = MAX_OUTBOUND_BODY_LENGTH - OUTBOUND_SUMMARY_MARGIN -
            headerPrefix.length - headerSuffix.length - restLength
        val itemBudget = minOf(MAX_MENU_LINE_LENGTH, remainingBudget)
        if (itemBudget < 2) return fallback
        return "$headerPrefix${truncateWithEllipsis(cleaned, itemBudget)}$headerSuffix"
    }

    private fun formatChooseVariantOutOfStockHeader(
        outOfStockItem: String,
        productName: String,
        restLength: Int,
    ): String {
        val cleanedProduct = safe(cleanMenuPart(productName)).trim()
        val cleanedItem = safe(cleanMenuPart(outOfStockItem)).trim()
        if (cleanedItem.isEmpty() || cleanedProduct.isEmpty()) {
            if (cleanedProduct.isNotEmpty()) {
                val basePrefix = "Um item acabou agorinha. Olha o que ainda tem de *"
                val baseSuffix = "*:"
                val pBudget = minOf(
                    MAX_MENU_LINE_LENGTH,
                    MAX_OUTBOUND_BODY_LENGTH - OUTBOUND_SUMMARY_MARGIN -
                        basePrefix.length - baseSuffix.length - restLength,
                )
                if (pBudget >= 2) {
                    return "$basePrefix${truncateWithEllipsis(cleanedProduct, pBudget)}$baseSuffix"
                }
            }
            return "Um item acabou agorinha. Olha o que ainda tem:"
        }
        val headerPrefix = "*"
        val headerMid = "* acabou agorinha. Olha o que ainda tem de *"
        val headerSuffix = "*:"
        val remainingBudget = MAX_OUTBOUND_BODY_LENGTH - OUTBOUND_SUMMARY_MARGIN -
            headerPrefix.length - headerMid.length - headerSuffix.length - restLength
        val pBudget = minOf(MAX_MENU_LINE_LENGTH, (remainingBudget / 2).coerceAtLeast(0))
        val iBudget = minOf(MAX_MENU_LINE_LENGTH, remainingBudget - minOf(cleanedProduct.length, pBudget))
        if (pBudget < 2 || iBudget < 2) {
            return "Um item acabou agorinha. Olha o que ainda tem:"
        }
        val finalProduct = truncateWithEllipsis(cleanedProduct, pBudget)
        val finalItem = truncateWithEllipsis(cleanedItem, iBudget)
        return "$headerPrefix$finalItem$headerMid$finalProduct$headerSuffix"
    }

    private fun formatCartEmptiedHeader(removedItem: String, restLength: Int): String {
        val fallback = "O item foi removido e seu carrinho ficou vazio."
        val cleaned = safe(cleanMenuPart(removedItem)).trim()
        if (cleaned.isEmpty()) return fallback
        val headerPrefix = "*"
        val headerSuffix = "* foi removido e seu carrinho ficou vazio."
        val remainingBudget = MAX_OUTBOUND_BODY_LENGTH - OUTBOUND_SUMMARY_MARGIN -
            headerPrefix.length - headerSuffix.length - restLength
        val itemsBudget = minOf(MAX_INLINE_SUMMARY_LENGTH, remainingBudget)
        if (itemsBudget < 20) return fallback
        val parts = cleaned.split(", ")
            .map { truncateWithEllipsis(it.trim(), MAX_MENU_LINE_LENGTH) }
            .filter { it.isNotBlank() }
        if (parts.isEmpty()) return fallback
        val summary = when {
            parts.size == 1 -> truncateWithEllipsis(parts[0], itemsBudget)
            cleaned.length <= itemsBudget -> cleaned
            else -> summarizeInline(parts, maxChars = itemsBudget, useAndForLast = true)
        }
        return "$headerPrefix$summary$headerSuffix"
    }

    private fun formatOutOfStockConfirmHeader(removedItems: List<String>, restLength: Int): String {
        val fallback = if (removedItems.size == 1) {
            "${prefix("⚠️ ")}Um item ficou em falta e saiu do seu carrinho."
        } else {
            "${prefix("⚠️ ")}Alguns itens ficaram em falta e saíram do seu carrinho."
        }
        val cleaned = removedItems
            .map { truncateWithEllipsis(safe(cleanMenuPart(it)).trim(), MAX_MENU_LINE_LENGTH) }
            .filter { it.isNotBlank() }
        if (cleaned.isEmpty()) return fallback
        val headerPrefix = "${prefix("⚠️ ")}*"
        val headerSuffix = "* ficou em falta e saiu do seu carrinho."
        val remainingBudget = MAX_OUTBOUND_BODY_LENGTH - OUTBOUND_SUMMARY_MARGIN -
            headerPrefix.length - headerSuffix.length - restLength
        val itemsBudget = minOf(MAX_INLINE_SUMMARY_LENGTH, remainingBudget)
        if (itemsBudget < 20) return fallback
        val summary = summarizeInline(cleaned, maxChars = itemsBudget, useAndForLast = true)
        return "$headerPrefix$summary$headerSuffix"
    }

    private fun formatMinOrderNotMet(reply: OrderReply.MinOrderNotMet): String {
        val min = Brl.format(reply.minOrderCents)
        val missing = Brl.format(reply.missingCents)
        val header = if (withEmojis) {
            "⚠️ O pedido mínimo para entrega é *$min*. Faltam *$missing* para fechar."
        } else {
            "*Pedido mínimo para entrega: $min.* Faltam *$missing* para fechar."
        }
        val subtotalCents = Cents.sum(reply.cart.map { it.lineTotalCents })
        val cartBlock = joinBands(
            "*Seu carrinho:*",
            cartLines(reply.cart),
            "*Subtotal:* ${Brl.format(subtotalCents)}",
        )
        return joinBlocks(header, cartBlock, options(reply))
    }

    private fun reviewBody(reply: OrderReply.Review): String {
        val itemsBlock = joinBands(
            cartLines(reply.cart),
            "*Subtotal:* ${Brl.format(reply.subtotalCents)}",
            bottleLine(reply.bottle, reply.isPickup),
            if (reply.isPickup) {
                "*Retirada na loja:* sem taxa"
            } else {
                "*Entrega (${safe(reply.neighborhood)}):* ${Brl.format(reply.deliveryFeeCents)}"
            },
            "*Total:* ${Brl.format(reply.totalCents)}",
        )
        val detailsBlock = joinBands(
            if (reply.isPickup) "" else "*Endereço:* ${reply.addressDisplay}",
            "*Pagamento:* ${paymentDisplayReview(reply.paymentMethod)}",
            changeLine(reply.paymentMethod, reply.cashChangeForCents, reply.totalCents, reply.isPickup),
            // A previsão da loja é de ENTREGA: para quem vem buscar ela prometeria um horário que ninguém calculou.
            if (reply.isPickup) "" else "*Previsão:* ${reply.eta}",
            alcoholNotice(reply.containsAlcohol, reply.isPickup),
        )
        return joinBlocks(itemsBlock, detailsBlock, options(reply))
    }

    private fun formatOrderConfirmed(reply: OrderReply.OrderConfirmed): String {
        val header = "${prefix("✅ ")}*Pedido #${reply.orderNumber} recebido, ${safe(reply.name)}!*"
        val summary = joinBands(
            cartLines(reply.cart),
            "*Total:* ${Brl.format(reply.totalCents)} (${paymentDisplayFinal(reply.paymentMethod)})",
            changeLine(reply.paymentMethod, reply.cashChangeForCents, reply.totalCents, reply.isPickup),
            bottleLine(reply.bottle, reply.isPickup),
            if (reply.isPickup) "*$PICKUP_ADDRESS*" else "*Endereço:* ${reply.addressDisplay}",
            if (reply.isPickup) "" else "*Previsão de entrega:* ${reply.eta}",
        )
        val pixBlock = if (reply.paymentMethod == PaymentMethod.PIX && !reply.pixKey.isNullOrBlank()) {
            val cleanKey = reply.pixKey.trim()
            val formattedKey = if ("```" !in cleanKey) "```$cleanKey```" else cleanKey
            val holderSuffix = reply.pixHolder?.let { safe(it).trim() }?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
            "${prefix("💸 ")}*Chave Pix:*$holderSuffix\n$formattedKey\nEnvie o comprovante aqui na conversa. A loja confere no banco antes de liberar ${if (reply.isPickup) "a retirada" else "a entrega"}."
        } else {
            ""
        }
        val footer = "PEDIDO — NÃO É DOCUMENTO FISCAL.\n$TRACK_HINT"
        return joinBlocks(header, summary, pixBlock, alcoholNotice(reply.containsAlcohol, reply.isPickup), footer)
    }

    private fun formatAlcoholCutoffMidOrder(reply: OrderReply.AlcoholCutoffMidOrder): String {
        val header = joinBands(
            "A venda de bebidas alcoólicas encerrou às *${safe(reply.cutoff)}*, então estes itens foram retirados do seu carrinho:",
            bullets(reply.removed),
        )
        val nextBody = when (val next = reply.next) {
            null -> "Atendimento de bebidas encerrado por hoje."
            is OrderReply.ChooseCategory -> joinBlocks(
                "No momento não há outros itens no carrinho. Se quiser ver itens sem álcool, escolha uma categoria abaixo:",
                options(next),
            )

            else -> format(next)
        }
        return joinBlocks(header, nextBody)
    }

    private fun formatOrderStatus(reply: OrderReply.OrderStatusReply): String {
        val hint = statusHint(reply)
        val primary = OrderStatusLine(
            orderNumber = reply.orderNumber,
            status = reply.status,
            paymentMethod = reply.paymentMethod,
            totalCents = reply.totalCents,
            eta = reply.eta,
            deliveredAt = reply.deliveredAt,
            isPickup = reply.isPickup,
        )
        if (reply.others.isEmpty()) {
            val (label, detail) = statusLabelAndDetail(primary, reply.menuShortcuts)
            val totalBlock = joinBands(
                "*Total:* ${Brl.format(primary.totalCents)} (${paymentDisplayFinal(primary.paymentMethod)})",
                hint,
            )
            return joinBlocks(
                "${prefix("📦 ")}*Pedido #${primary.orderNumber}* — *$label*",
                detail,
                totalBlock,
            )
        }
        val all = listOf(primary) + reply.others
        val header = "Você tem *${all.size + reply.hiddenCount} pedidos* em andamento:"
        val blocks = all.map { formatStatusBlock(it, reply.menuShortcuts) }
        if (reply.hiddenCount > 0) {
            // "4" só fala com a loja onde a conversa fica no menu principal; num passo de lista o número é escolha de item,
            // então o caminho é "0" (volta ao menu principal) e depois "4" — mas só onde o "0" abre o menu (`menuHint`).
            // Com a loja fechada ou no cadastro ele não abre: o texto não promete esse caminho.
            val help = when {
                reply.menuShortcuts -> " (responda *4*)"
                reply.menuHint -> " (mande *0* e depois *4*)"
                else -> ""
            }
            val more = "e mais ${reply.hiddenCount} em andamento — para ver os outros, fale com a loja$help."
            return joinBlocks(header, *blocks.toTypedArray(), more, hint)
        }
        return joinBlocks(header, *blocks.toTypedArray(), hint)
    }

    private fun formatStatusBlock(line: OrderStatusLine, menuShortcuts: Boolean): String {
        val (label, detail) = statusLabelAndDetail(line, menuShortcuts)
        return joinBands(
            "${prefix("📦 ")}*Pedido #${line.orderNumber}* — *$label*",
            detail,
            "*Total:* ${Brl.format(line.totalCents)} (${paymentDisplayFinal(line.paymentMethod)})",
        )
    }

    private fun statusHint(reply: OrderReply.OrderStatusReply): String = when {
        reply.resumeHint && reply.menuHint -> RESUME_HINT
        reply.resumeHint -> RESUME_HINT_NO_MENU
        reply.menuHint -> STATUS_BACK_HINT
        else -> ""
    }

    private fun statusLabelAndDetail(line: OrderStatusLine, menuShortcuts: Boolean): Pair<String, String> = when (line.status) {
        OrderStatus.NEW -> {
            val detail = if (line.paymentMethod == PaymentMethod.PIX) {
                "Seu pedido chegou na loja e aguarda confirmação. A loja confere o Pix no banco antes de liberar."
            } else {
                "Seu pedido chegou na loja e aguarda confirmação."
            }
            "Recebido" to detail
        }

        OrderStatus.ACCEPTED ->
            "Em preparo" to if (line.isPickup) {
                "Pedido aceito! Estamos separando seus itens."
            } else {
                "Pedido aceito! Estamos separando seus itens. Previsão: ${line.eta}."
            }

        OrderStatus.OUT_FOR_DELIVERY -> if (line.isPickup) {
            "Pronto para retirada" to "Seu pedido está pronto! Pode vir buscar na loja."
        } else {
            "Saiu para entrega" to "Seu pedido já está a caminho!"
        }

        OrderStatus.DELIVERED -> {
            val detail = if (!line.deliveredAt.isNullOrBlank()) {
                "Pedido entregue às ${line.deliveredAt}."
            } else {
                "Pedido entregue."
            }
            "Entregue" to detail
        }

        OrderStatus.CANCELLED -> {
            // "4" só fala com a loja onde a conversa fica no menu principal; num passo de lista o número é escolha de item,
            // então o caminho é "0" (volta ao menu principal) e depois "4".
            val help = if (menuShortcuts) "responda *4* para falar com a loja" else "mande *0* e depois *4* para falar com a loja"
            "Cancelado" to "Este pedido foi cancelado. Se precisar de ajuda, $help."
        }
    }

    /** Aviso de loja fechada com o horário de funcionamento; o mesmo texto de [OrderReply.StoreClosed]. */
    private fun storeClosedNotice(openingHours: String): String {
        val hoursBlock = if (openingHours.isNotBlank()) "*Horário de funcionamento:* $openingHours" else ""
        return joinBlocks(
            "${prefix("🕒 ")}*Agora estamos fechados.*",
            hoursBlock,
            "Quando a gente abrir, é só mandar mensagem aqui que eu anoto seu pedido.",
        )
    }

    private fun prefix(emoji: String): String = if (withEmojis) emoji else ""

    private fun suffix(emoji: String): String = if (withEmojis) emoji else ""

    private fun safe(s: String): String = s.replace("*", "").replace("_", "").replace("~", "")

    private fun productVariantHeader(productName: String, variantLabel: String): String {
        val cleanProduct = safe(productName)
        val cleanVariant = safe(variantLabel)
        return if (cleanVariant.isBlank()) "*$cleanProduct*" else "*$cleanProduct · $cleanVariant*"
    }

    private data class MenuLine(val label: String, val detail: String = "")

    private fun cleanMenuPart(value: String): String = MENU_LINE_BREAKS.replace(value, " ")

    private fun formatMenuEntry(label: String, detail: String, maxLength: Int): String {
        val cleanLabel = cleanMenuPart(label)
        val cleanDetail = cleanMenuPart(detail)
        if (cleanDetail.isBlank()) return truncateWithEllipsis(cleanLabel, maxLength)
        val suffix = " $cleanDetail"
        val labelBudget = maxLength - suffix.length
        return if (labelBudget >= 2) {
            "${truncateWithEllipsis(cleanLabel, labelBudget)}$suffix"
        } else {
            truncateWithEllipsis("$cleanLabel$suffix", maxLength)
        }
    }

    private fun offerMenuLine(offer: OfferLine): MenuLine {
        val deposit = if (offer.hasReturnableDeposit) " (casco)" else ""
        val price = if (offer.fromPrice) {
            "a partir de ${Brl.format(offer.unitPriceCents)}"
        } else {
            Brl.format(offer.unitPriceCents)
        }
        // A temperatura vai com o preço, na parte que nunca é cortada: nome comprido não pode esconder a escolha.
        val temperature = when (offer.temperature) {
            Temperature.COLD -> "· gelada "
            Temperature.NATURAL -> "· natural "
            Temperature.NONE, null -> ""
        }
        return MenuLine(offer.label, "$temperature— $price$deposit")
    }

    private fun cartLines(cart: List<CartLine>): String = cart.joinToString("\n") { line ->
        val prefix = "• ${line.quantity}x "
        val available = (MAX_MENU_LINE_LENGTH - prefix.length).coerceAtLeast(1)
        "$prefix${formatMenuEntry(line.label, "— ${Brl.format(line.lineTotalCents)}", available)}"
    }

    private fun changeQuantityOption(cart: List<CartLine>): String {
        val shortName = cleanMenuPart(cart.lastOrNull()?.productName.orEmpty())
        if (shortName.isEmpty()) return "2️⃣ *Mudar quantidade*"
        val prefix = "2️⃣ *Mudar quantidade* ("
        val suffix = ")"
        val available = (MAX_MENU_LINE_LENGTH - prefix.length - suffix.length).coerceAtLeast(1)
        return "$prefix${truncateWithEllipsis(shortName, available)}$suffix"
    }

    private fun minOrderNotice(minOrderCents: Long, missingCents: Long): String =
        if (missingCents > 0L && minOrderCents > 0L) {
            "Pedido mínimo: ${Brl.format(minOrderCents)} (faltam ${Brl.format(missingCents)})."
        } else {
            ""
        }

    private fun otherAddressLabel(offersPickup: Boolean): String =
        if (offersPickup) "Outro endereço ou retirar na loja" else "Informar outro endereço"

    private fun bottleLine(bottle: BottleLine?, isPickup: Boolean): String = when (bottle) {
        null -> ""
        is BottleLine.Exchange ->
            "*Casco:* trocar ${bottle.quantity} ${bottleWord(bottle.quantity)} na ${if (isPickup) "retirada" else "entrega"}"
        is BottleLine.Charge -> "*Casco (${bottle.quantity}):* ${Brl.format(bottle.totalCents)}"
    }

    private fun changeLine(method: PaymentMethod, changeForCents: Long?, totalCents: Long, isPickup: Boolean): String {
        if (method != PaymentMethod.CASH || changeForCents == null) return ""
        val changeDueCents = changeForCents - totalCents
        return if (changeDueCents > 0L) {
            "*Troco para:* ${Brl.format(changeForCents)} (${if (isPickup) "troco de" else "levar"} ${Brl.format(changeDueCents)})"
        } else {
            "*Troco para:* ${Brl.format(changeForCents)}"
        }
    }

    private fun alcoholNotice(containsAlcohol: Boolean, isPickup: Boolean): String = if (containsAlcohol) {
        "${prefix("⚠️ ")}Pedido com bebida alcoólica: o documento com foto será conferido na ${if (isPickup) "retirada" else "entrega"}."
    } else {
        ""
    }

    private fun paymentDisplayReview(method: PaymentMethod): String = when (method) {
        PaymentMethod.PIX -> "Pix (a chave vai na confirmação)"
        PaymentMethod.CARD -> "Cartão na maquininha"
        PaymentMethod.CASH -> "Dinheiro"
    }

    private fun paymentDisplayFinal(method: PaymentMethod): String = when (method) {
        PaymentMethod.PIX -> "Pix"
        PaymentMethod.CARD -> "Cartão na maquininha"
        PaymentMethod.CASH -> "Dinheiro"
    }

    private fun paymentOptionLines(methods: List<PaymentMethod>): String {
        val labels = buildList {
            for (method in methods.distinct()) {
                when (method) {
                    PaymentMethod.PIX -> add("*Pix*")
                    PaymentMethod.CARD -> add("*Cartão na maquininha* (débito ou crédito)")
                    PaymentMethod.CASH -> {
                        add("*Dinheiro* (sem troco)")
                        add("*Dinheiro* (preciso de troco)")
                    }
                }
            }
        }
        return numberedLines(labels)
    }

    private fun numberedEntries(
        items: List<MenuLine>,
        startIndex: Int = 1,
        hasMore: Boolean = false,
        hasPrevious: Boolean = false,
        backLabel: String? = null,
    ): String {
        val optionLines = items.mapIndexed { i, item ->
            val prefix = "${MenuCopy.numberPrefix(startIndex + i)} "
            val available = (MAX_MENU_LINE_LENGTH - prefix.length).coerceAtLeast(1)
            "$prefix${formatMenuEntry(item.label, item.detail, available)}"
        }.joinToString("\n")
        val nav = buildList {
            var nextNum = startIndex + items.size
            if (hasMore) add("${MenuCopy.numberPrefix(nextNum++)} ${MenuCopy.MORE_OPTIONS_LABEL}")
            if (hasPrevious) add("${MenuCopy.numberPrefix(nextNum++)} ${MenuCopy.PREVIOUS_OPTIONS_LABEL}")
            if (!backLabel.isNullOrBlank()) add("${MenuCopy.numberPrefix(nextNum)} ${prefix("⬅️ ")}$backLabel")
        }.joinToString("\n")
        return joinBlocks(optionLines, nav)
    }

    private fun numberedLines(
        items: List<String>,
        startIndex: Int = 1,
        hasMore: Boolean = false,
        hasPrevious: Boolean = false,
    ): String = numberedEntries(
        items = items.map { MenuLine(it) },
        startIndex = startIndex,
        hasMore = hasMore,
        hasPrevious = hasPrevious,
    )

    private fun bullets(items: List<String>): String = items.joinToString("\n") { item ->
        val prefix = "• "
        val available = (MAX_MENU_LINE_LENGTH - prefix.length).coerceAtLeast(1)
        "$prefix${formatMenuEntry(item, "", available)}"
    }

    private fun joinInline(items: List<String>): String = when (items.size) {
        0 -> ""
        1 -> items[0]
        2 -> "${items[0]} e ${items[1]}"
        else -> "${items.dropLast(1).joinToString(", ")} e ${items.last()}"
    }

    /**
     * Formata uma lista em linha respeitando [maxChars]; quando excede, resume os excedentes
     * como `" e mais N item/itens"` sem partir pares substitutos UTF-16.
     */
    private fun summarizeInline(items: List<String>, maxChars: Int, useAndForLast: Boolean): String {
        if (items.isEmpty() || maxChars <= 0) return ""
        if (items.size == 1) return truncateWithEllipsis(items[0], maxChars)
        val full = if (useAndForLast) joinInline(items) else items.joinToString(", ")
        if (full.length <= maxChars) return full
        for (count in (items.size - 1) downTo 1) {
            val remaining = items.size - count
            val suffix = if (remaining == 1) " e mais 1 item" else " e mais $remaining itens"
            val candidate = items.take(count).joinToString(", ") + suffix
            if (candidate.length <= maxChars) return candidate
        }
        val remaining = items.size - 1
        val suffix = if (remaining == 1) " e mais 1 item" else " e mais $remaining itens"
        val firstBudget = maxChars - suffix.length
        return if (firstBudget >= 2) {
            "${truncateWithEllipsis(items[0], firstBudget)}$suffix"
        } else {
            truncateWithEllipsis("${items.size} itens", maxChars)
        }
    }

    private fun smallTalkText(kind: SmallTalkKind): String = when (kind) {
        SmallTalkKind.GREETING -> "*Oi!* Estou por aqui.${suffix(" 🍻")}"
        SmallTalkKind.THANKS -> "Por nada!${suffix(" 🍻")}"
        SmallTalkKind.GOODBYE -> "Até mais!${suffix(" 🍻")}"
    }

    private fun searchNoticeText(notice: SearchNotice): String = when (notice) {
        is SearchNotice.Confirm ->
            if (notice.exact) "Achei: *${safe(notice.product)}*. É esse?" else "Você quis dizer *${safe(notice.product)}*?"
        SearchNotice.Several -> "Temos mais de um. Qual você quer?"
        SearchNotice.Maybe -> "Não entendi bem. É uma dessas opções?"
        SearchNotice.NotFound -> "Não achei esse produto por aqui."
        is SearchNotice.OutOfStock ->
            notice.name?.let { "Estamos sem *${safe(it)}* agora." } ?: "Esses produtos estão em falta agora."
        SearchNotice.AlcoholForMinor -> "Esse produto é só para maiores de 18 anos."
        SearchNotice.AlcoholOutOfHours -> "A gente não vende bebida alcoólica neste horário."
    }

    private fun bottleWord(quantity: Int): String = if (quantity == 1) "casco" else "cascos"

    companion object {
        /** Depois do pedido confirmado a conversa fica onde "3" vale como status (ver `menuNumberShortcutsActive`). */
        private const val TRACK_HINT = "Para acompanhar, responda *3*."
        private const val TRACK_HINT_STATUS = "Para acompanhar, escreva *STATUS*."
        /** Opções que valem no menu principal, onde a conversa fica depois do aviso de pedido em andamento. */
        private const val OPEN_ORDERS_LIMIT_OPTIONS = "3️⃣ Ver meu pedido\n4️⃣ Falar com a loja\n0️⃣ Menu principal"
        private const val NO_ITEMS_HELP = "Se precisar de ajuda, responda *4* para falar com a loja."
        private const val BACK_TO_CATEGORIES_LABEL = "Voltar às categorias"
        private const val BACK_TO_PRODUCTS_LABEL = "Ver outros produtos"
        private const val BACK_TO_VARIANTS_LABEL = "Voltar às embalagens"
        private const val FOOTER_OPTION = "Responda com o *número* da opção."
        private const val FOOTER_OPTION_WITH_MENU = "Responda com o *número* da opção.\n0️⃣ Menu principal"
        private const val FOOTER_CATEGORY_WITH_MENU = "Responda com o *número* da categoria.\nOu só escreva o nome do produto.\n0️⃣ Menu principal"
        private const val FOOTER_ITEM_WITH_MENU = "Responda com o *número* do item.\n0️⃣ Menu principal"
        private const val MAIN_MENU_OPTIONS =
            "1️⃣ *Ver produtos*\n2️⃣ *Repetir último pedido*\n3️⃣ *Meu pedido* (status)\n4️⃣ *Falar com a loja*\n\n" +
                "Responda com o *número* da opção.\nOu só escreva o produto que você quer, que a gente verifica."
        private const val RESUME_HINT =
            "Seu carrinho continua salvo: responda com o *número* da opção para continuar ou *0* para o menu."
        private const val RESUME_HINT_NO_MENU =
            "Seu carrinho continua salvo."
        private const val STATUS_BACK_HINT =
            "Para voltar ao menu, responda *0*."

        /**
         * Formata turnos semanais de funcionamento para [OrderReply.StoreClosed].
         * Retorna vazio sem turnos; resume todos os 7 dias iguais como
         * `todos os dias, das HH:mm às HH:mm`; caso contrário lista cada turno em ordem ISO.
         */
        fun formatOpeningHours(hours: List<StoreHours>): String {
            if (hours.isEmpty()) return ""
            val normalized = hours
                .map { Triple(it.dayOfWeek, it.openMinute, it.closeMinute) }
                .distinct()
                .sortedWith(compareBy<Triple<Int, Int, Int>>({ it.first }, { it.second }, { it.third }))
            val byDay = normalized.groupBy { it.first }
            if (byDay.size == 7 && byDay.values.all { it.size == 1 }) {
                val shifts = normalized.map { it.second to it.third }.distinct()
                if (shifts.size == 1) {
                    val (open, close) = shifts.first()
                    return "todos os dias, das ${formatClockMinute(open)} às ${formatClockMinute(close)}"
                }
            }
            return normalized.joinToString(" · ") { (day, open, close) ->
                "${dayAbbrev(day)} ${formatClockMinute(open)}–${formatClockMinute(close)}"
            }
        }

        /** Formata um minuto do dia (`0..1439`) como `HH:mm`. */
        fun formatClockMinute(minute: Int): String {
            val clamped = minute.coerceIn(0, 1439)
            val hour = clamped / 60
            val min = clamped % 60
            return "${hour.toString().padStart(2, '0')}:${min.toString().padStart(2, '0')}"
        }

        private fun dayAbbrev(dayOfWeek: Int): String = when (dayOfWeek) {
            1 -> "seg"
            2 -> "ter"
            3 -> "qua"
            4 -> "qui"
            5 -> "sex"
            6 -> "sáb"
            7 -> "dom"
            else -> dayOfWeek.toString()
        }
    }
}
