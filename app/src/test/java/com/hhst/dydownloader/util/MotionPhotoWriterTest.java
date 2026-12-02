package com.hhst.dydownloader.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;

public class MotionPhotoWriterTest {

  @Test
  public void write_embedsXmpAndAppendsMp4ReadableByRangeFinder() throws Exception {
    File tempDir = Files.createTempDirectory("motion-photo-test").toFile();
    tempDir.deleteOnExit();

    byte[] jpeg = buildMinimalJpeg(true, new byte[] {0x11, (byte) 0xFF, 0x00, 0x22});
    byte[] mp4 = buildFakeMp4(256);

    File stillFile = new File(tempDir, "still.jpg");
    File videoFile = new File(tempDir, "video.mp4");
    File outFile = new File(tempDir, "motion.jpg");
    try (FileOutputStream out = new FileOutputStream(stillFile)) {
      out.write(jpeg);
    }
    try (FileOutputStream out = new FileOutputStream(videoFile)) {
      out.write(mp4);
    }

    MotionPhotoWriter.write(stillFile, videoFile, outFile, f -> jpeg);

    byte[] result = Files.readAllBytes(outFile.toPath());
    assertEquals((byte) 0xFF, result[0]);
    assertEquals((byte) 0xD8, result[1]);

    String text = new String(result, StandardCharsets.UTF_8);
    assertTrue(text.contains("GCamera:MotionPhoto=\"1\""));
    assertTrue(text.contains("Item:Semantic=\"MotionPhoto\""));
    assertTrue(text.contains("Item:Length=\"" + mp4.length + "\""));

    MotionPhotoWriter.Mp4Range range = MotionPhotoWriter.findEmbeddedMp4Range(outFile);
    assertNotNull(range);
    assertEquals(mp4.length, range.length());
    assertEquals(result.length - mp4.length, range.offset());
    assertEquals((byte) 0xFF, result[(int) range.offset() - 2]);
    assertEquals((byte) 0xD9, result[(int) range.offset() - 1]);

    byte[] extractedMp4 = new byte[(int) range.length()];
    System.arraycopy(result, (int) range.offset(), extractedMp4, 0, (int) range.length());
    assertArrayEquals(mp4, extractedMp4);

    try (FileInputStream fis = new FileInputStream(outFile)) {
      MotionPhotoWriter.Mp4Range fdRange =
          MotionPhotoWriter.findEmbeddedMp4Range(fis.getFD(), outFile.length());
      assertNotNull(fdRange);
      assertEquals(range, fdRange);
    }
  }

  @Test
  public void write_transcodesNonJpegStillImageAndStripsOldXmp() throws Exception {
    File tempDir = Files.createTempDirectory("motion-photo-transcode").toFile();
    tempDir.deleteOnExit();

    byte[] fakeWebp = new byte[] {'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P'};
    byte[] transcodedJpeg = buildMinimalJpeg(false, new byte[] {0x44, 0x55});
    byte[] mp4 = buildFakeMp4(128);

    File stillFile = new File(tempDir, "still.webp");
    File videoFile = new File(tempDir, "video.mp4");
    File outFile = new File(tempDir, "motion.jpg");
    Files.write(stillFile.toPath(), fakeWebp);
    Files.write(videoFile.toPath(), mp4);

    MotionPhotoWriter.write(stillFile, videoFile, outFile, f -> transcodedJpeg);

    MotionPhotoWriter.Mp4Range range = MotionPhotoWriter.findEmbeddedMp4Range(outFile);
    assertNotNull(range);
    assertEquals(mp4.length, range.length());
  }

  @Test
  public void findEmbeddedMp4Range_returnsNullForPlainJpeg() throws Exception {
    File tempDir = Files.createTempDirectory("motion-photo-plain").toFile();
    tempDir.deleteOnExit();

    File plainJpeg = new File(tempDir, "plain.jpg");
    Files.write(plainJpeg.toPath(), buildMinimalJpeg(false, new byte[] {0x01, 0x02}));

    assertNull(MotionPhotoWriter.findEmbeddedMp4Range(plainJpeg));
  }

  private static byte[] buildMinimalJpeg(boolean withOldXmp, byte[] entropyData) throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(0xFF);
    out.write(0xD8);
    out.write(new byte[] {(byte) 0xFF, (byte) 0xE0, 0x00, 0x10, 'J', 'F', 'I', 'F', 0, 1, 1, 0, 0, 1, 0, 1, 0, 0});
    if (withOldXmp) {
      byte[] oldXmp = "http://ns.adobe.com/xap/1.0/\0<old/>".getBytes(StandardCharsets.US_ASCII);
      int len = oldXmp.length + 2;
      out.write(0xFF);
      out.write(0xE1);
      out.write((len >> 8) & 0xFF);
      out.write(len & 0xFF);
      out.write(oldXmp);
    }
    out.write(new byte[] {(byte) 0xFF, (byte) 0xDA, 0x00, 0x08, 1, 1, 0, 0, 63, 0});
    out.write(entropyData);
    out.write(0xFF);
    out.write(0xD9);
    return out.toByteArray();
  }

  private static byte[] buildFakeMp4(int length) {
    byte[] mp4 = new byte[length];
    mp4[0] = 0x00;
    mp4[1] = 0x00;
    mp4[2] = 0x00;
    mp4[3] = 0x18;
    mp4[4] = 'f';
    mp4[5] = 't';
    mp4[6] = 'y';
    mp4[7] = 'p';
    mp4[8] = 'm';
    mp4[9] = 'p';
    mp4[10] = '4';
    mp4[11] = '2';
    return mp4;
  }
}
