package sessions

import dev.inmo.kslog.common.KSLog
import dev.inmo.kslog.common.LogLevel
import dev.inmo.tgbotapi.bot.TelegramBot
import dev.inmo.tgbotapi.bot.exceptions.BotException
import dev.inmo.tgbotapi.bot.ktor.telegramBot
import dev.inmo.tgbotapi.extensions.api.chat.forum.createForumTopic
import dev.inmo.tgbotapi.extensions.api.chat.forum.deleteForumTopic
import dev.inmo.tgbotapi.extensions.api.forwardMessage
import dev.inmo.tgbotapi.extensions.api.send.sendMessage
import dev.inmo.tgbotapi.types.ChatId
import dev.inmo.tgbotapi.types.ForumTopic
import dev.inmo.tgbotapi.types.MessageId
import dev.inmo.tgbotapi.types.MessageThreadId
import dev.inmo.tgbotapi.types.RawChatId
import dev.inmo.tgbotapi.types.buttons.InlineKeyboardMarkup
import dev.inmo.tgbotapi.types.message.HTMLParseMode
import dev.inmo.tgbotapi.utils.DefaultKTgBotAPIKSLog

/** Telegram's own reason when it gave one. */
fun Throwable.describe(): String = (this as? BotException)?.response?.description ?: message ?: toString()

/**
 * The few Bot API calls this plugin makes. Send-only: Telegram allows one
 * getUpdates consumer per token, and that is the telegram plugin.
 */
object Bot {
    private const val MAX_TEXT = 4096

    private val bot: TelegramBot by lazy {
        val token = Config.token ?: throw IllegalStateException("TELEGRAM_BOT_TOKEN is not set")
        // The library logs every failed request with a stack trace; the callers log what matters.
        DefaultKTgBotAPIKSLog = KSLog { level, _, message, throwable ->
            if (level >= LogLevel.ERROR && throwable !is BotException) log("ktgbotapi: $message${throwable?.let { " ($it)" } ?: ""}")
        }
        val api = Config.env("TELEGRAM_API_URL")?.trimEnd('/')
        if (api == null) telegramBot(token) else telegramBot(token, apiUrl = api)
    }

    private fun chat(id: String) = ChatId(RawChatId(id.toLong()))

    /** Creates a forum topic and returns its thread id. */
    suspend fun createTopic(chatId: String, title: String): Long =
        bot.createForumTopic(chat(chatId), title.take(128), ForumTopic.CYAN).messageThreadId.long

    suspend fun deleteTopic(chatId: String, threadId: Long) {
        bot.deleteForumTopic(chat(chatId), MessageThreadId(threadId))
    }

    suspend fun send(chatId: String, text: String, threadId: Long?, html: Boolean = false, markup: InlineKeyboardMarkup? = null) {
        bot.sendMessage(chat(chatId), text.take(MAX_TEXT), parseMode = if (html) HTMLParseMode else null,
            threadId = threadId?.let { MessageThreadId(it) }, replyMarkup = markup)
    }

    /** Native forward inside one chat, into another topic. */
    suspend fun forward(chatId: String, messageId: Long, threadId: Long) {
        bot.forwardMessage(chat(chatId), chat(chatId), MessageId(messageId), threadId = MessageThreadId(threadId))
    }
}
