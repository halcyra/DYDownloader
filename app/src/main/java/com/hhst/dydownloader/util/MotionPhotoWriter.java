package com.hhst.dydownloader.util;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class MotionPhotoWriter {
  private static final byte[] XMP_HEADER =
      "http://ns.adobe.com/xap/1.0/\0".getBytes(StandardCharsets.US_ASCII);
  private static final Pattern MOTION_PHOTO_ITEM_PATTERN =
      Pattern.compile(
          "<Container:Item\\b[^>]*Item:Semantic=\"MotionPhoto\"[^>]*Item:Length=\"(\\d+)\"|"
              + "<Container:Item\\b[^>]*Item:Length=\"(\\d+)\"[^>]*Item:Semantic=\"MotionPhoto\"",
          Pattern.DOTALL);
  private static final Pattern MICRO_VIDEO_OFFSET_PATTERN =
      Pattern.compile("GCamera:MicroVideoOffset=\"(\\d+)\"");

  private static final int INITIAL_PROBE_HEADER_BYTES = 8 * 1024;
  private static final int MAX_PROBE_HEADER_BYTES = 128 * 1024;
  private static final int IO_BUFFER_SIZE = 64 * 1024;
  private static final long HEADER_NEEDS_MORE_DATA = -2L;

  private MotionPhotoWriter() {}

  public interface ImageTranscoder {
    byte[] toJpeg(File imageFile) throws IOException;
  }

  public record Mp4Range(long offset, long length) {}

  public static void write(File stillImageFile, File videoFile, File outputFile)
      throws IOException {
    write(stillImageFile, videoFile, outputFile, MotionPhotoWriter::androidToJpeg);
  }

  public static void write(
      File stillImageFile, File videoFile, File outputFile, ImageTranscoder transcoder)
      throws IOException {
    if (stillImageFile == null || !stillImageFile.isFile()) {
      throw new IOException("Still image file missing");
    }
    if (videoFile == null || !videoFile.isFile()) {
      throw new IOException("Motion video file missing");
    }
    long videoLength = videoFile.length();
    if (!isMp4File(videoFile)) {
      throw new IOException("Invalid MP4 video for MotionPhoto");
    }

    byte[] rawStill = readAllBytes(stillImageFile);
    byte[] jpegBytes = isJpeg(rawStill) ? rawStill : transcoder.toJpeg(stillImageFile);
    if (!isJpeg(jpegBytes)) {
      throw new IOException("Failed to prepare JPEG bytes");
    }

    byte[] xmpSegment = buildXmpApp1Segment(videoLength);
    if (outputFile.getParentFile() != null) {
      outputFile.getParentFile().mkdirs();
    }

    File tmpOutput = new File(outputFile.getAbsolutePath() + ".tmp");
    try (OutputStream out =
            new BufferedOutputStream(new FileOutputStream(tmpOutput, false), IO_BUFFER_SIZE);
        InputStream videoIn = new FileInputStream(videoFile)) {
      writeJpegWithXmp(jpegBytes, xmpSegment, out);
      copyStream(videoIn, out);
      out.flush();
    } catch (Exception e) {
      if (tmpOutput.exists()) {
        tmpOutput.delete();
      }
      if (e instanceof IOException ioException) {
        throw ioException;
      }
      throw new IOException("Failed writing MotionPhoto", e);
    }

    if (outputFile.exists()) {
      outputFile.delete();
    }
    if (!tmpOutput.renameTo(outputFile)) {
      tmpOutput.delete();
      throw new IOException("Cannot finalize MotionPhoto output");
    }
  }

  public static Mp4Range findEmbeddedMp4Range(File file) {
    if (file == null || !file.isFile()) {
      return null;
    }
    long totalLength = file.length();
    if (totalLength < 32) {
      return null;
    }
    try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
      return findEmbeddedMp4Range(raf, totalLength);
    } catch (IOException ignored) {
      return null;
    }
  }

  public static Mp4Range findEmbeddedMp4Range(FileDescriptor fd, long totalLength) {
    if (fd == null || !fd.valid() || totalLength < 32) {
      return null;
    }
    try {
      FileInputStream fis = new FileInputStream(fd);
      fis.getChannel().position(0);
      byte[] header =
          readUpTo(fis, (int) Math.min(totalLength, INITIAL_PROBE_HEADER_BYTES));
      long mp4Length = parseMp4LengthFromJpegHeaderWithStatus(header);
      if (mp4Length == HEADER_NEEDS_MORE_DATA && totalLength > INITIAL_PROBE_HEADER_BYTES) {
        fis.getChannel().position(0);
        header = readUpTo(fis, (int) Math.min(totalLength, MAX_PROBE_HEADER_BYTES));
        mp4Length = parseMp4LengthFromJpegHeaderWithStatus(header);
      }
      if (mp4Length <= 8 || mp4Length >= totalLength) {
        return null;
      }
      long offset = totalLength - mp4Length;
      fis.getChannel().position(offset);
      byte[] ftyp = new byte[8];
      if (!readFully(fis, ftyp) || !hasFtypBox(ftyp)) {
        return null;
      }
      return new Mp4Range(offset, mp4Length);
    } catch (IOException ignored) {
      return null;
    }
  }

  private static Mp4Range findEmbeddedMp4Range(RandomAccessFile raf, long totalLength)
      throws IOException {
    raf.seek(0);
    byte[] header = new byte[(int) Math.min(totalLength, INITIAL_PROBE_HEADER_BYTES)];
    raf.readFully(header);
    long mp4Length = parseMp4LengthFromJpegHeaderWithStatus(header);
    if (mp4Length == HEADER_NEEDS_MORE_DATA && totalLength > INITIAL_PROBE_HEADER_BYTES) {
      raf.seek(0);
      header = new byte[(int) Math.min(totalLength, MAX_PROBE_HEADER_BYTES)];
      raf.readFully(header);
      mp4Length = parseMp4LengthFromJpegHeaderWithStatus(header);
    }
    if (mp4Length <= 8 || mp4Length >= totalLength) {
      return null;
    }
    long offset = totalLength - mp4Length;
    raf.seek(offset);
    byte[] ftyp = new byte[8];
    raf.readFully(ftyp);
    return hasFtypBox(ftyp) ? new Mp4Range(offset, mp4Length) : null;
  }

  private static long parseMp4LengthFromJpegHeaderWithStatus(byte[] bytes) {
    if (!isJpeg(bytes)) {
      return -1L;
    }
    int pos = 2;
    while (pos + 1 < bytes.length) {
      if ((bytes[pos] & 0xFF) != 0xFF) {
        return -1L;
      }
      while (pos < bytes.length && (bytes[pos] & 0xFF) == 0xFF) {
        pos++;
      }
      if (pos >= bytes.length) {
        return HEADER_NEEDS_MORE_DATA;
      }
      int marker = bytes[pos++] & 0xFF;
      if (marker == 0xDA || marker == 0xD9) {
        return -1L;
      }
      if (marker == 0x00 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD8)) {
        continue;
      }
      if (pos + 1 >= bytes.length) {
        return HEADER_NEEDS_MORE_DATA;
      }
      int segmentLength = ((bytes[pos] & 0xFF) << 8) | (bytes[pos + 1] & 0xFF);
      if (segmentLength < 2) {
        return -1L;
      }
      if (pos + segmentLength > bytes.length) {
        return HEADER_NEEDS_MORE_DATA;
      }
      int payloadStart = pos + 2;
      int payloadLength = segmentLength - 2;
      if (marker == 0xE1 && startsWith(bytes, payloadStart, payloadLength, XMP_HEADER)) {
        String xmp =
            new String(
                bytes,
                payloadStart + XMP_HEADER.length,
                payloadLength - XMP_HEADER.length,
                StandardCharsets.UTF_8);
        long parsed = extractMotionPhotoLength(xmp);
        if (parsed > 0) {
          return parsed;
        }
      }
      pos += segmentLength;
    }
    return HEADER_NEEDS_MORE_DATA;
  }

  private static long extractMotionPhotoLength(String xmp) {
    Matcher itemMatcher = MOTION_PHOTO_ITEM_PATTERN.matcher(xmp);
    if (itemMatcher.find()) {
      String group1 = itemMatcher.group(1);
      String value = group1 != null ? group1 : itemMatcher.group(2);
      if (value != null) {
        return parsePositiveLong(value);
      }
    }
    Matcher legacyMatcher = MICRO_VIDEO_OFFSET_PATTERN.matcher(xmp);
    if (legacyMatcher.find()) {
      return parsePositiveLong(legacyMatcher.group(1));
    }
    return -1L;
  }

  private static long parsePositiveLong(String value) {
    try {
      long parsed = Long.parseLong(value);
      return parsed > 0 ? parsed : -1L;
    } catch (NumberFormatException ignored) {
      return -1L;
    }
  }

  private static byte[] buildXmpApp1Segment(long videoLength) throws IOException {
    String xmpXml =
        String.format(
            Locale.ROOT,
            "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">"
                + "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">"
                + "<rdf:Description rdf:about=\"\""
                + " xmlns:GCamera=\"http://ns.google.com/photos/1.0/camera/\""
                + " xmlns:Container=\"http://ns.google.com/photos/1.0/container/\""
                + " xmlns:Item=\"http://ns.google.com/photos/1.0/container/item/\""
                + " GCamera:MotionPhoto=\"1\""
                + " GCamera:MotionPhotoVersion=\"1\""
                + " GCamera:MotionPhotoPresentationTimestampUs=\"0\">"
                + "<Container:Directory><rdf:Seq>"
                + "<rdf:li rdf:parseType=\"Resource\">"
                + "<Container:Item Item:Mime=\"image/jpeg\" Item:Semantic=\"Primary\" Item:Length=\"0\" Item:Padding=\"0\"/>"
                + "</rdf:li>"
                + "<rdf:li rdf:parseType=\"Resource\">"
                + "<Container:Item Item:Mime=\"video/mp4\" Item:Semantic=\"MotionPhoto\" Item:Length=\"%d\" Item:Padding=\"0\"/>"
                + "</rdf:li>"
                + "</rdf:Seq></Container:Directory>"
                + "</rdf:Description>"
                + "</rdf:RDF>"
                + "</x:xmpmeta>",
            videoLength);
    byte[] xmpBytes = xmpXml.getBytes(StandardCharsets.UTF_8);
    int segmentLength = 2 + XMP_HEADER.length + xmpBytes.length;
    if (segmentLength > 0xFFFF) {
      throw new IOException("XMP segment exceeds APP1 limit");
    }
    ByteArrayOutputStream segment = new ByteArrayOutputStream(segmentLength + 2);
    segment.write(0xFF);
    segment.write(0xE1);
    segment.write((segmentLength >> 8) & 0xFF);
    segment.write(segmentLength & 0xFF);
    segment.write(XMP_HEADER);
    segment.write(xmpBytes);
    return segment.toByteArray();
  }

  private static void writeJpegWithXmp(byte[] jpeg, byte[] xmpSegment, OutputStream out)
      throws IOException {
    out.write(0xFF);
    out.write(0xD8);

    int pos = 2;
    boolean xmpWritten = false;
    boolean eoiWritten = false;

    while (pos < jpeg.length) {
      int markerStart = pos;
      if ((jpeg[pos] & 0xFF) != 0xFF) {
        if (!xmpWritten) {
          out.write(xmpSegment);
          xmpWritten = true;
        }
        out.write(jpeg, pos, jpeg.length - pos);
        break;
      }
      while (pos < jpeg.length && (jpeg[pos] & 0xFF) == 0xFF) {
        pos++;
      }
      if (pos >= jpeg.length) {
        break;
      }
      int marker = jpeg[pos++] & 0xFF;

      if (marker == 0xD9) {
        if (!xmpWritten) {
          out.write(xmpSegment);
          xmpWritten = true;
        }
        out.write(0xFF);
        out.write(0xD9);
        eoiWritten = true;
        break;
      }

      if (marker == 0x00 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD8)) {
        out.write(0xFF);
        out.write(marker);
        continue;
      }

      if (pos + 1 >= jpeg.length) {
        break;
      }
      int segmentLength = ((jpeg[pos] & 0xFF) << 8) | (jpeg[pos + 1] & 0xFF);
      if (segmentLength < 2 || pos + segmentLength > jpeg.length) {
        break;
      }

      if (marker == 0xDA) {
        if (!xmpWritten) {
          out.write(xmpSegment);
          xmpWritten = true;
        }
        out.write(jpeg, markerStart, (pos + segmentLength) - markerStart);
        pos += segmentLength;

        int scanStart = pos;
        while (pos < jpeg.length) {
          if ((jpeg[pos] & 0xFF) != 0xFF) {
            pos++;
            continue;
          }
          int ffPos = pos;
          while (pos < jpeg.length && (jpeg[pos] & 0xFF) == 0xFF) {
            pos++;
          }
          if (pos >= jpeg.length) {
            out.write(jpeg, scanStart, jpeg.length - scanStart);
            break;
          }
          int next = jpeg[pos] & 0xFF;
          if (next == 0x00 || (next >= 0xD0 && next <= 0xD7)) {
            pos++;
            continue;
          }
          out.write(jpeg, scanStart, ffPos - scanStart);
          if (next == 0xD9) {
            out.write(0xFF);
            out.write(0xD9);
            eoiWritten = true;
            pos++;
            return;
          }
          pos = ffPos;
          break;
        }
        continue;
      }

      int payloadStart = pos + 2;
      int payloadLength = segmentLength - 2;
      boolean isOldXmp =
          marker == 0xE1 && startsWith(jpeg, payloadStart, payloadLength, XMP_HEADER);
      if (!isOldXmp) {
        out.write(jpeg, markerStart, (pos + segmentLength) - markerStart);
      }
      if (!xmpWritten && marker == 0xE0) {
        out.write(xmpSegment);
        xmpWritten = true;
      } else if (!xmpWritten && marker != 0xE0 && !isOldXmp) {
        out.write(xmpSegment);
        xmpWritten = true;
      }
      pos += segmentLength;
    }

    if (!xmpWritten) {
      out.write(xmpSegment);
    }
    if (!eoiWritten) {
      out.write(0xFF);
      out.write(0xD9);
    }
  }

  private static byte[] androidToJpeg(File imageFile) throws IOException {
    Bitmap bitmap = BitmapFactory.decodeFile(imageFile.getAbsolutePath());
    if (bitmap == null) {
      throw new IOException("Cannot decode still image");
    }
    try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
      if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 95, baos)) {
        throw new IOException("Cannot encode JPEG for MotionPhoto");
      }
      return baos.toByteArray();
    } finally {
      bitmap.recycle();
    }
  }

  private static boolean isJpeg(byte[] bytes) {
    return bytes != null
        && bytes.length >= 4
        && (bytes[0] & 0xFF) == 0xFF
        && (bytes[1] & 0xFF) == 0xD8;
  }

  private static boolean isMp4File(File file) throws IOException {
    if (file.length() < 8) {
      return false;
    }
    byte[] header = new byte[8];
    try (InputStream in = new FileInputStream(file)) {
      return readFully(in, header) && hasFtypBox(header);
    }
  }

  private static boolean hasFtypBox(byte[] header) {
    return header != null
        && header.length >= 8
        && header[4] == 0x66
        && header[5] == 0x74
        && header[6] == 0x79
        && header[7] == 0x70;
  }

  private static boolean startsWith(byte[] source, int offset, int length, byte[] prefix) {
    if (length < prefix.length || offset + prefix.length > source.length) {
      return false;
    }
    for (int i = 0; i < prefix.length; i++) {
      if (source[offset + i] != prefix[i]) {
        return false;
      }
    }
    return true;
  }

  private static byte[] readAllBytes(File file) throws IOException {
    try (InputStream in = new FileInputStream(file);
        ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.max(256, file.length()))) {
      copyStream(in, out);
      return out.toByteArray();
    }
  }

  private static byte[] readUpTo(InputStream in, int maxBytes) throws IOException {
    byte[] buffer = new byte[maxBytes];
    int total = 0;
    while (total < maxBytes) {
      int read = in.read(buffer, total, maxBytes - total);
      if (read < 0) {
        break;
      }
      total += read;
    }
    if (total == maxBytes) {
      return buffer;
    }
    byte[] exact = new byte[total];
    System.arraycopy(buffer, 0, exact, 0, total);
    return exact;
  }

  private static boolean readFully(InputStream in, byte[] target) throws IOException {
    int total = 0;
    while (total < target.length) {
      int read = in.read(target, total, target.length - total);
      if (read < 0) {
        return false;
      }
      total += read;
    }
    return true;
  }

  private static void copyStream(InputStream in, OutputStream out) throws IOException {
    byte[] buffer = new byte[IO_BUFFER_SIZE];
    int read;
    while ((read = in.read(buffer)) != -1) {
      out.write(buffer, 0, read);
    }
  }
}
