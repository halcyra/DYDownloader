package com.hhst.dydownloader.manager;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.model.Platform;
import com.hhst.dydownloader.model.ResourceItem;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public class DownloadQueueTest {

  @Test
  public void removedTaskCannotCompleteOrReplaceANewTaskWithTheSameKey() throws Exception {
    DownloadTask removed = task(Platform.DOUYIN, "same#video", DownloadTask.Status.DOWNLOADING);
    DownloadTask replacement = task(Platform.DOUYIN, "same#video", DownloadTask.Status.QUEUED);
    AtomicInteger saved = new AtomicInteger();
    try {
      clearTasks();
      currentTasks().add(removed);
      DownloadQueue.removeTasksForResource(removed.getResourceItem());
      currentTasks().add(replacement);
      try {
        DownloadQueue.completeTask(removed, saved::incrementAndGet);
        fail("Removed download must be cancelled before saving");
      } catch (java.util.concurrent.CancellationException expected) {
        assertEquals(0, saved.get());
      }
      DownloadQueue.updateTask(removed);
      assertEquals(DownloadTask.Status.QUEUED, DownloadQueue.getTasks().get(0).getStatus());
    } finally {
      clearTasks();
    }
  }

  @Test
  public void deletingOneLeafDoesNotRemoveWholeWorkOrOtherPlatforms() throws Exception {
    DownloadTask leaf = task(Platform.DOUYIN, "work#photo:1", DownloadTask.Status.QUEUED);
    DownloadTask root = task(Platform.DOUYIN, "work", DownloadTask.Status.QUEUED);
    DownloadTask other = task(Platform.TIKTOK, "work#photo:1", DownloadTask.Status.QUEUED);
    try {
      clearTasks();
      currentTasks().addAll(List.of(leaf, root, other));
      DownloadQueue.removeTasksForResource(leaf.getResourceItem());
      assertEquals(Set.of(root.getResourceKey(), other.getResourceKey()),
          DownloadQueue.getTasks().stream().map(DownloadTask::getResourceKey)
              .collect(java.util.stream.Collectors.toSet()));
    } finally {
      clearTasks();
    }
  }

  @Test
  public void retryDoesNotResetAnActiveDownload() throws Exception {
    DownloadTask active = task(Platform.DOUYIN, "work", DownloadTask.Status.DOWNLOADING);
    active.setProgress(70);
    try {
      clearTasks();
      currentTasks().add(active);
      DownloadQueue.retryTaskFor(active.getResourceItem());
      assertEquals(DownloadTask.Status.DOWNLOADING, active.getStatus());
      assertEquals(70, active.getProgress());
    } finally {
      clearTasks();
    }
  }

  @Test
  public void shouldPersist_throttlesIntermediateDownloadingTicks() {
    DownloadTask task = task(Platform.DOUYIN, "aweme-1#video", DownloadTask.Status.DOWNLOADING);
    task.setProgress(0);
    assertTrue(DownloadQueue.shouldPersist(null, -1, task));
    task.setProgress(10);
    assertFalse(DownloadQueue.shouldPersist(DownloadTask.Status.DOWNLOADING, 0, task));
    task.setProgress(20);
    assertTrue(DownloadQueue.shouldPersist(DownloadTask.Status.DOWNLOADING, 0, task));
    task.setStatus(DownloadTask.Status.COMPLETED);
    task.setProgress(100);
    assertTrue(DownloadQueue.shouldPersist(DownloadTask.Status.DOWNLOADING, 20, task));
  }

  private DownloadTask task(
      Platform platform, String sourceKey, DownloadTask.Status status) {
    ResourceItem item =
        new ResourceItem(
            platform, null, 0L, 0, "item", "", CardType.ALBUM, 1L, 0, true, "", null, sourceKey,
            List.of(), false, "", "");
    DownloadTask task = new DownloadTask(item.key(), item, 1L);
    task.setStatus(status);
    return task;
  }

  @SuppressWarnings("unchecked")
  private List<DownloadTask> currentTasks() throws Exception {
    Field field = DownloadQueue.class.getDeclaredField("TASKS");
    field.setAccessible(true);
    return (List<DownloadTask>) field.get(null);
  }

  private void clearTasks() throws Exception {
    currentTasks().clear();
  }
}
