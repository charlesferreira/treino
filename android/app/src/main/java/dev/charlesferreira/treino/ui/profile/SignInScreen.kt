package dev.charlesferreira.treino.ui.profile

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import dev.charlesferreira.treino.BuildConfig
import dev.charlesferreira.treino.appContainer
import dev.charlesferreira.treino.sync.ApiException
import dev.charlesferreira.treino.sync.SignedIn
import dev.charlesferreira.treino.sync.SyncManager
import dev.charlesferreira.treino.ui.components.GhostButton
import dev.charlesferreira.treino.ui.components.PrimaryButton
import dev.charlesferreira.treino.ui.components.TText
import dev.charlesferreira.treino.ui.components.TextInput
import dev.charlesferreira.treino.ui.screens.SubScreenHeader
import dev.charlesferreira.treino.ui.theme.TreinoColors
import dev.charlesferreira.treino.ui.theme.TreinoType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Where the sign-in stands: the two ways in, then the e-mail, then the code sent to it. */
data class SignInUi(
    val step: Step = Step.CHOOSE,
    val email: String = "",
    val code: String = "",
    val busy: Boolean = false,
    val error: String? = null,
) {
    enum class Step { CHOOSE, EMAIL, CODE }
}

class SignInViewModel(private val sync: SyncManager) : ViewModel() {
    private val _ui = MutableStateFlow(SignInUi())
    val ui: StateFlow<SignInUi> = _ui.asStateFlow()

    fun setEmail(email: String) = _ui.update { it.copy(email = email.trim(), error = null) }
    fun setCode(code: String) = _ui.update { it.copy(code = code.filter(Char::isDigit).take(6), error = null) }
    fun useEmail() = _ui.update { it.copy(step = SignInUi.Step.EMAIL, error = null) }

    /** Back inside the flow; false when already at the start (the screen closes). */
    fun back(): Boolean {
        val step = _ui.value.step
        if (step == SignInUi.Step.CHOOSE) return false
        _ui.update { it.copy(step = if (step == SignInUi.Step.CODE) SignInUi.Step.EMAIL else SignInUi.Step.CHOOSE, code = "", error = null) }
        return true
    }

    fun sendCode() = run {
        sync.api.startEmail(_ui.value.email)
        _ui.update { it.copy(step = SignInUi.Step.CODE, code = "") }
    }

    fun verify(onDone: () -> Unit) = run {
        finish(sync.api.verifyEmail(_ui.value.email, _ui.value.code), onDone)
    }

    fun google(context: Context, onDone: () -> Unit) = run {
        val option = GetSignInWithGoogleOption.Builder(BuildConfig.GOOGLE_WEB_CLIENT_ID).build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
        val idToken = try {
            val credential = CredentialManager.create(context).getCredential(context, request).credential
            if (credential !is CustomCredential || credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                throw ApiException(0, "google_failed")
            }
            GoogleIdTokenCredential.createFrom(credential.data).idToken
        } catch (_: GetCredentialCancellationException) {
            return@run
        } catch (_: NoCredentialException) {
            throw ApiException(0, "no_google_account")
        } catch (_: GetCredentialException) {
            throw ApiException(0, "google_failed")
        }
        finish(sync.api.signInWithGoogle(idToken), onDone)
    }

    private suspend fun finish(signedIn: SignedIn, onDone: () -> Unit) {
        sync.signedIn(signedIn)
        onDone()
    }

    private fun run(block: suspend () -> Unit) {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            val error = try {
                block()
                null
            } catch (e: ApiException) {
                message(e)
            }
            _ui.update { it.copy(busy = false, error = error) }
        }
    }

    private fun message(e: ApiException): String = when {
        e.code == "not_configured" -> "Servidor não configurado neste build."
        e.code == "no_google_account" -> "Nenhuma conta Google neste celular."
        e.code == "google_failed" -> "Não deu para entrar com o Google."
        e.offline -> "Sem conexão."
        e.status == 403 -> "Este e-mail não tem acesso."
        e.status == 429 -> "Muitas tentativas. Tente mais tarde."
        e.status == 401 && _ui.value.step == SignInUi.Step.CODE -> "Código errado."
        e.status == 410 -> "Código expirado. Peça outro."
        e.status == 400 -> "Confira o e-mail."
        else -> "Não deu certo. Tente de novo."
    }
}

/**
 * "Entrar": Google (Credential Manager) or a 6-digit code sent by e-mail. Signing in turns sync on;
 * the app keeps working without it. Not in the design; built from the onboarding's parts.
 */
@Composable
fun SignInScreen(onBack: () -> Unit, onDone: () -> Unit) {
    val container = appContainer()
    val vm = viewModel { SignInViewModel(container.sync) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val back = { if (!vm.back()) onBack() }
    androidx.activity.compose.BackHandler(enabled = ui.step != SignInUi.Step.CHOOSE) { back() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(ui.step) { if (ui.step != SignInUi.Step.CHOOSE) focus.requestFocus() }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SubScreenHeader("Entrar", back)
        Column(Modifier.padding(horizontal = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (ui.step) {
                SignInUi.Step.CHOOSE -> {
                    TText("Sincronize seus treinos.", style = TreinoType.Title, modifier = Modifier.padding(top = 12.dp, bottom = 8.dp))
                    if (BuildConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank()) {
                        PrimaryButton("Continuar com Google", onClick = { vm.google(context, onDone) }, enabled = !ui.busy)
                    }
                    if (BuildConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank()) {
                        GhostButton("Entrar com e-mail", onClick = vm::useEmail, enabled = !ui.busy, height = 54.dp)
                    } else {
                        PrimaryButton("Entrar com e-mail", onClick = vm::useEmail, enabled = !ui.busy)
                    }
                }
                SignInUi.Step.EMAIL -> {
                    Label("E-mail")
                    TextInput(
                        value = ui.email,
                        onValueChange = vm::setEmail,
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                        placeholder = "voce@email.com",
                        height = 54.dp,
                        fontSize = 17.sp,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { vm.sendCode() }),
                    )
                    PrimaryButton("Enviar código", onClick = vm::sendCode, enabled = !ui.busy && "@" in ui.email)
                }
                SignInUi.Step.CODE -> {
                    Label("Código enviado para ${ui.email}")
                    TextInput(
                        value = ui.code,
                        onValueChange = vm::setCode,
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                        placeholder = "000000",
                        height = 54.dp,
                        fontSize = 22.sp,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (ui.code.length == 6) vm.verify(onDone) }),
                    )
                    PrimaryButton("Entrar", onClick = { vm.verify(onDone) }, enabled = !ui.busy && ui.code.length == 6)
                    GhostButton("Reenviar código", onClick = vm::sendCode, enabled = !ui.busy)
                }
            }
            ui.error?.let { TText(it, style = TreinoType.Body.copy(fontSize = 14.sp, lineHeight = 20.sp), color = TreinoColors.AccentLight) }
        }
    }
}

@Composable
private fun Label(text: String) =
    TText(text, style = TreinoType.Label.copy(fontSize = 14.sp, lineHeight = 20.sp), modifier = Modifier.padding(top = 12.dp))
