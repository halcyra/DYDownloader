package com.hhst.dydownloader;

import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import com.hhst.dydownloader.douyin.DouyinDownloader;
import com.hhst.dydownloader.model.Platform;

/** Verify the saved session on entry and after returning from the login WebView. */
final class DouyinLoginStatus implements DefaultLifecycleObserver {
  private final TextView label;
  private final boolean summary;
  private DouyinDownloader pending;

  DouyinLoginStatus(TextView label, boolean summary) {
    this.label = label;
    this.summary = summary;
  }

  @Override
  public void onResume(@NonNull LifecycleOwner owner) {
    refresh();
  }

  private void refresh() {
    var context = label.getContext();
    String cookie = AppPrefs.getCookie(context, Platform.DOUYIN);
    if (!AppPrefs.hasAuthenticatedCookieValue(Platform.DOUYIN, cookie)) {
      label.setText(summary
          ? AppPrefs.resolveCookieStatusResId(context, Platform.DOUYIN, Platform.TIKTOK)
          : AppPrefs.resolveCookieStatusResId(context, Platform.DOUYIN));
      return;
    }
    label.setText(R.string.settings_status_checking);
    DouyinDownloader check = new DouyinDownloader(cookie);
    pending = check;
    new Thread(() -> {
      var result = check.checkLogin();
      label.post(() -> {
        if (pending != check) return;
        pending = null;
        if (!cookie.equals(AppPrefs.getCookie(context, Platform.DOUYIN))) {
          refresh();
          return;
        }
        if (result != DouyinDownloader.LoginStatus.UNKNOWN) {
          AppPrefs.setCheckDouyinLogin(context, result == DouyinDownloader.LoginStatus.LOGIN_REQUIRED);
        }
        label.setText(switch (result) {
          case LOGGED_IN -> summary ? R.string.settings_status_set : R.string.settings_status_logged_in;
          case LOGIN_REQUIRED -> R.string.settings_status_login_required;
          case UNKNOWN -> AppPrefs.resolveCookieStatusResId(context, Platform.DOUYIN);
        });
      });
    }, "douyin-login-check").start();
  }

  @Override
  public void onPause(@NonNull LifecycleOwner owner) {
    if (pending != null) pending.cancel();
    pending = null;
  }
}
