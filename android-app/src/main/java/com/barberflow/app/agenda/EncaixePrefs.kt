package com.barberflow.app.agenda

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

private const val PREFS_NAME = "barber_flow_agenda"
private const val KEY_PERMITIR_ENCAIXE = "permitir_encaixe"
private const val DEFAULT_PERMITIR_ENCAIXE = true

private fun encaixePrefs(context: Context): SharedPreferences =
    (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

fun permitirEncaixe(context: Context): Boolean =
    encaixePrefs(context).getBoolean(KEY_PERMITIR_ENCAIXE, DEFAULT_PERMITIR_ENCAIXE)

fun salvarPermitirEncaixe(context: Context, v: Boolean): Boolean =
    encaixePrefs(context).edit().putBoolean(KEY_PERMITIR_ENCAIXE, v).commit()

fun limparPermitirEncaixe(context: Context): Boolean =
    encaixePrefs(context).edit().clear().commit()

internal fun aplicarToggleEncaixe(
    context: Context,
    valorAtual: Boolean,
    novoValor: Boolean,
): Boolean = if (salvarPermitirEncaixe(context, novoValor)) {
    permitirEncaixe(context)
} else {
    valorAtual
}

@Composable
private fun rememberPermitirEncaixeMutableState(context: Context): MutableState<Boolean> {
    val lifecycleOwner = LocalLifecycleOwner.current
    val state = remember(context) { mutableStateOf(permitirEncaixe(context)) }
    DisposableEffect(context, lifecycleOwner) {
        val prefs = encaixePrefs(context)
        val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == KEY_PERMITIR_ENCAIXE) {
                state.value = permitirEncaixe(context)
            }
        }
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                state.value = permitirEncaixe(context)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        state.value = permitirEncaixe(context)
        onDispose {
            prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
        }
    }
    return state
}

@Composable
internal fun rememberPermitirEncaixe(): State<Boolean> {
    val context = LocalContext.current
    return rememberPermitirEncaixeMutableState(context)
}

@Composable
internal fun rememberPermitirEncaixeControl(): Pair<Boolean, (Boolean) -> Unit> {
    val context = LocalContext.current
    val state = rememberPermitirEncaixeMutableState(context)
    return state.value to { novoValor ->
        val valorAnterior = state.value
        state.value = aplicarToggleEncaixe(context, valorAnterior, novoValor)
    }
}
