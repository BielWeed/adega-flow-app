package com.barberflow.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import com.barberflow.app.conversation.MessageDraft
import com.barberflow.app.conversation.MessageEditorCodec
import com.barberflow.app.conversation.MessageTemplates
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ConversationPreferencesEntity
import com.barberflow.app.data.MessageTemplateEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/** Local editor: templates change wording, never the mandatory engine instructions. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MessageTemplatesPanel(db: AppDatabase, legacyGreeting: String, legacyInvalid: String) {
    val scope = rememberCoroutineScope()
    var key by rememberSaveable { mutableStateOf("greeting") }
    var saved by remember(db) { mutableStateOf(emptyMap<String, String>()) }
    var draft by rememberSaveable(db, stateSaver = listSaver(
        save = { listOf(it.body, it.baseline) },
        restore = { MessageDraft(it[0], it[1]) }
    )) { mutableStateOf(MessageDraft("", "")) }
    var field by rememberSaveable(db, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var loaded by remember(db) { mutableStateOf(false) }
    var readError by remember(db) { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var pendingKey by remember { mutableStateOf<String?>(null) }
    var confirmRestore by remember { mutableStateOf(false) }
    var bounds by remember { mutableStateOf(Rect.Zero) }
    var textOrigin by remember { mutableStateOf(Offset.Zero) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var draggedTag by remember { mutableStateOf<String?>(null) }
    var dragPosition by remember { mutableStateOf(Offset.Zero) }
    val definition = MessageTemplates.definitions.first { it.key == key }
    fun currentBody(templateKey: String): String = saved[templateKey] ?: when (templateKey) {
        "greeting" -> legacyGreeting.takeUnless { it == ConversationPreferencesEntity().greeting } ?: MessageTemplates.defaultBody(templateKey)
        "invalid" -> legacyInvalid.takeUnless { it == ConversationPreferencesEntity().invalidInput } ?: MessageTemplates.defaultBody(templateKey)
        else -> MessageTemplates.defaultBody(templateKey)
    }
    fun isLegacy(templateKey: String): Boolean = saved[templateKey] == null && when (templateKey) {
        "greeting" -> legacyGreeting != ConversationPreferencesEntity().greeting
        "invalid" -> legacyInvalid != ConversationPreferencesEntity().invalidInput
        else -> false
    }
    fun setBody(body: String, baseline: String = body, literalLegacy: Boolean = isLegacy(key)) {
        draft = MessageDraft(body, baseline)
        field = TextFieldValue(if (literalLegacy) body else MessageEditorCodec.toEditor(body))
    }
    fun switch(templateKey: String) {
        key = templateKey
        setBody(currentBody(templateKey))
        feedback = ""
    }
    LaunchedEffect(db, refresh) {
        readError = false
        try {
            db.templates().observe().collect { rows ->
                saved = rows.associate { it.key to it.body }
                loaded = true
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { readError = true }
    }
    LaunchedEffect(saved, loaded, legacyGreeting, legacyInvalid) {
        if (loaded) {
            val updated = draft.refresh(currentBody(key))
            if (updated != draft) setBody(updated.body, updated.baseline)
        }
    }
    val editable = loaded && !readError && !busy
    // Only palette tokens become substitutions. Previously saved literal braces stay literal.
    val rawBraces = field.text.any { it == '{' || it == '}' }
    val valid = !rawBraces && MessageTemplates.validate(key, draft.body)
    val dirty = draft.body != draft.baseline
    fun insert(tag: String, at: Int? = null) {
        if (!editable) return
        val start = at ?: field.selection.min
        val end = at ?: field.selection.max
        val text = field.text.replaceRange(start, end, MessageEditorCodec.symbol(tag))
        field = TextFieldValue(text, TextRange(start + 1))
        draft = draft.copy(body = MessageEditorCodec.toBody(text))
        feedback = "Etiqueta ${MessageTemplates.tagLabels.getValue(tag)} inserida."
    }
    fun persist(body: String) {
        val targetKey = key
        scope.launch {
            busy = true
            try {
                require(MessageTemplates.validate(targetKey, body))
                db.templates().save(MessageTemplateEntity(targetKey, body))
                setBody(body, literalLegacy = false)
                feedback = "Mensagem salva neste aparelho. Vale para as próximas respostas."
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { feedback = "Não foi possível salvar. Seu texto continua no editor; tente novamente." }
            finally { busy = false }
        }
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Mensagens do atendimento", style = MaterialTheme.typography.titleLarge)
            Text("Dê seu jeito às mensagens. As opções, os dados da reserva e as instruções necessárias são acrescentados automaticamente.")
            if (!loaded && !readError || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (readError) {
                Text("Não foi possível carregar as mensagens. Seu rascunho foi mantido.")
                OutlinedButton(onClick = { refresh++ }) { Text("Tentar novamente") }
            }
            Box {
                OutlinedButton(enabled = editable, onClick = { menu = true }) { Text("Mensagem: ${definition.label}") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    MessageTemplates.definitions.forEach { item ->
                        DropdownMenuItem(text = { Text(item.label) }, onClick = {
                            menu = false
                            if (item.key != key) {
                                if (dirty) pendingKey = item.key else switch(item.key)
                            }
                        })
                    }
                }
            }
            Text("Texto da mensagem", style = MaterialTheme.typography.labelLarge)
            val tagColor = MaterialTheme.colorScheme.secondaryContainer
            val tagTextColor = MaterialTheme.colorScheme.onSecondaryContainer
            BasicTextField(value = field, enabled = editable, onValueChange = { changed ->
                field = changed
                draft = draft.copy(body = MessageEditorCodec.toBody(changed.text))
                feedback = ""
            }, textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                visualTransformation = TagTransformation(tagColor, tagTextColor), onTextLayout = { layout = it },
                modifier = Modifier.semantics { contentDescription = "Texto da mensagem" }.fillMaxWidth().border(1.dp,
                    if (draggedTag != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                    RoundedCornerShape(8.dp)).padding(12.dp).heightIn(min = 96.dp)
                    .onGloballyPositioned { bounds = it.boundsInRoot(); textOrigin = it.positionInRoot() })
            Text("${draft.body.length}/1000 caracteres. Toque em uma etiqueta para inserir no cursor, ou segure e arraste para o texto. Apagar uma etiqueta remove o campo inteiro.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                definition.tags.forEach { tag ->
                    var tagOrigin by remember(tag) { mutableStateOf(Offset.Zero) }
                    val currentInsert by rememberUpdatedState<(String, Int?) -> Unit>({ selected, at -> insert(selected, at) })
                    AssistChip(enabled = editable, onClick = { insert(tag) }, label = { Text(MessageTemplates.tagLabels.getValue(tag)) },
                        modifier = Modifier.onGloballyPositioned { tagOrigin = it.positionInRoot() }
                            .pointerInput(tag, editable) {
                                if (editable) detectDragGesturesAfterLongPress(
                                    onDragStart = { position -> draggedTag = tag; dragPosition = tagOrigin + position },
                                    onDragCancel = { draggedTag = null },
                                    onDragEnd = {
                                        val localDrop = editorDropPosition(dragPosition, textOrigin, bounds)
                                        if (localDrop != null) {
                                            val visualOffset = layout?.getOffsetForPosition(localDrop)
                                            if (visualOffset != null) currentInsert(tag, MessageEditorCodec.toOriginal(field.text, visualOffset))
                                        }
                                        draggedTag = null
                                    },
                                    onDrag = { change, amount -> change.consume(); dragPosition += amount }
                                )
                            })
                }
            }
            if (draggedTag != null) Text("Arrastando ${MessageTemplates.tagLabels[draggedTag]} — solte dentro do texto.")
            if (!valid && loaded) Text("Use de 1 a 1000 caracteres e as etiquetas disponíveis acima. Não digite comandos entre chaves.", color = MaterialTheme.colorScheme.error)
            if (rawBraces && isLegacy(key)) Text("Seu texto antigo continua ativo exatamente como foi salvo. Para salvar uma nova versão, remova as chaves ou substitua esse trecho por uma etiqueta acima. Você também pode restaurar o padrão.")
            Text("Prévia com dados fictícios", style = MaterialTheme.typography.titleMedium)
            Text(if (isLegacy(key) && !dirty) draft.body else if (valid) MessageTemplates.render(key, draft.body, mapOf("client" to "Alex", "service" to "Corte", "professional" to "Rafa", "date" to "17/09/2026", "time" to "14:30")) else "Ajuste o texto para ver a prévia.")
            Text("A prévia mostra seu texto; a resposta também terá as orientações e os dados obrigatórios da etapa.")
            if (feedback.isNotBlank()) Text(feedback)
            Button(enabled = editable && valid && dirty, onClick = { persist(draft.body) }) { Text("Salvar mensagem") }
            OutlinedButton(enabled = editable, onClick = { confirmRestore = true }) { Text("Restaurar esta mensagem") }
        }
    }
    if (pendingKey != null) AlertDialog(onDismissRequest = { pendingKey = null },
        title = { Text("Descartar alterações desta mensagem?") }, text = { Text("O texto ainda não foi salvo. Você pode continuar editando antes de trocar de mensagem.") },
        confirmButton = { TextButton(onClick = { val target = pendingKey; pendingKey = null; if (target != null) switch(target) }) { Text("Descartar e trocar") } },
        dismissButton = { TextButton(onClick = { pendingKey = null }) { Text("Continuar editando") } })
    if (confirmRestore) AlertDialog(onDismissRequest = { confirmRestore = false },
        title = { Text("Restaurar esta mensagem?") }, text = { Text("Substitui o texto salvo e as alterações no editor pelo padrão. As outras mensagens serão preservadas.") },
        confirmButton = { TextButton(onClick = { confirmRestore = false; persist(MessageTemplates.defaultBody(key)) }) { Text("Restaurar padrão") } },
        dismissButton = { TextButton(onClick = { confirmRestore = false }) { Text("Manter texto") } })
}

private class TagTransformation(private val background: Color, private val foreground: Color) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        val visual = buildAnnotatedString {
            raw.forEach { character ->
                val tag = MessageEditorCodec.tagFor(character)
                if (tag == null) append(character) else withStyle(SpanStyle(color = foreground, background = background)) {
                    append("[${MessageTemplates.tagLabels.getValue(tag)}]")
                }
            }
        }
        return TransformedText(visual, object : OffsetMapping {
            override fun originalToTransformed(offset: Int) = MessageEditorCodec.toVisual(raw, offset)
            override fun transformedToOriginal(offset: Int) = MessageEditorCodec.toOriginal(raw, offset)
        })
    }
}

internal fun editorDropPosition(position: Offset, textOrigin: Offset, visibleBounds: Rect): Offset? =
    if (visibleBounds.contains(position)) position - textOrigin else null
