package kr.happycall.local

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ConversationSessionTest {
    @Test fun failedTurnsNeverTeachTheModelToRepeatApplicationErrors() {
        val session = ConversationSession()
        session.begin("잠시 통화 괜찮으실까요?")
        session.addCustomer("네")
        session.recordDecision("네", CallDecision("불편한 점이 있으신가요?", CallStage.STATUS, "model_ask_status", ReplyOrigin.MODEL))
        val beforeFailure = session.history()
        session.addCustomer("있어요")
        val failure = DialoguePolicy.parseAndValidate("{\"reply\":\"어떤 점인가요?\"", CallStage.STATUS)
        session.recordDecision("있어요", failure, "GPU", 900, 2)
        assertEquals(beforeFailure, session.history())
        assertEquals("system", session.messages.last().role)
        assertEquals("app_error", session.messages.last().source)
        assertEquals(2, session.messages.last().inferenceId)
        session.addCustomer("충전이 안돼요")
        session.recordDecision("충전이 안돼요", CallDecision("언제부터 충전이 되지 않았나요?", CallStage.CLARIFY, "model_clarify", ReplyOrigin.MODEL))
        assertEquals("충전이 안돼요", session.history().takeLast(2).first().second)
        assertFalse(session.history().any { it.second.contains("다시 생성해 주세요") })
        assertFalse(session.history().any { it.second == "있어요" })
    }

    @Test fun modelHistoryMatchesJsonContractWhileVisibleMessagesStayNatural() {
        val session = ConversationSession()
        session.begin("잠시 통화 괜찮으실까요?")
        session.addCustomer("네")
        session.recordDecision("네", CallDecision("불편한 점이 있으신가요?", CallStage.STATUS, "model_ask_status", ReplyOrigin.MODEL), "GPU", 1250, 1)
        val greeting = JSONObject(session.history().first().second)
        assertEquals("clarify", greeting.getString("action"))
        val answer = JSONObject(session.history().last().second)
        assertEquals("ask_status", answer.getString("action"))
        assertEquals("불편한 점이 있으신가요?", answer.getString("reply"))
        assertEquals("불편한 점이 있으신가요?", session.messages.last().text)
        assertEquals("local_model", session.messages.last().source)
        val export = session.messages.last().toJson()
        assertEquals(1250L, export.getLong("duration_ms"))
        assertEquals("GPU", export.getString("backend"))
    }

    @Test fun technicalNoticesAndRetryDoNotDuplicateAcceptedCustomerTurns() {
        val session = ConversationSession()
        session.begin("잠시 통화 괜찮으실까요?")
        session.addCustomer("네")
        session.addNotice("생성 시간이 초과됐습니다.", "app_error", 1)
        session.recordDecision("네", CallDecision("불편한 점이 있으신가요?", CallStage.STATUS, "model_ask_status", ReplyOrigin.MODEL), "CPU", 3200, 2)
        assertEquals(1, session.history().count { it.first == "user" })
        assertEquals(1, session.messages.count { it.role == "user" })
        assertFalse(session.history().any { it.second.contains("초과") })
    }

    @Test fun newSessionClearsPriorDialogueAndKeepsApplicationGreetingDistinct() {
        val session = ConversationSession()
        session.begin("첫 인사입니다.")
        session.addCustomer("있어요")
        session.addNotice("이전 오류")
        session.begin("새 인사입니다.")
        assertEquals(1, session.messages.size)
        assertEquals("app_greeting", session.messages.single().source)
        assertEquals(1, session.history().size)
        assertFalse(session.history().single().second.contains("이전"))
    }

    @Test fun fixedHandoffIsNotLabeledAsGeneratedLanguage() {
        val session = ConversationSession()
        session.begin("불편한 점이 있으신가요?")
        val decision = DialoguePolicy.parseAndValidate("{\"reply\":\"담당자에게 연결했습니다.\",\"action\":\"handoff\"}", CallStage.STATUS)
        session.recordDecision("기사님과 통화할게요", decision, "GPU", 800, 1)
        assertEquals("app_safety", session.messages.last().source)
        assertEquals("handoff", JSONObject(session.history().last().second).getString("action"))
    }
}
