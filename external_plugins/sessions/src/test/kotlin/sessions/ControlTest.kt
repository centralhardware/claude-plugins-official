package sessions

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ControlTest {
    @Test fun parsesCloseButtons() {
        assertEquals("drop" to "visa-run", Control.parse("nsclose:drop:visa-run"))
        assertEquals("keep" to "a", Control.parse("nsclose:keep:a"))
    }

    @Test fun rejectsAnythingElse() {
        for (d in listOf("", "nsclose:drop:", "nsclose:kill:a", "nsclose:drop:../main", "ask:0", "nsclose:drop:A")) assertNull(Control.parse(d))
    }
}
