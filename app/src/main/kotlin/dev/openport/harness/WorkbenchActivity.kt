package dev.openport.harness

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.openport.harness.engine.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.nio.file.Files
import java.util.concurrent.*
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The only authored Android screen. The original launcher/chat/config remain compiled host code. */
class WorkbenchActivity : ComponentActivity() {
    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(HarnessResourceContext(base))
    }
    override fun getTheme(): android.content.res.Resources.Theme = baseContext.theme
    override fun getAssets(): android.content.res.AssetManager = applicationContext.assets
    private lateinit var workspace: Workspace
    private lateinit var runtime: LocalRuntime
    private lateinit var bridge: ChatGptBridgeController
    /** Um pedido de aprovação por vez, venha do agente local ou do ChatGPT web. */
    private val approvalLock = java.util.concurrent.locks.ReentrantLock(true)
    private val preferences by lazy { getSharedPreferences("harness-connection", MODE_PRIVATE) }
    private val executor = Executors.newSingleThreadExecutor()
    private val terminal = TerminalSession()
    private var running: Future<*>? = null
    private var agent: AgentSession? = null
    private var history = JSONArray()
    private val entries = mutableStateListOf<Pair<String, String>>()
    private var page by mutableStateOf("Terminal")
    private var busy by mutableStateOf(false)
    private var phase by mutableStateOf("Pronto · ações sensíveis pedem aprovação")
    private var terminalText by mutableStateOf("")
    private var alpineMode by mutableStateOf(false)
    private var approval by mutableStateOf<PendingApproval?>(null)
    private var notice by mutableStateOf<String?>(null)
    private var importUri: android.net.Uri? by mutableStateOf(null)
    private val commands = mutableListOf<String>()
    private var commandIndex = 0
    private lateinit var system: String
    private lateinit var planFile: File
    private val engineState by lazy { File(filesDir, "harness-engine") }
    private data class PendingApproval(val request: ApprovalRequest, val answer: CompletableFuture<ApprovalDecision>)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = OriginalColors.background.toArgb()
        window.navigationBarColor = OriginalColors.background.toArgb()
        try {
            workspace = Workspace(File(filesDir, "project"))
            if (!File(filesDir, "initialized").exists()) {
                workspace.write("README.md", "# Projeto local\n\nPasta de trabalho do OpenCode Mobile.\n")
                File(filesDir, "initialized").writeBytes(byteArrayOf())
            }
            runtime = LocalRuntime(this, workspace)
            bridge = ChatGptBridgeController(
                this, workspace.root, engineState, ApprovalGateway(::approvalGateway),
                ShellRunner { command, _, timeoutMs, cancel -> AndroidShell.run(runtime.command(command, alpineMode), timeoutMs, cancel) },
                denyPendingApproval = { approval?.takeIf { it.request.title.startsWith("ChatGPT web") }?.answer?.complete(ApprovalDecision.DENY); approval = approval?.takeUnless { it.answer.isDone } },
            )
            planFile = PlanMigration.migrate(File(filesDir, "todo.json"), engineState)
            system = listOf("prompts/android.txt", "prompts/harness.txt").joinToString("\n") { name ->
                assets.open(name).use { Provider.readBounded(it, 32768) }
            } + "\nTools return a structured JSON envelope. Never claim success for erro/negado/cancelado/timeout. Read before overwrite. Use expectedHash to avoid stale edits. PRoot is not a security sandbox."
            val stored = File(filesDir, "harness-session-v1.json")
            if (stored.isFile && stored.length() <= 800000) {
                val json = JSONObject(stored.readText())
                history = json.optJSONArray("history") ?: JSONArray()
                val oldEntries = json.optJSONArray("entries") ?: JSONArray()
                for (i in 0 until oldEntries.length()) oldEntries.optJSONObject(i)?.let {
                    entries.add(it.optString("title") to it.optString("body"))
                }
            }
        } catch (e: Exception) {
            setContent { OriginalTheme { Text("Falha ao iniciar: ${e.message}", Modifier.padding(24.dp)) } }
            return
        }
        setContent { OriginalTheme { Workbench() } }
    }

    private fun ui(action: () -> Unit) { runOnUiThread { if (!isDestroyed) action() } }
    private fun toast(message: String?) { ui { Toast.makeText(this, message ?: "Falha.", Toast.LENGTH_LONG).show() } }
    private fun emit(actor: String, text: String) = ui {
        if (actor == "Status" || actor.endsWith("· Status")) phase = text
        else { entries.add(actor to text); if (entries.size > 300) entries.removeAt(0) }
    }
    private fun appendTerminal(text: String) = ui { terminalText = (terminalText + text).takeLast(128000) }
    private fun guarded(action: () -> Unit) { if (busy) toast("Pare o agente primeiro.") else action() }
    private fun connection() = Connection(
        runCatching { Connection.Wire.valueOf(preferences.getString("wire", "OPENAI")!!) }.getOrDefault(Connection.Wire.OPENAI),
        preferences.getString("base", "https://api.openai.com/v1")!!,
        preferences.getString("model", "")!!, preferences.getString("key", "")!!,
    )

    private fun approvalGateway(request: ApprovalRequest): ApprovalDecision {
        if (!approvalLock.tryLock(120, TimeUnit.SECONDS)) return ApprovalDecision.DENY
        try { return askUser(request) } finally { approvalLock.unlock() }
    }
    private fun askUser(request: ApprovalRequest): ApprovalDecision {
        val future = CompletableFuture<ApprovalDecision>()
        ui {
            if (isFinishing) future.complete(ApprovalDecision.DENY)
            else { phase = "Aguardando aprovação · ${request.tool}"; approval = PendingApproval(request, future) }
        }
        return try { future.get(120, TimeUnit.SECONDS) }
        finally { future.complete(ApprovalDecision.DENY); ui { if (approval?.answer === future) approval = null } }
    }
    private fun engineEvent(event: EngineEvent) {
        when (event) {
            is EngineEvent.ToolStarted -> emit("Status", "Executando ${event.call.name} · ${event.effect.wire}")
            is EngineEvent.ApprovalTimedOut -> ui {
                approval?.takeIf { it.request.callId == event.callId }?.answer?.complete(ApprovalDecision.DENY)
                if (approval?.request?.callId == event.callId) approval = null
                phase = "Aprovação expirada · ação negada"
            }
            is EngineEvent.ToolFinished -> emit("Status", "${event.result.tool} · ${event.result.status.wire} · ${event.result.durationMs}ms")
            is EngineEvent.PolicyDecided -> if (event.outcome == "deny") emit("Status", "${event.tool} · negado: ${event.reason}")
            is EngineEvent.Status -> emit("Status", event.text)
        }
    }
    private fun createAgent(): AgentSession {
        val config = connection().also { it.validate() }
        val host = HarnessToolHost(
            ToolHostConfig(workspace.root, engineState, capabilities = EffectClass.entries.toSet()),
            ApprovalGateway(::approvalGateway), EngineEventSink(::engineEvent),
            shell = ShellRunner { command, _, timeoutMs, cancel ->
                AndroidShell.run(runtime.command(command, alpineMode), timeoutMs, cancel)
            },
            fetcher = JvmWebFetcher(),
            delegate = ChildSessions(workspace, Provider(config), system, ::emit, File(filesDir, "child-sessions")),
        )
        return AgentSession(Provider(config), host, system, ::emit, history)
    }
    private fun send(request: String) {
        if (busy || request.isBlank()) return
        val current = try { agent ?: createAgent().also { agent = it } }
        catch (e: Exception) { toast(e.message); page = "Conexão"; return }
        terminal.stop()
        emit("Você", request)
        busy = true
        phase = "Preparando contexto"
        val checkpoint = history.toString()
        running = executor.submit {
            try { current.run(request) }
            catch (e: Exception) {
                emit("Erro", if (e is InterruptedException) "Execução interrompida. Histórico do modelo restaurado." else e.message ?: "Falha.")
                current.close()
                agent = null
                history = JSONArray(checkpoint)
            } finally { ui { busy = false; phase = "Pronto"; save() } }
        }
    }
    private fun cancel() {
        approval?.answer?.complete(ApprovalDecision.DENY)
        agent?.close()
        agent = null
        running?.cancel(true)
    }
    private fun save() {
        try {
            val data = Json.obj("history", history, "entries", JSONArray().apply {
                entries.forEach { (actor, text) -> put(Json.obj("title", actor, "body", text)) }
            }).toString()
            require(data.length <= 780000) { "Sessão excedeu o limite de persistência." }
            val file = android.util.AtomicFile(File(filesDir, "harness-session-v1.json"))
            val out = file.startWrite()
            try { out.write(data.toByteArray(Charsets.UTF_8)); file.finishWrite(out) }
            catch (e: Exception) { file.failWrite(out); throw e }
        } catch (e: Exception) { toast("Não foi possível salvar a sessão: ${e.message}") }
    }

    @Composable private fun Workbench() {
        BackHandler { if (page != "Terminal") page = "Terminal" else finish() }
        Column(Modifier.fillMaxSize().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { finish() }, modifier = Modifier.semantics { contentDescription = "Voltar ao app" }) { OriginalIcon(OriginalGlyph.CLOSE) }
                Text("OpenCode", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = { page = "Conexão" }) { Text("Conexão") }
            }
            HorizontalDivider(color = OriginalColors.line)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf("Terminal", "Chat", "Arquivos", "Plano", "ChatGPT").forEach { name ->
                    TextButton(onClick = { page = name }, colors = ButtonDefaults.textButtonColors(contentColor = if (page == name) OriginalColors.accent else OriginalColors.muted)) {
                        if (name == "Terminal") { OriginalIcon(OriginalGlyph.CODE, if (page == name) OriginalColors.accent else OriginalColors.muted); Spacer(Modifier.width(6.dp)) }
                        Text(name)
                    }
                }
            }
            Row(Modifier.fillMaxWidth().background(OriginalColors.surface).padding(horizontal = 20.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                if (busy) { CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp); Spacer(Modifier.width(8.dp)) }
                Text(phase, fontSize = 11.sp, color = if (busy) OriginalColors.accent else OriginalColors.muted, modifier = Modifier.weight(1f))
                if (busy) TextButton(onClick = ::cancel) { Text("Parar") }
            }
            Column(Modifier.weight(1f).fillMaxWidth().padding(18.dp)) {
                when (page) {
                    "Terminal" -> TerminalScreen()
                    "Chat" -> ChatScreen()
                    "Arquivos" -> FileScreen()
                    "Plano" -> PlanScreen()
                    "ChatGPT" -> ChatGptScreen(bridge, ::toast)
                    else -> ConnectionScreen()
                }
            }
        }
        approval?.let { pending ->
            fun answer(value: ApprovalDecision) { pending.answer.complete(value); approval = null }
            AlertDialog(onDismissRequest = { answer(ApprovalDecision.DENY) },
                title = { Text(pending.request.title) },
                text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("${pending.request.tool} · ${pending.request.effect.wire}", color = OriginalColors.accent)
                    SelectionContainer { Text(pending.request.detail.take(16000), fontFamily = FontFamily.Monospace, fontSize = 12.sp) }
                    Text("Aprovação vale somente para estes argumentos. Expira em 120 s.", color = OriginalColors.muted, fontSize = 12.sp)
                } },
                confirmButton = { Column {
                    TextButton(onClick = { answer(ApprovalDecision.ALLOW_ONCE) }) { Text("Permitir uma vez") }
                    TextButton(onClick = { answer(ApprovalDecision.ALLOW_SESSION) }) { Text("Permitir nesta sessão") }
                } },
                dismissButton = { TextButton(onClick = { answer(ApprovalDecision.DENY) }) { Text("Negar") } })
        }
        notice?.let { message -> AlertDialog(onDismissRequest = { notice = null }, title = { Text("OpenCode") }, text = { Text(message) },
            confirmButton = { TextButton(onClick = { notice = null }) { Text("Fechar") } }) }
        importUri?.let { uri ->
            var path by remember(uri) { mutableStateOf("importado.txt") }
            AlertDialog(onDismissRequest = { importUri = null }, title = { Text("Importar texto UTF-8 · máx. 512 KiB") },
                text = { Field(path, { path = it }, "Caminho de destino relativo") },
                confirmButton = { TextButton(onClick = { guarded {
                    runCatching { contentResolver.openInputStream(uri)!!.use { workspace.write(path, Provider.readBounded(it, Workspace.MAX_FILE)) } }
                        .onSuccess { toast("Arquivo importado.") }.onFailure { toast(it.message) }
                    importUri = null
                } }) { Text("Importar") } },
                dismissButton = { TextButton(onClick = { importUri = null }) { Text("Voltar") } })
        }
    }

    @Composable private fun Field(value: String, change: (String) -> Unit, label: String, modifier: Modifier = Modifier, secret: Boolean = false) {
        if (secret) OutlinedTextField(value, change, modifier.fillMaxWidth(), label = { Text(label) }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
        else OutlinedTextField(value, change, modifier.fillMaxWidth(), label = { Text(label) })
    }
    @Composable private fun Action(label: String, enabled: Boolean = true, action: () -> Unit) {
        OutlinedButton(onClick = action, enabled = enabled, shape = RoundedCornerShape(10.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) { Text(label, fontSize = 12.sp) }
    }
    @Composable private fun Actions(content: @Composable RowScope.() -> Unit) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = content)
    }

    @Composable private fun ColumnScope.TerminalScreen() {
        var line by rememberSaveable { mutableStateOf("") }
        Text("Terminal", style = MaterialTheme.typography.headlineMedium)
        Text("${if (alpineMode) "Alpine Linux" else "Android shell"} · console sem PTY", color = OriginalColors.muted, fontSize = 12.sp)
        Spacer(Modifier.height(10.dp))
        Actions {
            Action("Iniciar", !busy) { startTerminal() }
            Action("Interromper") { terminal.stop(); appendTerminal("\n[interrompido; reinicie para continuar]\n") }
            Action("Limpar") { terminalText = "" }
        }
        Actions {
            Action("Instalar Alpine offline", !busy) {
                terminal.stop(); busy = true; phase = "Extraindo Alpine e validando PRoot"
                running = executor.submit {
                    try { runtime.install(); ui { alpineMode = true; appendTerminal("\n[Alpine instalado e validado]\n") } }
                    catch (e: Exception) { appendTerminal("\n[Alpine indisponível: ${e.message}. Shell Android continua disponível.]\n") }
                    finally { ui { busy = false; phase = "Pronto" } }
                }
            }
            Action("Trocar shell", !busy) {
                terminal.stop()
                if (!alpineMode && !runtime.installed()) toast("Instale Alpine primeiro.") else alpineMode = !alpineMode
            }
        }
        val scroll = rememberScrollState()
        LaunchedEffect(terminalText) { scroll.scrollTo(scroll.maxValue) }
        Surface(Modifier.weight(1f).fillMaxWidth().padding(vertical = 10.dp), shape = RoundedCornerShape(10.dp), color = OriginalColors.surface, border = BorderStroke(1.dp, OriginalColors.line)) {
            SelectionContainer { Text(terminalText.ifEmpty { "Pronto para executar.\nA pasta de trabalho é privada deste app." },
                Modifier.fillMaxSize().verticalScroll(scroll).padding(14.dp), fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = OriginalColors.text) }
        }
        Field(line, { line = it }, "$ comando ou entrada do programa")
        Actions {
            Button(onClick = { guarded {
                try {
                    startTerminal()
                    terminal.send(line)
                    appendTerminal("$ $line\n")
                    if (line.isNotEmpty()) { commands.add(line); if (commands.size > 50) commands.removeAt(0) }
                    commandIndex = commands.size; line = ""
                } catch (e: Exception) { toast(e.message) }
            } }, enabled = !busy, shape = RoundedCornerShape(10.dp)) { OriginalIcon(OriginalGlyph.SEND, OriginalColors.background); Spacer(Modifier.width(8.dp)); Text("Enviar ↵") }
            Action("Anterior") { if (commands.isNotEmpty()) { commandIndex = maxOf(0, commandIndex - 1); line = commands[commandIndex] } }
        }
    }
    private fun startTerminal() { guarded { runCatching { terminal.start(runtime.interactive(alpineMode), ::appendTerminal) }.onFailure { toast(it.message) } } }

    @Composable private fun ColumnScope.ChatScreen() {
        var request by rememberSaveable { mutableStateOf("") }
        var clear by remember { mutableStateOf(false) }
        Text("Assistente", style = MaterialTheme.typography.headlineMedium)
        Text(connection().model.ifEmpty { "Configure uma conexão para começar" }, color = OriginalColors.muted, fontSize = 12.sp)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (entries.isEmpty()) item {
                Text("Seu espaço de construção", style = MaterialTheme.typography.titleLarge)
                Text("Leia o código. Planeje os passos. Execute e confira.\n\nO agente pede aprovação antes de alterar ou executar.", color = OriginalColors.muted)
                TextButton(onClick = { request = "Explore os arquivos desta pasta e sugira um plano. Não altere nada ainda." }) { Text("Explorar esta pasta") }
            }
            items(entries.toList()) { (actor, text) ->
                Surface(shape = RoundedCornerShape(10.dp), color = OriginalColors.surface) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Text(actor, fontSize = 12.sp, color = OriginalColors.accent)
                        Spacer(Modifier.height(6.dp))
                        SelectionContainer { Text(text, fontSize = 14.sp, fontFamily = if (actor.startsWith("Tool")) FontFamily.Monospace else FontFamily.SansSerif) }
                    }
                }
            }
        }
        Field(request, { request = it }, "Descreva o que você quer construir…")
        Actions {
            Action("Enviar", !busy) { val value = request; send(value); if (busy) request = "" }
            Action("Parar", busy) { cancel() }
            Action("Nova conversa", !busy) { clear = true }
        }
        if (clear) AlertDialog(onDismissRequest = { clear = false }, text = { Text("Limpar a conversa? Arquivos permanecem.") },
            confirmButton = { TextButton(onClick = { agent?.close(); agent = null; history = JSONArray(); entries.clear(); save(); clear = false }) { Text("Limpar") } },
            dismissButton = { TextButton(onClick = { clear = false }) { Text("Voltar") } })
    }

    @Composable private fun ColumnScope.ConnectionScreen() {
        val config = connection()
        var wire by remember { mutableStateOf(config.wire) }
        var base by rememberSaveable { mutableStateOf(config.base) }
        var model by rememberSaveable { mutableStateOf(config.model) }
        var key by remember { mutableStateOf(config.key) }
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Conexão", style = MaterialTheme.typography.headlineMedium)
            Text("Chave somente neste dispositivo", color = OriginalColors.muted, fontSize = 12.sp)
            Actions { Connection.Wire.entries.forEach { value ->
                FilterChip(selected = wire == value, onClick = { wire = value }, label = { Text(value.name, fontSize = 11.sp) })
            } }
            Field(base, { base = it }, "URL da API com versão")
            Field(model, { model = it }, "ID do modelo")
            Field(key, { key = it }, "Chave da API", secret = true)
            Text("OpenAI / OpenRouter / OpenCode: formato OPENAI.\nAnthropic: https://api.anthropic.com/v1\nGemini: https://generativelanguage.googleapis.com/v1beta\nNão há modelo ou crédito de API incluído.", color = OriginalColors.muted, fontSize = 12.sp)
            Action("Salvar", !busy) {
                runCatching {
                    Connection(wire, base.trim(), model.trim(), key.trim()).validate()
                    preferences.edit().putString("wire", wire.name).putString("base", base.trim()).putString("model", model.trim()).putString("key", key.trim()).apply()
                    agent?.close(); agent = null; toast("Conexão salva."); page = "Chat"
                }.onFailure { toast(it.message) }
            }
        }
    }

    @Composable private fun ColumnScope.FileScreen() {
        var path by rememberSaveable { mutableStateOf("README.md") }
        var content by rememberSaveable { mutableStateOf("") }
        var confirm by remember { mutableStateOf(false) }
        Text("Arquivos", style = MaterialTheme.typography.headlineMedium)
        Text("Pasta local privada · caminhos relativos", color = OriginalColors.muted, fontSize = 12.sp)
        Field(path, { path = it }, "Caminho do arquivo")
        OutlinedTextField(content, { content = it }, Modifier.weight(1f).fillMaxWidth().padding(vertical = 10.dp),
            label = { Text("Conteúdo") }, textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp))
        Actions {
            Action("Abrir") { runCatching { content = workspace.read(path) }.onFailure { toast(it.message) } }
            Action("Salvar arquivo", !busy) { confirm = true }
            Action("Listar arquivos") { runCatching { content = workspace.files(".").joinToString("\n") }.onFailure { toast(it.message) } }
        }
        Actions {
            Action("Exportar pasta como ZIP", !busy) { startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip").putExtra(Intent.EXTRA_TITLE, "opencode-workspace.zip").addCategory(Intent.CATEGORY_OPENABLE), 21) }
            Action("Importar arquivo", !busy) { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE), 22) }
        }
        if (confirm) AlertDialog(onDismissRequest = { confirm = false }, text = { Text("Gravar $path?") },
            confirmButton = { TextButton(onClick = { guarded { runCatching { workspace.write(path, content) }.onSuccess { toast("Gravado.") }.onFailure { toast(it.message) } }; confirm = false }) { Text("Gravar") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Voltar") } })
    }
    @Composable private fun ColumnScope.PlanScreen() {
        var version by remember { mutableIntStateOf(0) }
        val todos = remember(version) { runCatching { if (planFile.isFile && planFile.length() < 64000) JSONArray(planFile.readText()) else JSONArray() }.getOrElse { toast(it.message); JSONArray() } }
        Text("Plano do agente", style = MaterialTheme.typography.headlineMedium)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (todos.length() == 0) item { Text("Nenhum passo registrado. Peça ao agente um plano para uma tarefa com várias etapas.", color = OriginalColors.muted) }
            items(todos.length()) { index ->
                val todo = todos.getJSONObject(index)
                Surface(color = OriginalColors.surface, shape = RoundedCornerShape(10.dp)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) { Text(todo.optString("status"), color = OriginalColors.accent, fontSize = 12.sp); Text(todo.optString("content")) }
                }
            }
        }
        Action("Atualizar") { version++ }
    }

    @Deprecated("Activity result compatibility with original saved document flows")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        if (requestCode == 22) importUri = uri
        if (requestCode == 21) guarded {
            busy = true; phase = "Exportando pasta"
            running = executor.submit {
                try {
                    ZipOutputStream(contentResolver.openOutputStream(uri)!!).use { zip ->
                        var total = 0L
                        for (path in workspace.files(".")) {
                            val file = workspace.resolve(path)
                            total += file.length()
                            require(total <= 50L * 1024 * 1024) { "Exportação excedeu 50 MiB." }
                            zip.putNextEntry(ZipEntry(path)); Files.copy(file.toPath(), zip); zip.closeEntry()
                        }
                    }
                    toast("Pasta exportada.")
                } catch (e: Exception) { toast(e.message) }
                finally { ui { busy = false; phase = "Pronto" } }
            }
        }
    }
    override fun onDestroy() {
        if (::bridge.isInitialized) bridge.revoke("Tela fechada")
        cancel()
        approval?.answer?.complete(ApprovalDecision.DENY)
        terminal.close()
        executor.shutdownNow()
        super.onDestroy()
    }
}

/** Structured cancellable shell bridge for F1; no success inferred from text. */
object AndroidShell {
    fun run(builder: ProcessBuilder, timeoutMs: Long, cancel: CancellationSignal): ShellOutcome {
        val process = builder.redirectErrorStream(true).start()
        val reader = Executors.newSingleThreadExecutor()
        val output = reader.submit<String> {
            val text = StringBuilder()
            process.inputStream.reader().use { input ->
                val chars = CharArray(4096)
                while (true) {
                    val count = input.read(chars)
                    if (count < 0) break
                    if (text.length < 1024 * 1024) text.append(chars, 0, minOf(count, 1024 * 1024 - text.length))
                }
            }
            text.toString()
        }
        cancel.onCancel { process.destroyForcibly() }
        return try {
            val complete = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!complete) process.destroyForcibly()
            val text = runCatching { output.get(5, TimeUnit.SECONDS) }.getOrDefault("[leitura interrompida]")
            ShellOutcome(if (complete) process.exitValue() else null, text, timedOut = !complete, cancelled = cancel.isCancelled)
        } catch (e: InterruptedException) { process.destroyForcibly(); throw e }
        finally { if (process.isAlive) process.destroyForcibly(); process.inputStream.close(); reader.shutdownNow() }
    }
}
