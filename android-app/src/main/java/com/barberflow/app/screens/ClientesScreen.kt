package com.barberflow.app.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.room.withTransaction
import com.barberflow.app.adega.data.RoomCustomerRepository
import com.barberflow.app.adega.domain.EraseResult
import com.barberflow.app.clientes.clientPhoneErrorText
import com.barberflow.app.clientes.filterClients
import com.barberflow.app.clientes.findDuplicateClientByPhone
import com.barberflow.app.clientes.formatClientSavedAddress
import com.barberflow.app.clientes.formatDuplicatePhoneWarning
import com.barberflow.app.clientes.formatLastOrderLabel
import com.barberflow.app.clientes.formatPhone
import com.barberflow.app.clientes.isValidClientPhone
import com.barberflow.app.clientes.nameInitials
import com.barberflow.app.clientes.neighborhoodLabelsById
import com.barberflow.app.clientes.sortClientsForDisplay
import com.barberflow.app.clientes.visibleClients
import com.barberflow.app.conversas.WaitingForStore
import com.barberflow.app.conversas.formatAskedAgo
import com.barberflow.app.conversas.waitingForStore
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.messaging.CLIENT_LINKED_ELSEWHERE_MESSAGE
import com.barberflow.app.messaging.ConversationBindings
import com.barberflow.app.messaging.ReturnToRobotResult
import com.barberflow.app.messaging.StoreRequestAlerts
import com.barberflow.app.safeDatabaseFlow
import com.barberflow.app.ui.FeedbackNotice
import com.barberflow.app.ui.runInsideOverlay
import com.barberflow.app.ui.shell.TabHeader
import com.barberflow.app.ui.theme.BarberColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.UUID

private val CLIENTS_LIST_HORIZONTAL_PADDING = 24.dp
private val CLIENT_ROW_PADDING = 16.dp
private val CLIENTS_CARD_CORNER_RADIUS = 16.dp
private val CLIENTS_CARD_SHAPE_SINGLE = RoundedCornerShape(CLIENTS_CARD_CORNER_RADIUS)
private val CLIENTS_CARD_SHAPE_TOP = RoundedCornerShape(
    topStart = CLIENTS_CARD_CORNER_RADIUS,
    topEnd = CLIENTS_CARD_CORNER_RADIUS,
)
private val CLIENTS_CARD_SHAPE_BOTTOM = RoundedCornerShape(
    bottomStart = CLIENTS_CARD_CORNER_RADIUS,
    bottomEnd = CLIENTS_CARD_CORNER_RADIUS,
)

@Volatile
internal var clientesNowEpochMs: () -> Long = System::currentTimeMillis

/** De quanto em quanto tempo a tela Clientes relê a hora (cartão "esperando a loja" e fim da pausa de 1 hora). */
private const val WAITING_CLOCK_REFRESH_MS = 30_000L

internal const val ANONYMIZED_CLIENT_EDIT_REFUSED_MESSAGE =
    "Este cliente teve os dados apagados e não pode ser editado."
internal const val MISSING_CLIENT_EDIT_REFUSED_MESSAGE =
    "Este cliente não está mais cadastrado."
internal const val CLIENT_ERASE_DIALOG_BODY =
    "Nome, telefone e endereço somem do cadastro. Os pedidos ficam no histórico sem identificar a pessoa, e o número não volta a ser reconhecido. Se houver pedido em andamento, a entrega segue e os dados somem ao finalizar."
internal const val CLIENT_ERASE_CONFIRM_LABEL = "Confirmar exclusão"
internal const val AGE_18_CONFIRMED_LABEL = "18+ confirmado"

internal fun canDismissClientesSheet(busy: Boolean): Boolean = !busy

internal fun resolveSavedClientNameConfirmed(existing: ClientEntity?, submittedName: String): Boolean {
    if (existing == null) return true
    return if (submittedName.trim() == existing.name.trim()) existing.nameConfirmed else true
}

