package com.hhst.dydownloader.home;

import com.hhst.dydownloader.manager.DownloadTask;
import com.hhst.dydownloader.model.ResourceItem;

/** Home-screen display state for a library item or a download task. */
public record Card(ResourceItem item, State state, int progress, String error, long queuedAt) {

  public enum State {
    DONE,
    QUEUED,
    DOWNLOADING,
    FAILED
  }

  public static Card done(ResourceItem item) {
    return new Card(item, State.DONE, 100, "", 0L);
  }

  public static Card fromTask(DownloadTask task) {
    State state =
        switch (task.getStatus()) {
          case QUEUED -> State.QUEUED;
          case DOWNLOADING -> State.DOWNLOADING;
          case COMPLETED -> State.DONE;
          case FAILED -> State.FAILED;
        };
    int progress = state == State.DONE ? 100 : Math.max(0, Math.min(99, task.getProgress()));
    return new Card(
        task.getResourceItem(),
        state,
        progress,
        state == State.FAILED ? DownloadErrorMessage.compactError(task.getError()) : "",
        task.getCreatedAt());
  }

  public String key() {
    return item.key();
  }
}
