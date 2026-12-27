package com.chatmailsync.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.chatmailsync.core.mail.readChat
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File

/**
 * BUG-46: the date lines of nine more languages on Android, whose regex engine is another one than the PC's (their
 * digits and the Arabic comma). The day is 25, so nothing depends on the phone's language or region. Made-up chats.
 */
@RunWith(AndroidJUnit4::class)
class NineLanguagesDeviceTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private class Case(val code: String, val times: List<String>, val attached: String, val edited: String)

    private val cases = listOf(
        Case(
            "es",
            listOf("25/12/25 09:05", "25/12/25 09:06", "25/12/25 09:07"),
            " (archivo adjunto)",
            "<Se edit\u00f3 este mensaje.>",
        ),
        Case(
            "id",
            listOf("25/12/25 09.05", "25/12/25 09.06", "25/12/25 09.07"),
            " (file terlampir)",
            "<Pesan ini diedit>",
        ),
        Case(
            "tr",
            listOf("25.12.2025 09:05", "25.12.2025 09:06", "25.12.2025 09:07"),
            " (dosya ekli)",
            "<Bu mesaj d\u00fczenlendi>",
        ),
        Case(
            "ar",
            listOf("\u0662\u0665\u200f/\u0661\u0662\u200f/\u0662\u0660\u0662\u0665\u060c \u0660\u0669:\u0660\u0665", "\u0662\u0665\u200f/\u0661\u0662\u200f/\u0662\u0660\u0662\u0665\u060c \u0660\u0669:\u0660\u0666", "\u0662\u0665\u200f/\u0661\u0662\u200f/\u0662\u0660\u0662\u0665\u060c \u0660\u0669:\u0660\u0667"),
            " (\u0627\u0644\u0645\u0644\u0641 \u0645\u0631\u0641\u0642)",
            "<\u062a\u0645 \u062a\u0639\u062f\u064a\u0644 \u0647\u0630\u0647 \u0627\u0644\u0631\u0633\u0627\u0644\u0629>",
        ),
        Case(
            "gu",
            listOf("25/12/25 09:05", "25/12/25 09:06", "25/12/25 09:07"),
            " (\u0aab\u0abe\u0a87\u0ab2 \u0a9c\u0acb\u0aa1\u0abe\u0aaf\u0ac7\u0ab2)",
            "<\u0a86 \u0aae\u0ac7\u0ab8\u0ac7\u0a9c\u0aae\u0abe\u0a82 \u0aab\u0ac7\u0ab0\u0aab\u0abe\u0ab0 \u0a95\u0ab0\u0acd\u0aaf\u0acb \u0ab9\u0aa4\u0acb>",
        ),
        Case(
            "te",
            listOf("25-12-25 09:05", "25-12-25 09:06", "25-12-25 09:07"),
            " (\u0c2b\u0c48\u0c32\u0c4d \u0c1c\u0c4b\u0c21\u0c3f\u0c02\u0c1a\u0c2c\u0c21\u0c3f\u0c28\u0c26\u0c3f)",
            "<\u0c08 \u0c2e\u0c46\u0c38\u0c47\u0c1c\u0c4d \u0c0e\u0c21\u0c3f\u0c1f\u0c4d \u0c1a\u0c47\u0c2f\u0c2c\u0c21\u0c3f\u0c02\u0c26\u0c3f>",
        ),
        Case(
            "bn",
            listOf("\u09e8\u09eb/\u09e7\u09e8/\u09e8\u09eb \u09e6\u09ef:\u09e6\u09eb", "\u09e8\u09eb/\u09e7\u09e8/\u09e8\u09eb \u09e6\u09ef:\u09e6\u09ec", "\u09e8\u09eb/\u09e7\u09e8/\u09e8\u09eb \u09e6\u09ef:\u09e6\u09ed"),
            " (\u09ab\u09be\u0987\u09b2 \u0985\u09cd\u09af\u09be\u099f\u09be\u099a \u0995\u09b0\u09be \u09b9\u09af\u09bc\u09c7\u099b\u09c7)",
            "<\u098f\u0987 \u09ae\u09c7\u09b8\u09c7\u099c\u099f\u09bf \u098f\u09a1\u09bf\u099f \u0995\u09b0\u09be \u09b9\u09af\u09bc\u09c7\u099b\u09c7>",
        ),
        Case(
            "zh",
            listOf("2025/12/25 09:05", "2025/12/25 09:06", "2025/12/25 09:07"),
            " (\u6587\u4ef6\u9644\u4ef6)",
            "<\u8fd9\u6761\u6d88\u606f\u5df2\u7ecf\u8fc7\u7f16\u8f91>",
        ),
        Case(
            "ja",
            listOf("2025/12/25 9:05", "2025/12/25 9:06", "2025/12/25 9:07"),
            "(\u6dfb\u4ed8\u30d5\u30a1\u30a4\u30eb)",
            "<\u3053\u306e\u30e1\u30c3\u30bb\u30fc\u30b8\u306f\u7de8\u96c6\u3055\u308c\u307e\u3057\u305f>",
        ),
    )

    @Test
    fun eachLanguageIsReadOnAndroid() {
        for (c in cases) {
            val file = File(tmp.newFolder(), "WhatsApp Chat with Rohan Mehta.txt")
            file.writeText(
                "${c.times[0]} - Meera Iyer: one\n" +
                    "${c.times[1]} - Rohan Mehta: notes.pdf${c.attached}\n" +
                    "${c.times[2]} - Meera Iyer: two ${c.edited}\n",
            )
            val got = readChat(file, "rohan_mehta")
            assertEquals(c.code, 0, got.unreadable)
            assertEquals(
                c.code,
                listOf("2025-12-25T09:05:00", "2025-12-25T09:06:00", "2025-12-25T09:07:00"),
                got.messages.map { it.timestampIso },
            )
            assertEquals(c.code, listOf(null, "notes.pdf", null), got.messages.map { it.attachmentFilename })
            assertEquals(c.code, "two <This message was edited>", got.messages[2].body)
        }
    }
}
