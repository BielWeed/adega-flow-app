package com.barberflow.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.barberflow.app.conversation.ConversationStyles
import com.barberflow.app.conversation.PresetPreview
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ConversationPreferencesEntity
import com.barberflow.app.data.LocalConversationSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Service preset picker: interaction mode and text style, with a live sample preview. */
@Composable
fun ServicePresetCard(db: AppDatabase) {
    val settings = remember(db) { LocalConversationSettings(db) }
    val scope = rememberCoroutineScope()
    var loaded by remember(db) { mutableStateOf(false) }
    var touched by remember(db) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }
    var menusOnly by remember { mutableStateOf(false) }
    var stylePresetId by remember { mutableStateOf(ConversationStyles.PADRAO) }
    var styleEmojis by remember { mutableStateOf(true) }
    var styleFormal by remember { mutableStateOf(false) }
    var styleConcise by remember { mutableStateOf(false) }
    var savedTemplates by remember(db) { mutableStateOf(emptyMap<String, String>()) }

    LaunchedEffect(db) {
        try {
            db.templates().observe().collect { rows -> savedTemplates = rows.associate { it.key to it.body } }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { }
    }
    LaunchedEffect(db) {
        try {
            db.dao().conversationPreferencesFlow().collect { value ->
                if (touched) return@collect
                // A fresh install has no row yet: the factory defaults below are the current state.
                val current = value ?: ConversationPreferencesEntity()
                menusOnly = current.menusOnly
                stylePresetId = current.stylePresetId
                styleEmojis = current.styleEmojis
                styleFormal = current.styleFormal
                styleConcise = current.styleConcise
                loaded = true
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { feedback = "Não foi possível ler o preset atual." }
    }
    fun apply() {
        scope.launch {
            busy = true
            try {
                settings.saveServicePreset(menusOnly, stylePresetId, styleEmojis, styleFormal, styleConcise)
                touched = false
                feedback = "Preset salvo neste aparelho. Vale para as próximas mensagens."
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { feedback = "Não foi possível salvar. Tente novamente; o preset anterior foi mantido." }
            finally { busy = false }
        }
    }
    fun pickPreset(id: String) {
        touched = true
        stylePresetId = id
        when (id) {
            ConversationStyles.FORMAL -> { styleEmojis = false; styleFormal = true; styleConcise = false }
            ConversationStyles.ENXUTO -> { styleEmojis = false; styleFormal = false; styleConcise = true }
            else -> { styleEmojis = true; styleFormal = false; styleConcise = false }
        }
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Preset de atendimento", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            Text("Escolhe como o bot atende todas as conversas. A mudança vale para as próximas mensagens, sem reinstalar.")
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (feedback.isNotBlank()) Text(feedback)
            Text("Modo de interação", style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = menusOnly, enabled = !busy, onCheckedChange = { value -> touched = true; menusOnly = value })
                Text("Somente menus numerados: o cliente confirma e corrige por números, sem digitar palavras.", Modifier.weight(1f))
            }
            if (!menusOnly) Text("Modo atual: menus numerados com atalhos por palavra e digitação livre de data e horário.")
            Text("Estilo do texto (só afeta mensagens que você não editou)", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ConversationStyles.presetIds.forEach { id ->
                    FilterChip(selected = stylePresetId == id, enabled = !busy, onClick = { pickPreset(id) },
                        label = { Text(ConversationStyles.label(id)) })
                }
            }
            if (stylePresetId == ConversationStyles.PERSONALIZADO) Text("Personalizado: combinação de eixos abaixo.")
            Column(Modifier.padding(start = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = styleEmojis, enabled = !busy, onCheckedChange = { value -> touched = true; stylePresetId = ConversationStyles.PERSONALIZADO; styleEmojis = value })
                    Text("Emojis nas mensagens")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = styleFormal, enabled = !busy, onCheckedChange = { value -> touched = true; stylePresetId = ConversationStyles.PERSONALIZADO; styleFormal = value })
                    Text("Tom formal")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = styleConcise, enabled = !busy, onCheckedChange = { value -> touched = true; stylePresetId = ConversationStyles.PERSONALIZADO; styleConcise = value })
                    Text("Mensagens enxutas")
                }
            }
            Text("Prévia da conversa", style = MaterialTheme.typography.titleMedium)
            PresetPreview.bubbles(menusOnly, stylePresetId, styleEmojis, styleFormal, styleConcise, savedTemplates).forEachIndexed { index, bubble ->
                Card(Modifier.fillMaxWidth()) {
                    Text(bubble, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
                }
                if (index == 0) Text("…o cliente responde 1…", style = MaterialTheme.typography.labelSmall)
            }
            Button(enabled = loaded && !busy, onClick = { apply() }) { Text("Aplicar preset") }
            Text("Mensagens que você editou em Instalação › Mensagens do robô continuam valendo em qualquer preset. O modo se aplica a todas as respostas.")
        }
    }
}
