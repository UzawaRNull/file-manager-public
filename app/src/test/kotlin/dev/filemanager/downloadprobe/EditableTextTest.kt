package dev.filemanager.downloadprobe

import org.junit.Assert.*
import org.junit.Test

class EditableTextTest {
    @Test fun preserveNonAsciiLineEndingsByteOrderAndBom() {
        for (original in listOf(
            EditableText("中文\r\nä🙂", "UTF-8", true),
            EditableText("中文\r\nä🙂", "UTF-8", false),
            EditableText("测试\r\n", "GB18030", false),
            EditableText("\n会话", "UTF-16LE", true),
            EditableText("abc", "UTF-16BE", true),
            EditableText("", "UTF-8", false)
        )) {
            assertEquals(original, EditableText.decode(original.bytes()))
        }
    }

    @Test fun neverSilentlyReplaceDamagedOrUnsupportedCharacters() {
        assertTrue(runCatching { EditableText.decode(byteArrayOf(-17, -69, -65, -1)) }.isFailure)
        assertTrue(runCatching { EditableText.decode(byteArrayOf(65, 0, 66)) }.isFailure)
        assertTrue(runCatching { EditableText("中国", "ISO-8859-1", false).bytes() }.isFailure)
    }

    @Test fun saveAsAvoidsExistingNamesIncludingDotFiles() {
        assertEquals("计划 (2).md", EditableText.copyName("计划.md", setOf("计划 (1).md")))
        assertEquals(".env (1)", EditableText.copyName(".env", emptySet()))
    }
}
