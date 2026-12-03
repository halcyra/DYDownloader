package com.hhst.dydownloader.douyin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.hhst.dydownloader.model.Platform;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Before;
import org.junit.Test;

public class DouyinMobileClientTest {

  @Before
  public void setUp() {
    DouyinMobileClient.resetDeviceCache();
  }

  @Test
  public void collectWorkInfo_fallsBackToAnonymousMobileDetailForStory25Filter() throws Exception {
    AtomicInteger mobileRegisterCalls = new AtomicInteger();
    AtomicInteger mobileDetailCalls = new AtomicInteger();
    OkHttpClient client =
        new OkHttpClient.Builder()
            .addInterceptor(
                chain -> {
                  Request req = chain.request();
                  String url = req.url().toString();
                  String host = req.url().host();
                  if (url.contains("v.douyin.com/NHqxmHjQC8w")) {
                    return jsonResponse(
                        req,
                        200,
                        "<html><head></head><body></body></html>",
                        "https://www.iesdouyin.com/share/video/7714981929652644977/");
                  }
                  if (url.contains("/aweme/v1/web/aweme/detail/")) {
                    // Simulate Douyin Web story_25_filter rejection even with UIFID cookie.
                    return jsonResponse(
                        req,
                        200,
                        "{\"status_code\":0,\"aweme_detail\":null,\"filter_detail\":{\"filter_reason\":\"story_25_filter\"}}");
                  }
                  if (url.contains("/web/api/v2/aweme/iteminfo/")) {
                    return jsonResponse(req, 200, "");
                  }
                  if (url.contains("/service/2/device_register/")) {
                    mobileRegisterCalls.incrementAndGet();
                    return jsonResponse(
                        req,
                        200,
                        "{\"device_id_str\":\"3779438446684960\",\"install_id_str\":\"3779438446689056\"}");
                  }
                  if ((host.equals("api.amemv.com") || host.equals("aweme.snssdk.com"))
                      && url.contains("/aweme/v1/aweme/detail/")) {
                    mobileDetailCalls.incrementAndGet();
                    assertEquals(null, req.header("Cookie"));
                    assertFalse(req.header("X-Gorgon").isBlank());
                    assertFalse(req.header("X-Khronos").isBlank());
                    return jsonResponse(
                        req,
                        200,
                        "{\"status_code\":0,\"aweme_detail\":{"
                            + "\"aweme_id\":\"7714981929652644977\","
                            + "\"is_story\":1,"
                            + "\"desc\":\"日常测试\","
                            + "\"create_time\":1796292500,"
                            + "\"author\":{\"nickname\":\"慈\",\"sec_uid\":\"MS4wLjABAAAA8wsh\"},"
                            + "\"video\":{\"cover\":{\"url_list\":[\"https://cdn.example/cover.jpg\"]},"
                            + "\"play_addr\":{\"url_list\":[\"https://cdn.example/story.mp4\"]}}"
                            + "}}");
                  }
                  throw new AssertionError("Unexpected request: " + url);
                })
            .build();

    DouyinDownloader downloader = new DouyinDownloader(client, "UIFID=test_uifid; sessionid=abc");
    AwemeProfile profile = downloader.collectWorkInfo("https://v.douyin.com/NHqxmHjQC8w/");

    assertEquals(Platform.DOUYIN, profile.platform());
    assertEquals("7714981929652644977", profile.awemeId());
    assertEquals("日常测试", profile.desc());
    assertEquals("慈", profile.authorNickname());
    assertEquals("MS4wLjABAAAA8wsh", profile.authorSecUserId());
    assertTrue(profile.downloadUrls().contains("https://cdn.example/story.mp4"));
    assertEquals(1, mobileRegisterCalls.get());
    assertEquals(1, mobileDetailCalls.get());
  }

  private static Response jsonResponse(Request req, int code, String body) {
    return jsonResponse(req, code, body, null);
  }

  private static Response jsonResponse(Request req, int code, String body, String redirectUrl) {
    Request finalReq = redirectUrl == null ? req : req.newBuilder().url(redirectUrl).build();
    return new Response.Builder()
        .request(finalReq)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("OK")
        .body(ResponseBody.create(body, MediaType.get("application/json")))
        .build();
  }
}
