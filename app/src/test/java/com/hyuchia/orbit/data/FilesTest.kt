package com.hyuchia.orbit.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class FilesTest {
    private val folder: File = Files.createTempDirectory("orbit-files").toFile()

    @After
    fun cleanUp() {
        folder.deleteRecursively()
    }

    @Test
    fun `a file is written whole, with nothing left beside it`() {
        val file = File(folder, "map.md")
        writeAtomically(file, "# One\n")
        writeAtomically(file, "# Two\n")
        assertEquals("# Two\n", file.readText())
        assertEquals(listOf("map.md"), folder.list()!!.toList())
    }

    @Test
    fun `a write that can't take the file's place leaves it as it was, and says so`() {
        val file = File(folder, "map.md")
        file.mkdirs()
        File(file, "inside").writeText("kept")

        try {
            writeAtomically(file, "# New\n")
            fail("The write should have failed")
        } catch (expected: IOException) {
            // Nothing written over the file in place, and no partial file left.
        }

        assertEquals("kept", File(file, "inside").readText())
        assertEquals(listOf("map.md"), folder.list()!!.toList())
    }

    @Test
    fun `two writes of one file at once each fill a partial file of their own`() {
        val file = File(folder, "photo.jpg")
        var inner: String? = null

        writeAtomically(file) { outer ->
            outer.write("first".toByteArray())
            writeAtomically(file) { it.write("second".toByteArray()) }
            inner = file.readText()
        }

        assertEquals("second", inner)
        assertEquals("first", file.readText())
        assertEquals(listOf("photo.jpg"), folder.list()!!.toList())
    }

    @Test
    fun `text in UTF-8, with or without a byte order mark, reads as it was written`() {
        assertEquals("Café ☕ 東京", decodeText("Café ☕ 東京".toByteArray()))
        assertEquals("Café", decodeText(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "Café".toByteArray()))
        assertEquals("Café", decodeText(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "Café".toByteArray(Charsets.UTF_16LE)))
    }

    @Test
    fun `text from an older editor keeps every character`() {
        // "Café – résumé" in Windows-1252, and a byte it leaves undefined.
        val bytes = byteArrayOf(0x43, 0x61, 0x66, 0xE9.toByte(), 0x20, 0x96.toByte(), 0x20, 0x72, 0xE9.toByte(), 0x73, 0x75, 0x6D, 0xE9.toByte(), 0x81.toByte())
        val text = decodeText(bytes)
        assertEquals("Café – résumé\u0081", text)
        assertTrue('�' !in text)
    }

    @Test
    fun `a UTF-8 file with a stray byte keeps its characters, and only that byte reads as Windows-1252`() {
        val bytes = "Canción, corazón, ñandú".toByteArray() + byteArrayOf(0xE9.toByte()) + " 🧳".toByteArray()
        assertEquals("Canción, corazón, ñandúé 🧳", decodeText(bytes))
        assertEquals("Canción é", decodeText("Canción ".toByteArray() + byteArrayOf(0xE9.toByte())))
    }

    @Test
    fun `a file that stops partway through a character is still arriving`() {
        val whole = "## 🧳 To pack\n".toByteArray()
        val cut = "## 🧳".toByteArray()

        for (end in 1..3) {
            assertTrue(endsMidCharacter(cut.copyOf(cut.size - end)))
        }

        assertFalse(endsMidCharacter(whole))
        assertFalse(endsMidCharacter("Plain".toByteArray()))
        // Windows-1252 with a stray byte before the end isn't UTF-8 cut short.
        assertFalse(endsMidCharacter(byteArrayOf(0x43, 0xE9.toByte(), 0x20, 0xE9.toByte())))
    }

    @Test
    fun `a UTF-16 file that stops partway through a character is still arriving, whichever way round its bytes go`() {
        val littleEnd = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        val bigEnd = byteArrayOf(0xFE.toByte(), 0xFF.toByte())

        for ((mark, charset) in listOf(littleEnd to Charsets.UTF_16LE, bigEnd to Charsets.UTF_16BE)) {
            val whole = mark + "## 🧳 To pack\n".toByteArray(charset)
            val packing = mark + "## 🧳".toByteArray(charset)

            // Cut inside a code unit: an odd number of bytes after the mark.
            assertTrue(endsMidCharacter(whole.copyOf(whole.size - 1)))
            // Cut between 🧳's two code units: it ends in the first of them.
            assertTrue(endsMidCharacter(packing.copyOf(packing.size - 2)))
            assertFalse(endsMidCharacter(whole))
            assertFalse(endsMidCharacter(packing))
            assertFalse(endsMidCharacter(mark))
        }

        // A UTF-8 file with its mark is told as any UTF-8 file is.
        val marked = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "## 🧳".toByteArray()
        assertTrue(endsMidCharacter(marked.copyOf(marked.size - 1)))
        assertFalse(endsMidCharacter(marked))
    }

    @Test
    fun `a UTF-16 file that stays cut partway through a character reads as what's whole of it`() {
        val mark = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        val whole = mark + "# Trip\n- Lisbon\n".toByteArray(Charsets.UTF_16LE)
        val packing = mark + "# 🧳".toByteArray(Charsets.UTF_16LE)

        assertEquals("# Trip\n- Lisbon", decodeText(whole.copyOf(whole.size - 1)))
        assertEquals("# ", decodeText(packing.copyOf(packing.size - 2)))
    }
}
