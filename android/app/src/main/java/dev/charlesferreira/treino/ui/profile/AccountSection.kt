package dev.charlesferreira.treino.ui.profile

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.charlesferreira.treino.appContainer
import dev.charlesferreira.treino.sync.Account
import dev.charlesferreira.treino.sync.ApiException
import dev.charlesferreira.treino.sync.SyncManager
import dev.charlesferreira.treino.sync.SyncStatus
import dev.charlesferreira.treino.ui.components.Card
import dev.charlesferreira.treino.ui.components.CardRow
import dev.charlesferreira.treino.ui.components.GhostButton
import dev.charlesferreira.treino.ui.components.SectionLabel
import dev.charlesferreira.treino.ui.components.TText
import dev.charlesferreira.treino.ui.theme.TreinoColors
import dev.charlesferreira.treino.ui.theme.TreinoType
import dev.charlesferreira.treino.ui.today.Sheet
import dev.charlesferreira.treino.ui.today.SheetTitle
import dev.charlesferreira.treino.ui.workouts.DangerColor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class AccountViewModel(private val sync: SyncManager) : ViewModel() {
    val account: StateFlow<Account?> = sync.accounts.account
    val status: StateFlow<SyncStatus> = sync.status
    private val _deleteError = MutableStateFlow<String?>(null)
    val deleteError: StateFlow<String?> = _deleteError.asStateFlow()

    fun syncNow() {
        if (status.value != SyncStatus.Running) viewModelScope.launch { sync.syncNow() }
    }

    fun signOut() {
        viewModelScope.launch { sync.signOut() }
    }

    fun deleteAccount(onDone: () -> Unit) {
        _deleteError.value = null
        viewModelScope.launch {
            try {
                sync.deleteAccount()
                onDone()
            } catch (e: ApiException) {
                _deleteError.value = if (e.offline) "Sem conexão." else "Não deu certo. Tente de novo."
            }
        }
    }
}

/** "Conta" on the Profile: sign in, or the connected account with its last sync, Sair and Apagar conta. */
@Composable
fun AccountSection(onSignIn: () -> Unit) {
    val container = appContainer()
    val vm = viewModel { AccountViewModel(container.sync) }
    val account by vm.account.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    var confirmDelete by rememberSaveable { mutableStateOf(false) }

    SectionLabel("Conta")
    Card {
        val a = account
        if (a == null) {
            CardRow("Entrar", subtitle = "sincroniza seus treinos", onClick = onSignIn, trailing = { Chevron() })
        } else {
            CardRow(a.email, subtitle = syncLine(status, a.lastSyncAt), onClick = vm::syncNow)
            CardRow("Sair", divider = true, onClick = vm::signOut)
            CardRow("Apagar conta", divider = true, onClick = { confirmDelete = true })
        }
    }
    if (confirmDelete) {
        DeleteAccountSheet(
            error = vm.deleteError.collectAsStateWithLifecycle().value,
            onConfirm = { vm.deleteAccount { confirmDelete = false } },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun DeleteAccountSheet(error: String?, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    Sheet(onDismiss) {
        SheetTitle("Apagar conta?")
        TText(
            "A conta e os treinos guardados no servidor são apagados. Este celular continua com os seus dados. Não pode ser desfeito.",
            style = TreinoType.Body,
            color = TreinoColors.TextDim,
        )
        error?.let { TText(it, style = TreinoType.Body, color = TreinoColors.AccentLight) }
        GhostButton("Apagar conta", onClick = onConfirm, contentColor = DangerColor)
        GhostButton("Cancelar", onClick = onDismiss)
    }
}

private val time = DateTimeFormatter.ofPattern("HH:mm")
private val day = DateTimeFormatter.ofPattern("dd/MM 'às' HH:mm")

internal fun syncLine(status: SyncStatus, lastSyncAt: Long?, zone: ZoneId = ZoneId.systemDefault()): String = when (status) {
    SyncStatus.Running -> "sincronizando…"
    SyncStatus.Offline -> "sem conexão"
    is SyncStatus.Failed -> "não sincronizou, toque para tentar"
    SyncStatus.Idle -> lastSyncAt?.let {
        val at = Instant.ofEpochMilli(it).atZone(zone)
        if (at.toLocalDate() == LocalDate.now(zone)) "sincronizado hoje às ${time.format(at)}" else "sincronizado em ${day.format(at)}"
    } ?: "toque para sincronizar"
}
