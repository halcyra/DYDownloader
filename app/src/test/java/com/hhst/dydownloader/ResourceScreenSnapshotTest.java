package com.hhst.dydownloader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.model.Platform;
import com.hhst.dydownloader.model.ResourceItem;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import org.junit.Test;

public class ResourceScreenSnapshotTest {

  @Test
  public void snapshotCleanupStaysInsideItsDirectory() throws Exception {
    File root = Files.createTempDirectory("dy-snapshot-cleanup").toFile();
    File directory = new File(root, "snapshots");
    assertTrue(directory.mkdir());
    File outside = new File(root, "outside.json");
    Files.write(outside.toPath(), "keep".getBytes(StandardCharsets.UTF_8));
    File inside = new File(directory, "screen.json");
    Files.write(inside.toPath(), "[]".getBytes(StandardCharsets.UTF_8));
    ResourceScreenSnapshot.delete(directory, "../outside");
    assertTrue(outside.isFile());
    ResourceScreenSnapshot.delete(directory, "screen");
    assertFalse(inside.exists());
  }

  @Test
  public void snapshot_rejectsIncompleteLegacyAndroidRecords() throws Exception {
    assertTrue(ResourceScreenSnapshot.restore(null, "[{\"leaf\":true}]").isEmpty());
  }

  @Test
  public void snapshot_persistsNestedResourceItemsOutsideBundlePayload() throws Exception {
    ResourceItem child =
        new ResourceItem(
            Platform.TIKTOK,
            11L,
            7L,
            CardType.VIDEO.getIconResId(),
            "Video",
            "Creator",
            CardType.VIDEO,
            2L,
            0,
            true,
            "thumb",
            null,
            "aweme-1#video",
            List.of("https://video.example.com/1.mp4"),
            false,
            "",
            "creator/Work");
    ResourceItem root =
        new ResourceItem(
            Platform.TIKTOK,
            7L,
            0L,
            CardType.ALBUM.getIconResId(),
            "Work",
            "Creator",
            CardType.ALBUM,
            1L,
            1,
            false,
            "thumb",
            List.of(child),
            "aweme-1",
            List.of(),
            false,
            "",
            "creator/Work");

    File snapshotDir = Files.createTempDirectory("dy-resource-snapshot").toFile();
    String token = ResourceScreenSnapshot.persist(snapshotDir, "screen-1", List.of(root));
    List<ResourceItem> restored = ResourceScreenSnapshot.restore(snapshotDir, token);

    assertEquals(1, restored.size());
    assertEquals("screen-1", token);
    assertEquals(Platform.TIKTOK, restored.get(0).platform());
    assertEquals("creator/Work", restored.get(0).storageDir());
    assertEquals(1, restored.get(0).children().size());
    assertEquals("aweme-1#video", restored.get(0).children().get(0).sourceKey());
    assertTrue(new File(snapshotDir, "screen-1.json").exists());
  }

  @Test
  public void snapshot_restoreBlankTokenReturnsEmptyList() throws Exception {
    File snapshotDir = Files.createTempDirectory("dy-resource-snapshot-empty").toFile();
    assertTrue(ResourceScreenSnapshot.restore(snapshotDir, "").isEmpty());
  }
}
