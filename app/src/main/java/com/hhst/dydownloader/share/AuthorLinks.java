package com.hhst.dydownloader.share;

import com.hhst.dydownloader.model.Platform;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

public final class AuthorLinks {
  private AuthorLinks() {}

  public static String buildAuthorUrl(Platform platform, String secUserId) {
    if (secUserId == null || secUserId.isBlank()) {
      return "";
    }
    String trimmed = secUserId.trim();
    if (platform == Platform.TIKTOK) {
      try {
        return "https://www.tiktok.com/@_?secUid="
            + URLEncoder.encode(trimmed, StandardCharsets.UTF_8.name());
      } catch (UnsupportedEncodingException e) {
        throw new IllegalStateException(e);
      }
    }
    return "https://www.douyin.com/user/" + trimmed;
  }
}
