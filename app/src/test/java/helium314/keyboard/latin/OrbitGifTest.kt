// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileNotFoundException
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class OrbitGifTest {
    private val app = RuntimeEnvironment.getApplication()
    private val authority = app.packageName + ".orbitgifs"
    private val provider = OrbitGifProvider().apply {
        attachInfo(app, ProviderInfo().apply { authority = this@OrbitGifTest.authority })
    }
    private val name = "a".repeat(64) + ".gif"
    private fun uri(path: String) = Uri.parse("content://$authority/$path")

    @Test fun onlySingleGifFilesAreReadable() {
        val file = File(app.noBackupFilesDir, "orbit-gifs/$name")
        file.parentFile!!.mkdirs()
        file.writeText("GIF89a")
        assertEquals("image/gif", provider.getType(uri(name)))
        provider.query(uri(name), arrayOf(OpenableColumns.SIZE), null, null, null).use {
            assertTrue(it.moveToFirst())
            assertEquals(6L, it.getLong(0))
        }
        ParcelFileDescriptor.AutoCloseInputStream(provider.openFile(uri(name), "r")).use {
            assertEquals("GIF89a", it.readBytes().decodeToString())
        }
        assertFailsWith<FileNotFoundException> { provider.openFile(uri(name), "rw") }
        assertEquals("GIF89a", file.readText())
    }

    @Test fun rejectsNestedPathsAndUnrelatedFiles() {
        for (path in listOf("other", "../$name", "%2e%2e%2f$name", "dir/$name", "incoming.tmp")) {
            assertFailsWith<FileNotFoundException> { provider.query(uri(path), null, null, null, null) }
        }
    }
}
