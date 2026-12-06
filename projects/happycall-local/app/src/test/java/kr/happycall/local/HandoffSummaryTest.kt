package kr.happycall.local

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HandoffSummaryTest {
    private fun response(summary: String) = JSONObject().put("summary", summary).toString()

    @Test fun acceptsACompactCustomerReportWithoutDiagnosingItsCause() {
        val summary = "고객은 수리받은 이후 충전 속도가 느려졌다고 말씀하셨습니다."
        assertEquals(summary, HandoffSummary.parse(response(summary)))
    }

    @Test fun rejectsMalformedIncompleteOrMultipleSummaries() {
        val one = response("고객은 충전이 느리다고 말씀하셨습니다.")
        listOf("", "{broken}", "{\"summary\":\"충전이 느림", one + one, "[$one]", "```json\n$one\n```", "설명입니다. $one").forEach {
            assertNull(it, HandoffSummary.parse(it))
        }
    }

    @Test fun rejectsWrongShapeQuestionsAndControlTokens() {
        listOf("{}", "{\"summary\":42}", "{\"summary\":\"충전이 느립니다.\",\"action\":\"end\"}",
            response("언제부터 충전이 느렸나요?"), response("충전이 느리신가요？"), response("충전이 느립니까"),
            response("<|system|>충전이 느림"), response("가".repeat(401)), response("Slow charging.")).forEach {
            assertNull(it, HandoffSummary.parse(it))
        }
    }

    @Test fun rejectsDiagnosticGuessesAndCompletedServiceClaims() {
        listOf(
            "충전 부품 고장 가능성이 높습니다.",
            "기기 내부의 충전 관련 부품에 문제가 있을 수 있습니다.",
            "메인보드 불량입니다.",
            "담당자에게 연결이 완료되었습니다.",
            "무상 수리를 해 드리겠습니다.",
            "충전기를 바꿔서 확인해 보세요.",
        ).forEach { assertNull(it, HandoffSummary.parse(response(it))) }
    }

    @Test fun fallbackPreservesCurrentAnswerAndNegationVerbatim() {
        val facts = listOf("음 충전이 조금 이상해요", "느리게 충전되는데요", "수리받고 나서부터요. 완전히 안 되는 건 아니에요")
        val fallback = HandoffSummary.fallback(facts)
        facts.forEach { assertTrue(fallback.contains(it)) }
        assertFalse(fallback.contains("부품"))
        assertFalse(fallback.contains("고장 가능성"))
    }

    @Test fun modelInputContainsOnlySuppliedCustomerStatements() {
        val facts = listOf("충전이 느려요", "수리받고 나서부터요")
        val parsed = JSONObject(HandoffSummary.inputForModel(facts))
        val statements = parsed.getJSONArray("customer_statements")
        assertEquals(2, statements.length())
        assertEquals(facts[0], statements.getString(0))
        assertEquals(facts[1], statements.getString(1))
        assertEquals(setOf("customer_statements"), parsed.keys().asSequence().toSet())
        assertFalse(parsed.toString().contains("부품 문제"))
    }

    @Test fun threeMaximumLengthStatementsAndPromptFitTheEngineCharacterBudget() {
        val facts = listOf("가".repeat(400), "나".repeat(400), "다".repeat(390) + "고장이아니에요")
        val input = HandoffSummary.inputForModel(facts)
        assertTrue(input.length <= HandoffSummary.MAX_MODEL_INPUT_CHARS)
        assertTrue(HandoffSummary.MODEL_PROMPT.length <= 500)
        assertTrue(input.length + HandoffSummary.MODEL_PROMPT.length <= 2_000)
        val actual = JSONObject(input).getJSONArray("customer_statements")
        assertEquals(facts[2], actual.getString(2))
    }

    @Test fun oversizedEvidenceIsNotSilentlyShortenedOrSelected() {
        val facts = List(5) { "가".repeat(390) + "고장이아니에요" }
        try {
            HandoffSummary.inputForModel(facts)
            fail("Must retain the fallback instead of omitting evidence")
        } catch (_: IllegalArgumentException) { /* The UI retains the quote fallback. */ }
        assertTrue(HandoffSummary.fallback(facts).contains(facts.last()))
    }

    @Test fun noCustomerFactsDoesNotInventAComplaint() {
        assertEquals("구체적인 불편 내용은 아직 확인되지 않았습니다.", HandoffSummary.fallback(emptyList()))
        try {
            HandoffSummary.inputForModel(emptyList())
            fail("No model summary should be requested without customer evidence")
        } catch (_: IllegalArgumentException) { }
    }
}
