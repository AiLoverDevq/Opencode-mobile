package dev.openport.harness.engine

/**
 * Leitura do `harness-session-v1.json` (0.9.x-preview): `{"history":[mensagens OpenAI], "entries":[{title, body}]}`.
 * Importa para o SQLite sem perda e sem apagar o arquivo antigo (quem decide apagar é o app).
 */
public object SessionV1Migration {
    public data class Report(val messages: Int, val entries: Int, val skipped: Boolean)

    public fun import(json: String, store: EventStore, sessionId: String): Report {
        val root = Json.parse(json) as? JsonValue.Obj ?: throw IllegalArgumentException("session-v1 não é objeto.")
        val history = root.array("history").orEmpty().map(ChatMessage::fromJson)
        val entries = root.array("entries").orEmpty()
        return store.transaction {
            store.ensureSession(sessionId, "importada de session-v1")
            if (store.events(sessionId, "migration.v1").isNotEmpty()) return@transaction Report(0, 0, skipped = true)
            val runId = "migrated-v1"
            store.startRun(runId, sessionId, "importação session-v1")
            history.forEach { store.appendMessage(sessionId, runId, it) }
            entries.forEach { store.event(sessionId, runId, "ui.entry", Json.write(it)) }
            store.finishRun(runId, sessionId, RunState.COMPLETED.wire, "migração")
            store.event(sessionId, runId, "migration.v1", Json.write(Json.obj("messages" to history.size, "entries" to entries.size)))
            Report(history.size, entries.size, skipped = false)
        }
    }
}
