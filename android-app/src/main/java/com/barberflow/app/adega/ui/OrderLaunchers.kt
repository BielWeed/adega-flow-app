package com.barberflow.app.adega.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import com.barberflow.app.adega.domain.OrderWithItems
import com.barberflow.app.conversation.ConversationStyles
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.messaging.ManualNotifyEcho
import com.barberflow.app.messaging.WHATSAPP_BUSINESS_PACKAGE
import com.barberflow.app.messaging.isWhatsAppBusinessInstalled
import com.barberflow.app.ui.FeedbackNotice
import com.barberflow.app.ui.finishDespiteRotation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val ECHO_RECORD_FAILED_WARNING =
    "Não deu para avisar o robô: ele vai pausar esta conversa quando você mandar."
internal const val WHATSAPP_BUSINESS_MISSING_MESSAGE =
    "WhatsApp Business não encontrado neste celular."
internal const val WHATSAPP_OPEN_BLOCKED_MESSAGE =
    "Não foi possível abrir o WhatsApp Business neste celular."
internal const val COURIER_SHARE_FAILED_MESSAGE =
    "Não foi possível abrir o compartilhamento neste celular."

private enum class LaunchResult {
    OPENED,
    NOT_FOUND,
    BLOCKED,
}

internal enum class NotifyOutcome {
    OPENED_CHAT,
    OPENED_SHARE,
    WHATSAPP_MISSING,
}

internal data class NotifyCustomerResult(
    val outcome: NotifyOutcome,
    val echoRecordFailed: Boolean,
)

/**
 * Lê o estilo configurado para a adega (`conversation_preferences.stylePresetId`) para decidir
 * se as mensagens manuais de pedido levam emojis decorativos. Padrão sem linha gravada: com emojis.
 */
internal suspend fun readOrderMessagesUseEmojis(db: AppDatabase): Boolean {
    val prefs = db.dao().conversationPreferences()
    return prefs?.let { ConversationStyles.usesDecorativeEmojis(it.stylePresetId) } ?: true
}

/**
 * Grava o eco `MANUAL_NOTIFY` (quando há conversa vinculada) com o MESMO texto pré-preenchido e
 * abre o WhatsApp Business (`com.whatsapp.w4b`) em conversa direta (`wa.me`) ou compartilhamento.
 */
internal suspend fun notifyCustomer(
    context: Context,
    db: AppDatabase,
    order: OrderWithItems,
    withEmojis: Boolean,
): NotifyOutcome = notifyCustomerDetailed(context, db, order, withEmojis).outcome

internal suspend fun notifyCustomerDetailed(
    context: Context,
    db: AppDatabase,
    order: OrderWithItems,
    withEmojis: Boolean,
): NotifyCustomerResult {
    val text = OrderMessages.customerDispatchText(order, withEmojis = withEmojis)
    var echoRecordFailed = false
    // Cliente que pediu APAGAR (ou que não existe mais): nada de texto dele guardado nem número usado.
    // O aviso vai pelo compartilhar comum; o pedido em andamento ainda tem a conversa, mas o eco ficaria para sempre.
    val erased = isClientErased(db, order.order.clientId)
    val conversationId = order.order.conversationId.takeUnless { erased }
    val binding = readConversationBinding(db, conversationId)
    val ownedConversationId = conversationId?.takeIf {
        order.order.clientId != null && binding?.clientId == order.order.clientId
    }
    if (ownedConversationId != null && isWhatsAppBusinessInstalled(context)) {
        try {
            finishDespiteRotation { ManualNotifyEcho.record(db, ownedConversationId, text) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            echoRecordFailed = true
        }
    }

    // A conversa em que o pedido foi feito vale mais que o cadastro: quem tem dois números receberia o aviso no outro.
    val digits = if (erased) {
        null
    } else {
        conversationDigits(binding, order.order.clientId) ?: OrderMessages.waMeDigits(order.order.customerPhoneSnapshot)
    }
    val outcome = withContext(Dispatchers.Main.immediate) {
        openWhatsAppBusiness(context, digits, text)
    }
    return NotifyCustomerResult(
        outcome = outcome,
        echoRecordFailed = echoRecordFailed,
    )
}

private suspend fun readConversationBinding(db: AppDatabase, conversationId: String?): MessagingBindingEntity? {
    if (conversationId == null) return null
    return try {
        db.dao().messagingBinding(conversationId)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null // sem conseguir ler, não grava eco em conversa desconhecida e vale o telefone gravado no pedido
    }
}

private fun conversationDigits(
    binding: MessagingBindingEntity?,
    expectedClientId: String?,
): String? {
    if (expectedClientId == null || binding == null || binding.clientId != expectedClientId) return null
    val detected = binding.detectedPhone ?: return null
    // O número da conversa é guardado só em dígitos, já com o país: sem o "+", um dos EUA ganharia 55 na frente.
    return OrderMessages.waMeDigits("+" + detected.trimStart('+'))
}

private suspend fun isClientErased(db: AppDatabase, clientId: String?): Boolean {
    if (clientId == null) return true
    val client = try {
        db.dao().client(clientId)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null // sem conseguir ler, o caminho seguro é não guardar texto nem usar o número
    } ?: return true
    return client.anonymizedAt != null
}

/** Abre o seletor de compartilhamento do Android com o texto pronto para o entregador (sem pacote fixo). */
internal fun shareWithCourier(context: Context, text: String) {
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    val chooser = Intent.createChooser(sendIntent, "Mandar ao entregador")
    if (startActivitySafely(context, chooser) != LaunchResult.OPENED) {
        throw FeedbackNotice(COURIER_SHARE_FAILED_MESSAGE)
    }
}

private fun openWhatsAppBusiness(
    context: Context,
    digits: String?,
    text: String,
): NotifyOutcome {
    var blockedBySecurity = false
    if (digits != null) {
        val chatIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://wa.me/$digits?text=${Uri.encode(text)}"),
        ).apply {
            setPackage(WHATSAPP_BUSINESS_PACKAGE)
        }
        when (startActivitySafely(context, chatIntent)) {
            LaunchResult.OPENED -> return NotifyOutcome.OPENED_CHAT
            LaunchResult.BLOCKED -> blockedBySecurity = true
            LaunchResult.NOT_FOUND -> Unit
        }
    }

    val shareIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
        setPackage(WHATSAPP_BUSINESS_PACKAGE)
    }
    return when (startActivitySafely(context, shareIntent)) {
        LaunchResult.OPENED -> NotifyOutcome.OPENED_SHARE
        LaunchResult.BLOCKED -> throw FeedbackNotice(WHATSAPP_OPEN_BLOCKED_MESSAGE)
        LaunchResult.NOT_FOUND -> {
            if (blockedBySecurity) throw FeedbackNotice(WHATSAPP_OPEN_BLOCKED_MESSAGE)
            NotifyOutcome.WHATSAPP_MISSING
        }
    }
}

private fun startActivitySafely(context: Context, intent: Intent): LaunchResult {
    if (context.findActivity() == null) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return try {
        context.startActivity(intent)
        LaunchResult.OPENED
    } catch (_: ActivityNotFoundException) {
        LaunchResult.NOT_FOUND
    } catch (_: SecurityException) {
        LaunchResult.BLOCKED
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
