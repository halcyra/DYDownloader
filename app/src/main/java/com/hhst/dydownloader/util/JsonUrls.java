package com.hhst.dydownloader.util;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Optional;

public final class JsonUrls {
  private JsonUrls() {}

  /** Returns the last non-blank URL in a JSON string array, or empty. */
  public static Optional<String> last(JsonNode urls) {
    if (!urls.isArray() || urls.isEmpty()) {
      return Optional.empty();
    }
    for (int i = urls.size() - 1; i >= 0; i--) {
      String url = urls.path(i).asText("").trim();
      if (!url.isEmpty()) {
        return Optional.of(url);
      }
    }
    return Optional.empty();
  }
}
