package dev.openport.harness.engine

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Aprovação roteirizada: devolve [decide] e registra cada pedido. */
class ScriptedApprovals(var decide: (ApprovalRequest) -> ApprovalDecision = { ApprovalDecision.DENY }) : ApprovalGateway {
    val requests = CopyOnWriteArrayList<ApprovalRequest>()
    override fun request(request: ApprovalRequest): ApprovalDecision {
        requests += request
        return decide(request)
    }
}

/** Shell falso que conta execuções e devolve saída fixa. */
class CountingShell(var output: String = "ok", var exit: Int = 0) : ShellRunner {
    val runs = AtomicInteger()
    val commands = CopyOnWriteArrayList<String>()
    override fun run(command: String, workingDir: File, timeoutMs: Long, cancel: CancellationSignal): ShellOutcome {
        runs.incrementAndGet(); commands += command
        return ShellOutcome(exit, output)
    }
}

class CountingFetcher : WebFetcher {
    val fetches = AtomicInteger()
    override fun fetch(url: String): String { fetches.incrementAndGet(); return "<html>ok</html>" }
}

class RecordingEvents : EngineEventSink {
    val events = CopyOnWriteArrayList<EngineEvent>()
    override fun emit(event: EngineEvent) { events += event }
}

class Fixture(
    mode: PermissionMode = PermissionMode.ASK,
    capabilities: Set<EffectClass> = EffectClass.entries.toSet(),
    approvalTimeoutMs: Long = 2_000,
    val approvals: ScriptedApprovals = ScriptedApprovals(),
    val shell: CountingShell = CountingShell(),
    val fetcher: CountingFetcher = CountingFetcher(),
    shellRunner: ShellRunner? = null,
    maxModelOutputChars: Int = 32_000,
) {
    val base: File = Files.createTempDirectory("harness-engine").toFile()
    val root: File = File(base, "workspace").apply { mkdirs() }
    val state: File = File(base, "state")
    val events = RecordingEvents()
    val host = HarnessToolHost(
        ToolHostConfig(root, state, mode, capabilities, approvalTimeoutMs, maxModelOutputChars = maxModelOutputChars),
        approvals, events, shellRunner ?: shell, fetcher, TaskDelegate { d, _, _ -> "filho: $d" },
    )
    private var seq = 0

    fun call(name: String, vararg args: Pair<String, Any?>): ToolResult =
        host.execute(ToolCall("c${seq++}", name, Json.write(Json.obj(*args))))

    fun raw(name: String, json: String): ToolResult = host.execute(ToolCall("c${seq++}", name, json))

    fun file(path: String, text: String): File = File(root, path).apply { parentFile.mkdirs(); writeText(text) }

    fun text(path: String): String = File(root, path).readText()

    val handlers: Int get() = host.registry.handlerInvocations.get()
}
