package de.messplan.app.edithplus

import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.io.FileNotFoundException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppFilesImportTest {
    @Test
    fun persistedWindowsExportSurvivesRejectedReplacement() {
        val context = RuntimeEnvironment.getApplication()
        val script = listOf("cryo_wait(2;140) // Kühlung – bestätigen", "wait(35)", "sample_prep_finished()")
        val complete = "complete"
        val duplicate = "duplicate"
        val provider = ExportProvider(mapOf(
            complete to listOf(
                ScriptFile("legacy", "Lab.S54", script.joinToString("\r\n").toByteArray(charset("windows-1252"))),
            ),
            duplicate to listOf(
                ScriptFile("duplicate-1", "Other.s54", "wait(999)".toByteArray()),
                ScriptFile("duplicate-2", "other.S54", "wait(1000)".toByteArray()),
            ),
        ))
        provider.attachInfo(context, ProviderInfo().apply {
            authority = AUTHORITY
            packageName = context.packageName
            applicationInfo = context.applicationInfo
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = readPermission
        })
        ShadowContentResolver.registerProviderInternal(AUTHORITY, provider)

        val expected = mapOf("Lab.S54" to script)
        val imported = AppFiles.importCatalog(context, DocumentsContract.buildTreeDocumentUri(AUTHORITY, complete))
        assertEquals(expected, imported.scripts)
        val reloaded = AppFiles.loadCatalog(context)
        assertEquals(expected, reloaded.scripts)
        assertEquals(35L, reloaded.estimate("Lab.S54", 1).minimumSeconds)

        val invalidTree = DocumentsContract.buildTreeDocumentUri(AUTHORITY, duplicate)
        val error = assertThrows(IllegalArgumentException::class.java) {
            AppFiles.importCatalog(context, invalidTree)
        }
        assertTrue(error.message.orEmpty().contains("Duplicate script filename"))
        assertEquals(expected, AppFiles.loadCatalog(context).scripts)
    }

    private data class ScriptFile(val id: String, val name: String, val bytes: ByteArray)

    private class ExportProvider(private val folders: Map<String, List<ScriptFile>>) : DocumentsProvider() {
        private val files = folders.values.flatten().associateBy(ScriptFile::id)

        override fun onCreate() = true

        override fun queryRoots(projection: Array<out String>?): Cursor =
            MatrixCursor(projection ?: arrayOf(DocumentsContract.Root.COLUMN_ROOT_ID))

        override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
            scriptsCursor(projection, listOf(findFile(documentId)))

        override fun queryChildDocuments(
            parentDocumentId: String,
            projection: Array<out String>?,
            sortOrder: String?,
        ): Cursor = scriptsCursor(projection, folders[parentDocumentId].orEmpty())

        override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
            folders[parentDocumentId].orEmpty().any { it.id == documentId }

        override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
            val script = findFile(documentId)
            val backingFile = File(requireNotNull(context).cacheDir, script.id)
            backingFile.writeBytes(script.bytes)
            return ParcelFileDescriptor.open(backingFile, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        private fun findFile(documentId: String) = files[documentId] ?: throw FileNotFoundException(documentId)

        private fun scriptsCursor(projection: Array<out String>?, scripts: List<ScriptFile>): Cursor {
            val columns = projection ?: arrayOf(
                Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            )
            return MatrixCursor(columns).apply {
                for (script in scripts) addRow(columns.map {
                    when (it) {
                        Document.COLUMN_DOCUMENT_ID -> script.id
                        Document.COLUMN_DISPLAY_NAME -> script.name
                        Document.COLUMN_MIME_TYPE -> "text/plain"
                        else -> null
                    }
                })
            }
        }
    }

    private companion object {
        const val AUTHORITY = "de.messplan.app.edithplus.test-export"
    }
}
