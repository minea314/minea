package kr.happycall.local

/**
 * Limits the number of additional issue questions independently of model instructions.
 *
 * Call recordCustomer before deciding whether to hand off so the operator's summary includes
 * the customer's answer to the last allowed question. Call recordAcceptedDecision only after
 * accepting a reply for display; failed, cancelled, or stale generations are not questions.
 * This session state is owned by the main thread.
 */
class HandoffTracker {
    private val statements = mutableListOf<String>()

    var questionsAsked: Int = 0
        private set

    /** A snapshot, not a mutable view of the current session. Whole turns preserve negations. */
    val customerStatements: List<String> get() = statements.toList()

    fun reset() {
        questionsAsked = 0
        statements.clear()
    }

    fun recordCustomer(text: String, stage: CallStage, retry: Boolean = false) {
        if (retry || !isIssueStage(stage)) return
        val statement = text.trim()
        if (statement.isNotEmpty()) statements.add(statement)
    }

    /** Invoke on a new customer answer, after explicit end/unavailability controls. */
    fun shouldHandoffBeforeReply(stage: CallStage): Boolean =
        isIssueStage(stage) && questionsAsked >= MAX_QUESTIONS

    fun recordAcceptedDecision(requestStage: CallStage, decision: CallDecision) {
        if (!isIssueStage(requestStage) || !decision.usable || decision.nextStage != CallStage.CLARIFY) return
        questionsAsked = (questionsAsked + 1).coerceAtMost(MAX_QUESTIONS)
    }

    private fun isIssueStage(stage: CallStage): Boolean =
        stage == CallStage.STATUS || stage == CallStage.CLARIFY

    private companion object {
        const val MAX_QUESTIONS = 2
    }
}
