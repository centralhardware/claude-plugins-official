package sessions

import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.serialization.json.*
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** Telegram's own reason when it gave one. */
fun Throwable.describe(): String = message ?: toString()

class BotError(val code: Int, description: String) : Exception(description)

/**
 * The few Bot API calls this plugin makes. Send-only: Telegram allows one
 * getUpdates consumer per token, and that is the telegram plugin.
 */
object Bot {
    private const val MAX_TEXT = 4096
    private const val TOPIC_COLOR = 0x6FB9F0
    private val http: HttpClient by lazy { HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build() }
    private val base get() = Config.env("TELEGRAM_API_URL")?.trimEnd('/') ?: "https://api.telegram.org"

    private suspend fun call(method: String, params: JsonObject): JsonElement {
        val token = Config.token ?: throw IllegalStateException("TELEGRAM_BOT_TOKEN is not set")
        val request = HttpRequest.newBuilder(URI("$base/bot$token/$method"))
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(params.toString()))
            .build()
        var attempt = 0
        while (true) {
            val body = http.sendAsync(request, HttpResponse.BodyHandlers.ofString()).await().body()
            val answer = try { Json.parseToJsonElement(body).jsonObject } catch (_: Exception) { throw BotError(0, "$method: unreadable answer from Telegram") }
            if (answer.bool("ok") == true) return answer["result"] ?: JsonNull
            val code = answer.long("error_code")?.toInt() ?: 0
            val wait = answer.o("parameters")?.long("retry_after")
            if (code == 429 && wait != null && wait <= 30 && attempt++ < 2) { delay(wait * 1000); continue }
            throw BotError(code, answer.str("description") ?: "$method failed ($code)")
        }
    }

    /** Creates a forum topic and returns its thread id. */
    suspend fun createTopic(chatId: String, title: String): Long =
        call("createForumTopic", json("chat_id" to chatId, "name" to title.take(128), "icon_color" to TOPIC_COLOR))
            .jsonObject.long("message_thread_id") ?: throw BotError(0, "createForumTopic returned no thread id")

    suspend fun deleteTopic(chatId: String, threadId: Long) {
        call("deleteForumTopic", json("chat_id" to chatId, "message_thread_id" to threadId))
    }

    suspend fun send(chatId: String, text: String, threadId: Long?, html: Boolean = false, markup: JsonObject? = null) {
        call("sendMessage", json(
            "chat_id" to chatId, "text" to text.take(MAX_TEXT), "message_thread_id" to threadId,
            "parse_mode" to if (html) "HTML" else null, "reply_markup" to markup,
        ))
    }

    /** Native forward inside one chat, into another topic. */
    suspend fun forward(chatId: String, messageId: Long, threadId: Long) {
        call("forwardMessage", json("chat_id" to chatId, "from_chat_id" to chatId, "message_id" to messageId, "message_thread_id" to threadId))
    }
}
