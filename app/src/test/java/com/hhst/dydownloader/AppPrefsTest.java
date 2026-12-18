package com.hhst.dydownloader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.hhst.dydownloader.model.Platform;
import org.junit.Test;

public class AppPrefsTest {
  @Test
  public void emptyLoginFieldsDoNotCountAsSession() {
    assertFalse(AppPrefs.hasAuthenticatedCookieValue(
        Platform.DOUYIN, "sessionid=; sessionid_ss= ; sid_guard=; UIFID=device"));
    assertFalse(AppPrefs.isConfiguredCookieValue(Platform.DOUYIN, "sessionid=  "));
    assertTrue(AppPrefs.isConfiguredCookieValue(Platform.DOUYIN, "sessionid=; UIFID=device"));
  }


  @Test
  public void douyinAuthenticatedCookieValue_requiresLoginSessionCookie() {
    assertFalse(
        AppPrefs.hasAuthenticatedCookieValue(
            Platform.DOUYIN,
            "passport_csrf_token=token; msToken=request-token; UIFID=device-id"));

    assertTrue(
        AppPrefs.hasAuthenticatedCookieValue(
            Platform.DOUYIN,
            "sessionid=login-session; passport_csrf_token=token; msToken=request-token"));
  }

  @Test
  public void tiktokConfiguredCookieValue_acceptsRequestCookieWithoutLoginSession() {
    assertTrue(AppPrefs.isConfiguredCookieValue(Platform.TIKTOK, "msToken=req-token; ttwid=wid"));
  }

  @Test
  public void tiktokAuthenticatedCookieValue_requiresSessionIdSs() {
    assertTrue(AppPrefs.hasAuthenticatedCookieValue(Platform.TIKTOK, "sessionid_ss=login"));
    assertFalse(AppPrefs.hasAuthenticatedCookieValue(Platform.TIKTOK, "msToken=req-token"));
  }

  @Test
  public void canonicalClipboardKey_normalizesAndPreventsDuplicateAutoOpen() {
    String shareText = "0.58 复制打开抖音 https://v.douyin.com/NHqxmHjQC8w/ ";
    String key = AppPrefs.canonicalClipboardKey(shareText);

    assertEquals("https://v.douyin.com/NHqxmHjQC8w/", key);
    assertFalse(AppPrefs.shouldAutoOpenClipboardKey(key, key));
    assertTrue(
        AppPrefs.shouldAutoOpenClipboardKey(
            key, AppPrefs.canonicalClipboardKey("https://v.douyin.com/OTHER123/")));
    assertFalse(AppPrefs.shouldAutoOpenClipboardKey("", " "));
  }
}
