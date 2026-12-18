package com.hhst.dydownloader.douyin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DouyinDownloaderTest {
  private DouyinDownloader.LoginStatus checkLogin(int code, String json) {
    var client = new okhttp3.OkHttpClient.Builder().addInterceptor(chain -> {
      assertFalse(chain.call().isCanceled());
      assertEquals("www.douyin.com", chain.request().url().host());
      assertEquals("/aweme/v1/web/user/profile/self/", chain.request().url().encodedPath());
      assertEquals("sessionid=test", chain.request().header("Cookie"));
      if (code == 0) throw new java.io.IOException("offline");
      return new okhttp3.Response.Builder().request(chain.request())
          .protocol(okhttp3.Protocol.HTTP_1_1).code(code).message("test")
          .body(okhttp3.ResponseBody.create(json, okhttp3.MediaType.get("application/json")))
          .build();
    }).build();
    return new DouyinDownloader(client, "sessionid=test").checkLogin();
  }

  @Test
  public void loginRequiresConfirmedSelfProfile() {
    assertEquals(DouyinDownloader.LoginStatus.LOGGED_IN,
        checkLogin(200, "{\"status_code\":0,\"user\":{\"uid\":\"1234567890123456789\"}}"));
    assertEquals(DouyinDownloader.LoginStatus.LOGIN_REQUIRED, checkLogin(401, ""));
    assertEquals(DouyinDownloader.LoginStatus.LOGIN_REQUIRED,
        checkLogin(200, "{\"status_code\":0,\"need_login\":true,\"user\":{\"uid\":\"123\"}}"));
    assertEquals(DouyinDownloader.LoginStatus.LOGIN_REQUIRED,
        checkLogin(200, "{\"status_msg\":\"请先登录\"}"));
  }

  @Test
  public void loginNeverAssumesSuccessOrLogoutOnAmbiguousResponses() {
    for (String body : java.util.List.of("", "<html>", "{\"status_code\":0}",
        "{\"status_code\":0,\"user\":{\"uid\":\"0\"}}",
        "{\"status_code\":123,\"user\":{\"uid\":\"123\"}}")) {
      assertEquals(DouyinDownloader.LoginStatus.UNKNOWN, checkLogin(200, body));
    }
    for (int code : new int[]{0, 302, 403, 429, 503}) {
      assertEquals(DouyinDownloader.LoginStatus.UNKNOWN, checkLogin(code, ""));
    }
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
  public void loadAccountPage_preservesCursorForRetryAndStopsAtEnd() throws Exception {
    var requests = new java.util.ArrayList<String>();
    var client = new okhttp3.OkHttpClient.Builder().addInterceptor(chain -> {
      requests.add(chain.request().url().queryParameter("max_cursor"));
      String body = switch (requests.size()) {
        case 1 -> "{\"has_more\":1,\"max_cursor\":99,\"aweme_list\":[{\"aweme_id\":\"1\"}]}";
        case 2 -> "{\"has_more\":1,\"max_cursor\":99,\"aweme_list\":[]}";
        default -> "{\"has_more\":0,\"aweme_list\":[{\"aweme_id\":\"2\"}]}";
      };
      return new okhttp3.Response.Builder().request(chain.request())
          .protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
          .body(okhttp3.ResponseBody.create(body, okhttp3.MediaType.get("application/json")))
          .build();
    }).build();
    var downloader = new DouyinDownloader(client, "UIFID=test");
    var first = downloader.loadAccountPage("https://www.douyin.com/user/MS4wLjABAAAA8wsh", null, "0");
    assertEquals(java.util.List.of("0"), requests);
    assertEquals("1", first.profiles().get(0).awemeId());
    var last = downloader.loadAccountPage("", first.accountId(), first.nextCursor());
    assertEquals(java.util.List.of("0", "99", "99"), requests);
    assertEquals("2", last.profiles().get(0).awemeId());
    org.junit.Assert.assertNull(last.nextCursor());
  }

  @Test
  public void loadAccountPage_followsSessionAndRetriesSameCursorWithSmallerPage() throws Exception {
    var requests = new java.util.ArrayList<okhttp3.Request>();
    var client = new okhttp3.OkHttpClient.Builder().addInterceptor(chain -> {
      requests.add(chain.request());
      var response = new okhttp3.Response.Builder().request(chain.request())
          .protocol(okhttp3.Protocol.HTTP_1_1).message("test");
      int call = requests.size();
      if (call == 1) {
        response.addHeader("Set-Cookie", "msToken=updated; Path=/; Secure");
        response.addHeader("Set-Cookie", "other=ignore; Path=/unrelated");
      }
      String body = switch (call) {
        case 1 -> "{\"has_more\":1,\"max_cursor\":\"99000000000000000001\",\"whale_cut_token\":\"next-token\",\"aweme_list\":[{\"aweme_id\":\"1\"}]}";
        case 2 -> "";
        case 3 -> "{\"has_more\":1,\"max_cursor\":\"88\",\"aweme_list\":null}";
        case 4 -> "{\"has_more\":1,\"max_cursor\":\"77\",\"aweme_list\":[{\"aweme_id\":\"2\"}]}";
        default -> "{\"status_code\":0,\"has_more\":0,\"aweme_list\":null}";
      };
      return response.code(call == 2 ? 503 : 200)
          .body(okhttp3.ResponseBody.create(body, okhttp3.MediaType.get("application/json")))
          .build();
    }).build();
    var downloader = new DouyinDownloader(client, "UIFID=test; msToken=old");
    var first = downloader.loadAccountPage("", "creator", "0");
    assertEquals(1, requests.size());
    var next = downloader.loadAccountPage("", "creator", first.nextCursor());
    assertEquals("2", next.profiles().get(0).awemeId());
    assertEquals(4, requests.size());
    for (int i = 1; i <= 3; i++) {
      assertEquals("UIFID=test; msToken=updated", requests.get(i).header("Cookie"));
      assertEquals("updated", requests.get(i).url().queryParameter("msToken"));
      assertEquals("next-token", requests.get(i).url().queryParameter("whale_cut_token"));
      assertEquals(i == 3 ? "88" : "99000000000000000001",
          requests.get(i).url().queryParameter("max_cursor"));
    }
    assertEquals("18", requests.get(1).url().queryParameter("count"));
    assertEquals("9", requests.get(2).url().queryParameter("count"));
    var end = downloader.loadAccountPage("", "creator", next.nextCursor());
    assertEquals("9", requests.get(4).url().queryParameter("count"));
    assertEquals("next-token", requests.get(4).url().queryParameter("whale_cut_token"));
    assertTrue(end.profiles().isEmpty());
    org.junit.Assert.assertNull(end.nextCursor());
    assertEquals(5, requests.size());
  }

  @Test
  public void loadAccountPage_guestCanExpandPublicListUntilItStopsGrowing() throws Exception {
    var requests = new java.util.ArrayList<String>();
    var client = new okhttp3.OkHttpClient.Builder().addInterceptor(chain -> {
      var url = chain.request().url();
      String cursor = url.queryParameter("max_cursor");
      int count = Integer.parseInt(url.queryParameter("count"));
      requests.add(cursor + "/" + count);
      String body = "{\"status_code\":0}";
      if ("0".equals(cursor)) {
        assertEquals("", url.queryParameter("whale_cut_token"));
        int size = Math.min(count, 41);
        String posts = java.util.stream.IntStream.rangeClosed(1, size)
            .mapToObj(i -> "{\"aweme_id\":\"" + i + "\"}")
            .collect(java.util.stream.Collectors.joining(","));
        body = "{\"has_more\":1,\"max_cursor\":" + size
            + ",\"whale_cut_token\":\"next\",\"aweme_list\":[" + posts + "]}";
      } else {
        assertEquals("next", url.queryParameter("whale_cut_token"));
      }
      return new okhttp3.Response.Builder().request(chain.request())
          .protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
          .body(okhttp3.ResponseBody.create(body, okhttp3.MediaType.get("application/json"))).build();
    }).build();
    var guest = new DouyinDownloader(client, "UIFID=device");
    var first = guest.loadAccountPage("", "creator", "0");
    assertEquals(18, first.profiles().size());
    assertEquals(1, requests.size());
    var second = guest.loadAccountPage("", "creator", first.nextCursor());
    assertEquals(18, second.profiles().size());
    assertEquals("19", second.profiles().get(0).awemeId());
    var third = guest.loadAccountPage("", "creator", second.nextCursor());
    assertEquals(5, third.profiles().size());
    assertEquals("37", third.profiles().get(0).awemeId());
    org.junit.Assert.assertThrows(DouyinDownloader.AuthRequiredException.class,
        () -> guest.loadAccountPage("", "creator", third.nextCursor()));
    assertEquals(java.util.List.of("0/18", "18/18", "0/36", "36/18", "0/54", "41/18", "0/59"),
        requests);
  }

  @Test
  public void loadAccountPage_missingListRechecksOnceAndResumesAtSameCursor() throws Exception {
    var cursors = new java.util.ArrayList<String>();
    var client = new okhttp3.OkHttpClient.Builder().addInterceptor(chain -> {
      String cursor = chain.request().url().queryParameter("max_cursor");
      cursors.add(cursor);
      String body;
      if ("0".equals(cursor)) {
        body = "{\"has_more\":1,\"max_cursor\":41,\"aweme_list\":[{\"aweme_id\":\"1\"}]}";
      } else if (chain.request().header("Cookie").contains("sessionid=renewed")) {
        body = "{\"has_more\":0,\"aweme_list\":[{\"aweme_id\":\"2\"}]}";
      } else {
        body = "{\"status_code\":0,\"status_msg\":\"\"}";
      }
      return new okhttp3.Response.Builder().request(chain.request())
          .protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
          .body(okhttp3.ResponseBody.create(body, okhttp3.MediaType.get("application/json"))).build();
    }).build();
    var expired = new DouyinDownloader(client, "UIFID=test; sessionid=expired");
    var first = expired.loadAccountPage("", "creator", "0");
    org.junit.Assert.assertThrows(DouyinDownloader.AuthRequiredException.class,
        () -> expired.loadAccountPage("", first.accountId(), first.nextCursor()));
    assertEquals(java.util.List.of("0", "41", "0"), cursors);

    var renewed = new DouyinDownloader(client, "UIFID=test; sessionid=renewed");
    var second = renewed.loadAccountPage("", first.accountId(), first.nextCursor());
    assertEquals(java.util.List.of("0", "41", "0", "41"), cursors);
    assertEquals("2", second.profiles().get(0).awemeId());
    org.junit.Assert.assertNull(second.nextCursor());
  }

  @Test
  public void loadAccountPage_skipsOverlappingPostsAndHonorsEmptyLastPage() throws Exception {
    var client = new okhttp3.OkHttpClient.Builder().addInterceptor(chain -> {
      String body = switch (chain.request().url().queryParameter("max_cursor")) {
        case "0" -> "{\"has_more\":1,\"max_cursor\":90,\"aweme_list\":[{\"aweme_id\":\"1\"}]}";
        case "90" -> "{\"data\":{\"has_more\":1,\"max_cursor\":80,\"aweme_list\":[{\"aweme_id\":\"1\"},{\"aweme_id\":\"2\"}]}}";
        default -> "{\"status_code\":0,\"has_more\":0,\"aweme_list\":[]}";
      };
      return new okhttp3.Response.Builder().request(chain.request())
          .protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
          .body(okhttp3.ResponseBody.create(body, okhttp3.MediaType.get("application/json"))).build();
    }).build();
    var downloader = new DouyinDownloader(client, "UIFID=test");
    var first = downloader.loadAccountPage("", "creator", "0");
    var second = downloader.loadAccountPage("", "creator", first.nextCursor());
    assertEquals(1, second.profiles().size());
    assertEquals("2", second.profiles().get(0).awemeId());
    var end = downloader.loadAccountPage("", "creator", second.nextCursor());
    assertTrue(end.profiles().isEmpty());
    org.junit.Assert.assertNull(end.nextCursor());
  }

  @Test
  public void loadAccountPage_stopsImmediatelyOnRateLimit() {
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    var client = new okhttp3.OkHttpClient.Builder().addInterceptor(chain -> {
      if (calls.incrementAndGet() == 1) {
        String body = "{\"status_code\":0,\"status_msg\":\"请求过于频繁，请稍后重试\",\"extra\":{\"secret\":\"private\"}}";
        return new okhttp3.Response.Builder().request(chain.request())
            .protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
            .body(okhttp3.ResponseBody.create(body, okhttp3.MediaType.get("application/json"))).build();
      }
      return new okhttp3.Response.Builder().request(chain.request())
          .protocol(okhttp3.Protocol.HTTP_1_1).code(429).message("Too Many Requests")
          .body(okhttp3.ResponseBody.create("", okhttp3.MediaType.get("text/plain"))).build();
    }).build();
    var downloader = new DouyinDownloader(client, "UIFID=test; sessionid=private");
    org.junit.Assert.assertThrows(
        com.hhst.dydownloader.downloader.AccountPageSession.RateLimitException.class,
        () -> downloader.loadAccountPage("", "creator", "12345"));
    assertEquals(1, calls.get());
    org.junit.Assert.assertThrows(
        com.hhst.dydownloader.downloader.AccountPageSession.RateLimitException.class,
        () -> downloader.loadAccountPage("", "creator", "123"));
    assertEquals(2, calls.get());
  }

  @Test
  public void loadAccountPage_followsExplicitContinuationWhenEmptyListIsOmitted() throws Exception {
    var cursors = new java.util.ArrayList<String>();
    var client = new okhttp3.OkHttpClient.Builder().addInterceptor(chain -> {
      String cursor = chain.request().url().queryParameter("max_cursor");
      cursors.add(cursor);
      String body = "800".equals(cursor)
          ? "{\"status_code\":0,\"has_more\":1,\"max_cursor\":700}"
          : "{\"status_code\":0,\"has_more\":0,\"aweme_list\":[{\"aweme_id\":\"5\"}]}";
      return new okhttp3.Response.Builder().request(chain.request())
          .protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
          .body(okhttp3.ResponseBody.create(body, okhttp3.MediaType.get("application/json"))).build();
    }).build();
    var downloader = new DouyinDownloader(client, "UIFID=test");
    var page = downloader.loadAccountPage("", "creator", "800");
    assertEquals(java.util.List.of("800", "700"), cursors);
    assertEquals("5", page.profiles().get(0).awemeId());
    org.junit.Assert.assertNull(page.nextCursor());
  }

  @Test
  public void loadAccountPage_stopsOnExplicitLoginInsteadOfTreatingItAsAnEmptyPage() throws Exception {
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    var client = new okhttp3.OkHttpClient.Builder().addInterceptor(chain -> {
      String body = calls.incrementAndGet() == 1
          ? "{\"has_more\":1,\"max_cursor\":800,\"aweme_list\":[{\"aweme_id\":\"1\"}]}"
          : "{\"status_code\":0,\"need_login\":true}";
      return new okhttp3.Response.Builder().request(chain.request())
          .protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
          .body(okhttp3.ResponseBody.create(body, okhttp3.MediaType.get("application/json"))).build();
    }).build();
    var downloader = new DouyinDownloader(client, "UIFID=test");
    var first = downloader.loadAccountPage("", "creator", "0");
    org.junit.Assert.assertThrows(DouyinDownloader.AuthRequiredException.class,
        () -> downloader.loadAccountPage("", "creator", first.nextCursor()));
    assertEquals(2, calls.get());
  }

  @Test
  public void loadAccountPage_failedRecoveryKeepsLastSuccessfulPositionOnManualRetry() throws Exception {
    var requests = new java.util.ArrayList<okhttp3.HttpUrl>();
    var client = new okhttp3.OkHttpClient.Builder().addInterceptor(chain -> {
      requests.add(chain.request().url());
      String body = switch (requests.size()) {
        case 1 -> "{\"has_more\":1,\"max_cursor\":900,\"aweme_list\":[{\"aweme_id\":\"1\"}]}";
        case 2 -> "{\"has_more\":1,\"max_cursor\":800,\"whale_cut_token\":\"ok\",\"aweme_list\":[{\"aweme_id\":\"2\"},{\"aweme_id\":\"3\"}]}";
        case 3 -> "{\"has_more\":1,\"max_cursor\":800,\"aweme_list\":[]}";
        case 4 -> "{\"has_more\":1,\"max_cursor\":810,\"whale_cut_token\":\"temp\",\"aweme_list\":[{\"aweme_id\":\"2\"}]}";
        case 5 -> "{\"status_code\":1234}";
        default -> "{\"has_more\":0,\"aweme_list\":[{\"aweme_id\":\"4\"}]}";
      };
      return new okhttp3.Response.Builder().request(chain.request())
          .protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
          .body(okhttp3.ResponseBody.create(body, okhttp3.MediaType.get("application/json"))).build();
    }).build();
    var downloader = new DouyinDownloader(client, "UIFID=test");
    var first = downloader.loadAccountPage("", "creator", "0");
    var second = downloader.loadAccountPage("", "creator", first.nextCursor());
    org.junit.Assert.assertThrows(java.io.IOException.class,
        () -> downloader.loadAccountPage("", "creator", second.nextCursor()));
    var third = downloader.loadAccountPage("", "creator", second.nextCursor());
    assertEquals("4", third.profiles().get(0).awemeId());
    assertEquals("800", requests.get(5).queryParameter("max_cursor"));
    assertEquals("ok", requests.get(5).queryParameter("whale_cut_token"));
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
