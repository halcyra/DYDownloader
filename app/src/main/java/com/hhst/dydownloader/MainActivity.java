package com.hhst.dydownloader;

import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Toast;
import androidx.activity.EdgeToEdge;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.google.android.material.textfield.TextInputEditText;
import com.hhst.dydownloader.manager.DownloadQueue;
import com.hhst.dydownloader.share.LinkResolver;

public class MainActivity extends AppCompatActivity {

  private static final long EXIT_CONFIRM_WINDOW_MS = 2000L;
  private static final long CLIPBOARD_CHECK_DELAY_MS = 250L;
  private static final long CLIPBOARD_PROMPT_AUTO_HIDE_MS = 5000L;
  private static final float CLIPBOARD_PROMPT_TRANSLATION_Y_PX = 24f;
  private static final long CLIPBOARD_PROMPT_ANIM_DURATION_MS = 200L;
  private final Handler mainHandler = new Handler(Looper.getMainLooper());
  private View clipboardPrompt;
  private Runnable checkClipboardRunnable;
  private Runnable hideClipboardPromptRunnable;
  private Runnable clearExitPendingRunnable;
  private long lastBackPressedAt;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    EdgeToEdge.enable(this);
    setContentView(R.layout.activity_main);

    DownloadQueue.init(this);
    getOnBackPressedDispatcher()
        .addCallback(
            this,
            new OnBackPressedCallback(true) {
              @Override
              public void handleOnBackPressed() {
                handleRootBackPressed();
              }
            });

    findViewById(R.id.downloadButton).setOnClickListener(v -> onDownloadClick());
    clipboardPrompt = findViewById(R.id.clipboardPrompt);
    findViewById(R.id.clipboardPromptDismiss).setOnClickListener(v -> hideClipboardPrompt());
    findViewById(R.id.clipboardPromptLoad)
        .setOnClickListener(
            v -> {
              String text = getClipboardText();
              if (!looksLikeSupportedLink(text)) {
                hideClipboardPrompt();
                return;
              }
              hideClipboardPrompt();
              AppPrefs.setLastAutoOpenedClipboardLink(this, text);
              openResourceFromShareText(text);
            });

