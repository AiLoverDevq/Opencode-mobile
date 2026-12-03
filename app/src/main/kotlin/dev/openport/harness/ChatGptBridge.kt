package dev.openport.harness

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.openport.harness.engine.*
import dev.openport.harness.engine.mcp.*
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Chave de runtime do túnel cifrada com AES-GCM do Android Keystore. Nunca volta para a tela,
 * nunca vai para log, backup (allowBackup=false no host) ou para o ChatGPT.
 */
class DeviceSecretStore(context: Context) {
    private val prefs = context.getSharedPreferences("chatgpt-bridge-secret", Context.MODE_PRIVATE)

    fun has(): Boolean = prefs.contains(FIELD)

    fun save(value: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val sealed = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        prefs.edit().putString(FIELD, Base64.encodeToString(sealed, Base64.NO_WRAP)).apply()
    }

    fun load(): String? {
        val sealed = Base64.decode(prefs.getString(FIELD, null) ?: return null, Base64.NO_WRAP)
        if (sealed.size <= IV_BYTES) return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, IV_BYTES))
        return String(cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES), Charsets.UTF_8)
    }

    fun clear() {
        prefs.edit().remove(FIELD).apply()
        runCatching { KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(ALIAS) }
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build(),
            )
        }.generateKey()
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "opencode-chatgpt-tunnel-runtime"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val FIELD = "runtime-key"
        const val IV_BYTES = 12
    }
}

/**
 * Ponte ChatGPT web → ferramentas do celular pelo Secure MCP Tunnel oficial da OpenAI.
 * Só existe enquanto a tela está aberta: sair, revogar ou expirar fecha o túnel e limpa as aprovações.
 */
class ChatGptBridgeController(
    private val context: Context,
    private val workspaceRoot: File,
    private val stateRoot: File,
    private val approvals: ApprovalGateway,
    private val shell: ShellRunner,
    private val denyPendingApproval: () -> Unit,
) {
    private val prefs = context.getSharedPreferences("chatgpt-bridge", Context.MODE_PRIVATE)
    private val secrets = DeviceSecretStore(context)
    private val main = Handler(Looper.getMainLooper())
    private val session = BridgeSession()
    private var stop: CancellationSignal? = null
    private var host: HarnessToolHost? = null

    var tunnelId by mutableStateOf(prefs.getString("tunnel-id", "") ?: "")
    var keySaved by mutableStateOf(secrets.has())
    var allowEdits by mutableStateOf(false)
    var allowShell by mutableStateOf(false)
    var minutes by mutableIntStateOf(30)
    var active by mutableStateOf(false)
        private set
    var status by mutableStateOf("Desligado · nada do celular está acessível ao ChatGPT")
        private set
    var problem by mutableStateOf(false)
        private set
    var remainingMs by mutableLongStateOf(0L)
        private set
    val audit = mutableStateListOf<BridgeAuditEntry>()

    init {
        session.onRevoke { reason -> ui { finishSession(reason) } }
    }

    fun saveTunnelId(value: String) {
        val clean = value.trim()
        require(TunnelConfig.isValidTunnelId(clean)) { "tunnel_id inválido. Copie-o de platform.openai.com → Tunnels." }
        tunnelId = clean
        prefs.edit().putString("tunnel-id", clean).apply()
    }

    fun saveKey(value: String) {
        val clean = value.trim()
        require(clean.length >= 20 && clean.none { it.isWhitespace() }) { "Chave de runtime inválida." }
        secrets.save(clean)
        keySaved = true
    }

    fun forgetKey() {
        revoke("Chave apagada")
        secrets.clear()
        keySaved = false
    }

    /** Só é chamado pelo botão do diálogo de consentimento, com a caixa marcada. */
    fun start(userConsented: Boolean) {
        if (active) return
        val config = TunnelConfig(tunnelId, secrets.load() ?: error("Salve a chave de runtime primeiro."), CLIENT_VERSION)
        val capabilities = buildSet {
            add(EffectClass.READ); add(EffectClass.PLAN_STATE)
            if (allowEdits) add(EffectClass.WORKSPACE_WRITE)
            if (allowShell) add(EffectClass.SHELL)
        }
        val exposed = McpToolBridge.READ_TOOLS +
            (if (allowEdits) McpToolBridge.EDIT_TOOLS else emptySet()) +
            (if (allowShell) McpToolBridge.SHELL_TOOLS else emptySet())
        val remoteApprovals = ApprovalGateway { request ->
            if (!session.isActive()) ApprovalDecision.DENY
            else approvals.request(request.copy(title = "ChatGPT web pede: ${request.title}"))
        }
        val toolHost = HarnessToolHost(
            ToolHostConfig(
                workspaceRoot, File(stateRoot, "chatgpt-bridge"), PermissionMode.ASK, capabilities,
                approvalTimeoutMs = 90_000, confirmReads = true,
            ),
            remoteApprovals,
            shell = if (allowShell) shell else null,
        )
        session.grant(userConsented, minutes * 60_000L)
        val signal = CancellationSignal()
        stop = signal
        host = toolHost
        audit.clear()
        active = true
        problem = false
        status = "Conectando ao túnel…"
        tick()
        val bridge = McpToolBridge(toolHost, session, exposed, CLIENT_VERSION) { entry ->
            ui { audit.add(0, entry); if (audit.size > 40) audit.removeAt(audit.lastIndex) }
        }
        val client = TunnelClient(config, bridge::handle, onState = { state -> ui { show(state) } })
        Thread({
            when (val check = client.checkTunnel()) {
                is TunnelState.Stopped -> { ui { show(check) }; session.revoke(check.reason); return@Thread }
                else -> ui { show(check) }
            }
            client.run(signal) { session.isActive() }
        }, "chatgpt-tunnel").apply { isDaemon = true }.start()
    }

    fun revoke(reason: String = "Revogado por você") = session.revoke(reason)

    private fun finishSession(reason: String) {
        stop?.cancel(); stop = null
        host?.closeSession(); host = null
        denyPendingApproval()
        active = false
        remainingMs = 0
        if (!problem) status = "Desligado · $reason"
    }

    private fun show(state: TunnelState) {
        if (!active) return
        when (state) {
            TunnelState.Connecting -> status = "Conectando ao túnel…"
            TunnelState.Online -> { problem = false; status = "Conectado · aguardando pedidos do ChatGPT" }
            is TunnelState.Retrying -> status = "Tentando de novo · ${state.reason}"
            is TunnelState.Stopped -> { problem = state.authProblem || state.reason != "Sessão encerrada."; status = state.reason }
        }
    }

    private fun tick() {
        main.postDelayed({
            if (!active) return@postDelayed
            remainingMs = session.remainingMs()
            if (remainingMs <= 0) session.revoke("A sessão expirou") else tick()
        }, 1_000)
        remainingMs = session.remainingMs()
    }

    private fun ui(action: () -> Unit) = main.post(action)

    companion object {
        const val CLIENT_VERSION = "0.8.0-harness"
    }
}

