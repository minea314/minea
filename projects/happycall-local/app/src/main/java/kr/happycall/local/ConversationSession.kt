package kr.happycall.local

import org.json.JSONObject

data class ChatEntry(
    val role: String,
    val text: String,
    val source: String,
    val backend: String? = null,
    val durationMs: Long? = null,
    val inferenceId: Int? = null,
) {
    fun toJson(): JSONObject = JSONObject().put("role", role).put("text", text)
        .put("source", source).apply {
            backend?.let { put("backend", it) }
            durationMs?.let { put("duration_ms", it) }
            inferenceId?.let { put("inference_id", it) }
        }
}

/** Keeps visible diagnostics separate from the accepted conversation supplied to the model. */
class ConversationSession {
    private val entries = mutableListOf<ChatEntry>()
    private val acceptedHistory = mutableListOf<Pair<String, String>>()
    val messages: List<ChatEntry> get() = entries.toList()

    fun begin(greeting: String) {
        entries.clear()
        acceptedHistory.clear()
        entries.add(ChatEntry("assistant", greeting, "app_greeting"))
        acceptedHistory.add("assistant" to modelMessage(greeting, "clarify"))
    }

    fun addCustomer(text: String) { entries.add(ChatEntry("user", text, "customer")) }

    fun addAnnouncement(text: String, source: String = "app_handoff") {
        entries.add(ChatEntry("assistant", text, source))
    }

    fun addNotice(text: String, source: String = "app_notice", inferenceId: Int? = null) {
        entries.add(ChatEntry("system", text, source, inferenceId = inferenceId))
    }

    fun history(): List<Pair<String, String>> = acceptedHistory.toList()

    fun recordDecision(
        customer: String,
        decision: CallDecision,
        backend: String? = null,
        durationMs: Long? = null,
        inferenceId: Int? = null,
    ) {
        val source = when (decision.origin) {
            ReplyOrigin.MODEL -> "local_model"
            ReplyOrigin.MODEL_REPAIRED -> "local_model_repaired"
            ReplyOrigin.APP_RULE -> "app_rule"
            ReplyOrigin.APP_SAFETY -> "app_safety"
            ReplyOrigin.APP_ERROR -> "app_error"
        }
        if (!decision.usable) {
            entries.add(ChatEntry("system", decision.reply, source, backend, durationMs, inferenceId))
            return
        }
        entries.add(ChatEntry("assistant", decision.reply, source, backend, durationMs, inferenceId))
        // Only completed, accepted turns enter the prompt. Technical errors and failed customer
        // attempts must not teach the model to repeat an application fallback as its own reply.
        acceptedHistory.add("user" to customer)
        val action = when (decision.nextStage) {
            CallStage.STATUS -> "ask_status"
            CallStage.HANDOFF_PENDING, CallStage.HANDOFF -> "handoff"
            CallStage.ENDED -> "end"
            else -> "clarify"
        }
        // Keep assistant history consistent with the model's structured output contract.
        acceptedHistory.add("assistant" to modelMessage(decision.reply, action))
    }

    private fun modelMessage(reply: String, action: String): String =
        JSONObject().put("reply", reply).put("action", action).toString()
}
