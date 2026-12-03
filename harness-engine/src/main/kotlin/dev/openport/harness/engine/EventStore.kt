package dev.openport.harness.engine

/** Fase de um efeito no diário: intenção → início → feito. Sem "feito", o resultado é desconhecido. */
public enum class EffectPhase(public val wire: String) {
    INTENT("intent"), STARTED("started"), DONE("done");

    public companion object {
        public fun of(wire: String): EffectPhase = entries.first { it.wire == wire }
    }
}

public data class EffectRecord(
    val callId: String,
    val runId: String,
    val tool: String,
    val effect: EffectClass,
    val argumentsJson: String,
    val argsHash: String,
    val phase: EffectPhase,
    val status: String?,
)

public data class RunRecord(val id: String, val sessionId: String, val request: String, val state: String, val reason: String?)

/**
 * Log de eventos em SQLite (ideia do armazenamento de sessão do Hermes + IDs de sessão do Claude Code).
 * Cada passo é uma transação; não existe rollback do histórico: o que aconteceu fica registrado.
 */
public class EventStore(private val db: SqlDriver, private val clock: () -> Long = System::currentTimeMillis) {
    init {
        db.transaction {
            SCHEMA.forEach { db.execute(it) }
            val version = db.query("SELECT value FROM meta WHERE key='schema_version'").firstOrNull()?.get("value") as String?
            if (version == null) db.execute("INSERT INTO meta(key, value) VALUES('schema_version', ?)", listOf(SCHEMA_VERSION.toString()))
            else check(version.toInt() <= SCHEMA_VERSION) { "Banco do harness é de uma versão mais nova ($version)." }
        }
    }

    public fun <T> transaction(block: () -> T): T = db.transaction(block)

    // ---------- sessões e runs ----------

    public fun ensureSession(sessionId: String, title: String = "") {
        db.execute("INSERT OR IGNORE INTO sessions(id, title, created_at) VALUES(?, ?, ?)", listOf(sessionId, title, clock()))
    }

    public fun startRun(runId: String, sessionId: String, request: String) {
        db.execute(
            "INSERT INTO runs(id, session_id, request, state, started_at) VALUES(?, ?, ?, 'running', ?)",
            listOf(runId, sessionId, request, clock()),
        )
        event(sessionId, runId, "run.start", request)
    }

    public fun finishRun(runId: String, sessionId: String, state: String, reason: String?) {
        db.execute("UPDATE runs SET state=?, reason=?, ended_at=? WHERE id=?", listOf(state, reason, clock(), runId))
        event(sessionId, runId, "run.end", Json.write(Json.obj("state" to state, "reason" to reason)))
    }

    public fun runs(sessionId: String): List<RunRecord> =
        db.query("SELECT id, session_id, request, state, reason FROM runs WHERE session_id=? ORDER BY started_at, rowid", listOf(sessionId)).map {
            RunRecord(it["id"] as String, it["session_id"] as String, it["request"] as String, it["state"] as String, it["reason"] as String?)
        }

    public fun runningRuns(sessionId: String): List<RunRecord> = runs(sessionId).filter { it.state == "running" }

    // ---------- histórico ----------

    public fun appendMessage(sessionId: String, runId: String?, message: ChatMessage) {
        db.execute(
            "INSERT INTO messages(session_id, run_id, json, created_at) VALUES(?, ?, ?, ?)",
            listOf(sessionId, runId, Json.write(message.toJson()), clock()),
        )
    }

    public fun history(sessionId: String): List<ChatMessage> =
        db.query("SELECT json FROM messages WHERE session_id=? ORDER BY seq", listOf(sessionId))
            .map { ChatMessage.fromJson(Json.parse(it["json"] as String)) }

    public fun messageCount(sessionId: String): Int =
        (db.query("SELECT COUNT(*) AS n FROM messages WHERE session_id=?", listOf(sessionId)).first()["n"] as Long).toInt()

    // ---------- diário de efeitos ----------

    public fun recordIntent(sessionId: String, runId: String, call: ToolCall, effect: EffectClass, argsHash: String) {
        db.execute(
            "INSERT INTO effects(call_id, session_id, run_id, tool, effect, args_json, args_hash, phase, updated_at) " +
                "VALUES(?, ?, ?, ?, ?, ?, ?, 'intent', ?)",
            listOf(call.id, sessionId, runId, call.name, effect.name, call.argumentsJson, argsHash, clock()),
        )
        event(sessionId, runId, "effect.intent", call.id)
    }

    public fun recordStarted(sessionId: String, runId: String, callId: String) {
        db.execute("UPDATE effects SET phase='started', updated_at=? WHERE call_id=? AND session_id=?", listOf(clock(), callId, sessionId))
        event(sessionId, runId, "effect.start", callId)
    }

