package com.hhst.dydownloader.util;

public final class Cookies {
  private Cookies() {}

  public static String normalize(String cookie) {
    return cookie == null ? "" : cookie.trim();
  }
}
