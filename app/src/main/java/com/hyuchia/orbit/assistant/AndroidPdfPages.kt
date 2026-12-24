package com.hyuchia.orbit.assistant

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import androidx.annotation.RequiresApi
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** The pages of a PDF that go as pictures, at most. */
private const val PAGES = 8

/** A page's picture's longest side, as the pictures that go to the AI are sized. */
private const val LONGEST_SIDE = 1568

private const val QUALITY = 85

/**
 * A PDF's first pages as pictures, for an AI that sees pictures but doesn't
 * read PDFs, rendered by Android's own `PdfRenderer`, which reads a file:
 * on Android 11 and later one in memory (`memfd_create`), so a private
 * map's PDF never reaches the storage; on Android 10, one in `folder` (the
 * app's cache), a file of its own for each render, deleted as soon as it's
 * rendered, and every one there as the app starts and as private maps lock
 * ([clear]), should Android have closed Orbit in the middle of one. A PDF it can't render
 * gives none, and the AI is told it wasn't sent.
 */
class AndroidPdfPages(private val folder: File) : PdfPages {
    override suspend fun pictures(pdf: Attachment): List<Attachment> = withContext(Dispatchers.IO) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) inMemory(pdf) else throughAFile(pdf)
        } catch (unrendered: Exception) {
            emptyList()
        }
    }

    /** Deletes every PDF left in the folder. */
    fun clear() {
        folder.listFiles()?.forEach { it.delete() }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun inMemory(pdf: Attachment): List<Attachment> {
        val memory = Os.memfd_create("orbit-pdf", 0)

        try {
            var written = 0

            while (written < pdf.bytes.size) {
                written += Os.write(memory, pdf.bytes, written, pdf.bytes.size - written)
            }

            Os.lseek(memory, 0, OsConstants.SEEK_SET)
            return ParcelFileDescriptor.dup(memory).use { rendered(pdf, it) }
        } finally {
            Os.close(memory)
        }
    }

    // A file of its own for each render, as two may run at once: the folder is cleared only as Orbit starts and as private maps lock.
    private fun throughAFile(pdf: Attachment): List<Attachment> {
        folder.mkdirs()
        val file = File(folder, "${UUID.randomUUID()}.pdf")

        try {
            file.writeBytes(pdf.bytes)
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { rendered(pdf, it) }
        } finally {
            file.delete()
        }
    }

    private fun rendered(pdf: Attachment, descriptor: ParcelFileDescriptor): List<Attachment> = PdfRenderer(descriptor).use { renderer ->
        (0 until minOf(renderer.pageCount, PAGES)).map { index -> renderer.openPage(index).use { page -> picture(pdf, index, page) } }
    }

    private fun picture(pdf: Attachment, index: Int, page: PdfRenderer.Page): Attachment {
        val scale = LONGEST_SIDE.toFloat() / maxOf(page.width, page.height, 1)
        val bitmap = createBitmap((page.width * scale).toInt().coerceAtLeast(1), (page.height * scale).toInt().coerceAtLeast(1))

        try {
            // A PDF's page is drawn over nothing: white, as paper.
            bitmap.eraseColor(Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }.toByteArray()
            return Attachment("${pdf.name.substringBeforeLast('.')}, page ${index + 1}.jpg", "image/jpeg", bytes)
        } finally {
            bitmap.recycle()
        }
    }
}
