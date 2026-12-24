package com.github.kr328.clash.util

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GeoDatabaseImportTest {
    private val dir: File = Files.createTempDirectory("geo").toFile()
    private val target = File(dir, "geosite.dat").apply { writeText("working") }

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun replacesTheDatabase() {
        // File.renameTo replaces an existing file on Android and Linux, not on a Windows workstation.
        if (File.separatorChar == '\\') target.delete()
        assertTrue(replaceFile(target) { ByteArrayInputStream("new".toByteArray()) })
        assertEquals("new", target.readText())
        assertEquals(listOf("geosite.dat"), dir.list()!!.toList())
    }

    @Test
    fun aFailedImportKeepsTheDatabase() {
        val breaks = object : InputStream() {
            private var left = 100
            override fun read(): Int = if (left-- > 0) 1 else throw IOException("provider went away")
        }
        assertFalse(replaceFile(target) { breaks })
        assertFalse(replaceFile(target) { ByteArrayInputStream(ByteArray(0)) })
        assertFalse(replaceFile(target) { null })
        assertEquals("working", target.readText())
        assertEquals(listOf("geosite.dat"), dir.list()!!.toList())
    }
}