    ViewCompat.setOnApplyWindowInsetsListener(
        findViewById(R.id.main),
        (v, insets) -> {
          var systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
          v.setPadding(systemBars.left, 0, systemBars.right, systemBars.bottom);
          return insets;
        });
  }

  public void setFabConfig(int iconResId, View.OnClickListener listener) {
    var fab = (FloatingActionButton) findViewById(R.id.downloadButton);
    if (fab != null) {
      fab.setImageResource(iconResId);
      fab.setOnClickListener(listener != null ? listener : v -> onDownloadClick());
      int contentDescriptionRes =
          iconResId == R.drawable.ic_delete ? R.string.action_delete : R.string.download;
      fab.setContentDescription(getString(contentDescriptionRes));
    }
  }

  public void handleRootBackPressed() {
    long now = System.currentTimeMillis();
    if (now - lastBackPressedAt <= EXIT_CONFIRM_WINDOW_MS) {
      finish();
      return;
    }
    lastBackPressedAt = now;
    Toast.makeText(this, R.string.press_back_again_to_exit, Toast.LENGTH_SHORT).show();
    scheduleExitConfirmReset();
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (((DYDownloaderApp) getApplication()).consumeClipboardCheckPending()) {
      if (checkClipboardRunnable != null) {
        mainHandler.removeCallbacks(checkClipboardRunnable);
      }
      checkClipboardRunnable = this::checkClipboardLink;
      mainHandler.postDelayed(checkClipboardRunnable, CLIPBOARD_CHECK_DELAY_MS);
    }
  }

  @Override
  protected void onPause() {
    super.onPause();
    if (checkClipboardRunnable != null) {
      mainHandler.removeCallbacks(checkClipboardRunnable);
      checkClipboardRunnable = null;
    }
  }

  private void onDownloadClick() {
    var dialog = new BottomSheetDialog(this);
    var parent = (android.view.ViewGroup) findViewById(android.R.id.content);
    var view =
        LayoutInflater.from(this)
            .inflate(R.layout.dialog_download_bottom_sheet, parent, false);
    dialog.setContentView(view);

    var urlInput = (TextInputEditText) view.findViewById(R.id.urlInput);
    String clipboardText = getClipboardText();
    if (looksLikeSupportedLink(clipboardText)) {
      urlInput.setText(clipboardText);
      urlInput.selectAll();
    }
    view.findViewById(R.id.btnClear).setOnClickListener(v -> urlInput.setText(""));

    view.findViewById(R.id.btnPaste)
        .setOnClickListener(
            v -> {
              String text = getClipboardText();
              if (text != null) {
                urlInput.setText(text);
              }
            });

    view.findViewById(R.id.btnLoad)
        .setOnClickListener(
            v -> {
              var text = urlInput.getText().toString().trim();
              if (text.isEmpty()) {
                urlInput.setError(getString(R.string.hint_enter_url));
                return;
              }
              if (!looksLikeSupportedLink(text)) {
                urlInput.setError(getString(R.string.invalid_supported_link));
                return;
              }
              dialog.dismiss();
              openResourceFromShareText(text);
            });
    dialog.show();
  }

  private void checkClipboardLink() {
    if (isFinishing() || isDestroyed()) {
      return;
    }
    String text = getClipboardText();
    if (!looksLikeSupportedLink(text)) {
      return;
    }
    if (AppPrefs.shouldAutoOpenClipboardLink(this)) {
      String key = AppPrefs.canonicalClipboardKey(text);
      if (AppPrefs.shouldAutoOpenClipboardKey(
          AppPrefs.getLastAutoOpenedClipboardLink(this), key)) {
        AppPrefs.setLastAutoOpenedClipboardLink(this, key);
        hideClipboardPrompt();
        openResourceFromShareText(text);
      }
      return;
    }
    showClipboardPrompt();
  }

  private boolean looksLikeSupportedLink(String text) {
    return text != null && !text.isBlank() && LinkResolver.containsSupportedLink(text);
  }

  private void openResourceFromShareText(String text) {
    startActivity(
        new Intent(MainActivity.this, ResourceActivity.class)
            .putExtra("share_link", text)
            .putExtra(ResourceActivity.EXTRA_REFERRER, ResourceActivity.REFERRER_RESOURCE));
  }

  @Override
  protected void onDestroy() {
    super.onDestroy();
    if (checkClipboardRunnable != null) {
      mainHandler.removeCallbacks(checkClipboardRunnable);
      checkClipboardRunnable = null;
    }
    hideClipboardPrompt();
    if (clearExitPendingRunnable != null) {
      mainHandler.removeCallbacks(clearExitPendingRunnable);
      clearExitPendingRunnable = null;
    }
  }

  private void showClipboardPrompt() {
    if (clipboardPrompt == null) {
      return;
    }
    clipboardPrompt.animate().cancel();
    clipboardPrompt.setAlpha(0f);
    clipboardPrompt.setTranslationY(CLIPBOARD_PROMPT_TRANSLATION_Y_PX);
    clipboardPrompt.setVisibility(View.VISIBLE);
    clipboardPrompt.bringToFront();
    clipboardPrompt
        .animate()
        .alpha(1f)
        .translationY(0f)
        .setDuration(CLIPBOARD_PROMPT_ANIM_DURATION_MS)
        .start();
    if (hideClipboardPromptRunnable != null) {
      mainHandler.removeCallbacks(hideClipboardPromptRunnable);
    }
    hideClipboardPromptRunnable = this::hideClipboardPrompt;
    mainHandler.postDelayed(hideClipboardPromptRunnable, CLIPBOARD_PROMPT_AUTO_HIDE_MS);
  }

  private void hideClipboardPrompt() {
    if (hideClipboardPromptRunnable != null) {
      mainHandler.removeCallbacks(hideClipboardPromptRunnable);
      hideClipboardPromptRunnable = null;
    }
    if (clipboardPrompt != null) {
      clipboardPrompt.animate().cancel();
      clipboardPrompt.setVisibility(View.GONE);
    }
  }

  @Nullable
  private String getClipboardText() {
    ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
    if (clipboard == null || !clipboard.hasPrimaryClip()) {
      return null;
    }
    CharSequence clipText = clipboard.getPrimaryClip().getItemAt(0).coerceToText(this);
    if (clipText == null) {
      return null;
    }
    String text = clipText.toString().trim();
    return text.isEmpty() ? null : text;
  }

  private void scheduleExitConfirmReset() {
    if (clearExitPendingRunnable != null) {
      mainHandler.removeCallbacks(clearExitPendingRunnable);
    }
    clearExitPendingRunnable = () -> lastBackPressedAt = 0L;
    mainHandler.postDelayed(clearExitPendingRunnable, EXIT_CONFIRM_WINDOW_MS);
  }
}
