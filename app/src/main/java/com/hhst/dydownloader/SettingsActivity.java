package com.hhst.dydownloader;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputEditText;
import com.hhst.dydownloader.model.Platform;
import com.hhst.dydownloader.util.CacheFiles;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class SettingsActivity extends AppCompatActivity {
  private final ExecutorService cacheExecutor = Executors.newSingleThreadExecutor();
  private TextView currentLanguage, cacheText, cookieStatus, downloadSubdirectoriesSummary,
      clipboardAutoOpenSummary, fileNamingSummary;
  private MaterialSwitch downloadSubdirectoriesSwitch, clipboardAutoOpenSwitch;
  private boolean updatingSwitches;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    androidx.activity.EdgeToEdge.enable(this);
    setContentView(R.layout.activity_settings);

    var toolbar = (com.google.android.material.appbar.MaterialToolbar) findViewById(R.id.toolbar);
    setSupportActionBar(toolbar);
    toolbar.setNavigationOnClickListener(v -> finish());

    androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(
        findViewById(R.id.settings_main),
        (v, insets) -> {
          var systemBars =
              insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars());
          v.setPadding(systemBars.left, 0, systemBars.right, systemBars.bottom);
          toolbar.setPadding(0, systemBars.top, 0, 0);
          return insets;
        });

    currentLanguage = findViewById(R.id.currentLanguage);
    cacheText = findViewById(R.id.cacheSize);
    cookieStatus = findViewById(R.id.cookieStatus);
    downloadSubdirectoriesSummary = findViewById(R.id.downloadSubdirectoriesSummary);
    downloadSubdirectoriesSwitch = findViewById(R.id.downloadSubdirectoriesSwitch);
    clipboardAutoOpenSummary = findViewById(R.id.clipboardAutoOpenSummary);
    clipboardAutoOpenSwitch = findViewById(R.id.clipboardAutoOpenSwitch);
    fileNamingSummary = findViewById(R.id.fileNamingSummary);

    findViewById(R.id.layoutLanguage).setOnClickListener(v -> showLanguageDialog());
    bindSwitchRow(
        R.id.layoutDownloadSubdirectories,
        downloadSubdirectoriesSwitch,
        enabled -> {
          AppPrefs.setUseDownloadSubdirectories(this, enabled);
          updateDownloadSubdirectorySetting();
        });
    bindSwitchRow(
        R.id.layoutClipboardAutoOpen,
        clipboardAutoOpenSwitch,
        enabled -> {
          AppPrefs.setAutoOpenClipboardLink(this, enabled);
          updateClipboardAutoOpenSetting();
        });
    findViewById(R.id.layoutFileNaming).setOnClickListener(v -> showFileNameTemplateDialog());
    findViewById(R.id.layoutClearCache).setOnClickListener(v -> showClearCacheDialog());
    findViewById(R.id.layoutCookies)
        .setOnClickListener(
            v -> {
              Intent intent = new Intent(this, CookiesActivity.class);
              startActivity(intent);
            });
  }

  @Override
  protected void onResume() {
    super.onResume();
    updateCurrentLanguage();
    updateCookieStatus();
    updateDownloadSubdirectorySetting();
    updateClipboardAutoOpenSetting();
    updateFileNameTemplate();
    updateCacheSize();
  }

  @Override
  protected void onDestroy() {
    cacheExecutor.shutdownNow();
    super.onDestroy();
  }

  private void showFileNameTemplateDialog() {
    View view = getLayoutInflater().inflate(R.layout.dialog_file_name_template, null);
    var input = (TextInputEditText) view.findViewById(R.id.fileNameTemplateInput);
    input.setText(AppPrefs.getFileNameTemplate(this));
    new MaterialAlertDialogBuilder(this)
        .setTitle(R.string.file_naming)
        .setView(view)
        .setPositiveButton(
            R.string.dialog_ok,
            (dialog, which) -> {
              CharSequence text = input.getText();
              AppPrefs.setFileNameTemplate(this, text == null ? "" : text.toString());
              updateFileNameTemplate();
            })
        .setNegativeButton(R.string.dialog_cancel, null)
        .show();
  }

  private void updateFileNameTemplate() {
    if (fileNamingSummary != null) {
      fileNamingSummary.setText(AppPrefs.getFileNameTemplate(this));
    }
  }

  private void showLanguageDialog() {
    String[] tags = {
      AppLocaleManager.TAG_EN, AppLocaleManager.TAG_ZH_CN, AppLocaleManager.TAG_ZH_TW
    };
    String[] langs = {
      AppLocaleManager.getLanguageLabel(AppLocaleManager.TAG_EN),
      AppLocaleManager.getLanguageLabel(AppLocaleManager.TAG_ZH_CN),
      AppLocaleManager.getLanguageLabel(AppLocaleManager.TAG_ZH_TW)
    };
    String current = AppPrefs.getLanguageTag(this);
    int checkedItem = 0;
    for (int i = 0; i < tags.length; i++) {
      if (tags[i].equals(current)) {
        checkedItem = i;
        break;
      }
    }
    new MaterialAlertDialogBuilder(this)
        .setTitle(R.string.language)
        .setSingleChoiceItems(
            langs,
            checkedItem,
            (dialog, which) -> {
              currentLanguage.setText(AppLocaleManager.getLanguageLabel(tags[which]));
              AppLocaleManager.setLocale(this, tags[which]);
              dialog.dismiss();
            })
        .setNegativeButton(R.string.dialog_cancel, null)
        .show();
  }

  private void updateCurrentLanguage() {
    currentLanguage.setText(AppLocaleManager.getLanguageLabel(AppPrefs.getLanguageTag(this)));
  }

  private void showClearCacheDialog() {
    new MaterialAlertDialogBuilder(this)
        .setTitle(R.string.clear_cache)
        .setMessage(R.string.clear_cache_confirm)
        .setPositiveButton(
            R.string.clear,
            (dialog, which) -> {
              cacheExecutor.execute(() -> {
                CacheFiles.clear(getCacheDir());
                postCacheSize(CacheFiles.size(getCacheDir()));
              });
            })
        .setNegativeButton(R.string.dialog_cancel, null)
        .show();
  }

  private void updateCacheSize() {
    cacheExecutor.execute(() -> postCacheSize(CacheFiles.size(getCacheDir())));
  }

  private void postCacheSize(long size) {
    runOnUiThread(() -> {
      if (!isDestroyed()) showCacheSize(size);
    });
  }

  private void showCacheSize(long size) {
    if (size < 1024) {
      cacheText.setText(getString(R.string.cache_size_bytes, size));
    } else if (size < 1048576) {
      cacheText.setText(getString(R.string.cache_size_kb, size / 1024.0));
    } else {
      cacheText.setText(getString(R.string.cache_size_mb, size / 1048576.0));
    }
  }

  private void updateCookieStatus() {
    if (cookieStatus == null) {
      return;
    }
    cookieStatus.setText(
        AppPrefs.resolveCookieStatusResId(this, Platform.DOUYIN, Platform.TIKTOK));
  }

  private void bindSwitchRow(
      int rowId, MaterialSwitch toggle, java.util.function.Consumer<Boolean> onToggle) {
    findViewById(rowId)
        .setOnClickListener(v -> onToggle.accept(!toggle.isChecked()));
    toggle.setOnCheckedChangeListener(
        (buttonView, isChecked) -> {
          if (!updatingSwitches) {
            onToggle.accept(isChecked);
          }
        });
  }

  private void updateSwitchRow(
      MaterialSwitch toggle, TextView summary, boolean enabled, int summaryOn, int summaryOff) {
    if (toggle == null || summary == null) {
      return;
    }
    if (toggle.isChecked() != enabled) {
      updatingSwitches = true;
      try {
        toggle.setChecked(enabled);
      } finally {
        updatingSwitches = false;
      }
    }
    summary.setText(enabled ? summaryOn : summaryOff);
  }

  private void updateDownloadSubdirectorySetting() {
    updateSwitchRow(
        downloadSubdirectoriesSwitch,
        downloadSubdirectoriesSummary,
        AppPrefs.shouldUseDownloadSubdirectories(this),
        R.string.download_subdirectories_summary_on,
        R.string.download_subdirectories_summary_off);
  }

  private void updateClipboardAutoOpenSetting() {
    updateSwitchRow(
        clipboardAutoOpenSwitch,
        clipboardAutoOpenSummary,
        AppPrefs.shouldAutoOpenClipboardLink(this),
        R.string.clipboard_auto_open_summary_on,
        R.string.clipboard_auto_open_summary_off);
  }
}