/**
 * Grava cliente novo ou atualiza um cliente existente preservando todos os campos da adega e LGPD
 * (`savedAddress`, `savedReference`, `savedNeighborhoodId`, `age18ConfirmedAt`, `lgpdNoticeShownAt`,
 * `createdAt`, `lastOrderAt`, `source`). Recusa editar cliente anonimizado ou removido.
 *
 * [newClientId]: o id do cliente NOVO (a folha de editar o gera uma vez, junto com a folha: tocar duas vezes em "Adicionar" grava
 * o MESMO cliente). [initialName]: o nome de quando a folha abriu; se o robô renomeou o cliente enquanto ela estava aberta, salvar
 * só o telefone não pode desfazer o nome novo, então nome igual ao inicial mantém o nome (e o `nameConfirmed`) que o banco tem agora.
 */
internal suspend fun saveAdegaClient(
    db: AppDatabase,
    editingClientId: String?,
    name: String,
    phone: String,
    nowEpochMs: Long = clientesNowEpochMs(),
    newClientId: String = UUID.randomUUID().toString(),
    initialName: String? = null,
): ClientEntity = db.withTransaction {
    val trimmedName = name.trim()
    val trimmedPhone = phone.trim()
    val dao = db.dao()
    if (editingClientId != null) {
        val existing = db.adegaCustomers().client(editingClientId)
            ?: throw FeedbackNotice(MISSING_CLIENT_EDIT_REFUSED_MESSAGE)
        if (existing.anonymizedAt != null) {
            throw FeedbackNotice(ANONYMIZED_CLIENT_EDIT_REFUSED_MESSAGE)
        }
        val nameUnchanged = initialName != null && trimmedName == initialName.trim()
        val updated = existing.copy(
            name = if (nameUnchanged) existing.name else trimmedName,
            phone = trimmedPhone,
            nameConfirmed = if (nameUnchanged) existing.nameConfirmed else resolveSavedClientNameConfirmed(existing, trimmedName),
        )
        dao.saveClient(updated)
        updated
    } else {
        val created = ClientEntity(
            id = newClientId,
            name = trimmedName,
            phone = trimmedPhone,
            source = null,
            nameConfirmed = true,
            createdAt = nowEpochMs,
        )
        dao.saveClient(created)
        created
    }
}

