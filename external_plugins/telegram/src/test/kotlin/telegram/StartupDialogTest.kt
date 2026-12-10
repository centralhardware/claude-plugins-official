package telegram

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A wrong answer makes claude exit on launch. */
class StartupDialogTest {
    private val foot = "enter to confirm · esc to cancel"
    private val oldFoot = "Enter to confirm · Esc to cancel"
    private val dev = "1. I am using this for local development"
    private val box = "─────\n❯ \n─────\n  auto mode on"

    private fun pane(vararg lines: String) = lines.joinToString("\n\n") { "  $it" } + "\n\n"

    @Test fun acceptsDevChannelsWithEitherFooter() {
        for (f in listOf(foot, oldFoot)) {
            assertEquals(listOf("Enter"), Sessions.dialogKeys(pane("❯ $dev", "2. Exit", f)))
            assertEquals(listOf("Up", "Enter"), Sessions.dialogKeys(pane(dev, "❯ 2. Exit", f)))
        }
    }

    @Test fun acceptsTrust() {
        assertEquals(listOf("Down", "Enter"), Sessions.dialogKeys(pane("❯ No, exit", "Yes, I trust this folder", foot)))
        assertEquals(listOf("Enter"), Sessions.dialogKeys(pane("No, exit", "❯ Yes, I trust this folder", foot)))
    }

    @Test fun answersOnlyTheLastDialog() =
        assertEquals(listOf("Enter"), Sessions.dialogKeys(pane(dev, "❯ 2. Exit", foot, "❯ 1. Foo", "2. Bar", foot)))

    @Test fun typesNothingWithoutADialog() {
        assertNull(Sessions.dialogKeys(""))
        assertNull(Sessions.dialogKeys("Loading…"))
        assertNull(Sessions.dialogKeys(pane(dev, "❯ 2. Exit", foot, "claude@claude:~$")))
        assertNull(Sessions.dialogKeys(box))
    }

    @Test fun readyOnlyAtTheInputBox() {
        assertTrue(Sessions.isReady(box))
        assertFalse(Sessions.isReady(pane("❯ $dev", "2. Exit", foot)))
    }
}
