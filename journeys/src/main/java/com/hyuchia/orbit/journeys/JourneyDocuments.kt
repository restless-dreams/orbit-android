package com.hyuchia.orbit.journeys

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/**
 * A place of the journeys' own to save files into, as an app that keeps documents offers one in Android's save
 * screen: "Journeys", a folder, its documents held in memory. Each is written through a pipe whose reading can be
 * held up ([hold]), so a journey catches an app in the middle of writing one, as a slow cloud or a full card would,
 * and sees what the app does with it afterwards: what was written each time it was opened, and whether it was
 * deleted.
 */
class JourneyDocuments : DocumentsProvider() {
    /** A document saved here: its name, and each time it was opened to be written, what reached it. */
    class Saved(val name: String, val type: String) {
        /** What each write that reached its end held, in order; a write the app didn't finish isn't among them. */
        val writes = mutableListOf<ByteArray>()

        /** How many times it was opened to be written, whether those writes ended or not. */
        @Volatile
        var opened = 0

        @Volatile
        var deleted = false

        /** What it holds now: the last write that reached its end, or nothing. */
        val bytes: ByteArray get() = synchronized(writes) { writes.lastOrNull() ?: ByteArray(0) }
    }

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(projection ?: ROOT_COLUMNS).apply {
        newRow()
            .add(Root.COLUMN_ROOT_ID, ROOT)
            .add(Root.COLUMN_DOCUMENT_ID, ROOT)
            .add(Root.COLUMN_TITLE, TITLE)
            .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE or Root.FLAG_LOCAL_ONLY)
            .add(Root.COLUMN_ICON, android.R.drawable.ic_menu_save)
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor = MatrixCursor(projection ?: DOCUMENT_COLUMNS).apply {
        if (documentId == ROOT) {
            newRow()
                .add(Document.COLUMN_DOCUMENT_ID, ROOT)
                .add(Document.COLUMN_DISPLAY_NAME, TITLE)
                .add(Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR)
                .add(Document.COLUMN_FLAGS, Document.FLAG_DIR_SUPPORTS_CREATE)
        } else {
            row(this, documentId, documents[documentId]?.takeUnless { it.deleted } ?: throw FileNotFoundException(documentId))
        }
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor =
        MatrixCursor(projection ?: DOCUMENT_COLUMNS).apply {
            documents.filterValues { !it.deleted }.forEach { (id, saved) -> row(this, id, saved) }
        }

    private fun row(cursor: MatrixCursor, id: String, saved: Saved) {
        cursor.newRow()
            .add(Document.COLUMN_DOCUMENT_ID, id)
            .add(Document.COLUMN_DISPLAY_NAME, saved.name)
            .add(Document.COLUMN_MIME_TYPE, saved.type)
            .add(Document.COLUMN_SIZE, saved.bytes.size.toLong())
            .add(Document.COLUMN_FLAGS, Document.FLAG_SUPPORTS_WRITE or Document.FLAG_SUPPORTS_DELETE)
            .add(Document.COLUMN_LAST_MODIFIED, System.currentTimeMillis())
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        val id = UUID.randomUUID().toString()
        documents[id] = Saved(displayName, mimeType)
        return id
    }

    override fun deleteDocument(documentId: String) {
        (documents[documentId] ?: throw FileNotFoundException(documentId)).deleted = true
    }

    /**
     * A document to read gets what it holds; one to write gets a pipe, read here once nothing holds it up ([hold]):
     * what an app writes there blocks once the pipe is full, until then. A write that ends with the app closing it
     * is kept; one the app gives up, or whose app stops, isn't.
     */
    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val saved = documents[documentId]?.takeUnless { it.deleted } ?: throw FileNotFoundException(documentId)
        val (reading, writing) = ParcelFileDescriptor.createReliablePipe()

        if ('w' !in mode) {
            thread(name = "Journey document out") { ParcelFileDescriptor.AutoCloseOutputStream(writing).use { it.write(saved.bytes) } }
            return reading
        }

        saved.opened += 1

        thread(name = "Journey document in") {
            hold?.await()
            val read = ByteArrayOutputStream()

            try {
                FileInputStream(reading.fileDescriptor).copyTo(read)
                // How the app closed it: given up, or its process stopped, it throws.
                reading.checkError()
                synchronized(saved.writes) { saved.writes += read.toByteArray() }
            } catch (_: IOException) {
                // Nothing of a write that didn't reach its end is kept.
            } finally {
                reading.close()
            }
        }

        return writing
    }

    companion object {
        const val TITLE = "Journeys"

        private const val ROOT = "root"

        private val ROOT_COLUMNS = arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_FLAGS, Root.COLUMN_ICON)

        private val DOCUMENT_COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_FLAGS,
            Document.COLUMN_LAST_MODIFIED,
        )

        /** Every document made here since the journeys' process started, by its id, deleted ones too. */
        val documents = ConcurrentHashMap<String, Saved>()

        /** While set, what's written to a document waits in its pipe until it's counted down. */
        @Volatile
        var hold: CountDownLatch? = null
    }
}