/** Clientes da adega: busca em pílula, último pedido, endereço salvo, selo 18+ e folha com edição e LGPD ("Apagar dados"). Assinatura congelada. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ClientesScreen(db: AppDatabase, data: AppData, host: ScreenHost) {
    val clients = remember(data.clients) { sortClientsForDisplay(visibleClients(data.clients)) }
    val neighborhoods by remember(db) {
        safeDatabaseFlow({ db.store().neighborhoodsFlow() })
    }.collectAsState(initial = emptyList())
    val neighborhoodNamesById = remember(neighborhoods) { neighborhoodLabelsById(neighborhoods) }

    var query by rememberSaveable { mutableStateOf("") }
    var sheetOpen by rememberSaveable { mutableStateOf(false) }
    var editingClientId by rememberSaveable { mutableStateOf<String?>(null) }
    var formName by rememberSaveable { mutableStateOf("") }
    var formPhone by rememberSaveable { mutableStateOf("") }
    var nameError by rememberSaveable { mutableStateOf(false) }
    var phoneError by rememberSaveable { mutableStateOf(false) }
    var clientSaveError by rememberSaveable { mutableStateOf<String?>(null) }
    var duplicateClientId by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmErase by rememberSaveable { mutableStateOf(false) }

    val filteredClients = remember(clients, query) { filterClients(clients, query) }
    // Quem pediu a loja e está parado esperando: cartão no topo e aviso na linha do cliente. Um cliente pode ter mais de
    // uma conversa; basta UMA em pedido para marcá-lo (nada de associateBy descartando as outras).
    // A hora anda sozinha: quando a pausa da loja passa de 1 hora a conversa sai do cartão sem esperar outro dado mudar.
    var nowEpochMs by remember { mutableLongStateOf(clientesNowEpochMs()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(WAITING_CLOCK_REFRESH_MS)
            nowEpochMs = clientesNowEpochMs()
        }
    }
    val waiting = remember(data.messagingBindings, data.conversations, data.clients, nowEpochMs) {
        waitingForStore(data.messagingBindings, data.conversations, data.clients, nowEpochMs)
    }
    val waitingClientIds = remember(waiting) { waiting.mapNotNullTo(HashSet()) { it.clientId } }
    val appContext = LocalContext.current.applicationContext
    // O MESMO caminho seguro do botão da notificação; devolver também tira o aviso desta conversa do celular.
    val returnBindings = remember(db, appContext) {
        val alerts = StoreRequestAlerts(appContext)
        ConversationBindings(db, onLeftWaiting = { alerts.ownerReturned(it) })
    }

    // Usa `data.clients` (e não só os visíveis) para não fechar a folha em silêncio caso o cliente
    // seja anonimizado enquanto ela está aberta — ao tentar salvar, a recusa aparece na própria folha.
    val editingStillExists = remember(data.clients, editingClientId) {
        editingClientId == null || data.clients.any { it.id == editingClientId }
    }
    LaunchedEffect(data.clientsLoaded, sheetOpen, editingStillExists) {
        if (data.clientsLoaded && sheetOpen && !editingStillExists) {
            sheetOpen = false
            editingClientId = null
            clientSaveError = null
            duplicateClientId = null
            confirmErase = false
        }
    }

    val fontScale = LocalDensity.current.fontScale
    val cardBackgroundColor = MaterialTheme.colorScheme.surface
    val cardBorderColor = MaterialTheme.colorScheme.outlineVariant

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val rowWidth = (maxWidth - CLIENTS_LIST_HORIZONTAL_PADDING * 2 - CLIENT_ROW_PADDING * 2).coerceAtLeast(0.dp)
        val narrowRow = rowWidth.value / fontScale.coerceAtLeast(1f) < 200f
        // Cartão "Esperando atendimento": avatar 40 + vãos 24 + respiro do botão 48 ≈ 112dp fixos; o texto do botão
        // (~120dp) e um mínimo legível para o nome (~110dp) crescem com a fonte. Sem esse espaço, o botão desce para
        // baixo do nome — senão, num celular de 360dp, o nome virava "…" e não dava para saber de quem é cada botão.
        val stackWaitingButton = rowWidth.value < 112f + 230f * fontScale.coerceAtLeast(1f)

        LazyColumn(
            modifier = Modifier.fillMaxSize().imePadding(),
            contentPadding = PaddingValues(
                start = CLIENTS_LIST_HORIZONTAL_PADDING,
                end = CLIENTS_LIST_HORIZONTAL_PADDING,
                top = 8.dp,
                bottom = 96.dp,
            ),
        ) {
            item(key = "header") {
                TabHeader(
                    overline = if (clients.size == 1) "1 cadastrado" else "${clients.size} cadastrados",
                    title = "Clientes",
                    onOpenInstalacao = host::openInstalacao,
                )
            }
            if (waiting.isNotEmpty()) {
                item(key = "waiting-for-store", contentType = "waiting") {
                    WaitingForStoreCard(
                        waiting = waiting,
                        nowEpochMs = nowEpochMs,
                        busy = host.busy,
                        stackButton = stackWaitingButton,
                        onReturn = { request ->
                            host.execute {
                                when (returnBindings.returnToRobot(request.conversationId, requireWaitingForStore = true)) {
                                    ReturnToRobotResult.RETURNED -> "Conversa devolvida ao robô."
                                    ReturnToRobotResult.CLIENT_LINKED_ELSEWHERE -> throw FeedbackNotice(CLIENT_LINKED_ELSEWHERE_MESSAGE)
                                    ReturnToRobotResult.NOT_WAITING -> throw FeedbackNotice("Essa conversa já não está esperando atendimento.")
                                    ReturnToRobotResult.MAINTENANCE ->
                                        throw FeedbackNotice("Espere a cópia ou o apagamento de dados terminar e tente de novo.")
                                    ReturnToRobotResult.FAILED -> throw FeedbackNotice("Não foi possível devolver ao robô.")
                                }
                            }
                        },
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }
            item(key = "search") {
                Box(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    ClientSearchBar(
                        query = query,
                        onQueryChange = { query = it },
                    )
                }
            }

            if (clients.isEmpty()) {
                item(key = "empty-catalog") {
                    EmptyClientsCard(
                        title = "Nenhum cliente cadastrado ainda",
                        detail = "Toque em Novo cliente para cadastrar o primeiro.",
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            } else if (filteredClients.isEmpty()) {
                item(key = "empty-search") {
                    EmptyClientsCard(
                        title = "Nenhum cliente encontrado",
                        detail = "Tente buscar por outro nome ou número de telefone.",
                        actionLabel = "Limpar busca",
                        onAction = { query = "" },
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            } else {
                itemsIndexed(
                    items = filteredClients,
                    key = { _, client -> client.id },
                    contentType = { _, _ -> "client" },
                ) { index, client ->
                    val isFirst = index == 0
                    val isLast = index == filteredClients.lastIndex
                    val formattedPhone = remember(client.phone) { formatPhone(client.phone) }
                    val lastOrderLabel = remember(client.lastOrderAt, data.zone) {
                        formatLastOrderLabel(client.lastOrderAt, data.zone)
                    }
                    val savedAddressText = remember(
                        client.savedAddress,
                        client.savedReference,
                        client.savedNeighborhoodId,
                        neighborhoodNamesById,
                    ) {
                        formatClientSavedAddress(
                            savedAddress = client.savedAddress,
                            savedReference = client.savedReference,
                            neighborhoodName = client.savedNeighborhoodId?.let { neighborhoodNamesById[it] },
                        )
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(if (isFirst) Modifier.padding(top = 16.dp) else Modifier)
                            .groupedClientsCardItem(
                                isFirst = isFirst,
                                isLast = isLast,
                                backgroundColor = cardBackgroundColor,
                                borderColor = cardBorderColor,
                            ),
                    ) {
                        if (!isFirst) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 16.dp),
                                thickness = 1.dp,
                                color = cardBorderColor,
                            )
                        }
                        ClientRow(
                            client = client,
                            formattedPhone = formattedPhone,
                            lastOrderLabel = lastOrderLabel,
                            savedAddressText = savedAddressText,
                            age18Confirmed = client.age18ConfirmedAt != null,
                            waiting = client.id in waitingClientIds,
                            narrowRow = narrowRow,
                            onClick = {
                                editingClientId = client.id
                                formName = client.name
                                formPhone = client.phone
                                nameError = false
                                phoneError = false
                                clientSaveError = null
                                duplicateClientId = null
                                confirmErase = false
                                sheetOpen = true
                            },
                        )
                    }
                }
            }
        }

        LabeledFab(
            label = "Novo cliente",
            icon = Icons.Filled.Add,
            onClick = {
                editingClientId = null
                formName = ""
                formPhone = ""
                nameError = false
                phoneError = false
                clientSaveError = null
                duplicateClientId = null
                confirmErase = false
                sheetOpen = true
            },
            modifier = Modifier.align(Alignment.BottomEnd),
        )
    }

    if (sheetOpen) {
        val busyNow by rememberUpdatedState(host.busy)
        val sheetState = rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { target -> target != SheetValue.Hidden || canDismissClientesSheet(busyNow) },
        )
        val editingClient = editingClientId?.let { id -> data.clients.find { it.id == id } }
        val duplicateClient = duplicateClientId?.let { id -> clients.find { it.id == id } }
        fun saveFormClient() {
            val trimmedName = formName.trim()
            val trimmedPhone = formPhone.trim()
            val validName = trimmedName.isNotEmpty()
            val validPhone = isValidClientPhone(trimmedPhone)
            nameError = !validName
            phoneError = !validPhone
            clientSaveError = null
            if (!validName || !validPhone) return
            val existingId = editingClientId
            host.execute {
                runInsideOverlay(onError = { clientSaveError = it }) {
                    saveAdegaClient(
                        db = db,
                        editingClientId = existingId,
                        name = trimmedName,
                        phone = trimmedPhone,
                    )
                    withContext(Dispatchers.Main) {
                        sheetOpen = false
                        editingClientId = null
                        formName = ""
                        formPhone = ""
                        nameError = false
                        phoneError = false
                        clientSaveError = null
                        duplicateClientId = null
                        confirmErase = false
                    }
                    "Cliente salvo."
                }
            }
        }
        fun eraseEditingClient() {
            val targetId = editingClientId ?: return
            confirmErase = false
            clientSaveError = null
            host.execute {
                runInsideOverlay(onError = { clientSaveError = it }) {
                    val current = db.adegaCustomers().client(targetId)
                        ?: throw FeedbackNotice(MISSING_CLIENT_EDIT_REFUSED_MESSAGE)
                    if (current.anonymizedAt != null) {
                        withContext(Dispatchers.Main) {
                            sheetOpen = false
                            editingClientId = null
                            formName = ""
                            formPhone = ""
                            nameError = false
                            phoneError = false
                            clientSaveError = null
                            duplicateClientId = null
                            confirmErase = false
                        }
                        return@runInsideOverlay "Os dados desse cliente já estavam apagados."
                    }
                    val repo = RoomCustomerRepository(db)
                    when (val result = repo.eraseClient(targetId, clientesNowEpochMs())) {
                        is EraseResult.Erased -> {
                            withContext(Dispatchers.Main) {
                                sheetOpen = false
                                editingClientId = null
                                formName = ""
                                formPhone = ""
                                nameError = false
                                phoneError = false
                                clientSaveError = null
                                duplicateClientId = null
                                confirmErase = false
                            }
                            if (result.openOrdersKept > 0) {
                                "Dados apagados. O pedido em andamento segue até finalizar."
                            } else {
                                "Dados do cliente apagados."
                            }
                        }
                        EraseResult.NotFound -> throw FeedbackNotice(MISSING_CLIENT_EDIT_REFUSED_MESSAGE)
                    }
                }
            }
        }
        ModalBottomSheet(
            onDismissRequest = {
                if (canDismissClientesSheet(busyNow)) {
                    sheetOpen = false
                    clientSaveError = null
                    duplicateClientId = null
                    confirmErase = false
                }
            },
            sheetState = sheetState,
            properties = ModalBottomSheetProperties(shouldDismissOnBackPress = canDismissClientesSheet(host.busy)),
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 24.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = if (editingClientId == null) "Novo cliente" else "Editar cliente",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                }

                OutlinedTextField(
                    value = formName,
                    onValueChange = {
                        formName = it
                        if (nameError && it.isNotBlank()) nameError = false
                        clientSaveError = null
                    },
                    label = { Text("Nome do cliente") },
                    singleLine = true,
                    isError = nameError,
                    supportingText = if (nameError) {
                        {
                            Text(
                                text = "Informe o nome do cliente.",
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                            )
                        }
                    } else null,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Words,
                        imeAction = ImeAction.Next,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = formPhone,
                    onValueChange = {
                        formPhone = it
                        duplicateClientId = null
                        if (phoneError && isValidClientPhone(it)) phoneError = false
                        clientSaveError = null
                    },
                    label = { Text("Telefone") },
                    placeholder = { Text("(34) 99999-9999") },
                    singleLine = true,
                    isError = phoneError,
                    supportingText = if (phoneError) {
                        {
                            Text(
                                text = clientPhoneErrorText(formPhone),
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                            )
                        }
                    } else null,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Phone,
                        imeAction = ImeAction.Done,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                if (editingClient != null && editingClient.anonymizedAt == null) {
                    val editingLastOrder = remember(editingClient.lastOrderAt, data.zone) {
                        formatLastOrderLabel(editingClient.lastOrderAt, data.zone)
                    }
                    val editingAddress = remember(
                        editingClient.savedAddress,
                        editingClient.savedReference,
                        editingClient.savedNeighborhoodId,
                        neighborhoodNamesById,
                    ) {
                        formatClientSavedAddress(
                            savedAddress = editingClient.savedAddress,
                            savedReference = editingClient.savedReference,
                            neighborhoodName = editingClient.savedNeighborhoodId?.let { neighborhoodNamesById[it] },
                        )
                    }
                    if (editingClient.lastOrderAt != null || editingAddress != null || editingClient.age18ConfirmedAt != null) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = editingLastOrder,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (editingAddress != null) {
                                    Text(
                                        text = "Endereço salvo: $editingAddress",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                if (editingClient.age18ConfirmedAt != null) {
                                    Age18ConfirmedBadge(modifier = Modifier.padding(top = 2.dp))
                                }
                            }
                        }
                    }
                }

                clientSaveError?.takeIf { it.isNotBlank() }?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                }

                if (duplicateClient != null) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = formatDuplicatePhoneWarning(duplicateClient.name),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            Button(
                                enabled = !host.busy,
                                onClick = {
                                    query = duplicateClient.name
                                    sheetOpen = false
                                    editingClientId = null
                                    formName = ""
                                    formPhone = ""
                                    nameError = false
                                    phoneError = false
                                    clientSaveError = null
                                    duplicateClientId = null
                                    confirmErase = false
                                },
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) {
                                Text("Usar esse cliente", style = MaterialTheme.typography.labelLarge)
                            }
                            OutlinedButton(
                                enabled = !host.busy,
                                onClick = { saveFormClient() },
                                shape = MaterialTheme.shapes.medium,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                ),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) {
                                Text("Salvar mesmo assim", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                } else {
                    Button(
                        enabled = !host.busy,
                        onClick = {
                            val trimmedName = formName.trim()
                            val trimmedPhone = formPhone.trim()
                            val validName = trimmedName.isNotEmpty()
                            val validPhone = isValidClientPhone(trimmedPhone)
                            nameError = !validName
                            phoneError = !validPhone
                            clientSaveError = null
                            if (validName && validPhone) {
                                val existingClient = editingClientId?.let { id -> data.clients.find { it.id == id } }
                                if (existingClient?.anonymizedAt != null) {
                                    clientSaveError = ANONYMIZED_CLIENT_EDIT_REFUSED_MESSAGE
                                } else {
                                    val duplicate = findDuplicateClientByPhone(
                                        phone = trimmedPhone,
                                        clients = clients,
                                        excludeClientId = editingClientId,
                                        originalPhone = existingClient?.phone,
                                    )
                                    if (duplicate != null) {
                                        duplicateClientId = duplicate.id
                                    } else {
                                        saveFormClient()
                                    }
                                }
                            }
                        },
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    ) {
                        Text(
                            text = if (editingClientId == null) "Adicionar cliente" else "Salvar cliente",
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }

                if (editingClientId != null) {
                    OutlinedButton(
                        enabled = !host.busy,
                        onClick = { confirmErase = true },
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        Text("Apagar dados", style = MaterialTheme.typography.labelLarge)
                    }
                }

                TextButton(
                    enabled = canDismissClientesSheet(host.busy),
                    onClick = {
                        if (canDismissClientesSheet(busyNow)) {
                            sheetOpen = false
                            clientSaveError = null
                            duplicateClientId = null
                            confirmErase = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text("Cancelar", style = MaterialTheme.typography.labelLarge)
                }

                Spacer(Modifier.height(8.dp))
            }
        }

        if (confirmErase && editingClientId != null) {
            val eraseName = (editingClient?.name ?: formName).trim()
            val eraseTitle = if (eraseName.isNotEmpty()) {
                "Apagar dados de $eraseName?"
            } else {
                "Apagar dados deste cliente?"
            }
            AlertDialog(
                onDismissRequest = { if (!busyNow) confirmErase = false },
                title = { Text(eraseTitle) },
                text = { Text(CLIENT_ERASE_DIALOG_BODY) },
                confirmButton = {
                    TextButton(
                        enabled = !host.busy,
                        onClick = { eraseEditingClient() },
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text(CLIENT_ERASE_CONFIRM_LABEL)
                    }
                },
                dismissButton = {
                    TextButton(
                        enabled = !host.busy,
                        onClick = { confirmErase = false },
                    ) {
                        Text("Cancelar")
                    }
                },
            )
        }
    }
}

@Composable
private fun ClientSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = "Buscar cliente por nome ou telefone" },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.onSurface,
        ),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        interactionSource = interactionSource,
        decorationBox = { innerTextField ->
            Surface(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    1.dp,
                    if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(start = 16.dp, end = if (query.isNotEmpty()) 4.dp else 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Box(
                        modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (query.isEmpty()) {
                            Text(
                                text = "Buscar por nome ou telefone",
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        innerTextField()
                    }
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { onQueryChange("") }) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Limpar busca",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
    )
}

private fun Modifier.groupedClientsCardItem(
    isFirst: Boolean,
    isLast: Boolean,
    backgroundColor: Color,
    borderColor: Color,
    borderWidth: Dp = 1.dp,
): Modifier {
    val shape = when {
        isFirst && isLast -> CLIENTS_CARD_SHAPE_SINGLE
        isFirst -> CLIENTS_CARD_SHAPE_TOP
        isLast -> CLIENTS_CARD_SHAPE_BOTTOM
        else -> RectangleShape
    }
    return this
        .clip(shape)
        .background(backgroundColor, shape)
        .drawWithCache {
            val stroke = borderWidth.toPx()
            val half = stroke / 2f
            val w = size.width
            val h = size.height
            val maxR = minOf(CLIENTS_CARD_CORNER_RADIUS.toPx(), w / 2f, h / 2f)
            val r = (maxR - half).coerceAtLeast(0f)
            val path = when {
                w <= stroke || h <= 0f -> null
                isFirst && isLast -> null
                isFirst -> Path().apply {
                    moveTo(half, h)
                    lineTo(half, half + r)
                    if (r > 0f) {
                        arcTo(
                            rect = Rect(half, half, half + 2f * r, half + 2f * r),
                            startAngleDegrees = 180f,
                            sweepAngleDegrees = 90f,
                            forceMoveTo = false,
                        )
                    }
                    lineTo(w - half - r, half)
                    if (r > 0f) {
                        arcTo(
                            rect = Rect(w - half - 2f * r, half, w - half, half + 2f * r),
                            startAngleDegrees = 270f,
                            sweepAngleDegrees = 90f,
                            forceMoveTo = false,
                        )
                    }
                    lineTo(w - half, h)
                }
                isLast -> Path().apply {
                    moveTo(half, 0f)
                    lineTo(half, h - half - r)
                    if (r > 0f) {
                        arcTo(
                            rect = Rect(half, h - half - 2f * r, half + 2f * r, h - half),
                            startAngleDegrees = 180f,
                            sweepAngleDegrees = -90f,
                            forceMoveTo = false,
                        )
                    }
                    lineTo(w - half - r, h - half)
                    if (r > 0f) {
                        arcTo(
                            rect = Rect(w - half - 2f * r, h - half - 2f * r, w - half, h - half),
                            startAngleDegrees = 90f,
                            sweepAngleDegrees = -90f,
                            forceMoveTo = false,
                        )
                    }
                    lineTo(w - half, 0f)
                }
                else -> null
            }
            val strokeStyle = Stroke(width = stroke)
            onDrawWithContent {
                drawContent()
                if (w <= stroke || h <= 0f) return@onDrawWithContent
                when {
                    isFirst && isLast -> {
                        drawRoundRect(
                            color = borderColor,
                            topLeft = Offset(half, half),
                            size = Size(w - stroke, (h - stroke).coerceAtLeast(0f)),
                            cornerRadius = CornerRadius(r, r),
                            style = strokeStyle,
                        )
                    }
                    path != null -> {
                        drawPath(path = path, color = borderColor, style = strokeStyle)
                    }
                    else -> {
                        drawLine(
                            color = borderColor,
                            start = Offset(half, 0f),
                            end = Offset(half, h),
                            strokeWidth = stroke,
                        )
                        drawLine(
                            color = borderColor,
                            start = Offset(w - half, 0f),
                            end = Offset(w - half, h),
                            strokeWidth = stroke,
                        )
                    }
                }
            }
        }
}

@Composable
private fun ClientRow(
    client: ClientEntity,
    formattedPhone: String,
    lastOrderLabel: String,
    savedAddressText: String?,
    age18Confirmed: Boolean,
    waiting: Boolean,
    narrowRow: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val initials = remember(client.name) { nameInitials(client.name) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(CLIENT_ROW_PADDING),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(if (waiting) BarberColors.WaitingAvatar else MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = initials,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = if (waiting) BarberColors.WaitingTitle else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = client.name,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (narrowRow) 2 else 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = formattedPhone.ifEmpty { "Sem telefone" },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (narrowRow) 2 else 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (waiting) {
                // O que o dono precisa saber agora: o robô está parado nessa pessoa.
                WaitingStatusLine()
            }
            Text(
                text = lastOrderLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (narrowRow) 2 else 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (savedAddressText != null) {
                Text(
                    text = savedAddressText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (age18Confirmed) {
                Age18ConfirmedBadge(modifier = Modifier.padding(top = 2.dp))
            }
        }
    }
}

/** "● Robô parado — esperando atendimento", em âmbar, sob o telefone do cliente. */
@Composable
private fun WaitingStatusLine() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(BarberColors.WaitingDot))
        Text(
            text = WAITING_STATUS_TEXT,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium),
            color = BarberColors.WaitingText,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal const val WAITING_STATUS_TEXT = "Robô parado — esperando atendimento"
