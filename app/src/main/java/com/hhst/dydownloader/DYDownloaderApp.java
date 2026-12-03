package com.hhst.dydownloader;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import androidx.annotation.NonNull;
import com.hhst.dydownloader.douyin.DouyinMobileClient;
import com.squareup.picasso.LruCache;
import com.squareup.picasso.OkHttp3Downloader;
import com.squareup.picasso.Picasso;
import java.io.File;
import java.util.concurrent.TimeUnit;
import okhttp3.Cache;
import okhttp3.ConnectionPool;
import okhttp3.OkHttpClient;

public class DYDownloaderApp extends Application {
  private static DYDownloaderApp instance;
  private int startedActivities;
  private boolean clipboardCheckPending = true;

  public static DYDownloaderApp getInstance() {
    return instance;
  }

  @Override
  public void onCreate() {
    super.onCreate();
    instance = this;
    AppLocaleManager.applySavedLocale(this);
    DouyinMobileClient.setDeviceStore(
        new DouyinMobileClient.DeviceStore() {
          @Override
          public String load() {
            return AppPrefs.getDouyinMobileDevice(DYDownloaderApp.this);
          }

          @Override
          public void save(String value) {
            AppPrefs.setDouyinMobileDevice(DYDownloaderApp.this, value);
          }
        });
    initPicasso();
    registerActivityLifecycleCallbacks(
        new ActivityLifecycleCallbacks() {
          @Override
          public void onActivityCreated(@NonNull Activity activity, Bundle savedInstanceState) {}

          @Override
          public void onActivityStarted(@NonNull Activity activity) {
            if (startedActivities == 0) {
              clipboardCheckPending = true;
            }
            startedActivities++;
          }

          @Override
          public void onActivityResumed(@NonNull Activity activity) {}

          @Override
          public void onActivityPaused(@NonNull Activity activity) {}

          @Override
          public void onActivityStopped(@NonNull Activity activity) {
            startedActivities = Math.max(0, startedActivities - 1);
          }

          @Override
          public void onActivitySaveInstanceState(
              @NonNull Activity activity, @NonNull Bundle outState) {}

          @Override
          public void onActivityDestroyed(@NonNull Activity activity) {}
        });
  }

  public boolean consumeClipboardCheckPending() {
    boolean current = clipboardCheckPending;
    clipboardCheckPending = false;
    return current;
  }

  private void initPicasso() {
    OkHttpClient client =
        new OkHttpClient.Builder()
            .connectionPool(new ConnectionPool(6, 5, TimeUnit.MINUTES))
            .cache(new Cache(new File(getCacheDir(), "picasso-http"), 64L * 1024L * 1024L))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build();
    try {
      Picasso.setSingletonInstance(
          new Picasso.Builder(this)
              .downloader(new OkHttp3Downloader(client))
              .memoryCache(new LruCache(this))
              .build());
    } catch (IllegalStateException ignored) {
    }
  }
}
