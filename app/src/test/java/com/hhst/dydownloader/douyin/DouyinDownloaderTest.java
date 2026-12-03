package com.hhst.dydownloader.douyin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DouyinDownloaderTest {

  @Test
  public void fetchPagedAwemeList_fallsBackAcrossEndpointsOnceWithoutDuplicateRetry()
      throws Exception {
    java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
    okhttp3.OkHttpClient client = new okhttp3.OkHttpClient.Builder()
        .addInterceptor(chain -> {
          int attempt = calls.incrementAndGet();
          String body = attempt == 1 ? "{\"status_code\":0,\"aweme_list\":[]}"
              : "{\"status_code\":0,\"aweme_list\":[{\"aweme_id\":\"123\"}]}";
          return new okhttp3.Response.Builder().request(chain.request())
              .protocol(okhttp3.Protocol.HTTP_1_1).code(attempt == 1 ? 403 : 200).message("test")
              .body(okhttp3.ResponseBody.create(body, okhttp3.MediaType.get("application/json")))
              .build();
        }).build();
    DouyinDownloader downloader = new DouyinDownloader(client, "");
    java.lang.reflect.Method fetch = DouyinDownloader.class.getDeclaredMethod(
        "fetchPagedAwemeList", java.util.List.class, String.class, String.class);
    fetch.setAccessible(true);
    com.fasterxml.jackson.databind.JsonNode result = (com.fasterxml.jackson.databind.JsonNode)
        fetch.invoke(downloader, java.util.List.of("https://www.douyin.com/primary", "https://www.iesdouyin.com/fallback"), "", "account");
    assertEquals(2, calls.get());
    assertEquals("123", result.path("aweme_list").get(0).path("aweme_id").asText());
  }

  @Test
  public void trustedShareUrl_onlyAllowsDouyinHosts() {
    assertTrue(DouyinDownloader.isTrustedShareUrl("https://v.douyin.com/abcdefg/"));
    assertTrue(DouyinDownloader.isTrustedShareUrl("https://www.iesdouyin.com/share/video/123"));
    assertFalse(DouyinDownloader.isTrustedShareUrl("https://example.com/video/123"));
  }

  @Test
  public void collectWorkInfo_surfacesFilterReasonWhenDetailIsFiltered() {
    okhttp3.OkHttpClient client = new okhttp3.OkHttpClient.Builder()
        .addInterceptor(chain -> {
          String url = chain.request().url().toString();
          if (url.contains("/aweme/v1/web/aweme/detail/")) {
            return new okhttp3.Response.Builder().request(chain.request())
                .protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                .body(okhttp3.ResponseBody.create(
                    "{\"status_code\":0,\"aweme_detail\":null,\"filter_detail\":{\"filter_reason\":\"private_post\"}}",
                    okhttp3.MediaType.get("application/json")))
                .build();
          }
          if (url.contains("/service/2/device_register/")) {
            return new okhttp3.Response.Builder().request(chain.request())
                .protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                .body(okhttp3.ResponseBody.create(
                    "{\"device_id_str\":\"123\",\"install_id_str\":\"456\"}",
                    okhttp3.MediaType.get("application/json")))
                .build();
          }
          return new okhttp3.Response.Builder().request(chain.request())
              .protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
              .body(okhttp3.ResponseBody.create("", okhttp3.MediaType.get("application/json")))
              .build();
        }).build();
    DouyinDownloader downloader = new DouyinDownloader(client, "UIFID=test_uifid");
    try {
      downloader.collectWorkInfo("https://www.douyin.com/video/7345678901234567890");
    } catch (DouyinDownloader.FilterException expected) {
      assertEquals("private_post", expected.getFilterReason());
      return;
    } catch (Exception other) {
      throw new AssertionError("Expected FilterException, got " + other, other);
    }
    throw new AssertionError("Expected FilterException");
  }

  @Test
  public void collectAccountWorksInfo_skipsHtmlLookupForDirectUserUrlAndReportsAuthRequired() {
    java.util.List<String> requestedUrls = new java.util.ArrayList<>();
    okhttp3.OkHttpClient client = new okhttp3.OkHttpClient.Builder()
        .addInterceptor(chain -> {
          String url = chain.request().url().toString();
          requestedUrls.add(url);
          if (url.contains("/aweme/v1/web/aweme/post/")) {
            return new okhttp3.Response.Builder().request(chain.request())
                .protocol(okhttp3.Protocol.HTTP_1_1).code(403).message("Forbidden")
                .body(okhttp3.ResponseBody.create(
                    "Blocked by ArgusSecurityPlugin Uifid Not Found",
                    okhttp3.MediaType.get("text/plain")))
                .build();
          }
          return new okhttp3.Response.Builder().request(chain.request())
              .protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
              .body(okhttp3.ResponseBody.create(
                  "{\"status_code\":0,\"aweme_list\":[]}",
                  okhttp3.MediaType.get("application/json")))
              .build();
        }).build();
    DouyinDownloader downloader = new DouyinDownloader(client, "UIFID=test_uifid");
    try {
      downloader.collectAccountWorksInfo("https://www.douyin.com/user/MS4wLjABAAAA8wsh");
    } catch (DouyinDownloader.AuthRequiredException expected) {
      assertFalse(requestedUrls.stream().anyMatch(u -> u.equals("https://www.douyin.com/user/MS4wLjABAAAA8wsh")));
      return;
    } catch (Exception other) {
      throw new AssertionError("Expected AuthRequiredException, got " + other, other);
    }
    throw new AssertionError("Expected AuthRequiredException");
  }

  @Test
  public void collectAccountWorksInfo_preservesLoadedPagesWhenLaterPageFails() throws Exception {
    java.util.concurrent.atomic.AtomicInteger pageCalls = new java.util.concurrent.atomic.AtomicInteger();
    okhttp3.OkHttpClient client = new okhttp3.OkHttpClient.Builder()
        .addInterceptor(chain -> {
          String url = chain.request().url().toString();
          if (url.contains("/aweme/v1/web/aweme/post/")) {
            int call = pageCalls.incrementAndGet();
            if (call == 1) {
              return new okhttp3.Response.Builder().request(chain.request())
                  .protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                  .body(okhttp3.ResponseBody.create(
                      "{\"status_code\":0,\"has_more\":1,\"max_cursor\":1000,"
                          + "\"aweme_list\":[{\"aweme_id\":\"7345678901234567890\",\"desc\":\"w1\","
                          + "\"author\":{\"nickname\":\"Mamo.\",\"sec_uid\":\"MS4wLjABAAAA8wsh\"},"
                          + "\"video\":{\"cover\":{\"url_list\":[\"https://cdn.example/c.jpg\"]},"
                          + "\"play_addr\":{\"url_list\":[\"https://cdn.example/v.mp4\"]}}}]}",
                      okhttp3.MediaType.get("application/json")))
                  .build();
            }
            return new okhttp3.Response.Builder().request(chain.request())
                .protocol(okhttp3.Protocol.HTTP_1_1).code(403).message("Forbidden")
                .body(okhttp3.ResponseBody.create("Blocked", okhttp3.MediaType.get("text/plain")))
                .build();
          }
          return new okhttp3.Response.Builder().request(chain.request())
              .protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
              .body(okhttp3.ResponseBody.create("", okhttp3.MediaType.get("text/plain")))
              .build();
        }).build();

    DouyinDownloader downloader = new DouyinDownloader(client, "UIFID=test_uifid");
    java.util.List<AwemeProfile> streamed = new java.util.ArrayList<>();
    java.util.List<AwemeProfile> result =
        downloader.collectAccountWorksInfo(
            "https://www.douyin.com/user/MS4wLjABAAAA8wsh", "UIFID=test_uifid", streamed::addAll);

    assertEquals(1, result.size());
    assertEquals(1, streamed.size());
    assertEquals("7345678901234567890", result.get(0).awemeId());
    assertTrue(downloader.hasIncompletePagination());
  }

  @Test
  public void collectAccountWorksInfo_recoversLaterPageAndContinuesAcrossEmptySlice()
      throws Exception {
    java.util.concurrent.atomic.AtomicInteger pageCalls = new java.util.concurrent.atomic.AtomicInteger();
    okhttp3.OkHttpClient client = new okhttp3.OkHttpClient.Builder()
        .addInterceptor(chain -> {
          String url = chain.request().url().toString();
          if (url.contains("/aweme/v1/web/aweme/post/")) {
            int call = pageCalls.incrementAndGet();
            String body;
            if (call == 1) {
              body =
                  "{\"status_code\":0,\"has_more\":1,\"max_cursor\":900,"
                      + "\"aweme_list\":[{\"aweme_id\":\"7345678901234567890\",\"desc\":\"w1\","
                      + "\"author\":{\"nickname\":\"Mamo.\",\"sec_uid\":\"MS4wLjABAAAA8wsh\"},"
                      + "\"video\":{\"cover\":{\"url_list\":[\"https://cdn.example/c1.jpg\"]},"
                      + "\"play_addr\":{\"url_list\":[\"https://cdn.example/v1.mp4\"]}}}]}";
            } else if (call == 2) {
              body = "";
            } else if (call == 3) {
              body = "{\"status_code\":0,\"has_more\":1,\"max_cursor\":800,\"aweme_list\":[]}";
            } else {
              body =
                  "{\"status_code\":0,\"has_more\":0,\"max_cursor\":0,"
                      + "\"aweme_list\":[{\"aweme_id\":\"7345678901234567891\",\"desc\":\"w2\","
                      + "\"author\":{\"nickname\":\"Mamo.\",\"sec_uid\":\"MS4wLjABAAAA8wsh\"},"
                      + "\"video\":{\"cover\":{\"url_list\":[\"https://cdn.example/c2.jpg\"]},"
                      + "\"play_addr\":{\"url_list\":[\"https://cdn.example/v2.mp4\"]}}}]}";
            }
            return new okhttp3.Response.Builder().request(chain.request())
                .protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                .body(okhttp3.ResponseBody.create(body, okhttp3.MediaType.get("application/json")))
                .build();
          }
          return new okhttp3.Response.Builder().request(chain.request())
              .protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
              .body(okhttp3.ResponseBody.create("", okhttp3.MediaType.get("text/plain")))
              .build();
        }).build();

    DouyinDownloader downloader = new DouyinDownloader(client, "UIFID=test_uifid");
    java.util.List<AwemeProfile> streamed = new java.util.ArrayList<>();
    java.util.List<AwemeProfile> result =
        downloader.collectAccountWorksInfo(
            "https://www.douyin.com/user/MS4wLjABAAAA8wsh", "UIFID=test_uifid", streamed::addAll);

    assertFalse(downloader.hasIncompletePagination());
    assertEquals(2, result.size());
    assertEquals(2, streamed.size());
    assertEquals("7345678901234567890", result.get(0).awemeId());
    assertEquals("7345678901234567891", result.get(1).awemeId());
  }
}
