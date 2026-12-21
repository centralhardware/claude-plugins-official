package telegram

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

class SessionsPluginTest {
    private fun enabled(settings: String?, local: String? = null): Boolean {
        val dir = Files.createTempDirectory("cfg").toFile()
        try {
            settings?.let { dir.resolve("settings.json").writeText(it) }
            local?.let { dir.resolve("settings.local.json").writeText(it) }
            return sessionsPluginEnabled(dir)
        } finally { dir.deleteRecursively() }
    }
    private fun plugins(on: Boolean) = """{"enabledPlugins":{"$SESSIONS_PLUGIN":$on}}"""

    @Test fun followsSettings() {
        assertEquals(false, enabled(null))
        assertEquals(false, enabled("not json"))
        assertEquals(false, enabled("""{"enabledPlugins":{"telegram@centralhardware-plugins":true}}"""))
        assertEquals(true, enabled(plugins(true)))
        assertEquals(false, enabled(plugins(false)))
    }

    @Test fun localSettingsWin() {
        assertEquals(false, enabled(plugins(true), plugins(false)))
        assertEquals(true, enabled(plugins(false), plugins(true)))
        assertEquals(true, enabled(plugins(true), "{}"))
    }
}
