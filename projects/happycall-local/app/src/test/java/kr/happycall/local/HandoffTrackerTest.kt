package kr.happycall.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandoffTrackerTest {
    private fun question(reply: String = "언제부터 불편하셨나요?") =
        CallDecision(reply, CallStage.CLARIFY, "model_clarify", ReplyOrigin.MODEL)

    @Test fun reportedChargingFlowHandsOffAfterTheSecondAnswerWithoutAThirdQuestion() {
        val tracker = HandoffTracker()
        tracker.recordCustomer("네", CallStage.PERMISSION)
        tracker.recordAcceptedDecision(
            CallStage.PERMISSION,
            CallDecision("수리 후 불편한 점이 있으신가요?", CallStage.STATUS, "model_ask_status", ReplyOrigin.MODEL),
        )
        assertEquals(0, tracker.questionsAsked)
        assertTrue(tracker.customerStatements.isEmpty())

        tracker.recordCustomer("음 충전이 조금 이상해요", CallStage.STATUS)
        assertFalse(tracker.shouldHandoffBeforeReply(CallStage.STATUS))
        tracker.recordAcceptedDecision(CallStage.STATUS, question("충전이 어떤 점에서 불편하신가요?"))
        assertEquals(1, tracker.questionsAsked)

        tracker.recordCustomer("느리게 충전되는데요", CallStage.CLARIFY)
        assertFalse(tracker.shouldHandoffBeforeReply(CallStage.CLARIFY))
        tracker.recordAcceptedDecision(CallStage.CLARIFY, question("언제부터 충전이 느려졌나요?"))
        assertEquals(2, tracker.questionsAsked)

        tracker.recordCustomer("수리받고 나서 부터요", CallStage.CLARIFY)
        assertTrue(tracker.shouldHandoffBeforeReply(CallStage.CLARIFY))
        assertEquals(
            listOf("음 충전이 조금 이상해요", "느리게 충전되는데요", "수리받고 나서 부터요"),
            tracker.customerStatements,
        )
        assertFalse(tracker.customerStatements.any { it.contains("부품") })
    }

    @Test fun errorAndRepeatedRetriesDoNotConsumeAQuestionOrDuplicateCustomerText() {
        val tracker = HandoffTracker()
        tracker.recordCustomer("충전이 안돼요", CallStage.STATUS)
        val failure = CallDecision("다시 생성해 주세요.", CallStage.CLARIFY, "invalid_json", ReplyOrigin.APP_ERROR)
        tracker.recordAcceptedDecision(CallStage.STATUS, failure)
        repeat(3) {
            tracker.recordCustomer("충전이 안돼요", CallStage.STATUS, retry = true)
            tracker.recordAcceptedDecision(CallStage.STATUS, failure)
        }
        assertEquals(0, tracker.questionsAsked)
        assertEquals(listOf("충전이 안돼요"), tracker.customerStatements)
        tracker.recordCustomer("충전이 안돼요", CallStage.STATUS, retry = true)
        tracker.recordAcceptedDecision(CallStage.STATUS, question())
        assertEquals(1, tracker.questionsAsked)
        assertEquals(listOf("충전이 안돼요"), tracker.customerStatements)
    }

    @Test fun permissionClarificationsAndInitialStatusPromptAreExcluded() {
        val tracker = HandoffTracker()
        repeat(3) {
            tracker.recordCustomer("네", CallStage.PERMISSION)
            tracker.recordAcceptedDecision(CallStage.PERMISSION, question("통화 가능하실까요?"))
        }
        tracker.recordAcceptedDecision(
            CallStage.PERMISSION,
            CallDecision("불편한 점이 있으신가요?", CallStage.STATUS, "model_ask_status", ReplyOrigin.MODEL),
        )
        assertEquals(0, tracker.questionsAsked)
        assertTrue(tracker.customerStatements.isEmpty())
        assertFalse(tracker.shouldHandoffBeforeReply(CallStage.STATUS))
    }

    @Test fun ordinaryIdenticalTurnsAreKeptButBlankAndRetryInputsAreNot() {
        val tracker = HandoffTracker()
        tracker.recordCustomer("  네  ", CallStage.STATUS)
        tracker.recordCustomer("네", CallStage.CLARIFY, retry = true)
        tracker.recordCustomer("네", CallStage.CLARIFY)
        tracker.recordCustomer(" \n ", CallStage.CLARIFY)
        assertEquals(listOf("네", "네"), tracker.customerStatements)
    }

    @Test fun earlyHandoffOrEndDoesNotConsumeAQuestion() {
        val tracker = HandoffTracker()
        tracker.recordCustomer("담당자와 통화하고 싶어요", CallStage.STATUS)
        tracker.recordAcceptedDecision(
            CallStage.STATUS,
            CallDecision("잠시만 기다려 주세요.", CallStage.HANDOFF, "customer_requested_handoff", ReplyOrigin.APP_RULE),
        )
        tracker.recordAcceptedDecision(
            CallStage.STATUS,
            CallDecision("안내를 마치겠습니다.", CallStage.ENDED, "customer_requested_end", ReplyOrigin.APP_RULE),
        )
        assertEquals(0, tracker.questionsAsked)
        assertEquals(listOf("담당자와 통화하고 싶어요"), tracker.customerStatements)
    }

    @Test fun repairedQuestionStillUsesOneQuestionFromTheBudget() {
        val tracker = HandoffTracker()
        tracker.recordCustomer("있어요", CallStage.STATUS)
        tracker.recordAcceptedDecision(
            CallStage.STATUS,
            CallDecision(
                "어떤 점이 불편하신가요?", CallStage.CLARIFY, "model_clarify", ReplyOrigin.MODEL_REPAIRED,
                listOf("ask_status_normalized_to_clarify"),
            ),
        )
        assertEquals(1, tracker.questionsAsked)
    }

    @Test fun inactiveStagesCannotCollectStatementsOrTriggerAnotherHandoff() {
        val tracker = HandoffTracker()
        tracker.recordAcceptedDecision(CallStage.STATUS, question())
        tracker.recordAcceptedDecision(CallStage.CLARIFY, question())
        CallStage.entries.filter { it != CallStage.STATUS && it != CallStage.CLARIFY }.forEach { stage ->
            tracker.recordCustomer("뒤늦게 도착한 입력", stage)
            tracker.recordAcceptedDecision(stage, question())
            assertFalse(stage.name, tracker.shouldHandoffBeforeReply(stage))
        }
        assertEquals(2, tracker.questionsAsked)
        assertTrue(tracker.customerStatements.isEmpty())
    }

    @Test fun customerSnapshotAndWholeNegativeStatementSurviveLaterChanges() {
        val tracker = HandoffTracker()
        val negativeStatement = "설명".repeat(210) + " 그렇다고 부품 고장이라는 뜻은 아니에요"
        tracker.recordCustomer(negativeStatement, CallStage.STATUS)
        val snapshot = tracker.customerStatements
        tracker.recordCustomer("다시 확인해 주세요", CallStage.CLARIFY)
        assertEquals(listOf(negativeStatement), snapshot)
        assertTrue(tracker.customerStatements.first().endsWith("부품 고장이라는 뜻은 아니에요"))
    }

    @Test fun newSessionResetsTheBudgetAndComplaintWithoutMutatingOldSnapshots() {
        val tracker = HandoffTracker()
        tracker.recordCustomer("충전이 느려요", CallStage.STATUS)
        tracker.recordAcceptedDecision(CallStage.STATUS, question())
        tracker.recordCustomer("수리 후부터요", CallStage.CLARIFY)
        tracker.recordAcceptedDecision(CallStage.CLARIFY, question())
        val oldStatements = tracker.customerStatements
        tracker.reset()
        assertEquals(0, tracker.questionsAsked)
        assertTrue(tracker.customerStatements.isEmpty())
        assertFalse(tracker.shouldHandoffBeforeReply(CallStage.STATUS))
        assertEquals(listOf("충전이 느려요", "수리 후부터요"), oldStatements)
    }

    @Test fun questionCountNeverExceedsTheTwoQuestionBudget() {
        val tracker = HandoffTracker()
        repeat(10) { tracker.recordAcceptedDecision(CallStage.CLARIFY, question()) }
        assertEquals(2, tracker.questionsAsked)
        assertTrue(tracker.shouldHandoffBeforeReply(CallStage.CLARIFY))
    }
}
