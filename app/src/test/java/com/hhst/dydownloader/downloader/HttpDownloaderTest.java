package com.hhst.dydownloader.downloader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.fail;
import static org.junit.Assert.assertNull;

import com.hhst.dydownloader.model.Platform;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Test;

public class HttpDownloaderTest {

  @Test
  public void download_cancellationRemovesPartialFile() throws Exception {
    OkHttpClient client = new OkHttpClient.Builder()
        .addInterceptor(chain -> response(chain.request(), 200, "image/jpeg", jpegBytes(), null))
        .build();
    HttpDownloader downloader =
        new HttpDownloader(client, PlatformRequestContexts.forPlatform(Platform.DOUYIN, ""));
    File output = new File(Files.createTempDirectory("cancel-download").toFile(), "image.jpg");
    try {
      downloader.download("https://example.com/image.jpg", output,
          (progress, downloaded, total) -> {
            if (downloaded > 0) throw new java.util.concurrent.CancellationException();
          }, HttpDownloader.ExpectedContent.IMAGE);
      fail("Download should be cancelled");
    } catch (java.util.concurrent.CancellationException expected) {
      assertFalse(output.exists());
      assertFalse(new File(output.getAbsolutePath() + ".part").exists());
    } finally {
      output.getParentFile().delete();
    }
  }

  @Test
  public void download_appliesPlatformHeadersToGetWithoutHeadPreflight() throws Exception {
    java.util.concurrent.atomic.AtomicInteger requestCount =
        new java.util.concurrent.atomic.AtomicInteger();
    AtomicReference<String> getMethod = new AtomicReference<>();
    AtomicReference<String> getCookie = new AtomicReference<>();
    AtomicReference<String> getReferer = new AtomicReference<>();
    AtomicReference<String> getUserAgent = new AtomicReference<>();
    OkHttpClient client =
        new OkHttpClient.Builder()
            .addInterceptor(
                chain -> {
                  requestCount.incrementAndGet();
                  Request request = chain.request();
                  getMethod.set(request.method());
                  getCookie.set(request.header("Cookie"));
                  getReferer.set(request.header("Referer"));
                  getUserAgent.set(request.header("User-Agent"));
                  return response(
                      request,
                      200,
                      "image/jpeg",
                      jpegBytes(),
                      String.valueOf(jpegBytes().length));
                })
            .build();
    HttpDownloader downloader =
        new HttpDownloader(
            client, PlatformRequestContexts.forPlatform(Platform.TIKTOK, "sessionid=1"));
    File output = Files.createTempFile("http-downloader", ".jpg").toFile();
    output.deleteOnExit();

    downloader.download(
        "https://www.tiktok.com/file.jpg",
        output,
        null,
        HttpDownloader.ExpectedContent.IMAGE);

    assertEquals(1, requestCount.get());
    assertEquals("GET", getMethod.get());
    assertEquals("sessionid=1", getCookie.get());
    assertEquals("https://www.tiktok.com/explore", getReferer.get());
    assertFalse(getUserAgent.get() == null || getUserAgent.get().isBlank());
  }

  @Test
  public void download_skipsCookieWhenHostIsOutsidePlatformAllowList() throws Exception {
    java.util.concurrent.atomic.AtomicInteger requestCount =
        new java.util.concurrent.atomic.AtomicInteger();
    AtomicReference<String> getCookie = new AtomicReference<>("unset");
    OkHttpClient client =
        new OkHttpClient.Builder()
            .addInterceptor(
                chain -> {
                  requestCount.incrementAndGet();
                  Request request = chain.request();
                  getCookie.set(request.header("Cookie"));
                  return response(request, 200, "image/jpeg", jpegBytes(), null);
                })
            .build();
    HttpDownloader downloader =
        new HttpDownloader(
            client, PlatformRequestContexts.forPlatform(Platform.TIKTOK, "sessionid=1"));
    File output = Files.createTempFile("http-downloader-no-cookie", ".jpg").toFile();
    output.deleteOnExit();

    downloader.download(
        "https://cdn.example.com/file.jpg",
        output,
        null,
        HttpDownloader.ExpectedContent.IMAGE);

    assertEquals(1, requestCount.get());
    assertNull(getCookie.get());
  }

  private static Response response(
      Request request, int code, String contentType, byte[] body, String contentLength) {
    Response.Builder builder =
        new Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("OK")
            .body(ResponseBody.create(body, okhttp3.MediaType.get(contentType)));
    if (contentLength != null) {
      builder.header("Content-Length", contentLength);
    }
    return builder.build();
  }

  private static byte[] jpegBytes() throws IOException {
    return new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x00};
  }
}
