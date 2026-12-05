package com.asistan.cip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;

public class AttachmentUploadClientTest {
    @Test
    public void allowsOnlyDocumentAndImageAttachmentMimeTypes() {
        assertTrue(AttachmentUploadClient.isSupportedMimeType("image/jpeg"));
        assertTrue(AttachmentUploadClient.isSupportedMimeType("image/png"));
        assertTrue(AttachmentUploadClient.isSupportedMimeType("application/pdf"));
        assertTrue(AttachmentUploadClient.isSupportedMimeType("text/plain"));
        assertFalse(AttachmentUploadClient.isSupportedMimeType("application/octet-stream"));
        assertFalse(AttachmentUploadClient.isSupportedMimeType("image/svg+xml"));
    }

    @Test
    public void appliesSeparateTextAndBinarySizeLimits() {
        assertEquals(10L * 1024L * 1024L,
                AttachmentUploadClient.maxBytesForMimeType("image/jpeg"));
        assertEquals(10L * 1024L * 1024L,
                AttachmentUploadClient.maxBytesForMimeType("application/pdf"));
        assertEquals(2L * 1024L * 1024L,
                AttachmentUploadClient.maxBytesForMimeType("text/plain"));
        assertEquals(0L,
                AttachmentUploadClient.maxBytesForMimeType("application/octet-stream"));
    }

    @Test
    public void rejectsSpoofedPngAndAcceptsPdfSignature() throws Exception {
        File png = File.createTempFile("cip-png-", ".part");
        File pdf = File.createTempFile("cip-pdf-", ".part");
        try (FileOutputStream pngOutput = new FileOutputStream(png);
             FileOutputStream pdfOutput = new FileOutputStream(pdf)) {
            pngOutput.write("not-png".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            pdfOutput.write("%PDF-1.7 test".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        try {
            assertFalse(AttachmentUploadClient.magicMatches(png, "image/png"));
            assertTrue(AttachmentUploadClient.magicMatches(pdf, "application/pdf"));
        } finally {
            png.delete();
            pdf.delete();
        }
    }

    @Test
    public void preparedAttachmentCleanupDeletesTemporaryFile() throws Exception {
        File temp = File.createTempFile("cip-cleanup-", ".part");
        AttachmentUploadClient.PreparedAttachment prepared =
                new AttachmentUploadClient.PreparedAttachment(
                        null, "text/plain", "notes.txt", 1L, temp);
        prepared.cleanup();
        assertFalse(temp.exists());
    }
}
