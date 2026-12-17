package com.barberflow.app.adega.ui

import androidx.compose.runtime.Composable
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.screens.AppData
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.ui.shell.ScreenColumn
import com.barberflow.app.ui.shell.TabHeader

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun PedidosScreen(db: AppDatabase, data: AppData, host: ScreenHost) {
    ScreenColumn {
        TabHeader(
            overline = "Adega Flow",
            title = "Pedidos",
            onOpenInstalacao = host::openInstalacao,
        )
    }
}
