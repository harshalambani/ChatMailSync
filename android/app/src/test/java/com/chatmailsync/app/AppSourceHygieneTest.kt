package com.chatmailsync.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * QA-05: the `:core` SourceHygieneTest rules, applied to `:app`. Same two checks, same character set,
 * same regexes (a copy, because the `:core` helpers are private to that test and `:app` does not
 * depend on `:core`'s test tree):
 *  1. no raw invisible or control character in any `.kt` / `.kts` under `app/src/{main,test,androidTest}`,
 *     nor in the Gradle `.kts` files (`app/build.gradle.kts`, `build.gradle.kts`, `settings.gradle.kts`);
 *  2. no `%d`-style format without a Locale in `app/src/main` (PAR-01: the phone's language would
 *     choose the digits).
 * If SourceHygieneTest in `:core` changes its character set or regexes, change them here too.
 */
class AppSourceHygieneTest {

    private fun androidDir(): File =
        generateSequence(File("").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(it, File(it, "android")) }
            .first { File(it, "app/src/main/java/com/chatmailsync/app/MainActivity.kt").isFile }

    private fun scannedFiles(android: File): List<File> {
        val trees = listOf("main", "test", "androidTest").map { File(android, "app/src/$it") }
        val kts = listOf("app/build.gradle.kts", "build.gradle.kts", "settings.gradle.kts").map { File(android, it) }
        val files = trees.filter { it.isDirectory }.flatMap { dir ->
            dir.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "kts") }.toList()
        } + kts.filter { it.isFile }
        return files.sortedBy { it.path }
    }

    @Test
    fun noAppSourceContainsRawInvisibleOrControlCharacters() {
        val android = androidDir()
        val files = scannedFiles(android)
        assertTrue("the scan must reach the three source sets and the .kts files: ${files.size} files", files.size > 50)
        val violations = invisibleHits(files, android)
        if (violations.isNotEmpty()) {
            fail(
                "Found ${violations.size} raw invisible/control character(s) in :app Kotlin sources -- " +
                    "replace each with its \\uXXXX escape:\n" + violations.joinToString("\n"),
            )
        }
    }

    @Test
    fun noDecimalFormatInAppMainLacksAnExplicitLocale() {
        val android = androidDir()
        val mainDir = File(android, "app/src/main")
        val violations = mutableListOf<String>()
        mainDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.sortedBy { it.path }.forEach { file ->
            file.readLines(Charsets.UTF_8).forEachIndexed { idx, line ->
                if (formatWithoutLocale(line)) violations.add("${file.relativeTo(mainDir).path}:${idx + 1}: ${line.trim()}")
            }
        }
        if (violations.isNotEmpty()) {
            fail(
                "Found ${violations.size} %d-style format call(s) with no explicit Locale " +
                    "(use String.format(Locale.ROOT, ...) or padStart):\n" + violations.joinToString("\n"),
            )
        }
    }

    // NEGATIVE: a planted file with a raw guarded character is reported, with its line, so the scan
    // is not vacuous. The character is built from an escape so this file stays clean.
    @Test
    fun scanReportsAPlantedInvisibleCharacterWithItsLine() {
        val dir = java.nio.file.Files.createTempDirectory("qa05-hygiene").toFile()
        try {
            val planted = File(dir, "Planted.kt")
            planted.writeText("val a = 1\nval b = \"x\u200Ey\"\n", Charsets.UTF_8)
            val clean = File(dir, "Clean.kt")
            clean.writeText("val a = \"x y\"\n", Charsets.UTF_8)
            val hits = invisibleHits(listOf(planted, clean), dir)
            assertTrue("planted hit expected: $hits", hits.size == 1 && hits[0].startsWith("Planted.kt:2:U+200E"))
        } finally {
            dir.deleteRecursively()
        }
    }

    // NEGATIVE: the format detector flags the unlocalised shapes and leaves Locale.ROOT and hex alone.
    @Test
    fun formatDetectorFlagsUnlocalisedDecimalFormatsOnly() {
        assertTrue(formatWithoutLocale("return \"A%04d\".format(n)"))
        assertTrue(formatWithoutLocale("val s = String.format(\"%02d\", n)"))
        assertFalse(formatWithoutLocale("val s = String.format(Locale.ROOT, \"%02d\", n)"))
        assertFalse(formatWithoutLocale("val hex = \"%02x\".format(b)"))
    }

    private fun invisibleHits(files: List<File>, base: File): List<String> {
        val violations = mutableListOf<String>()
        for (file in files) {
            var line = 1
            var col = 0
            for (ch in file.readText(Charsets.UTF_8)) {
                if (ch == '\n') {
                    line++
                    col = 0
                    continue
                }
                col++
                if (isGuardedInvisibleOrControlChar(ch)) {
                    val hex = ch.code.toString(16).uppercase().padStart(4, '0')
                    violations.add("${file.relativeTo(base).path.replace('\\', '/')}:$line:U+$hex (col $col)")
                }
            }
        }
        return violations
    }
}

private fun isGuardedInvisibleOrControlChar(ch: Char): Boolean {
    val code = ch.code
    return code in 0x00..0x08 ||
        code == 0x0B ||
        code == 0x0C ||
        code in 0x0E..0x1F ||
        code == 0x85 ||
        code in 0x200B..0x200F ||
        code == 0x2028 ||
        code == 0x2029 ||
        code == 0x202F ||
        code == 0xFEFF ||
        code == 0x00A0 ||
        code in 0x2060..0x2064
}

private val UNLOCALISED_STRING_FORMAT = Regex("\"[^\"\\n]*%[-#+ 0,(]*\\d*d[^\"\\n]*\"\\.format\\(")
private val UNLOCALISED_STATIC_FORMAT = Regex("String\\.format\\(\\s*\"[^\"\\n]*%[-#+ 0,(]*\\d*d")

private fun formatWithoutLocale(line: String): Boolean =
    UNLOCALISED_STRING_FORMAT.containsMatchIn(line) || UNLOCALISED_STATIC_FORMAT.containsMatchIn(line)