internal const val WAITING_HELP_TEXT = "Pediram para falar com a loja. Enquanto você não devolver, o robô só avisa o cliente que a loja vai responder."
internal const val WAITING_RETURN_LABEL = "Devolver ao robô"

/**
 * Cartão do topo da tela Clientes: quem pediu a loja e está esperando, cada um com o botão "Devolver ao robô". Os botões
 * têm no mínimo 48dp e descem para baixo do nome quando a letra está grande ou a tela estreita.
 */
@Composable
private fun WaitingForStoreCard(
    waiting: List<WaitingForStore>,
    nowEpochMs: Long,
    busy: Boolean,
    stackButton: Boolean,
    onReturn: (WaitingForStore) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = CLIENTS_CARD_SHAPE_SINGLE,
        color = BarberColors.WaitingCard,
        border = BorderStroke(1.dp, BarberColors.WaitingBorder),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Esperando atendimento (${waiting.size})",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = BarberColors.WaitingTitle,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = WAITING_HELP_TEXT,
                    style = MaterialTheme.typography.bodyMedium,
                    color = BarberColors.WaitingHelp,
                )
            }
            waiting.forEachIndexed { index, request ->
                if (index > 0) HorizontalDivider(thickness = 1.dp, color = BarberColors.WaitingBorder.copy(alpha = 0.4f))
                WaitingForStoreRow(
                    request = request,
                    askedAgo = formatAskedAgo(request.requestedAt, nowEpochMs),
                    busy = busy,
                    stackButton = stackButton,
                    onReturn = { onReturn(request) },
                )
            }
        }
    }
}

