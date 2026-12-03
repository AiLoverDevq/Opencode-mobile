package dev.openport.harness

import dev.openport.harness.engine.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** Android/provider adapter only. Registry, schemas, permission policy and tools live in F1. */
class AgentSession(
    private val provider: Provider,
    private val tools: HarnessToolHost,
    private val system: String,
    private val events: Events,
    private val history: JSONArray,
) {
    fun interface Events { fun emit(actor: String, text: String) }
    @JvmField var maxTurns = 32
    val cancellation = CancellationSignal()
    fun run(request: String): String {
        check(history.toString().length <= 600000) { "Sessão extensa. Inicie uma nova conversa." }
        history.put(Json.obj("role", "user", "content", request))
        for (turn in 0 until maxTurns) {
            if (cancellation.isCancelled || Thread.currentThread().isInterrupted) throw InterruptedException("Cancelado.")
            check(history.toString().length <= 600000) { "Contexto extenso. Inicie uma nova conversa." }
            events.emit("Status", "Analisando · rodada ${turn + 1}/$maxTurns")
            val definitions = JSONArray()
            tools.definitions().forEach {
                definitions.put(Json.obj("name", it.name, "description", it.description, "parameters", JSONObject(it.parametersSchemaJson)))
            }
            val message = provider.next(system, history, definitions)
            history.put(message)
            val text = if (message.isNull("content")) "" else message.optString("content")
            if (text.isNotEmpty()) events.emit("Assistente", text)
            val calls = message.optJSONArray("tool_calls")
            if (calls == null || calls.length() == 0) return text
            check(calls.length() <= 12) { "Resposta excedeu o limite de 12 ferramentas." }
            for (i in 0 until calls.length()) {
                if (cancellation.isCancelled || Thread.currentThread().isInterrupted) throw InterruptedException("Cancelado.")
                val call = calls.getJSONObject(i)
                val fn = call.getJSONObject("function")
                val name = fn.getString("name")
                val output = tools.execute(ToolCall(call.getString("id"), name, fn.getString("arguments")), cancellation).toModelJson()
                history.put(Json.obj("role", "tool", "tool_call_id", call.getString("id"), "name", name, "content", output))
                events.emit("Tool · $name", output)
            }
        }
        throw IllegalStateException("Limite de rodadas atingido. Revise o plano antes de continuar.")
    }
    fun close() { cancellation.cancel(); tools.closeSession() }
}

/** Bounded read-only children. Never inherit parent transcript, approvals or delegation capability. */
class ChildSessions(
    private val workspace: Workspace,
    private val provider: Provider,
    private val system: String,
    private val events: AgentSession.Events,
    private val directory: File,
) : TaskDelegate {
    private var spawned = 0
    override fun run(description: String, prompt: String, cancel: CancellationSignal): String {
        require(description.length <= 200 && prompt.length <= 20000) { "Objetivo do subagente muito extenso." }
        check(++spawned <= 3) { "Limite de 3 subagentes por sessão. Integre os resultados antes de continuar." }
        if (cancel.isCancelled) throw InterruptedException("Cancelado.")
        val id = "child_" + UUID.randomUUID().toString().take(8)
        events.emit("Explore · $id", "Iniciando: $description\nSomente leitura · sessão isolada")
        val history = JSONArray()
        val host = HarnessToolHost(
            ToolHostConfig(workspace.root, File(directory, "$id-state"), capabilities = ToolHostConfig.READ_ONLY),
            ApprovalGateway { ApprovalDecision.DENY },
        )
        val child = AgentSession(provider, host,
            "$system\nYou are Explore, a read-only child. Investigate only the assigned objective. Cite file paths and return a concise summary. No writes/shell/nesting.",
            { actor, text -> events.emit("Explore $id · $actor", text) }, history)
        child.maxTurns = 8
        cancel.onCancel { child.cancellation.cancel() }
        directory.mkdirs()
        return try { "session_id=$id\n" + child.run("$description\n$prompt") }
        finally {
            child.close()
            if (history.toString().length < 600000) File(directory, "$id.json").writeText(history.toString())
            events.emit("Explore · $id", "Investigação encerrada. Histórico separado salvo no dispositivo.")
        }
    }
}

object PlanMigration {
    /** Copy, never delete or overwrite: old state remains recoverable on rollback. */
    fun migrate(legacy: File, state: File): File {
        state.mkdirs()
        val destination = File(state, "todos.json")
        if (!destination.exists() && legacy.isFile) {
            require(legacy.length() <= 64000) { "Plano legado excede o limite; arquivo original preservado." }
            val data = legacy.readText()
            JSONArray(data) // Refuse corrupt state without silently replacing it.
            val pending = File(state, "todos.migrating")
            pending.writeText(data)
            Files.move(pending.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        return destination
    }
}