@Composable
fun ColumnScope.ChatGptScreen(bridge: ChatGptBridgeController, onError: (String?) -> Unit) {
    var tunnelInput by remember { mutableStateOf(bridge.tunnelId) }
    var keyInput by remember { mutableStateOf("") }
    var consent by remember { mutableStateOf(false) }
    val minutesOptions = listOf(15, 30, 60)
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("ChatGPT web", style = MaterialTheme.typography.headlineMedium)
        Text("Ferramentas do celular no ChatGPT via Secure MCP Tunnel oficial", color = OriginalColors.muted, fontSize = 12.sp)

        Surface(shape = RoundedCornerShape(10.dp), color = OriginalColors.surface, border = BorderStroke(1.dp, if (bridge.active) OriginalColors.accent else OriginalColors.line)) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (bridge.active) "Sessão ativa" else "Sessão desligada", color = if (bridge.problem) OriginalColors.error else if (bridge.active) OriginalColors.success else OriginalColors.muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    if (bridge.active) Text("expira em ${bridge.remainingMs / 60_000}:${((bridge.remainingMs / 1000) % 60).toString().padStart(2, '0')}", color = OriginalColors.muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                }
                Text(bridge.status, fontSize = 14.sp, modifier = Modifier.semantics { contentDescription = "Estado da ponte ChatGPT" })
                if (bridge.active) Button(onClick = { bridge.revoke() }, shape = RoundedCornerShape(10.dp), colors = ButtonDefaults.buttonColors(containerColor = OriginalColors.error)) { Text("Revogar agora") }
            }
        }

        if (!bridge.active) {
            Text("1 · Túnel", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(tunnelInput, { tunnelInput = it.trim() }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("tunnel_id") },
                supportingText = { Text(if (tunnelInput.isEmpty() || TunnelConfig.isValidTunnelId(tunnelInput)) "Criado em platform.openai.com → Settings → Tunnels" else "Formato: tunnel_ + 32 letras minúsculas/dígitos") },
                isError = tunnelInput.isNotEmpty() && !TunnelConfig.isValidTunnelId(tunnelInput))
            if (bridge.keySaved) Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Chave de runtime salva e cifrada neste aparelho", color = OriginalColors.success, fontSize = 13.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { bridge.forgetKey() }) { Text("Apagar") }
            } else {
                OutlinedTextField(keyInput, { keyInput = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Chave de runtime (Tunnels Read + Use)") },
                    visualTransformation = PasswordVisualTransformation(), supportingText = { Text("Fica só no celular. Nunca cole em chat.") })
            }

            Text("2 · O que o ChatGPT pode pedir", style = MaterialTheme.typography.titleMedium)
            Permission("Ler arquivos da pasta de trabalho", "read, glob, grep, todoread", checked = true, enabled = false) {}
            Permission("Editar arquivos da pasta", "write, edit, patch", bridge.allowEdits) { bridge.allowEdits = it }
            Permission("Executar comandos no shell", "bash · desligado por padrão", bridge.allowShell) { bridge.allowShell = it }
            Text("Rede e subagentes nunca são expostos. Cada chamada abre um pedido de aprovação aqui (modo ask).", color = OriginalColors.muted, fontSize = 12.sp)

            Text("3 · Duração da sessão", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                minutesOptions.forEach { m -> FilterChip(selected = bridge.minutes == m, onClick = { bridge.minutes = m }, label = { Text("$m min") }) }
            }
            Button(
                onClick = {
                    runCatching {
                        bridge.saveTunnelId(tunnelInput)
                        if (!bridge.keySaved) { bridge.saveKey(keyInput); keyInput = "" }
                        consent = true
                    }.onFailure { onError(it.message) }
                },
                enabled = tunnelInput.isNotEmpty() && (bridge.keySaved || keyInput.isNotBlank()),
                shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth(),
            ) { Text("Autorizar sessão") }
        } else {
            Text("Chamadas desta sessão", style = MaterialTheme.typography.titleMedium)
            if (bridge.audit.isEmpty()) Text("Nenhuma chamada ainda.", color = OriginalColors.muted, fontSize = 13.sp)
            bridge.audit.forEach { e ->
                Text("${e.tool} · ${e.status}${e.errorCode?.let { " · $it" } ?: ""} · ${e.durationMs} ms", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            }
        }

        Surface(shape = RoundedCornerShape(10.dp), color = OriginalColors.surface) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Parear no navegador", color = OriginalColors.accent, fontSize = 13.sp)
                PAIRING_STEPS.forEachIndexed { i, step -> Text("${i + 1}. $step", fontSize = 13.sp) }
            }
        }
    }

    if (consent) {
        var understood by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { consent = false },
            title = { Text("Autorizar o ChatGPT web por ${bridge.minutes} min?") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Enquanto esta tela estiver aberta, o ChatGPT poderá pedir:")
                Text("• ler arquivos da pasta de trabalho" + (if (bridge.allowEdits) "\n• editar arquivos" else "") + (if (bridge.allowShell) "\n• executar comandos no shell" else ""), fontSize = 13.sp)
                Text("Cada pedido aparece aqui para você permitir ou negar. Você pode revogar a qualquer momento.", color = OriginalColors.muted, fontSize = 12.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(understood, { understood = it })
                    Text("Entendo e quero continuar", fontSize = 13.sp)
                }
            } },
            confirmButton = { TextButton(onClick = { runCatching { bridge.start(userConsented = understood) }.onFailure { onError(it.message) }; consent = false }, enabled = understood) { Text("Autorizar") } },
            dismissButton = { TextButton(onClick = { consent = false }) { Text("Voltar") } },
        )
    }
}

@Composable
private fun Permission(title: String, detail: String, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp)
            Text(detail, color = OriginalColors.muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
        }
        Switch(checked, change, enabled = enabled)
    }
}

val PAIRING_STEPS = listOf(
    "Em platform.openai.com → Settings → Tunnels, crie um túnel e associe-o ao seu workspace do ChatGPT.",
    "Crie uma chave de API restrita com Tunnels Read + Use e salve-a acima (só no celular).",
    "Autorize a sessão aqui e deixe esta tela aberta.",
    "Em chatgpt.com/plugins → + → Adicionar servidor MCP personalizado → Conexão: Túnel → escolha o túnel.",
    "Autenticação: Sem autenticação. Marque “Entendo e quero continuar” e crie o plugin.",
    "Na conversa, digite @ e escolha o plugin. Aprove cada pedido aqui.",
)
