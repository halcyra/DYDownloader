package com.hhst.dydownloader.downloader;

import com.hhst.dydownloader.model.AccountPage;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import okhttp3.Cookie;
import okhttp3.Request;
import okhttp3.Response;

/** One creator feed. Server cookie updates stay in memory and never change saved login data. */
public final class AccountPageSession {
  private static final int[] BACKOFF_MS = {500, 1200};
  private final Map<String, Cookie> updates = new LinkedHashMap<>();
  private String initialCookie;

  public static class LoginRequiredException extends IOException {
    public LoginRequiredException(String message) {
      super(message);
    }
  }

  public static final class RateLimitException extends IOException {}

  @FunctionalInterface
  public interface Fetcher {
    AccountPage fetch(String cursor, int count, String cookie) throws IOException;
  }

  public synchronized AccountPage load(String cursor, int count, String cookie, Fetcher fetcher)
      throws IOException {
    if (!cookie.equals(initialCookie)) {
      updates.clear();
      initialCookie = cookie;
    }
    for (int attempt = 0; ; attempt++) {
      if (Thread.currentThread().isInterrupted()) throw new IOException("Request cancelled");
      try {
        AccountPage page = fetcher.fetch(cursor, count, currentCookie());
        if (!page.profiles().isEmpty() || page.nextCursor() == null
            || attempt == BACKOFF_MS.length) {
          return page;
        }
        // Advance only across a valid empty slice. Never guess or decrement a cursor.
        if (cursor.equals(page.nextCursor())) count = Math.max(4, count / 2);
        cursor = page.nextCursor();
      } catch (LoginRequiredException | RateLimitException denied) {
        throw denied;
      } catch (IOException failure) {
        if (attempt == BACKOFF_MS.length) throw failure;
        count = Math.max(4, count / 2);
      }
      try {
        Thread.sleep(BACKOFF_MS[attempt]);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IOException("Request cancelled", e);
      }
    }
  }

  public synchronized void receive(Request request, Response response) throws RateLimitException {
    if (response.code() == 429) throw new RateLimitException();
    if (!response.isSuccessful() || !request.url().equals(response.request().url())) return;
    for (Cookie cookie : Cookie.parseAll(request.url(), response.headers())) {
      if (cookie.matches(request.url())) updates.put(cookie.name(), cookie);
    }
  }

  private String currentCookie() {
    if (updates.isEmpty()) return initialCookie;
    Map<String, String> pairs = new LinkedHashMap<>();
    for (String part : initialCookie.split(";")) {
      int split = part.indexOf('=');
      if (split > 0) pairs.put(part.substring(0, split).trim(), part.substring(split + 1).trim());
    }
    long now = System.currentTimeMillis();
    for (Cookie cookie : updates.values()) {
      if (cookie.expiresAt() <= now) pairs.remove(cookie.name());
      else pairs.put(cookie.name(), cookie.value());
    }
    StringBuilder header = new StringBuilder();
    pairs.forEach(
        (name, value) -> {
          if (header.length() > 0) header.append("; ");
          header.append(name).append('=').append(value);
        });
    return header.toString();
  }
}
