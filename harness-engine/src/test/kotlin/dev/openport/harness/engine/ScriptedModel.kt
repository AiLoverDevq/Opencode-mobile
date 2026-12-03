package dev.openport.harness.engine

import java.util.concurrent.atomic.AtomicInteger

/** F0: provedor falso roteirizado e determinístico (sem rede nem chave). */
class ScriptedModel(private val script: List<(List<ChatMessage>) -> ChatMessage>) : ModelClient {
    val calls = AtomicInteger()
    val seen = mutableListOf<List<ChatMessage>>()
    override fun next(system: String, history: List<ChatMessage>, tools: List<ToolDefinition>, cancel: CancellationSignal): ChatMessage {
        val i = calls.getAndIncrement()
        seen += history
        check(i < script.size) { "roteiro acabou na chamada $i" }
        return script[i](history)
    }

    companion object {
        fun of(vararg replies: ChatMessage) = ScriptedModel(replies.map { r -> { _: List<ChatMessage> -> r } })
        fun call(id: String, name: String, vararg args: Pair<String, Any?>) = ToolCall(id, name, Json.write(Json.obj(*args)))
    }
}

/** F0: injetor de falhas que simula a morte do processo uma vez, no ponto pedido. */
class SimulatedDeath(point: FaultPoint) : RuntimeException("processo morto em $point")

class OneShotFault(private val point: FaultPoint) : FaultInjector {
    var fired = false
    override fun at(point: FaultPoint, callId: String?) {
        if (!fired && point == this.point) { fired = true; throw SimulatedDeath(point) }
    }
}
