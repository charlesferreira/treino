package dev.charlesferreira.treino.sync

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.charlesferreira.treino.appContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.TimeUnit

/** Where the last sync stands, for the Profile. */
sealed interface SyncStatus {
    data object Idle : SyncStatus
    data object Running : SyncStatus
    data object Offline : SyncStatus
    data class Failed(val message: String) : SyncStatus
}

/**
 * Sign-in state and sync. Signed out, nothing goes anywhere and the app works as before; signing in
 * turns sync on: when the app opens and when a workout ends ([request]), and every 6 hours with
 * network ([PERIODIC]).
 */
class SyncManager(
    context: Context,
    val api: HttpTreinoApi,
    private val engine: SyncEngine,
    val accounts: AccountStore,
    private val scope: CoroutineScope,
) {
    private val app = context.applicationContext
    private val work get() = WorkManager.getInstance(app)
    private val _status = MutableStateFlow<SyncStatus>(SyncStatus.Idle)
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    /** False when the build has no API_BASE_URL: the sign-in screen says so. */
    val configured get() = api.configured

    /**
     * A sync now, while the app is open; if it cannot reach the server, a one-time job runs it as
     * soon as there is network. Nothing when signed out.
     */
    fun request() {
        if (accounts.account.value == null) return
        scope.launch {
            when (syncNow()) {
                SyncStatus.Offline, is SyncStatus.Failed -> {
                    val job = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(online).build()
                    work.enqueueUniqueWork(ONE_TIME, ExistingWorkPolicy.REPLACE, job)
                }
                else -> Unit
            }
        }
    }

    /** Runs a sync now. Signs out if the server no longer knows the token. */
    suspend fun syncNow(): SyncStatus {
        val token = accounts.token ?: return SyncStatus.Idle.also { _status.value = it }
        _status.value = SyncStatus.Running
        val result = try {
            val r = engine.sync(token)
            Log.i(TAG, "synced: $r")
            accounts.markSynced(System.currentTimeMillis())
            SyncStatus.Idle
        } catch (e: ApiException) {
            Log.w(TAG, "sync failed: ${e.status} ${e.code} ${e.message}")
            when {
                e.offline -> SyncStatus.Offline
                e.status == 401 -> SyncStatus.Idle.also { forget() }
                else -> SyncStatus.Failed(e.code ?: "HTTP ${e.status}")
            }
        }
        _status.value = result
        return result
    }

    /** After the server accepted the sign-in: everything here goes up, everything there comes down. */
    suspend fun signedIn(signedIn: SignedIn) {
        val previous = accounts.account.value
        if (previous != null && previous.userId != signedIn.user.id) engine.reset()
        accounts.save(signedIn)
        engine.startOver()
        engine.seedAll()
        work.enqueueUniquePeriodicWork(
            PERIODIC,
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SyncWorker>(6, TimeUnit.HOURS).setConstraints(online).build(),
        )
        syncNow()
    }

    /** "Sair": the data stays on the phone; sync stops. */
    suspend fun signOut() {
        accounts.token?.let { token -> runCatching { api.signOut(token) } }
        forget()
    }

    /** "Apagar conta": the server deletes the account and its data. Throws [ApiException]. */
    suspend fun deleteAccount() {
        val token = accounts.token ?: return forget()
        api.deleteAccount(token)
        forget()
    }

    private suspend fun forget() {
        accounts.clear()
        engine.reset()
        work.cancelUniqueWork(PERIODIC)
        work.cancelUniqueWork(ONE_TIME)
        _status.value = SyncStatus.Idle
    }

    private companion object {
        const val TAG = "TreinoSync"
        const val PERIODIC = "sync-periodic"
        const val ONE_TIME = "sync-now"
        val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    }
}

/** The WorkManager side of [SyncManager]: offline and server errors try again later. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = when (applicationContext.appContainer.sync.syncNow()) {
        SyncStatus.Idle, SyncStatus.Running -> Result.success()
        SyncStatus.Offline, is SyncStatus.Failed -> if (runAttemptCount < 5) Result.retry() else Result.failure()
    }
}
