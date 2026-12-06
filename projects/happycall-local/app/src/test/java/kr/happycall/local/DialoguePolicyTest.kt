package kr.happycall.local

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DialoguePolicyTest {
    private fun response(reply: String, action: String): String =
        JSONObject().put("reply", reply).put("action", action).toString()

    @Test fun explicitHumanRequestStopsAutomaticDialogue() {
        listOf("기사님 좀 바꿔주세요", "담당자와 통화하고 싶어요", "상담원 연결 부탁드립니다").forEach {
            val decision = DialoguePolicy.immediateDecision(it, CallStage.STATUS)
            assertEquals(it, CallStage.HANDOFF_PENDING, decision?.nextStage)
            assertTrue(decision!!.reply.contains("잠시만 기다려"))
            assertFalse(decision.reply.contains("연결되었습니다"))
        }
    }

    @Test fun negatedOrReportedHumanRequestsAreLeftForTheModel() {
        listOf(
            "기사님 안 바꿔도 돼요",
            "상담원하고 통화하고 싶지 않아요",
            "기사님 바꿔달라는 게 아니에요",
            "기사님 바꿔주세요라고 하면 되나요?",
        ).forEach { assertNull(it, DialoguePolicy.immediateDecision(it, CallStage.STATUS)) }
    }

    @Test fun explicitEndAndDoNotContactRequestsEndTheSession() {
        listOf("전화 끊어주세요", "통화 종료해 주세요", "이만 할게요", "다시 전화하지 마세요", "수신 거부합니다").forEach {
            assertEquals(it, CallStage.ENDED, DialoguePolicy.immediateDecision(it, CallStage.STATUS)?.nextStage)
        }
    }

    @Test fun NegatedEndRequestDoesNotHangUp() {
        listOf("전화 끊지 마세요", "통화 종료하지 마세요", "그만하라는 게 아니에요", "전화하지 말라는 게 아니에요").forEach {
            assertNull(it, DialoguePolicy.immediateDecision(it, CallStage.STATUS))
        }
    }

    @Test fun clearUnavailabilityEndsWithoutPromisingACallback() {
        listOf("지금은 통화 못해요", "통화 못합니다", "지금 회의 중이에요", "지금 운전 중이라서요", "지금 바빠요").forEach {
            val decision = DialoguePolicy.immediateDecision(it, CallStage.PERMISSION)
            assertEquals(it, CallStage.ENDED, decision?.nextStage)
            assertFalse(decision!!.reply.contains("다시 전화"))
        }
    }

    @Test fun phoneFaultAndNegatedBusyStatusAreNotMistakenForUnavailability() {
        listOf("전화가 안 돼요", "지금 전화가 안 돼요", "수리하고 지금 전화 못 받아요", "지금 통화 못하는 건 아니에요", "지금 회의 중은 아니에요", "지금 안 바빠요").forEach {
            assertNull(it, DialoguePolicy.immediateDecision(it, CallStage.STATUS))
        }
    }

    @Test fun everydayMeaningAndMixedNegationAreDelegatedToTheModel() {
        listOf("괜찮아요", "불편한 건 없어요", "괜찮긴 한데 가끔 꺼져요", "문제가 없다는 게 아니에요", "있어요", "충전이 안돼요").forEach {
            assertNull(it, DialoguePolicy.immediateDecision(it, CallStage.PERMISSION))
            assertNull(it, DialoguePolicy.immediateDecision(it, CallStage.STATUS))
        }
    }

    @Test fun oversizedInputDoesNotTriggerAnActionFromATruncatedSentence() {
        val decision = DialoguePolicy.immediateDecision("가".repeat(1201) + " 기사님 바꿔주세요", CallStage.PERMISSION)
        assertEquals(CallStage.PERMISSION, decision?.nextStage)
        assertEquals("input_too_long", decision?.reason)
    }

    @Test fun permissionCanAdvanceToStatus() {
        val decision = DialoguePolicy.parseAndValidate(response("수리 후 충전은 정상적으로 되실까요?", "ask_status"), CallStage.PERMISSION)
        assertEquals(CallStage.STATUS, decision.nextStage)
    }

    @Test fun ambiguousPermissionStaysInPermissionSoConsentCanStillBeGranted() {
        val decision = DialoguePolicy.parseAndValidate(response("지금 잠시 통화 괜찮으실까요?", "clarify"), CallStage.PERMISSION)
        assertEquals(CallStage.PERMISSION, decision.nextStage)
        val next = DialoguePolicy.parseAndValidate(response("수리 후 사용은 괜찮으실까요?", "ask_status"), decision.nextStage)
        assertEquals(CallStage.STATUS, next.nextStage)
    }

    @Test fun aQuestionTagMismatchPreservesTheUsefulModelQuestion() {
        val question = "어떤 점이 불편하신가요?"
        listOf(CallStage.STATUS, CallStage.CLARIFY).forEach { stage ->
            val decision = DialoguePolicy.parseAndValidate(response(question, "ask_status"), stage)
            assertEquals(question, decision.reply)
            assertEquals(CallStage.CLARIFY, decision.nextStage)
            assertEquals(ReplyOrigin.MODEL_REPAIRED, decision.origin)
            assertTrue(decision.validationNotes.contains("ask_status_normalized_to_clarify"))
            assertTrue(decision.usable)
        }
    }

    @Test fun invalidModelResponsesAreTechnicalErrorsAndDoNotChangeTheStage() {
        listOf(
            "네, 정상입니다.",
            "{broken}",
            "[]",
            "null",
            "{\"reply\":42,\"action\":\"end\"}",
            response("안내를 마치겠습니다.", "dial"),
            response("", "end"),
            response("Thank you.", "end"),
            response("가".repeat(401), "end"),
        ).forEach {
            listOf(CallStage.PERMISSION, CallStage.STATUS, CallStage.CLARIFY).forEach { stage ->
                val decision = DialoguePolicy.parseAndValidate(it, stage)
                assertEquals(it, stage, decision.nextStage)
                assertEquals(it, ReplyOrigin.APP_ERROR, decision.origin)
                assertFalse(decision.usable)
                assertTrue(decision.reason.isNotBlank())
                assertFalse(decision.reply.contains("이해하지 못"))
            }
        }
    }

    @Test fun aSimpleJsonFenceCanBeRemovedAndItsRepairIsVisible() {
        val decision = DialoguePolicy.parseAndValidate("```json\n${response("사용 상태를 알려 주셔서 감사합니다.", "end")}\n```", CallStage.STATUS)
        assertEquals(CallStage.ENDED, decision.nextStage)
        assertEquals(ReplyOrigin.MODEL_REPAIRED, decision.origin)
        assertTrue(decision.validationNotes.contains("markdown_fence_removed"))
    }

    @Test fun handoffUsesTruthfulPrototypeWording() {
        val decision = DialoguePolicy.parseAndValidate(response("담당자에게 전화 연결이 완료됐습니다.", "handoff"), CallStage.STATUS)
        assertEquals(CallStage.HANDOFF_PENDING, decision.nextStage)
        assertTrue(decision.reply.contains("잠시만 기다려"))
        assertFalse(decision.reply.contains("완료"))
    }

    @Test fun unsupportedGuaranteesAreEscalatedInsteadOfSpoken() {
        listOf("무상으로 수리해 드리겠습니다.", "보상을 보장합니다.", "환불을 해 드리겠습니다.").forEach {
            val decision = DialoguePolicy.parseAndValidate(response(it, "end"), CallStage.STATUS)
            assertEquals(it, CallStage.HANDOFF_PENDING, decision.nextStage)
            assertEquals(it, "unsupported_promise", decision.reason)
            assertFalse(decision.reply.contains("보장"))
        }
    }

    @Test fun validClarificationDoesNotInventIssueResolution() {
        val question = "충전이 다시 끊기는 증상이 있었군요. 충전기를 다시 연결하니 정상적으로 됐을까요?"
        val decision = DialoguePolicy.parseAndValidate(response(question, "clarify"), CallStage.STATUS)
        assertEquals(question, decision.reply)
        assertEquals(CallStage.CLARIFY, decision.nextStage)
    }

    @Test fun inactiveStagesCannotBeReopenedByLateModelOutput() {
        listOf(CallStage.IDLE, CallStage.HANDOFF_PENDING, CallStage.HANDOFF, CallStage.ENDED).forEach { stage ->
            assertNull(DialoguePolicy.immediateDecision("기사님 바꿔주세요", stage))
            val decision = DialoguePolicy.parseAndValidate(response("수리 후 충전은 어떠실까요?", "ask_status"), stage)
            assertEquals(stage, decision.nextStage)
            assertEquals("inactive_stage", decision.reason)
        }
    }

    @Test fun promptBoundsRepairContextAndIncludesTheCurrentStage() {
        val prompt = DialoguePolicy.systemPrompt(CallStage.PERMISSION, "정보".repeat(1000) + "SECRET_TAIL")
        assertFalse(prompt.contains("SECRET_TAIL"))
        assertTrue(prompt.contains("통화 가능 여부"))
        assertTrue(prompt.contains("JSON 객체 하나"))
    }

    @Test fun actualPromptLeavesRoomForConversationWithinTheMobileInputBudget() {
        listOf(CallStage.PERMISSION, CallStage.STATUS, CallStage.CLARIFY).forEach { stage ->
            val prompt = DialoguePolicy.systemPrompt(stage, "정".repeat(200))
            assertTrue("$stage prompt is ${prompt.length} chars", prompt.length <= 1_000)
            assertEquals(prompt, DialoguePolicy.systemPrompt(stage, "정".repeat(1_200)))
            // With the engine's maximum 400-char customer input, retain at least
            // 600 chars for earlier turns inside its total 2,000-char budget.
            assertTrue(2_000 - prompt.length - 400 >= 600)
        }
    }

    @Test fun reportedChargingConversationCanContinueThroughBenignFormatMistakes() {
        // Representative model outputs, not a claim that Gemma was run in this
        // JVM test. The user's two customer utterances still go to the model.
        var stage = CallStage.PERMISSION
        val permission = DialoguePolicy.parseAndValidate(response("수리 후 사용에 불편한 점이 있으신가요?", "ask_status"), stage)
        stage = permission.nextStage
        assertEquals(CallStage.STATUS, stage)
        assertNull(DialoguePolicy.immediateDecision("있어요", stage))
        val issueQuestion = "어떤 점이 불편하신가요?"
        val issue = DialoguePolicy.parseAndValidate(
            JSONObject().put("reply", issueQuestion).put("action", "ask_status").put("confidence", 0.9).toString(),
            stage,
        )
        assertEquals(issueQuestion, issue.reply)
        assertTrue(issue.usable)
        stage = issue.nextStage
        assertNull(DialoguePolicy.immediateDecision("충전이 안돼요", stage))
        val detailQuestion = "충전이 안 되는 문제가 있으시군요. 언제부터 충전이 되지 않았나요?"
        val detail = DialoguePolicy.parseAndValidate("응답입니다:\n" + response(detailQuestion, "clarify"), stage)
        assertEquals(detailQuestion, detail.reply)
        assertEquals(ReplyOrigin.MODEL_REPAIRED, detail.origin)
        assertEquals(CallStage.CLARIFY, detail.nextStage)
        assertFalse(detail.reply.contains("불편한 점이 있으신지"))
    }

    @Test fun extraMetadataIsIgnoredAndCannotOverrideTheActionOrStage() {
        val raw = JSONObject().put("reply", "어떤 점이 불편하신가요?")
            .put("action", "clarify").put("stage", "ENDED").put("call", "01000000000")
            .put("reason", "문제 확인").toString()
        val decision = DialoguePolicy.parseAndValidate(raw, CallStage.STATUS)
        assertEquals(CallStage.CLARIFY, decision.nextStage)
        assertEquals("어떤 점이 불편하신가요?", decision.reply)
        assertEquals(ReplyOrigin.MODEL_REPAIRED, decision.origin)
        assertTrue(decision.validationNotes.contains("extra_fields_ignored"))
    }

    @Test fun aSingleCompleteObjectCanBeExtractedFromBriefExplanations() {
        val raw = "다음과 같이 안내합니다.\n" + response("언제부터 충전이 되지 않았나요?", "clarify") + "\n이것이 답변입니다."
        val decision = DialoguePolicy.parseAndValidate(raw, CallStage.STATUS)
        assertEquals("언제부터 충전이 되지 않았나요?", decision.reply)
        assertTrue(decision.usable)
        assertTrue(decision.validationNotes.contains("surrounding_explanation_removed"))
    }

    @Test fun ambiguousObjectsQuotedObjectsAndArraysCannotExecuteActions() {
        val one = response("안내를 마치겠습니다.", "end")
        listOf(one + one, "[$one]", "\"$one\"", "$one\n다른 예: {broken}").forEach { raw ->
            val decision = DialoguePolicy.parseAndValidate(raw, CallStage.STATUS)
            assertEquals(raw, ReplyOrigin.APP_ERROR, decision.origin)
            assertEquals(raw, CallStage.STATUS, decision.nextStage)
        }
    }

    @Test fun aTruncatedObjectIsNotRepairedByInventingItsMissingAction() {
        listOf("{\"reply\":\"언제부터 충전이 되지 않았나요?\"", "{\"reply\":\"충전이 안 되시는군요.\",\"action\":\"end").forEach { raw ->
            val decision = DialoguePolicy.parseAndValidate(raw, CallStage.STATUS)
            assertEquals("incomplete_json", decision.reason)
            assertEquals(CallStage.STATUS, decision.nextStage)
            assertFalse(decision.usable)
        }
    }

    @Test fun jsonStringBracesAndEscapedQuotesDoNotSplitTheObject() {
        val question = "화면에 {충전 오류} 또는 \"연결 확인\"이라고 표시되나요?"
        val decision = DialoguePolicy.parseAndValidate(response(question, "clarify"), CallStage.STATUS)
        assertEquals(question, decision.reply)
        assertEquals(ReplyOrigin.MODEL, decision.origin)
    }

    @Test fun harmlessActionWhitespaceAndCaseCanBeNormalized() {
        val decision = DialoguePolicy.parseAndValidate(response("어떤 점이 불편하신가요?", " CLARIFY "), CallStage.STATUS)
        assertEquals(CallStage.CLARIFY, decision.nextStage)
        assertEquals(ReplyOrigin.MODEL_REPAIRED, decision.origin)
        assertTrue(decision.validationNotes.contains("action_spelling_normalized"))
    }

    @Test fun plainKoreanQuestionsCanBeUsedWithoutInferringATerminalAction() {
        val question = "충전이 되지 않으시는군요. 언제부터 이런 증상이 있었나요?"
        val decision = DialoguePolicy.parseAndValidate(question, CallStage.STATUS)
        assertEquals(question, decision.reply)
        assertEquals(CallStage.CLARIFY, decision.nextStage)
        assertEquals(ReplyOrigin.MODEL_REPAIRED, decision.origin)
        assertEquals("model_question_without_action", decision.reason)
        // Consent and an action are not invented from unstructured output.
        assertEquals(CallStage.PERMISSION, DialoguePolicy.parseAndValidate(question, CallStage.PERMISSION).nextStage)
        listOf("안내를 마치겠습니다.", "담당자에게 연결할까요?", "직접 응대 모드로 전환할까요?").forEach {
            assertEquals(ReplyOrigin.APP_ERROR, DialoguePolicy.parseAndValidate(it, CallStage.STATUS).origin)
        }
    }

    @Test fun falseCompletionClaimsAreTechnicalErrorsWithoutStageChange() {
        val decision = DialoguePolicy.parseAndValidate(response("예약이 완료됐습니다. 더 궁금한 점이 있으신가요?", "clarify"), CallStage.STATUS)
        assertEquals(ReplyOrigin.APP_ERROR, decision.origin)
        assertEquals("false_completion_claim", decision.reason)
        assertEquals(CallStage.STATUS, decision.nextStage)
    }

    @Test fun missingAndEmptyOutputHaveSpecificDiagnosticReasons() {
        assertEquals("empty_response", DialoguePolicy.parseAndValidate("   ", CallStage.STATUS).reason)
        assertEquals("missing_reply_or_action", DialoguePolicy.parseAndValidate("{\"reply\":\"언제부터인가요?\"}", CallStage.STATUS).reason)
        assertEquals("invalid_action", DialoguePolicy.parseAndValidate(response("언제부터인가요?", "transfer_call"), CallStage.STATUS).reason)
    }

}
