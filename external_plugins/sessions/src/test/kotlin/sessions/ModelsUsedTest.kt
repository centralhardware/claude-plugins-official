package sessions

import kotlin.test.Test
import kotlin.test.assertEquals

class ModelsUsedTest {
    private fun turn(model: String, effort: String? = null, side: Boolean = false) =
        """{"type":"assistant","isSidechain":$side,"message":{"model":"$model"}""" + (effort?.let { ""","effort":"$it"""" } ?: "") + "}"

    @Test fun listsEachModelAndEffortOnceInOrderOfUse() {
        val lines = sequenceOf(
            """{"type":"user","message":{"content":"hi"}}""",
            turn("claude-opus-5-5", "medium"),
            turn("claude-opus-5-5", "medium"),
            turn("claude-haiku-5-5", "low", side = true),
            turn("<synthetic>"),
            "not json",
            turn("claude-sonnet-5-5", "high"),
            turn("claude-haiku-5-5"),
        )
        assertEquals(listOf("claude-opus-5-5 · medium effort", "claude-sonnet-5-5 · high effort", "claude-haiku-5-5"), Sessions.modelsUsed(lines))
    }
}