    /** Resultado + mensagem de ferramenta no histórico, na mesma transação. */
    public fun recordResult(sessionId: String, runId: String, result: ToolResult) {
        db.transaction {
            db.execute(
                "UPDATE effects SET phase='done', status=?, result_json=?, updated_at=? WHERE call_id=? AND session_id=?",
                listOf(result.status.wire, result.toModelJson(), clock(), result.callId, sessionId),
            )
            appendMessage(sessionId, runId, ChatMessage.tool(result))
            event(sessionId, runId, "effect.done", Json.write(Json.obj("id" to result.callId, "status" to result.status.wire)))
        }
    }

    public fun effect(sessionId: String, callId: String): EffectRecord? =
        db.query("SELECT * FROM effects WHERE session_id=? AND call_id=?", listOf(sessionId, callId)).firstOrNull()?.let(::toEffect)

    public fun pendingEffects(sessionId: String): List<EffectRecord> =
        db.query("SELECT * FROM effects WHERE session_id=? AND phase<>'done' ORDER BY rowid", listOf(sessionId)).map(::toEffect)

    private fun toEffect(r: Map<String, Any?>) = EffectRecord(
        r["call_id"] as String, r["run_id"] as String, r["tool"] as String, EffectClass.valueOf(r["effect"] as String),
        r["args_json"] as String, r["args_hash"] as String, EffectPhase.of(r["phase"] as String), r["status"] as String?,
    )

    // ---------- eventos e aprovações ----------

    public fun event(sessionId: String, runId: String?, kind: String, payload: String) {
        db.execute(
            "INSERT INTO events(session_id, run_id, kind, payload, at) VALUES(?, ?, ?, ?, ?)",
            listOf(sessionId, runId, kind, payload, clock()),
        )
    }

    public fun events(sessionId: String, kind: String? = null): List<Pair<String, String>> =
        (if (kind == null) db.query("SELECT kind, payload FROM events WHERE session_id=? ORDER BY seq", listOf(sessionId))
        else db.query("SELECT kind, payload FROM events WHERE session_id=? AND kind=? ORDER BY seq", listOf(sessionId, kind)))
            .map { it["kind"] as String to it["payload"] as String }

    public fun recordApproval(sessionId: String, callId: String, tool: String, argsHash: String, decision: String) {
        db.execute(
            "INSERT INTO approvals(session_id, call_id, tool, args_hash, decision, at) VALUES(?, ?, ?, ?, ?, ?)",
            listOf(sessionId, callId, tool, argsHash, decision, clock()),
        )
    }

    public fun approvals(sessionId: String): List<Map<String, Any?>> =
        db.query("SELECT call_id, tool, args_hash, decision FROM approvals WHERE session_id=? ORDER BY seq", listOf(sessionId))

    public companion object {
        public const val SCHEMA_VERSION: Int = 1

        private val SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS meta(key TEXT PRIMARY KEY, value TEXT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS sessions(id TEXT PRIMARY KEY, title TEXT, created_at INTEGER NOT NULL)",
            "CREATE TABLE IF NOT EXISTS runs(id TEXT PRIMARY KEY, session_id TEXT NOT NULL, request TEXT NOT NULL, " +
                "state TEXT NOT NULL, reason TEXT, started_at INTEGER NOT NULL, ended_at INTEGER)",
            "CREATE TABLE IF NOT EXISTS messages(seq INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL, run_id TEXT, " +
                "json TEXT NOT NULL, created_at INTEGER NOT NULL)",
            "CREATE TABLE IF NOT EXISTS effects(call_id TEXT NOT NULL, session_id TEXT NOT NULL, run_id TEXT NOT NULL, tool TEXT NOT NULL, " +
                "effect TEXT NOT NULL, args_json TEXT NOT NULL, args_hash TEXT NOT NULL, phase TEXT NOT NULL, status TEXT, " +
                "result_json TEXT, updated_at INTEGER NOT NULL, PRIMARY KEY(session_id, call_id))",
            "CREATE TABLE IF NOT EXISTS events(seq INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL, run_id TEXT, " +
                "kind TEXT NOT NULL, payload TEXT NOT NULL, at INTEGER NOT NULL)",
            "CREATE TABLE IF NOT EXISTS approvals(seq INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL, call_id TEXT NOT NULL, " +
                "tool TEXT NOT NULL, args_hash TEXT NOT NULL, decision TEXT NOT NULL, at INTEGER NOT NULL)",
            "CREATE INDEX IF NOT EXISTS messages_session ON messages(session_id, seq)",
            "CREATE INDEX IF NOT EXISTS events_session ON events(session_id, seq)",
            "CREATE INDEX IF NOT EXISTS effects_pending ON effects(session_id, phase)",
            "CREATE INDEX IF NOT EXISTS runs_session ON runs(session_id, state)",
        )
    }
}
