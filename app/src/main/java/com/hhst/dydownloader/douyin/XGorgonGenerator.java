package com.hhst.dydownloader.douyin;

import com.hhst.dydownloader.util.SignatureDigest;
import java.nio.charset.StandardCharsets;

public final class XGorgonGenerator {
  private static final int LENGTH = 0x14;
  private static final int[] HEX_510 = {0x1E, 0x00, 0xE0, 0xE4, 0x93, 0x45, 0x01, 0xD0};

  private XGorgonGenerator() {}

  public static String sign(String query, long timestampSeconds) {
    return sign(query, timestampSeconds, "", "");
  }

  public static String sign(String query, long timestampSeconds, String body, String cookie) {
    int[] debug = new int[LENGTH];
    copyDigestPrefix(query, debug, 0);
    copyDigestPrefix(body, debug, 4);
    copyDigestPrefix(cookie, debug, 8);
    // Bytes 12..15 remain zero; bytes 16..19 hold big-endian timestamp seconds.
    debug[16] = (int) ((timestampSeconds >>> 24) & 0xFF);
    debug[17] = (int) ((timestampSeconds >>> 16) & 0xFF);
    debug[18] = (int) ((timestampSeconds >>> 8) & 0xFF);
    debug[19] = (int) (timestampSeconds & 0xFF);

    int[] sbox = buildSbox();
    applyStream(debug, sbox);
    transform(debug);

    StringBuilder out = new StringBuilder(52);
    out.append("0404");
    appendHexByte(out, HEX_510[7]);
    appendHexByte(out, HEX_510[3]);
    out.append("0001");
    for (int value : debug) {
      appendHexByte(out, value);
    }
    return out.toString();
  }

  private static void copyDigestPrefix(String value, int[] target, int offset) {
    if (value == null || value.isEmpty()) {
      return;
    }
    byte[] digest = SignatureDigest.md5(value.getBytes(StandardCharsets.UTF_8));
    for (int i = 0; i < 4; i++) {
      target[offset + i] = digest[i] & 0xFF;
    }
  }

  private static int[] buildSbox() {
    int[] sbox = new int[256];
    for (int i = 0; i < 256; i++) {
      sbox[i] = i;
    }
    int prev = -1;
    for (int i = 0; i < 256; i++) {
      int a;
      if (i == 0) {
        a = 0;
      } else if (prev >= 0) {
        a = prev;
      } else {
        a = sbox[i - 1];
      }
      if (a == 0x55 && i != 1 && prev != 0x55) {
        a = 0;
      }
      int c = (a + i + HEX_510[i & 7]) & 0xFF;
      prev = c < i ? c : -1;
      sbox[i] = sbox[c];
    }
    return sbox;
  }

  private static void applyStream(int[] debug, int[] sbox) {
    int[] state = sbox.clone();
    int acc = 0;
    for (int i = 0; i < LENGTH; i++) {
      acc = (sbox[i + 1] + acc) & 0xFF;
      int d = state[acc];
      state[i + 1] = d;
      int f = state[(d + d) & 0xFF];
      debug[i] ^= f;
    }
  }

  private static void transform(int[] debug) {
    for (int i = 0; i < LENGTH; i++) {
      int a = debug[i];
      int b = ((a & 0x0F) << 4) | ((a & 0xF0) >>> 4);
      int c = debug[(i + 1) % LENGTH];
      int d = b ^ c;
      int e = (Integer.reverse(d) >>> 24) & 0xFF;
      debug[i] = (~(e ^ LENGTH)) & 0xFF;
    }
  }

  private static void appendHexByte(StringBuilder out, int value) {
    int b = value & 0xFF;
    out.append(Character.forDigit((b >>> 4) & 0xF, 16));
    out.append(Character.forDigit(b & 0xF, 16));
  }
}
