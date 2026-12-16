package com.barberflow.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.barberflow.app.conversation.ConversationStyles
import com.barberflow.app.conversation.MessageDraft
import com.barberflow.app.conversation.MessageEditorCodec
import com.barberflow.app.conversation.MessageTemplates
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.MessageTemplateEntity
import com.barberflow.app.instalacao.GuiaPrimaryStepButton
import com.barberflow.app.instalacao.InstalacaoCard
import com.barberflow.app.mensagens.MensagensExpandableCard
import com.barberflow.app.mensagens.MensagensSecondaryButton
import com.barberflow.app.mensagens.MensagensStatusBanner
import com.barberflow.app.mensagens.MensagensTemplateCardRow
import com.barberflow.app.mensagens.SAMPLE_PREVIEW_VALUES
import com.barberflow.app.mensagens.WhatsAppPreviewBubble
import com.barberflow.app.mensagens.effectiveTemplateBody
import com.barberflow.app.mensagens.hasLegacyFallback
import com.barberflow.app.mensagens.humanLabelForTemplateKey
import com.barberflow.app.mensagens.isTemplateCustomized
import com.barberflow.app.mensagens.splitTemplateDefinitions
import com.barberflow.app.mensagens.twoLineExcerpt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Local editor: templates change wording, never the mandatory engine instructions. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun MessageTemplatesPanel(
    db: AppDatabase,
    legacyGreeting: String,
    legacyInvalid: String,
    stylePresetId: String = ConversationStyles.PADRAO,
    styleEmojis: Boolean = true,
    styleFormal: Boolean = false,
    styleConcise: Boolean = false,
) {
    val scope = rememberCoroutineScope()
    val (primaryDefinitions, extraDefinitions) = remember { splitTemplateDefinitions() }
    var editingKey by rememberSaveable { mutableStateOf<String?>(null) }
    var moreTemplatesOpen by rememberSaveable { mutableStateOf(false) }
    var saved by remember(db) { mutableStateOf(emptyMap<String, String>()) }
    var draft by rememberSaveable(
        db,
        stateSaver = listSaver(
            save = { listOf(it.body, it.baseline) },
            restore = { MessageDraft(it[0], it[1]) },
        ),
    ) { mutableStateOf(MessageDraft("", "")) }
    var field by rememberSaveable(db, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var loaded by remember(db) { mutableStateOf(false) }
    var readError by remember(db) { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }
    var feedbackIsError by remember { mutableStateOf(false) }
    var editorFeedback by remember { mutableStateOf("") }
    var editorFeedbackIsError by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var confirmRestore by remember { mutableStateOf(false) }
    var bounds by remember { mutableStateOf(Rect.Zero) }
    var textOrigin by remember { mutableStateOf(Offset.Zero) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var draggedTag by remember { mutableStateOf<String?>(null) }
    var dragPosition by remember { mutableStateOf(Offset.Zero) }

    fun currentBody(templateKey: String): String = effectiveTemplateBody(
        key = templateKey,
        saved = saved,
        legacyGreeting = legacyGreeting,
        legacyInvalid = legacyInvalid,
        stylePresetId = stylePresetId,
        styleEmojis = styleEmojis,
        styleFormal = styleFormal,
        styleConcise = styleConcise,
    )

    fun isLegacy(templateKey: String): Boolean =
        hasLegacyFallback(templateKey, saved, legacyGreeting, legacyInvalid)

    fun setBody(body: String, baseline: String = body, literalLegacy: Boolean) {
        draft = MessageDraft(body, baseline)
        val encoded = if (literalLegacy) body else MessageEditorCodec.toEditor(body)
        field = TextFieldValue(encoded, TextRange(encoded.length))
    }

    fun openEditor(templateKey: String) {
        val body = currentBody(templateKey)
        setBody(body, baseline = body, literalLegacy = isLegacy(templateKey))
        editorFeedback = ""
        editorFeedbackIsError = false
        draggedTag = null
        editingKey = templateKey
    }

    LaunchedEffect(db, refresh) {
        readError = false
        try {
            db.templates().observe().collect { rows ->
                saved = rows.associate { it.key to it.body }
                loaded = true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            readError = true
        }
    }

    LaunchedEffect(
        saved,
        loaded,
        legacyGreeting,
        legacyInvalid,
        stylePresetId,
        styleEmojis,
        styleFormal,
        styleConcise,
        editingKey,
    ) {
        val active = editingKey ?: return@LaunchedEffect
        if (loaded) {
            val updated = draft.refresh(currentBody(active))
            if (updated != draft) {
                setBody(updated.body, updated.baseline, literalLegacy = isLegacy(active))
            }
        }
    }

    val editable = loaded && !readError && !busy

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "Mensagens do atendimento",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = "Toque em qualquer mensagem para mudar o texto.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (!loaded && !readError) {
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
                        text = "Não foi possível carregar as mensagens salvas. O que você escreveu foi mantido.",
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

        if (loaded) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                primaryDefinitions.forEach { item ->
                    MensagensTemplateCardRow(
                        title = humanLabelForTemplateKey(item.key),
                        excerpt = twoLineExcerpt(currentBody(item.key)),
                        customized = isTemplateCustomized(item.key, saved),
                        legacy = isLegacy(item.key),
                        enabled = editable,
                        onClick = { openEditor(item.key) },
                    )
                }
            }

            if (extraDefinitions.isNotEmpty()) {
                val editedExtraCount = extraDefinitions.count { isTemplateCustomized(it.key, saved) }
                val extraSubtitle = if (editedExtraCount > 0) {
                    "Perguntas dos menus, orientações e avisos · $editedExtraCount ${if (editedExtraCount == 1) "editada" else "editadas"}"
                } else {
                    "Perguntas dos menus, orientações e avisos (${extraDefinitions.size})"
                }
                MensagensExpandableCard(
                    title = "Outras mensagens do menu",
                    subtitle = extraSubtitle,
                    expanded = moreTemplatesOpen,
                    onToggle = { moreTemplatesOpen = !moreTemplatesOpen },
                ) {
                    extraDefinitions.forEach { item ->
                        MensagensTemplateCardRow(
                            title = humanLabelForTemplateKey(item.key),
                            excerpt = twoLineExcerpt(currentBody(item.key)),
                            customized = isTemplateCustomized(item.key, saved),
                            legacy = isLegacy(item.key),
                            enabled = editable,
                            onClick = { openEditor(item.key) },
                        )
                    }
                }
            }
        }
    }

    val activeKey = editingKey
    if (activeKey != null) {
        val definition = remember(activeKey) {
            MessageTemplates.definitions.firstOrNull { it.key == activeKey }
        }
        if (definition != null) {
            // Only palette tokens become substitutions. Previously saved literal braces stay literal.
            val rawBraces = field.text.any { it == '{' || it == '}' }
            val valid = !rawBraces && MessageTemplates.validate(activeKey, draft.body)
            val dirty = draft.body != draft.baseline

            fun requestCloseEditor() {
                if (busy) return
                if (dirty) confirmDiscard = true else editingKey = null
            }

            fun insert(tag: String, at: Int? = null) {
                if (!editable) return
                val start = (at ?: field.selection.min).coerceIn(0, field.text.length)
                val end = (at ?: field.selection.max).coerceIn(start, field.text.length)
                val text = field.text.replaceRange(start, end, MessageEditorCodec.symbol(tag))
                field = TextFieldValue(text, TextRange(start + 1))
                draft = draft.copy(body = MessageEditorCodec.toBody(text))
                editorFeedback = "${MessageTemplates.tagLabels.getValue(tag)} colocado na mensagem."
                editorFeedbackIsError = false
            }

            fun persist(body: String, successMessage: String) {
                val targetKey = activeKey
                scope.launch {
                    busy = true
                    try {
                        require(MessageTemplates.validate(targetKey, body))
                        db.templates().save(MessageTemplateEntity(targetKey, body))
                        setBody(body, baseline = body, literalLegacy = false)
                        editingKey = null
                        editorFeedback = ""
                        feedback = successMessage
                        feedbackIsError = false
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        editorFeedback = "Não foi possível salvar agora. Seu texto continua aqui; tente novamente."
                        editorFeedbackIsError = true
                    } finally {
                        busy = false
                    }
                }
            }

            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = { requestCloseEditor() },
                sheetState = sheetState,
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                dragHandle = { BottomSheetDefaults.DragHandle() },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .imePadding()
                        .navigationBarsPadding()
                        .padding(horizontal = 24.dp)
                        .padding(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = humanLabelForTemplateKey(activeKey),
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .weight(1f)
                                .semantics { heading() },
                        )
                        IconButton(onClick = { requestCloseEditor() }, enabled = !busy) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Fechar",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Texto da mensagem",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        val tagColor = MaterialTheme.colorScheme.secondaryContainer
                        val tagTextColor = MaterialTheme.colorScheme.onSecondaryContainer
                        val borderColor = if (draggedTag != null) {
                            MaterialTheme.colorScheme.primary
                        } else if (!valid && loaded) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.outline
                        }
                        BasicTextField(
                            value = field,
                            enabled = editable,
                            onValueChange = { changed ->
                                field = changed
                                draft = draft.copy(body = MessageEditorCodec.toBody(changed.text))
                                editorFeedback = ""
                            },
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            visualTransformation = TagTransformation(tagColor, tagTextColor),
                            onTextLayout = { layout = it },
                            modifier = Modifier
                                .semantics { contentDescription = "Texto da mensagem" }
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
                                .border(
                                    width = if (draggedTag != null) 2.dp else 1.dp,
                                    color = borderColor,
                                    shape = RoundedCornerShape(12.dp),
                                )
                                .padding(14.dp)
                                .heightIn(min = 120.dp)
                                .onGloballyPositioned {
                                    bounds = it.boundsInRoot()
                                    textOrigin = it.positionInRoot()
                                },
                        )
                        Text(
                            text = "${draft.body.length}/1000 caracteres · Use *negrito* ou _itálico_ como no WhatsApp.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (definition.tags.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "Toque para colocar na mensagem",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                definition.tags.forEach { tag ->
                                    var tagOrigin by remember(tag) { mutableStateOf(Offset.Zero) }
                                    val currentInsert by rememberUpdatedState<(String, Int?) -> Unit>({ selected, at ->
                                        insert(selected, at)
                                    })
                                    AssistChip(
                                        enabled = editable,
                                        onClick = { insert(tag) },
                                        label = { Text(MessageTemplates.tagLabels.getValue(tag)) },
                                        colors = AssistChipDefaults.assistChipColors(
                                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                                            labelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        ),
                                        border = BorderStroke(
                                            1.dp,
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.25f),
                                        ),
                                        modifier = Modifier
                                            .onGloballyPositioned { tagOrigin = it.positionInRoot() }
                                            .pointerInput(tag, editable) {
                                                if (editable) {
                                                    detectDragGesturesAfterLongPress(
                                                        onDragStart = { position ->
                                                            draggedTag = tag
                                                            dragPosition = tagOrigin + position
                                                        },
                                                        onDragCancel = { draggedTag = null },
                                                        onDragEnd = {
                                                            val localDrop = editorDropPosition(
                                                                dragPosition,
                                                                textOrigin,
                                                                bounds,
                                                            )
                                                            if (localDrop != null) {
                                                                val visualOffset = layout?.getOffsetForPosition(localDrop)
                                                                if (visualOffset != null) {
                                                                    currentInsert(
                                                                        tag,
                                                                        MessageEditorCodec.toOriginal(
                                                                            field.text,
                                                                            visualOffset,
                                                                        ),
                                                                    )
                                                                }
                                                            }
                                                            draggedTag = null
                                                        },
                                                        onDrag = { change, amount ->
                                                            change.consume()
                                                            dragPosition += amount
                                                        },
                                                    )
                                                }
                                            },
                                    )
                                }
                            }
                            if (draggedTag != null) {
                                Text(
                                    text = "Arrastando ${MessageTemplates.tagLabels[draggedTag]} — solte dentro do texto.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }

                    if (!valid && loaded) {
                        Text(
                            text = "Escreva de 1 a 1000 caracteres e use só os botões acima para colocar informações automáticas. Evite digitar { ou }.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (rawBraces && isLegacy(activeKey)) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                        ) {
                            Text(
                                text = "Seu texto antigo continua valendo. Para salvar uma versão nova, tire os símbolos { } ou troque por um botão acima, ou volte ao texto padrão.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Como o cliente vai ver",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        val livePreviewText = when {
                            isLegacy(activeKey) && !dirty -> draft.body
                            valid -> MessageTemplates.render(activeKey, draft.body, SAMPLE_PREVIEW_VALUES)
                            else -> "Ajuste o texto acima para ver como fica."
                        }
                        WhatsAppPreviewBubble(text = livePreviewText)
                        Text(
                            text = "As opções numéricas e os dados obrigatórios da etapa entram automaticamente.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (editorFeedback.isNotBlank()) {
                        MensagensStatusBanner(
                            message = editorFeedback,
                            isError = editorFeedbackIsError,
                            onDismiss = { editorFeedback = "" },
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        GuiaPrimaryStepButton(
                            label = "Salvar",
                            enabled = editable && valid && dirty,
                            onClick = {
                                persist(
                                    body = draft.body,
                                    successMessage = "Mensagem salva. Já vale para as próximas respostas.",
                                )
                            },
                        )
                        MensagensSecondaryButton(
                            label = "Voltar ao texto padrão",
                            enabled = editable,
                            onClick = { confirmRestore = true },
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }

            if (confirmDiscard) {
                AlertDialog(
                    onDismissRequest = { confirmDiscard = false },
                    title = { Text("Sair sem salvar?") },
                    text = { Text("Você mudou o texto desta mensagem e ainda não salvou.") },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                confirmDiscard = false
                                editingKey = null
                            },
                        ) { Text("Sair sem salvar") }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirmDiscard = false }) {
                            Text("Continuar editando")
                        }
                    },
                )
            }

            if (confirmRestore) {
                AlertDialog(
                    onDismissRequest = { confirmRestore = false },
                    title = { Text("Voltar ao texto padrão?") },
                    text = { Text("Esta mensagem volta ao texto original do app. As outras mensagens continuam como você deixou.") },
                    confirmButton = {
                        TextButton(
                            enabled = !busy,
                            onClick = {
                                confirmRestore = false
                                persist(
                                    body = MessageTemplates.defaultBody(activeKey),
                                    successMessage = "Mensagem voltou ao texto padrão.",
                                )
                            },
                        ) { Text("Voltar ao padrão") }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirmRestore = false }) {
                            Text("Manter meu texto")
                        }
                    },
                )
            }
        }
    }
}

private class TagTransformation(
    private val background: Color,
    private val foreground: Color,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        val visual = buildAnnotatedString {
            raw.forEach { character ->
                val tag = MessageEditorCodec.tagFor(character)
                if (tag == null) {
                    append(character)
                } else {
                    withStyle(SpanStyle(color = foreground, background = background)) {
                        append("[${MessageTemplates.tagLabels.getValue(tag)}]")
                    }
                }
            }
        }
        return TransformedText(
            visual,
            object : OffsetMapping {
                override fun originalToTransformed(offset: Int) = MessageEditorCodec.toVisual(raw, offset)
                override fun transformedToOriginal(offset: Int) = MessageEditorCodec.toOriginal(raw, offset)
            },
        )
    }
}

internal fun editorDropPosition(position: Offset, textOrigin: Offset, visibleBounds: Rect): Offset? =
    if (visibleBounds.contains(position)) position - textOrigin else null
