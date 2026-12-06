package app.squeaker.core

import app.squeaker.core.db.SqueakDB
import app.squeaker.core.db.WrongPassphraseException
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SqueakDBTest {
    private val fast = SqueakDB.Options(kdfIterations = 1_000)
    private fun tmp(): File = Files.createTempDirectory("squeakerdb").toFile()
    private val pass = "correct horse battery staple".toCharArray()

    @Test fun `put get reopen`() {
        val dir = tmp()
        SqueakDB.open(dir, pass, fast).use { db ->
            db.put("contacts", "ana", "Ana".toByteArray())
            db.put("contacts", "bob", "Bob".toByteArray())
            db.put("contacts", "ana", "Ana Clara".toByteArray())
            db.delete("contacts", "bob")
        }
        SqueakDB.open(dir, pass, fast).use { db ->
            assertEquals("Ana Clara", db.get("contacts", "ana")!!.decodeToString())
            assertNull(db.get("contacts", "bob"))
            assertEquals(1, db.count("contacts"))
        }
    }

    @Test fun `file contains no plaintext`() {
        val dir = tmp()
        SqueakDB.open(dir, pass, fast).use { it.put("messages", "k", "super secret hello".toByteArray()) }
        val raw = File(dir, SqueakDB.FILE_NAME).readBytes().decodeToString(throwOnInvalidSequence = false)
        assertFalse(raw.contains("super secret"))
        assertFalse(raw.contains("messages"))
    }

    @Test fun `wrong passphrase is rejected`() {
        val dir = tmp()
        SqueakDB.open(dir, pass, fast).close()
        assertFailsWith<WrongPassphraseException> { SqueakDB.open(dir, "nope".toCharArray(), fast) }
    }

    @Test fun `prefix scans are ordered`() {
        SqueakDB.open(tmp(), pass, fast).use { db ->
            db.batch {
                for (i in listOf(3, 1, 2)) put("m", "chat1|%05d".format(i), "$i".toByteArray())
                put("m", "chat2|00001", "x".toByteArray())
            }
            assertEquals(listOf("1", "2", "3"), db.scan("m", "chat1|").map { it.second.decodeToString() })
            assertEquals(listOf("2", "3"), db.scan("m", "chat1|", limit = 2, fromEnd = true).map { it.second.decodeToString() })
        }
    }

    @Test fun `torn tail is truncated after crash`() {
        val dir = tmp()
        SqueakDB.open(dir, pass, fast).use { db ->
            db.put("c", "a", "1".toByteArray())
            db.put("c", "b", "2".toByteArray())
        }
        val f = File(dir, SqueakDB.FILE_NAME)
        RandomAccessFile(f, "rw").use { it.setLength(it.length() - 5) } // simulate power loss mid-write
        SqueakDB.open(dir, pass, fast).use { db ->
            assertContentEquals("1".toByteArray(), db.get("c", "a"))
            assertNull(db.get("c", "b"))
            db.put("c", "b", "3".toByteArray())
        }
        SqueakDB.open(dir, pass, fast).use { assertEquals("3", it.get("c", "b")!!.decodeToString()) }
    }

    @Test fun `tampering in the middle is detected`() {
        val dir = tmp()
        SqueakDB.open(dir, pass, fast).use { db -> repeat(5) { db.put("c", "k$it", ByteArray(100) { 7 }) } }
        val f = File(dir, SqueakDB.FILE_NAME)
        RandomAccessFile(f, "rw").use { it.seek(256 + 40); it.write(0x55) }
        assertFailsWith<Exception> { SqueakDB.open(dir, pass, fast) }
    }

    @Test fun `compaction and passphrase change keep data`() {
        val dir = tmp()
        SqueakDB.open(dir, pass, fast).use { db ->
            repeat(200) { db.put("c", "same", "v$it".toByteArray()) }
            db.put("c", "other", "o".toByteArray())
            val before = File(dir, SqueakDB.FILE_NAME).length()
            db.compact()
            assertTrue(File(dir, SqueakDB.FILE_NAME).length() < before)
            db.changePassphrase("new pass".toCharArray())
            assertEquals("v199", db.get("c", "same")!!.decodeToString())
        }
        assertFailsWith<WrongPassphraseException> { SqueakDB.open(dir, pass, fast) }
        SqueakDB.open(dir, "new pass".toCharArray(), fast).use { assertEquals("o", it.get("c", "other")!!.decodeToString()) }
    }
}
