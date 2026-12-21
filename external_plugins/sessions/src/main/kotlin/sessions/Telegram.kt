package sessions

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.*
import java.io.IOException

fun Throwable.describe(): String = message ?: toString()

/** A button under a message; the telegram plugin passes a tap on to [Control] by its [data]. */
data class Button(val text: String, val data: String)

/**
 * This plugin never talks to Telegram itself: it asks the telegram server started by the
 * same Claude, over that server's socket (see Api.kt there).
 */
object Telegram {
    /** Long enough for a rate limit the telegram server waits out. */
    private const val TIMEOUT_MS = 60_000L

    private suspend fun call(api: String, vararg args: Pair<String, Any?>): JsonObject {
        val answer = try {
            runInterruptible(Dispatchers.IO) { Ipc.call(Sessions.socketOf(Sessions.selfId), json("api" to api, *args).toString(), TIMEOUT_MS) }
        } catch (e: IOException) { throw IllegalStateException("the telegram plugin isn't available in this Claude (${e.describe()})", e) }
        val o = Json.parseToJsonElement(answer).jsonObject
        if (o.bool("ok") != true) throw IllegalStateException(o.str("error") ?: "$api failed")
        return o
    }

    /** Creates a forum topic, in the user's own chat when [chatId] is null. Returns its chat and thread id. */
    suspend fun createTopic(chatId: String?, title: String): Pair<String, Long> =
        call("create_topic", "chat_id" to chatId, "title" to title).let { it.str("chat_id")!! to it.long("thread_id")!! }

    suspend fun deleteTopic(chatId: String, threadId: Long) { call("delete_topic", "chat_id" to chatId, "thread_id" to threadId) }

    suspend fun send(chatId: String, text: String, threadId: Long?, html: Boolean = false, buttons: List<List<Button>>? = null) {
        call("send", "chat_id" to chatId, "text" to text, "thread_id" to threadId, "html" to html,
            "buttons" to buttons?.map { row -> row.map { json("text" to it.text, "data" to it.data) } })
    }

    /** Native forward inside one chat, into another topic. */
    suspend fun forward(chatId: String, messageId: Long, threadId: Long) {
        call("forward", "chat_id" to chatId, "message_id" to messageId, "thread_id" to threadId)
    }
}
