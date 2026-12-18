package com.hhst.dydownloader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.hhst.dydownloader.model.Platform;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class AppPrefsInstrumentedTest {
  private final Context appContext = InstrumentationRegistry.getInstrumentation().getTargetContext();

  @After
  public void tearDown() {
    AppPrefs.setCookie(appContext, Platform.DOUYIN, "");
  }

  @Test
  public void cookieConfiguredFlag_tracksStoredCookie() {
    AppPrefs.setCookie(appContext, Platform.DOUYIN, "msToken=abc123; UIFID=uifid123");
    assertTrue(AppPrefs.hasConfiguredCookie(appContext, Platform.DOUYIN));
    assertFalse(AppPrefs.getCookie(appContext, Platform.DOUYIN).isBlank());

    AppPrefs.setCookie(appContext, Platform.DOUYIN, "");
    assertFalse(AppPrefs.hasConfiguredCookie(appContext, Platform.DOUYIN));
  }

  @Test
  public void savedDouyinCookieAloneNeverConfirmsLogin() {
    AppPrefs.setCookie(appContext, Platform.DOUYIN, "sessionid=old; UIFID=device");
    assertEquals(R.string.settings_status_unknown,
        AppPrefs.resolveCookieStatusResId(appContext, Platform.DOUYIN));
    AppPrefs.setCheckDouyinLogin(appContext, true);
    assertEquals(R.string.settings_status_check_login,
        AppPrefs.resolveCookieStatusResId(appContext, Platform.DOUYIN, Platform.TIKTOK));
    assertFalse(AppPrefs.hasAuthenticatedCookie(appContext, Platform.DOUYIN));
    assertTrue(AppPrefs.hasConfiguredCookie(appContext, Platform.DOUYIN));
    AppPrefs.setCookie(appContext, Platform.DOUYIN, "sessionid=renewed");
    assertEquals(R.string.settings_status_unknown,
        AppPrefs.resolveCookieStatusResId(appContext, Platform.DOUYIN));
  }
}
