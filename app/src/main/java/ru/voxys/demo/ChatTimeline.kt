package ru.voxys.demo

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

internal sealed interface ChatListEntry {
    data class MessageRow(val message: ChatUiMessage) : ChatListEntry
    data class DateRow(val dayKey: Long, val label: String) : ChatListEntry
}

/**
 * Вставляет разделитель даты перед каждой группой календарного дня (визуально между днями).
 * Сообщения снизу вверх: новые первыми в списке (для [LazyColumn] с reverseLayout).
 */
internal fun buildChatListEntries(messages: List<ChatUiMessage>): List<ChatListEntry> {
    if (messages.isEmpty()) return emptyList()

    val chronological = messages.sortedWith(
        compareBy<ChatUiMessage>({ parseCreatedAtMillis(it.createdAt) ?: 0L }, { it.localId })
    )

    val rows = ArrayList<ChatListEntry>(chronological.size + 8)
    var lastDay: Long? = null

    for (msg in chronological) {
        val dk = dayKey(msg.createdAt)
        if (lastDay == null || dk != lastDay) {
            rows.add(ChatListEntry.DateRow(dk, formatDateSeparatorLabel(msg.createdAt)))
            lastDay = dk
        }
        rows.add(ChatListEntry.MessageRow(msg))
    }

    rows.reverse()
    return rows
}

internal fun formatDateSeparatorLabel(createdAt: String?): String {
    val calMessage = Calendar.getInstance()
    parseCreatedAtMillis(createdAt)?.let { calMessage.timeInMillis = it }

    val calToday = Calendar.getInstance()
    val sameDay =
        calMessage.get(Calendar.YEAR) == calToday.get(Calendar.YEAR) &&
            calMessage.get(Calendar.DAY_OF_YEAR) == calToday.get(Calendar.DAY_OF_YEAR)
    if (sameDay) return "Сегодня"

    val d = calMessage.get(Calendar.DAY_OF_MONTH)
    val m = calMessage.get(Calendar.MONTH) + 1
    val y = calMessage.get(Calendar.YEAR)
    return String.format(Locale.getDefault(), "%02d.%02d.%04d", d, m, y)
}

private fun dayKey(createdAt: String?): Long {
    val c = Calendar.getInstance()
    when (val ms = parseCreatedAtMillis(createdAt)) {
        null -> Unit
        else -> c.timeInMillis = ms
    }
    c.set(Calendar.HOUR_OF_DAY, 0)
    c.set(Calendar.MINUTE, 0)
    c.set(Calendar.SECOND, 0)
    c.set(Calendar.MILLISECOND, 0)
    return c.timeInMillis
}

private fun parseCreatedAtMillis(createdAt: String?): Long? {
    if (createdAt.isNullOrBlank()) return null
    val t = createdAt.trim()
    val patternsUtc = arrayOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        "yyyy-MM-dd'T'HH:mm:ss'Z'"
    )

    val patternsLocal = arrayOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
        "yyyy-MM-dd'T'HH:mm:ssXXX",
        "yyyy-MM-dd'T'HH:mm:ss.SSS",
        "yyyy-MM-dd'T'HH:mm:ss",
        "yyyy-MM-dd HH:mm:ss"
    )

    for (pattern in patternsUtc) {
        try {
            val sdf = SimpleDateFormat(pattern, Locale.US)
            sdf.timeZone = TimeZone.getTimeZone("UTC")
            sdf.parse(t)?.time?.let { return it }
        } catch (_: Exception) {
            continue
        }
    }

    for (pattern in patternsLocal) {
        try {
            val sdf = SimpleDateFormat(pattern, Locale.US)
            sdf.timeZone = TimeZone.getDefault()
            sdf.parse(t)?.time?.let { return it }
        } catch (_: Exception) {
            continue
        }
    }

    if (t.length >= 10 && t[4] == '-' && t[7] == '-') {
        return try {
            val y = t.substring(0, 4).toInt()
            val mo = t.substring(5, 7).toInt() - 1
            val d = t.substring(8, 10).toInt()
            Calendar.getInstance().apply {
                set(y, mo, d, 12, 0, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        } catch (_: Exception) {
            null
        }
    }

    return null
}