@Composable
private fun WaitingForStoreRow(
    request: WaitingForStore,
    askedAgo: String,
    busy: Boolean,
    stackButton: Boolean,
    onReturn: () -> Unit,
) {
    val initials = remember(request.name) { nameInitials(request.name) }
    @Composable
    fun Identity(modifier: Modifier) {
        Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                modifier = Modifier.size(40.dp).clip(CircleShape).background(BarberColors.WaitingAvatar),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = initials,
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium),
                    color = BarberColors.WaitingTitle,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = request.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = askedAgo,
                    style = MaterialTheme.typography.bodyMedium,
                    color = BarberColors.WaitingHelp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    @Composable
    fun ReturnButton(modifier: Modifier) {
        Button(
            onClick = onReturn,
            enabled = !busy,
            modifier = modifier
                .heightIn(min = 48.dp)
                .semantics { contentDescription = "$WAITING_RETURN_LABEL: ${request.name}" },
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = Color.White),
        ) {
            Text(WAITING_RETURN_LABEL, maxLines = 2, textAlign = TextAlign.Center)
        }
    }
    if (stackButton) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Identity(Modifier.fillMaxWidth())
            ReturnButton(Modifier.fillMaxWidth())
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Identity(Modifier.weight(1f))
            ReturnButton(Modifier)
        }
    }
}

@Composable
private fun Age18ConfirmedBadge(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.tertiaryContainer,
    ) {
        Text(
            text = AGE_18_CONFIRMED_LABEL,
            style = MaterialTheme.typography.labelMedium.copy(
                letterSpacing = 0.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = BarberColors.OkText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun EmptyClientsCard(
    title: String,
    detail: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (actionLabel != null && onAction != null) {
                TextButton(
                    onClick = onAction,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(actionLabel, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}
