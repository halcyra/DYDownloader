package com.hhst.dydownloader.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DownloadErrorMessageTest {

  @Test
  public void compactError_normalizesAndTruncates() {
    assertEquals(
        "Download failed: 403",
        DownloadErrorMessage.compactError(
            "IOException: Download failed: 403 (SocketTimeoutException: timed out)"));
    assertEquals("", DownloadErrorMessage.compactError("   "));
    String longError = "x".repeat(80);
    assertEquals(60, DownloadErrorMessage.compactError(longError).length());
    assertTrue(DownloadErrorMessage.compactError(longError).endsWith("..."));
  }
}
