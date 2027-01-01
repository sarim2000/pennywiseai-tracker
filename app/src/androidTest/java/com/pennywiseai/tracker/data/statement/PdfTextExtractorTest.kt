package com.pennywiseai.tracker.data.statement

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException

/** PDFBox runs here without Bouncy Castle, which the app leaves out. */
class PdfTextExtractorTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val file = File(context.cacheDir, "statement-test.pdf")

    @Before
    fun setUp() = PDFBoxResourceLoader.init(context)

    private fun extract(password: String? = null) = PdfTextExtractor.extractText(context, Uri.fromFile(file), password)

    private fun writeStatement(keyLength: Int?) = PDDocument().use { pdf ->
        val page = PDPage().also(pdf::addPage)
        PDPageContentStream(pdf, page).use {
            it.beginText()
            it.setFont(PDType1Font.HELVETICA, 12f)
            it.newLineAtOffset(50f, 700f)
            it.showText("Test Shop 120.00")
            it.endText()
        }
        if (keyLength != null) {
            pdf.protect(StandardProtectionPolicy("owner", "secret", AccessPermission()).apply { encryptionKeyLength = keyLength })
        }
        pdf.save(file)
    }

    @Test
    fun aPlainStatementIsRead() {
        writeStatement(keyLength = null)
        assertEquals("Test Shop 120.00", extract().trim())
    }

    @Test
    fun aPasswordStatementOpensOnlyWithItsPassword() {
        for (keyLength in listOf(40, 128, 256)) {
            writeStatement(keyLength)
            assertFalse(assertThrows(PdfPasswordRequiredException::class.java) { extract() }.wrongPassword)
            assertTrue(assertThrows(PdfPasswordRequiredException::class.java) { extract("wrong") }.wrongPassword)
            assertEquals("Test Shop 120.00", extract("secret").trim())
        }
    }

    /** It can't be opened, but as an error the import reports, not a missing class that crashes the app. */
    @Test
    fun aCertificateLockedPdfFailsAsUnreadable() {
        val pdf = StringBuilder("%PDF-1.6\n")
        val offsets = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [] /Count 0 >>",
            "<< /Filter /Adobe.PubSec /SubFilter /adbe.pkcs7.s4 /V 1 /Length 40 /Recipients [<3000>] >>"
        ).mapIndexed { i, body -> pdf.length.also { pdf.append("${i + 1} 0 obj\n$body\nendobj\n") } }
        val xref = pdf.length
        pdf.append("xref\n0 4\n0000000000 65535 f \n")
        offsets.forEach { pdf.append("%010d 00000 n \n".format(java.util.Locale.ROOT, it)) }
        pdf.append("trailer\n<< /Root 1 0 R /Encrypt 3 0 R /ID [<00> <00>] /Size 4 >>\nstartxref\n$xref\n%%EOF\n")
        file.writeText(pdf.toString())
        assertThrows(IOException::class.java) { extract("secret") }
    }
}
