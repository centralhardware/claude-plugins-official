package telegram

import dev.inmo.tgbotapi.extensions.api.chat.forum.createForumTopic
import dev.inmo.tgbotapi.extensions.api.chat.forum.deleteForumTopic
import dev.inmo.tgbotapi.extensions.api.forwardMessage
import dev.inmo.tgbotapi.extensions.api.send.sendMessage
import dev.inmo.tgbotapi.types.ForumTopic
import dev.inmo.tgbotapi.types.MessageThreadId
import dev.inmo.tgbotapi.types.buttons.InlineKeyboardButtons.CallbackDataInlineKeyboardButton
import dev.inmo.tgbotapi.types.buttons.InlineKeyboardMarkup
import dev.inmo.tgbotapi.types.message.HTMLParseMode
import kotlinx.serialization.json.*

/**
 * What the sessions plugin asks this server to do in Telegram, over this server's
 * socket: {"api": <name>, ...} answered with {"ok": true, ...} or {"ok": false, "error"}.
 * Only chats the inbound gate delivers from, like the tools.
 */
object Api {
    suspend fun handle(request: JsonObject): JsonObject = try {
        val result = call(request.str("api") ?: "", request)
        json("ok" to true) + result
    } catch (e: Exception) { json("ok" to false, "error" to e.describe()) }

    private suspend fun call(name: String, a: JsonObject): JsonObject {
        // Main asks without a chat when it starts a worker: the one it last heard from.
        val chatId = a.str("chat_id") ?: lastThread.keys.firstOrNull() ?: AccessStore.load().allowFrom.firstOrNull()
            ?: throw IllegalStateException("no chat to use")
        AccessStore.assertAllowedChat(chatId)
        val chat = chatIdOf(chatId)
        val thread = a.long("thread_id")
        fun need(key: String) = a.long(key) ?: throw IllegalArgumentException("$key required")
        when (name) {
            "create_topic" -> {
                val topic = Tg.bot.createForumTopic(chat, (a.str("title") ?: "session").take(128), ForumTopic.CYAN)
                return json("chat_id" to chatId, "thread_id" to topic.messageThreadId.long)
            }
            "delete_topic" -> Tg.bot.deleteForumTopic(chat, MessageThreadId(need("thread_id")))
            "send" -> {
                val buttons = a.arr("buttons")?.map { row ->
                    row.jsonArray.map { b -> CallbackDataInlineKeyboardButton(b.jsonObject.str("text")!!, b.jsonObject.str("data")!!) }
                }
                Tg.bot.sendMessage(chat, (a.str("text") ?: "").take(MAX_CHUNK_LIMIT), parseMode = if (a.bool("html") == true) HTMLParseMode else null,
                    threadId = threadOf(thread), replyMarkup = buttons?.let { InlineKeyboardMarkup(it) })
            }
            "forward" -> Tg.bot.forwardMessage(chat, chat, msgIdOf(need("message_id")), threadId = threadOf(need("thread_id")))
            else -> throw IllegalArgumentException("unknown api call \"$name\"")
        }
        return json()
    }
}
