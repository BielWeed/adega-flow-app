package com.barberflow.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.barberflow.app.conversation.ConversationStyles
import com.barberflow.app.conversation.PresetPreview
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ConversationMetricsEntity
import com.barberflow.app.data.ConversationPreferencesEntity
import com.barberflow.app.data.LocalConversationSettings
import com.barberflow.app.instalacao.GuiaCardFutureBackground
import com.barberflow.app.instalacao.GuiaPrimaryStepButton
import com.barberflow.app.instalacao.InstalacaoCard
import com.barberflow.app.mensagens.ExemploConversaDialog
import com.barberflow.app.mensagens.MensagensExpandableCard
import com.barberflow.app.mensagens.MensagensRadioCard
import com.barberflow.app.mensagens.MensagensSecondaryButton
import com.barberflow.app.mensagens.MensagensStatusBanner
import com.barberflow.app.mensagens.PREVIEW_STAGES
import com.barberflow.app.mensagens.WhatsAppPreviewBubble
import com.barberflow.app.mensagens.hasAnyLegacyPreferences
import com.barberflow.app.mensagens.presetSelectionFor
import com.barberflow.app.mensagens.responseModeOptions
import com.barberflow.app.mensagens.stylePresetOptions
import com.barberflow.app.ui.theme.BarberColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** The host supplies scrolling. Changes remain local and never enable messaging. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsPanel(db: AppDatabase) {
    val settings = remember(db) { LocalConversationSettings(db) }
    val scope = rememberCoroutineScope()
    val styleOptions = remember { stylePresetOptions() }
    val modeOptions = remember { responseModeOptions() }

    var preferences by remember(db) { mutableStateOf(ConversationPreferencesEntity()) }
    var metrics by remember(db) { mutableStateOf(emptyList<ConversationMetricsEntity>()) }
    var savedTemplates by remember(db) { mutableStateOf(emptyMap<String, String>()) }
    var loading by remember(db) { mutableStateOf(true) }
    var readError by remember(db) { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }
    var feedbackIsError by remember { mutableStateOf(false) }

    var presetTouched by remember(db) { mutableStateOf(false) }
    var menusOnly by remember(db) { mutableStateOf(false) }
    var stylePresetId by remember(db) { mutableStateOf(ConversationStyles.PADRAO) }
    var styleEmojis by remember(db) { mutableStateOf(true) }
    var styleFormal by remember(db) { mutableStateOf(false) }
    var styleConcise by remember(db) { mutableStateOf(false) }
    var customDetailsOpen by rememberSaveable { mutableStateOf(false) }
    var exampleDialogOpen by rememberSaveable { mutableStateOf(false) }
    var selectedPreviewStage by rememberSaveable { mutableIntStateOf(0) }

    var moreOptionsOpen by rememberSaveable { mutableStateOf(false) }
    var timeout by remember { mutableStateOf("30") }
    var confirmRevoke by remember { mutableStateOf(false) }

    LaunchedEffect(db, refresh) {
        loading = true
        readError = false
        try {
            combine(
                db.dao().conversationPreferencesFlow(),
                db.dao().conversationMetricsFlow(),
            ) { configuration, counters ->
                (configuration ?: ConversationPreferencesEntity()) to counters
            }.collect { (configuration, counters) ->
                preferences = configuration
                metrics = counters
                if (!presetTouched) {
                    menusOnly = configuration.menusOnly
                    stylePresetId = configuration.stylePresetId
                    styleEmojis = configuration.styleEmojis
                    styleFormal = configuration.styleFormal
                    styleConcise = configuration.styleConcise
                    if (configuration.stylePresetId == ConversationStyles.PERSONALIZADO) {
                        customDetailsOpen = true
                    }
                }
                loading = false
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            readError = true
            loading = false
        }
    }

    LaunchedEffect(db, refresh) {
        try {
            db.templates().observe().collect { rows ->
                savedTemplates = rows.associate { it.key to it.body }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // O painel de mensagens exibe seu próprio estado de erro caso a leitura falhe.
        }
    }

    LaunchedEffect(preferences.timeoutMinutes) {
        timeout = preferences.timeoutMinutes.toString()
    }

    fun execute(success: String, onSuccess: () -> Unit = {}, action: suspend () -> Unit) {
        scope.launch {
            busy = true
            try {
                action()
                onSuccess()
                feedback = success
                feedbackIsError = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IllegalArgumentException) {
                feedback = "Escolha um tempo entre 1 e 120 minutos. Os valores anteriores foram mantidos."
                feedbackIsError = true
            } catch (_: Exception) {
                feedback = "Não foi possível salvar agora. Tente novamente."
                feedbackIsError = true
            } finally {
                busy = false
            }
        }
    }

    val timeoutValid = timeout.toIntOrNull() in 1..120
    val canEdit = !loading && !readError && !busy
    val previewBubbles = remember(menusOnly, stylePresetId, styleEmojis, styleFormal, styleConcise, savedTemplates) {
        PresetPreview.bubbles(
            menusOnly = menusOnly,
            stylePresetId = stylePresetId,
            emojis = styleEmojis,
            formal = styleFormal,
            concise = styleConcise,
            saved = savedTemplates,
        )
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = "Escolha como o robô fala com seus clientes. Você pode mudar qualquer mensagem.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (loading) {
            InstalacaoCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Carregando mensagens…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        } else if (busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }

        if (readError) {
            InstalacaoCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Não foi possível carregar as opções das mensagens.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    MensagensSecondaryButton(
                        label = "Tentar novamente",
                        enabled = true,
                        onClick = { refresh++ },
                    )
                }
            }
        }

        if (feedback.isNotBlank()) {
            MensagensStatusBanner(
                message = feedback,
                isError = feedbackIsError,
                onDismiss = { feedback = "" },
            )
        }

        if (!loading && !readError) {
            // 1) Cartão "Jeito de falar"
            InstalacaoCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Jeito de falar",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = "Vale para as próximas mensagens que você ainda não editou.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectableGroup(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Tom das respostas",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        styleOptions.forEach { option ->
                            MensagensRadioCard(
                                title = option.title,
                                example = option.example,
                                selected = stylePresetId == option.id,
                                enabled = canEdit,
                                onSelect = {
                                    val picked = presetSelectionFor(option.id)
                                    presetTouched = true
                                    stylePresetId = picked.stylePresetId
                                    styleEmojis = picked.styleEmojis
                                    styleFormal = picked.styleFormal
                                    styleConcise = picked.styleConcise
                                },
                            )
                        }
                    }

                    // Ajustes finos do modo Personalizado (recolhido por padrão para manter a tela simples).
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = GuiaCardFutureBackground,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable(role = Role.Button) { customDetailsOpen = !customDetailsOpen }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = "Personalizar detalhes",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = if (stylePresetId == ConversationStyles.PERSONALIZADO) {
                                            "Usando combinação personalizada"
                                        } else {
                                            "Combinar emojis, tom formal e mensagens curtas"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Icon(
                                    imageVector = if (customDetailsOpen) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                                    contentDescription = if (customDetailsOpen) "Recolher" else "Expandir",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (customDetailsOpen) {
                                HorizontalDivider(
                                    thickness = 1.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                )
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(
                                            checked = styleEmojis,
                                            enabled = canEdit,
                                            onCheckedChange = { checked ->
                                                presetTouched = true
                                                stylePresetId = ConversationStyles.PERSONALIZADO
                                                styleEmojis = checked
                                            },
                                        )
                                        Text(
                                            text = "Usar emojis nas mensagens",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(
                                            checked = styleFormal,
                                            enabled = canEdit,
                                            onCheckedChange = { checked ->
                                                presetTouched = true
                                                stylePresetId = ConversationStyles.PERSONALIZADO
                                                styleFormal = checked
                                            },
                                        )
                                        Text(
                                            text = "Tom formal",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(
                                            checked = styleConcise,
                                            enabled = canEdit,
                                            onCheckedChange = { checked ->
                                                presetTouched = true
                                                stylePresetId = ConversationStyles.PERSONALIZADO
                                                styleConcise = checked
                                            },
                                        )
                                        Text(
                                            text = "Mensagens mais curtas",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectableGroup(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Como o cliente responde",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        modeOptions.forEach { option ->
                            MensagensRadioCard(
                                title = option.title,
                                example = option.example,
                                selected = menusOnly == option.menusOnly,
                                enabled = canEdit,
                                onSelect = {
                                    presetTouched = true
                                    menusOnly = option.menusOnly
                                },
                            )
                        }
                    }

                    MensagensSecondaryButton(
                        label = "Ver exemplo",
                        enabled = canEdit,
                        onClick = { exampleDialogOpen = true },
                    )

                    GuiaPrimaryStepButton(
                        label = "Salvar jeito de falar",
                        enabled = canEdit,
                        onClick = {
                            execute(
                                success = "Jeito de falar salvo. Já vale para as próximas mensagens.",
                                onSuccess = { presetTouched = false },
                            ) {
                                settings.saveServicePreset(
                                    menusOnly = menusOnly,
                                    stylePresetId = stylePresetId,
                                    styleEmojis = styleEmojis,
                                    styleFormal = styleFormal,
                                    styleConcise = styleConcise,
                                )
                            }
                        },
                    )
                }
            }

            // 2) Prévia estilo WhatsApp
            InstalacaoCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Como fica no WhatsApp",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = "Exemplo de conversa que o cliente recebe. Muda na hora conforme sua escolha acima.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PREVIEW_STAGES.forEach { stage ->
                            val selected = selectedPreviewStage == stage.index
                            FilterChip(
                                selected = selected,
                                onClick = { selectedPreviewStage = stage.index },
                                modifier = Modifier.heightIn(min = 48.dp),
                                shape = MaterialTheme.shapes.small,
                                label = {
                                    Text(
                                        text = stage.label,
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = MaterialTheme.colorScheme.surface,
                                    labelColor = MaterialTheme.colorScheme.onSurface,
                                    selectedContainerColor = BarberColors.ChipSelected,
                                    selectedLabelColor = MaterialTheme.colorScheme.onSecondary,
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = selected,
                                    borderColor = MaterialTheme.colorScheme.outlineVariant,
                                    selectedBorderColor = BarberColors.ChipSelected,
                                ),
                            )
                        }
                    }

                    val activeBubble = previewBubbles.getOrElse(selectedPreviewStage) {
                        previewBubbles.firstOrNull().orEmpty()
                    }
                    WhatsAppPreviewBubble(text = activeBubble)

                    Text(
                        text = "Mensagens que você editou abaixo continuam valendo em qualquer jeito de falar.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 3) Lista das mensagens editáveis + editor
            MessageTemplatesPanel(
                db = db,
                legacyGreeting = preferences.greeting,
                legacyInvalid = preferences.invalidInput,
                stylePresetId = stylePresetId,
                styleEmojis = styleEmojis,
                styleFormal = styleFormal,
                styleConcise = styleConcise,
            )

            // 4) Cartão recolhido "Mais opções" no fim
            MensagensExpandableCard(
                title = "Mais opções",
                subtitle = "Tempo para reiniciar a conversa e contagens neste aparelho",
                expanded = moreOptionsOpen,
                onToggle = { moreOptionsOpen = !moreOptionsOpen },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Tempo de espera da conversa",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = "Depois de quantos minutos sem resposta do cliente o robô começa a conversa do zero.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = timeout,
                        onValueChange = { timeout = it },
                        label = { Text("Minutos sem resposta") },
                        supportingText = { Text("Escolha entre 1 e 120 minutos. Padrão: 30.") },
                        isError = !timeoutValid,
                        enabled = canEdit,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    GuiaPrimaryStepButton(
                        label = "Salvar tempo",
                        enabled = canEdit && timeoutValid,
                        onClick = {
                            execute("Tempo de espera salvo neste aparelho.") {
                                settings.save(
                                    requireNotNull(timeout.toIntOrNull()),
                                    preferences.greeting,
                                    preferences.invalidInput,
                                )
                            }
                        },
                    )
                    MensagensSecondaryButton(
                        label = "Voltar para 30 minutos",
                        enabled = canEdit,
                        onClick = {
                            execute("Tempo de espera voltou para 30 minutos.") {
                                settings.save(30, preferences.greeting, preferences.invalidInput)
                            }
                        },
                    )
                    Text(
                        text = "Mudar o tempo mantém suas mensagens e sua escolha sobre contagens.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (hasAnyLegacyPreferences(preferences.greeting, preferences.invalidInput)) {
                    HorizontalDivider(
                        thickness = 1.dp,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Textos de versão anterior",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Este aparelho ainda guarda textos antigos de boas-vindas ou de resposta não entendida. Você pode editá-los na lista acima ou voltar esses textos antigos ao padrão.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        MensagensSecondaryButton(
                            label = "Limpar textos antigos",
                            enabled = canEdit,
                            onClick = {
                                val defaults = ConversationPreferencesEntity()
                                execute("Textos antigos voltaram ao padrão.") {
                                    settings.save(
                                        preferences.timeoutMinutes,
                                        defaults.greeting,
                                        defaults.invalidInput,
                                    )
                                }
                            },
                        )
                    }
                }

                HorizontalDivider(
                    thickness = 1.dp,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                )

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Contagens neste aparelho",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = "Guarda apenas quantos agendamentos começaram, foram confirmados, recusados ou passados para você. Não guarda mensagens, nomes nem telefones e não envia nada para fora do aparelho.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = preferences.metricsConsent,
                            enabled = canEdit,
                            onCheckedChange = { consent ->
                                if (!consent) {
                                    confirmRevoke = true
                                } else {
                                    execute("Contagens neste aparelho ativadas.") {
                                        settings.setMetricsConsent(true)
                                    }
                                }
                            },
                        )
                        Text(
                            text = "Autorizo guardar estas contagens neste aparelho.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (!preferences.metricsConsent) {
                        Text(
                            text = "Desativadas. Nenhuma contagem está sendo registrada.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        for ((source, label) in listOf(
                            "operational" to "Atendimentos no WhatsApp",
                            "simulator" to "Testes no simulador",
                        )) {
                            val count = metrics.firstOrNull { it.source == source } ?: ConversationMetricsEntity(source)
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                color = GuiaCardFutureBackground,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = "Agendamentos iniciados: ${count.started}\n" +
                                            "Agendamentos confirmados: ${count.completed}\n" +
                                            "Tentativas recusadas: ${count.failed}\n" +
                                            "Pedidos de atendente: ${count.human}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        Text(
                            text = "Estas contagens não comprovam entrega das mensagens no WhatsApp. Cancelamentos e remarcações não entram como novos agendamentos.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
    }

    if (confirmRevoke) {
        AlertDialog(
            onDismissRequest = { confirmRevoke = false },
            title = { Text("Desativar e apagar contagens?") },
            text = { Text("Apaga as contagens de atendimentos e do simulador neste aparelho. Sua agenda, clientes e conversas continuam intactos.") },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        confirmRevoke = false
                        execute("Contagens desativadas e apagadas.") {
                            settings.setMetricsConsent(false)
                        }
                    },
                ) { Text("Desativar e apagar") }
            },
            dismissButton = {
                TextButton(onClick = { confirmRevoke = false }) {
                    Text("Manter contagens")
                }
            },
        )
    }

    if (exampleDialogOpen) {
        ExemploConversaDialog(
            initialStylePresetId = stylePresetId,
            initialStyleEmojis = styleEmojis,
            initialStyleFormal = styleFormal,
            initialStyleConcise = styleConcise,
            menusOnly = menusOnly,
            savedTemplates = savedTemplates,
            legacyGreeting = preferences.greeting,
            busy = busy,
            onUseStyle = { chosen ->
                presetTouched = true
                stylePresetId = chosen.stylePresetId
                styleEmojis = chosen.styleEmojis
                styleFormal = chosen.styleFormal
                styleConcise = chosen.styleConcise
                exampleDialogOpen = false
                execute(
                    success = "Jeito de falar salvo. Já vale para as próximas mensagens.",
                    onSuccess = { presetTouched = false },
                ) {
                    settings.saveServicePreset(
                        menusOnly = menusOnly,
                        stylePresetId = chosen.stylePresetId,
                        styleEmojis = chosen.styleEmojis,
                        styleFormal = chosen.styleFormal,
                        styleConcise = chosen.styleConcise,
                    )
                }
            },
            onDismiss = { exampleDialogOpen = false },
        )
    }
}
