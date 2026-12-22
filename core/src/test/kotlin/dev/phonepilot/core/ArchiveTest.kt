package dev.phonepilot.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files

class ArchiveTest {
    @get:Rule val temp = TemporaryFolder()

    private fun sh(script: String, dir: File) =
        assertEquals(0, ProcessBuilder("sh", "-ec", script).directory(dir).inheritIO().start().waitFor())

    @Test fun keepsLinksModesAndLongNames() {
        val src = temp.newFolder()
        val long = "d".repeat(90) + "/" + "f".repeat(120)
        sh("mkdir -p usr/bin ${"d".repeat(90)}; echo hi > usr/bin/a; chmod 755 usr/bin/a; ln usr/bin/a usr/bin/b; ln -s usr/bin bin; echo long > $long", src)
        listOf("gnu", "pax").forEach { format ->
            sh("tar --format=$format -czf ../$format.tgz .", src)
            val out = temp.newFolder()
            Archive.extract(File(src.parentFile, "$format.tgz").inputStream(), out)
            assertEquals("hi\n", File(out, "usr/bin/b").readText())
            assertTrue(File(out, "usr/bin/a").canExecute())
            assertTrue(Files.isSymbolicLink(File(out, "bin").toPath()))
            assertEquals("long\n", File(out, long).readText())
            assertFalse(File(out, long).canExecute())
        }
    }

    @Test fun refusesToWriteOutside() {
        val src = temp.newFolder()
        sh("mkdir a; ln -s /tmp a/link; tar -cf ../x.tar a/link; rm a/link; mkdir a/link; echo x > a/link/evil; tar -rf ../x.tar a/link/evil; gzip ../x.tar", src)
        sh("echo x > evil; tar -czPf ../y.tgz --transform 's|^|../|' evil", src)
        listOf("x.tar.gz", "y.tgz").forEach {
            try {
                Archive.extract(File(src.parentFile, it).inputStream(), temp.newFolder())
                fail(it)
            } catch (e: IOException) {
                assertTrue(e.message!!, "Bad path" in e.message!!)
            }
        }
    }
}
