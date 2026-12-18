package com.hhst.dydownloader.manager;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.util.Log;
import androidx.core.content.ContextCompat;
import com.hhst.dydownloader.AppPrefs;
import com.hhst.dydownloader.R;
import com.hhst.dydownloader.db.App;
import com.hhst.dydownloader.db.ResourceDao;
import com.hhst.dydownloader.db.ResourceEntity;
import com.hhst.dydownloader.douyin.AwemeProfile;
import com.hhst.dydownloader.douyin.MediaType;
import com.hhst.dydownloader.downloader.Http;
import com.hhst.dydownloader.downloader.PlatformRequestContexts;
import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.model.Platform;
import com.hhst.dydownloader.model.ResourceItem;
import com.hhst.dydownloader.util.MotionPhotoWriter;
import com.hhst.dydownloader.util.StoragePath;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import okhttp3.ConnectionPool;
import okhttp3.Dispatcher;
import okhttp3.OkHttpClient;

public class Download {
  private static final String TAG = "Download";
  private static Download instance;
  private final Context context;
  private final App database;
  private static final int IMAGE_DOWNLOAD_CONCURRENCY = 4;
  private static final int THUMBNAIL_JPEG_QUALITY = 95;
  private final ExecutorService executor = Executors.newSingleThreadExecutor();
  private final ExecutorService imageExecutor =
      Executors.newFixedThreadPool(
          IMAGE_DOWNLOAD_CONCURRENCY,
          r -> {
            Thread t = new Thread(r, "dy-image-dl");
            t.setDaemon(true);
            return t;
          });
  private long lastProgressNanos;
  private final OkHttpClient httpClient;
  private final ResourceDao resourceDao;
  private final DownloadPayloadFactory payloadFactory = new DownloadPayloadFactory();
  private final DownloadStorage downloadStorage;

  private Download(Context context) {
    this.context = context.getApplicationContext();
    this.database = App.getDatabase(this.context);
    this.resourceDao = database.resourceDao();
    this.downloadStorage = new DownloadStorage(this.context);
    Dispatcher dispatcher = new Dispatcher();
    dispatcher.setMaxRequests(16);
    dispatcher.setMaxRequestsPerHost(8);
    this.httpClient =
        new OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(new ConnectionPool(8, 5, TimeUnit.MINUTES))
            .followRedirects(true)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build();
  }

  public static synchronized void init(Context context) {
    if (instance == null) {
      instance = new Download(context);
    }
  }

  public static synchronized Download getInstance() {
    if (instance == null) {
      throw new IllegalStateException("Download not initialized");
    }
    return instance;
  }

  public void onQueueUpdated() {
    try {
      ContextCompat.startForegroundService(context, new Intent(context, DownloadService.class));
    } catch (IllegalStateException | SecurityException e) {
      Log.w(TAG, "Foreground service unavailable, continuing in process", e);
      processQueue(() -> {});
    }
  }

  void processQueue(Runnable onIdle) {
    // The single-thread executor serializes overlapping starts, including retries.
    executor.execute(
        () -> {
          try {
            DownloadTask task;
            while ((task = DownloadQueue.peekNextQueuedTask()) != null) {
              downloadTask(task);
            }
          } finally {
            DownloadQueue.afterPendingWrites(onIdle);
          }
        });
  }

  private void downloadTask(DownloadTask task) {
    lastProgressNanos = 0;
    task.setStatus(DownloadTask.Status.DOWNLOADING);
    task.setProgress(0);
    task.setError(null);
    DownloadQueue.updateTask(task);

    File tempDownloadDir = downloadStorage.tempDirectory();

    ResourceItem item = task.getResourceItem();
    try {
      DownloadQueue.requireActive(task);
      if (item == null) {
        throw new IOException("Empty task");
      }
      String cookie = AppPrefs.getCookie(context, item.platform());

      DownloadPayload payload = payloadFactory.build(cookie, item);
      DownloadQueue.requireActive(task);
      String relativeDir = resolveDownloadRelativeDir(item);
      String baseName = buildFileBaseName(payload.profile(), item);

      Http httpDownloader =
          new Http(
              httpClient, PlatformRequestContexts.forPlatform(item.platform(), cookie));

      List<DownloadedAsset> assets =
          payload.imagePost()
              ? downloadImages(
                  httpDownloader, tempDownloadDir, relativeDir, baseName, payload, task)
              : downloadVideo(
                  httpDownloader, tempDownloadDir, relativeDir, baseName, payload, task);

      DownloadQueue.completeTask(
          task, () -> saveWorkToHome(item, payload.profile(), assets, payload.imagePost()));
    } catch (CancellationException ignored) {
      // The queue owns cancellation; removed tasks must not be persisted again.
    } catch (Exception e) {
      Log.e(TAG, "Download failed for " + describeTask(task), e);
      String errorMsg = getCompactErrorMessage(e);
      task.setStatus(DownloadTask.Status.FAILED);
      task.setError(errorMsg);
      DownloadQueue.updateTask(task);
    }
  }

  private String getCompactErrorMessage(Exception e) {
    String message =
        e.getMessage() != null
            ? e.getMessage()
            : context.getString(R.string.download_error_unknown);
    String className = e.getClass().getSimpleName();

    Throwable cause = e.getCause();
    if (cause != null && cause.getMessage() != null) {
      message += " (" + cause.getClass().getSimpleName() + ": " + cause.getMessage() + ")";
    }

    return className + ": " + message;
  }

  private String describeTask(DownloadTask task) {
    if (task == null || task.getResourceItem() == null) {
      return "<unknown>";
    }
    return task.getResourceItem().key();
  }

  @FunctionalInterface
  interface IndexedTask<T> {
    T run(int index) throws IOException;
  }

  static <T> List<T> runIndexedTasks(int count, ExecutorService pool, IndexedTask<T> worker)
      throws IOException {
    if (count <= 0) {
      return List.of();
    }
    if (count == 1 || pool == null) {
      ArrayList<T> results = new ArrayList<>(count);
      for (int i = 0; i < count; i++) {
        results.add(worker.run(i));
      }
      return results;
    }
    List<Future<T>> futures = new ArrayList<>(count);
    for (int i = 0; i < count; i++) {
      final int index = i;
      futures.add(pool.submit(() -> worker.run(index)));
    }
    ArrayList<T> results = new ArrayList<>(count);
    try {
      for (Future<T> future : futures) {
        results.add(future.get());
      }
      return results;
    } catch (InterruptedException e) {
      for (Future<T> future : futures) {
        future.cancel(true);
      }
      Thread.currentThread().interrupt();
      throw new CancellationException("Download interrupted");
    } catch (ExecutionException e) {
      for (Future<T> future : futures) {
        future.cancel(true);
      }
      Throwable cause = e.getCause();
      if (cause instanceof CancellationException cancellation) {
        throw cancellation;
      }
      if (cause instanceof IOException ioException) {
        throw ioException;
      }
      if (cause instanceof RuntimeException runtimeException) {
        throw runtimeException;
      }
      throw new IOException("Parallel asset download failed", cause);
    }
  }

  private List<DownloadedAsset> downloadImages(
      Http httpDownloader,
      File tempDownloadDir,
      String relativeDir,
      String baseName,
      DownloadPayload payload,
      DownloadTask task)
      throws IOException {
    List<String> urls = payload.urls();
    int total = urls.size();
    AtomicIntegerArray perItemProgress = new AtomicIntegerArray(total);
    AtomicInteger sum = new AtomicInteger();
    return runIndexedTasks(
        total,
        total > 1 ? imageExecutor : null,
        index -> {
          DownloadQueue.requireActive(task);
          String url = urls.get(index);
          MediaType mediaType = payload.mediaTypeAt(index);
          if (mediaType == MediaType.VIDEO) {
            return downloadMotionPhoto(
                httpDownloader,
                tempDownloadDir,
                relativeDir,
                baseName,
                index,
                total,
                url,
                payload.coverUrlAt(index),
                task,
                p -> reportItemProgress(task, perItemProgress, sum, index, p));
          }
          File out =
              new File(
                  tempDownloadDir,
                  baseName + "_" + String.format(Locale.ROOT, "%02d", index + 1) + ".jpg");
          httpDownloader.download(
              url,
              out,
              (p, downloaded, tot) -> reportItemProgress(task, perItemProgress, sum, index, p),
              Http.ExpectedContent.IMAGE);
          String mediaReference =
              downloadStorage.storeDownloadedFile(out, relativeDir, out.getName(), "image/jpeg");
          return new DownloadedAsset(MediaType.IMAGE, mediaReference, false);
        });
  }

  private void reportItemProgress(
      DownloadTask task, AtomicIntegerArray perItemProgress, AtomicInteger sum,
      int index, int itemProgress) {
    int clamped = Math.min(100, itemProgress);
    int delta = clamped - perItemProgress.getAndSet(index, clamped);
    updateProgress(task, sum.addAndGet(delta) / perItemProgress.length());
  }

  private DownloadedAsset downloadMotionPhoto(
      Http httpDownloader,
      File tempDownloadDir,
      String relativeDir,
      String baseName,
      int index,
      int total,
      String videoUrl,
      String coverUrl,
      DownloadTask task,
      java.util.function.IntConsumer itemProgressCallback)
      throws IOException {
    String indexToken = String.format(Locale.ROOT, "%02d", index + 1);
    File videoOut = new File(tempDownloadDir, baseName + "_" + indexToken + "_motion.mp4");
    File stillOut = new File(tempDownloadDir, baseName + "_" + indexToken + "_still.tmp");
    File motionOut = new File(tempDownloadDir, baseName + "_" + indexToken + ".jpg");
    try {
      httpDownloader.download(
          videoUrl,
          videoOut,
          (p, downloaded, tot) -> itemProgressCallback.accept((int) Math.round(p * 0.8)),
          Http.ExpectedContent.VIDEO);
      DownloadQueue.requireActive(task);
      if (coverUrl != null && !coverUrl.isBlank()) {
        try {
          httpDownloader.download(
              coverUrl,
              stillOut,
              (p, downloaded, tot) ->
                  itemProgressCallback.accept(80 + (int) Math.round(p * 0.15)),
              Http.ExpectedContent.IMAGE);
        } catch (IOException ignored) {
          deleteQuietly(stillOut);
        }
      }
      DownloadQueue.requireActive(task);
      if (!stillOut.isFile() || stillOut.length() == 0L) {
        extractVideoFrameAsJpeg(videoOut, stillOut);
      }
      if (stillOut.isFile() && stillOut.length() > 0L) {
        MotionPhotoWriter.write(stillOut, videoOut, motionOut);
        itemProgressCallback.accept(100);
        String mediaReference =
            downloadStorage.storeDownloadedFile(
                motionOut, relativeDir, motionOut.getName(), "image/jpeg");
        return new DownloadedAsset(MediaType.IMAGE, mediaReference, true);
      }
      File fallbackOut = new File(tempDownloadDir, baseName + "_" + indexToken + ".mp4");
      if (!videoOut.renameTo(fallbackOut)) {
        fallbackOut = videoOut;
      }
      itemProgressCallback.accept(100);
      String mediaReference =
          downloadStorage.storeDownloadedFile(
              fallbackOut, relativeDir, fallbackOut.getName(), "video/mp4");
      return new DownloadedAsset(MediaType.VIDEO, mediaReference, false);
    } finally {
      deleteQuietly(videoOut);
      deleteQuietly(stillOut);
      deleteQuietly(motionOut);
    }
  }

  private void extractVideoFrameAsJpeg(File videoFile, File outputFile) {
    MediaMetadataRetriever retriever = new MediaMetadataRetriever();
    Bitmap frame = null;
    try {
      retriever.setDataSource(videoFile.getAbsolutePath());
      frame = retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
      if (frame == null) {
        return;
      }
      try (FileOutputStream out = new FileOutputStream(outputFile)) {
        frame.compress(Bitmap.CompressFormat.JPEG, THUMBNAIL_JPEG_QUALITY, out);
      }
    } catch (Exception ignored) {
      deleteQuietly(outputFile);
    } finally {
      if (frame != null) {
        frame.recycle();
      }
      try {
        retriever.release();
      } catch (IOException | RuntimeException e) {
        Log.w(TAG, "Failed to release MediaMetadataRetriever", e);
      }
    }
  }

  private static void deleteQuietly(File file) {
    if (file != null && file.exists()) {
      file.delete();
    }
  }

  private List<DownloadedAsset> downloadVideo(
      Http httpDownloader,
      File tempDownloadDir,
      String relativeDir,
      String baseName,
      DownloadPayload payload,
      DownloadTask task)
      throws IOException {
    List<String> candidates = payload.urls();
    File out = new File(tempDownloadDir, baseName + ".mp4");

    IOException last = null;
    for (String url : candidates) {
      if (url == null || url.isBlank()) {
        continue;
      }
      try {
        httpDownloader.download(
            url,
            out,
            (p, downloaded, tot) -> updateProgress(task, p),
            Http.ExpectedContent.VIDEO);
        String mediaReference =
            downloadStorage.storeDownloadedFile(out, relativeDir, out.getName(), "video/mp4");
        return List.of(new DownloadedAsset(MediaType.VIDEO, mediaReference, false));
      } catch (IOException e) {
        last = e;
      }
    }
    if (last != null) {
      throw last;
    }
    throw new IOException("All video candidates failed");
  }

  static String resolveAuthorNickname(AwemeProfile profile, ResourceItem item) {
    if (profile != null && profile.authorNickname() != null && !profile.authorNickname().isBlank()) {
      return profile.authorNickname().trim();
    }
    return item == null ? "" : item.authorNickname().trim();
  }

  static String resolveAuthorSecUserId(AwemeProfile profile, ResourceItem item) {
    if (profile != null
        && profile.authorSecUserId() != null
        && !profile.authorSecUserId().isBlank()) {
      return profile.authorSecUserId().trim();
    }
    return item == null ? "" : item.authorSecUserId().trim();
  }

  private synchronized void updateProgress(DownloadTask task, int progress) {
    DownloadQueue.requireActive(task);
    int clamped = Math.min(99, Math.max(0, progress));
    long now = System.nanoTime();
    if (clamped > task.getProgress()
        && (clamped == 99 || lastProgressNanos == 0
            || now - lastProgressNanos >= TimeUnit.MILLISECONDS.toNanos(150))) {
      lastProgressNanos = now;
      task.setProgress(clamped);
      DownloadQueue.updateTask(task);
    }
  }

  private String buildFileBaseName(AwemeProfile profile, ResourceItem item) {
    String genericName = context.getString(R.string.generic_media_name);
    String desc = item != null && item.text() != null ? item.text().trim() : "";
    if (desc.isEmpty() && item != null && item.sourceKey() != null) {
      desc = item.sourceKey().trim();
    }
    long createTime =
        profile != null && profile.createTime() > 0
            ? profile.createTime() * 1000L
            : item != null ? item.createTime() : 0L;
    String expanded =
        StoragePath.expandFileNameTemplate(
            AppPrefs.getFileNameTemplate(context),
            resolveAuthorNickname(profile, item),
            desc,
            new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date(createTime)),
            SourceKey.baseOf(item != null ? item.sourceKey() : ""));
    String normalized = StoragePath.sanitizeSegment(expanded, genericName);
    if (normalized.isEmpty()) {
      normalized = genericName;
    }

    // Source-hash suffix keeps same-titled works from sharing a filename.
    if (item != null && item.sourceKey() != null && !item.sourceKey().isBlank()) {
      normalized = normalized + "_" + StoragePath.stableToken(item.sourceKey());
    }

    return normalized;
  }

  private String resolveDownloadRelativeDir(ResourceItem item) {
    if (item == null) {
      return "";
    }
    if (item.storageDir() != null && !item.storageDir().isBlank()) {
      return item.storageDir().trim();
    }
    return "";
  }

  private void saveWorkToHome(
      ResourceItem item, AwemeProfile profile, List<DownloadedAsset> assets, boolean imagePost) {
    if (assets.isEmpty()) {
      return;
    }

    database.runInTransaction(
        () -> {
          Platform platform = resolvePlatform(item, profile);
          long now = System.currentTimeMillis();
          boolean isSinglePhotoLeaf = imagePost && SourceKey.photoIndex(item.sourceKey()) >= 0;
          boolean isSingleLiveLeaf = imagePost && SourceKey.liveIndex(item.sourceKey()) >= 0;
          boolean isSingleImageLeaf = isSinglePhotoLeaf || isSingleLiveLeaf;
          boolean isVideoCoverLeaf = isVideoCover(item.sourceKey());
          String normalizedSourceKey = SourceKey.baseOf(item.sourceKey());
          if (normalizedSourceKey.isBlank() && item.sourceKey() != null) {
            normalizedSourceKey = item.sourceKey().trim();
          }
          String title =
              profile != null && profile.desc() != null && !profile.desc().isBlank()
                  ? profile.desc().trim()
                  : deriveRootTitle(item);
          CardType rootType = normalizeRootType(item.type());
          String thumb =
              profile != null && profile.thumbnailUrl() != null && !profile.thumbnailUrl().isBlank()
                  ? profile.thumbnailUrl()
                  : item.thumbnailUrl();
          String authorNickname = resolveAuthorNickname(profile, item);
          String authorSecUserId = resolveAuthorSecUserId(profile, item);
          int expectedChildren =
              imagePost
                      && profile != null
                      && profile.thumbnailUrls() != null
                      && !profile.thumbnailUrls().isEmpty()
                  ? Math.max(profile.thumbnailUrls().size(), countExpectedChildren(assets))
                  : countExpectedChildren(assets);

          ResourceEntity root = null;
          if (!normalizedSourceKey.isBlank()) {
            root = resourceDao.getBySourceKey(platform, normalizedSourceKey);
          }
          long rootId;
          if (root == null) {
            root =
                new ResourceEntity(
                    platform,
                    0,
                    rootType.getIconResId(),
                    title,
                    rootType,
                    now,
                    expectedChildren,
                    false);
            root.thumbnailUrl = thumb;
            root.sourceKey = normalizedSourceKey;
            root.downloadPath = assets.get(0).mediaReference();
            root.authorNickname = authorNickname;
            root.authorSecUserId = authorSecUserId;
            rootId = resourceDao.insert(root);
          } else {
            rootId = root.id;
            root.platform = platform;
            root.text = title;
            root.type = rootType;
            root.imageResId = rootType.getIconResId();
            root.childrenNum = Math.max(root.childrenNum, expectedChildren);
            root.createTime = now;
            root.thumbnailUrl = thumb;
            if (!authorNickname.isBlank()) {
              root.authorNickname = authorNickname;
            }
            if (!authorSecUserId.isBlank()) {
              root.authorSecUserId = authorSecUserId;
            }
            if (root.downloadPath == null || root.downloadPath.isBlank()) {
              root.downloadPath = assets.get(0).mediaReference();
            }
            resourceDao.update(root);
          }

          if (isSingleImageLeaf) {
            DownloadedAsset primaryAsset = assets.get(0);
            upsertSingleImageChild(
                rootId,
                platform,
                item.sourceKey(),
                thumb,
                primaryAsset.mediaReference(),
                primaryAsset.mediaType(),
                now);
          } else if (isVideoCoverLeaf) {
            upsertVideoAsset(
                rootId, platform, normalizedSourceKey, CardType.PHOTO,
                thumb, assets.get(0).mediaReference(), now);
          } else if (imagePost) {
            replaceChildren(rootId, platform, normalizedSourceKey, thumb, assets, now);
          } else {
            DownloadedAsset videoAsset = assets.get(0);
            upsertVideoAsset(
                rootId, platform, normalizedSourceKey, CardType.VIDEO,
                thumb, videoAsset.mediaReference(), now);
          }

          ResourceEntity updatedRoot = resourceDao.getById(rootId);
          if (updatedRoot != null) {
            syncRootAfterSave(
                updatedRoot, rootType, title, thumb, assets.get(0).mediaReference(), now);
          }
        });
  }

  private void syncRootAfterSave(
      ResourceEntity root,
      CardType rootType,
      String title,
      String thumb,
      String fallbackPath,
      long now) {
    List<ResourceEntity> children = resourceDao.getByParentId(root.id);
    root.text = title;
    root.type = normalizeRootType(rootType);
    root.imageResId = root.type.getIconResId();
    root.createTime = now;
    if (thumb != null && !thumb.isBlank()) {
      root.thumbnailUrl = thumb;
    }
    root.childrenNum = Math.max(1, children.size());
    String preferredPath = preferredRootPath(children);
    root.downloadPath =
        preferredPath.isBlank() ? (fallbackPath == null ? "" : fallbackPath) : preferredPath;
    resourceDao.update(root);
  }

  private String preferredRootPath(List<ResourceEntity> children) {
    for (ResourceEntity child : children) {
      if (child.type == CardType.VIDEO
          && child.downloadPath != null
          && !child.downloadPath.isBlank()) {
        return child.downloadPath;
      }
    }
    for (ResourceEntity child : children) {
      if (child.downloadPath != null && !child.downloadPath.isBlank()) {
        return child.downloadPath;
      }
    }
    return "";
  }

  private String deriveRootTitle(ResourceItem item) {
    String rawTitle = item != null && item.text() != null ? item.text().trim() : "";
    if (rawTitle.isEmpty()) {
      return context.getString(R.string.generic_work_title);
    }
    String sourceKey = item.sourceKey();
    if (sourceKey != null
        && (sourceKey.endsWith("#cover")
            || sourceKey.contains("#photo:")
            || sourceKey.contains("#live:"))) {
      int separatorIndex = rawTitle.lastIndexOf(" - ");
      if (separatorIndex > 0) {
        String strippedTitle = rawTitle.substring(0, separatorIndex).trim();
        if (!strippedTitle.isEmpty()) {
          return strippedTitle;
        }
      }
    }
    return rawTitle;
  }

  private boolean isVideoCover(String sourceKey) {
    return sourceKey != null && sourceKey.endsWith("#cover");
  }

  private void upsertVideoAsset(
      long rootId,
      Platform platform,
      String rootSourceKey,
      CardType type,
      String thumb,
      String reference,
      long now) {
    String safeRootSourceKey = rootSourceKey == null ? "" : rootSourceKey.trim();
    String sourceKey =
        safeRootSourceKey.isBlank()
            ? ""
            : safeRootSourceKey + (type == CardType.VIDEO ? "#video" : "#cover");
    ResourceEntity child =
        sourceKey.isBlank()
            ? resourceDao.getByParentId(rootId).stream()
                .filter(existing -> existing.type == type)
                .findFirst()
                .orElse(null)
            : resourceDao.getByParentIdAndSourceKey(rootId, platform, sourceKey);
    if (child == null) {
      child =
          new ResourceEntity(
              platform,
              rootId,
              type.getIconResId(),
              context.getString(
                  type == CardType.VIDEO ? R.string.download_child_video : R.string.download_child_cover),
              type,
              now,
              0,
              true);
      child.sourceKey = sourceKey;
    } else {
      child.platform = platform;
      child.createTime = now;
    }
    child.thumbnailUrl = thumb;
    child.downloadPath = reference;
    if (child.id == 0) {
      resourceDao.insert(child);
    } else {
      resourceDao.update(child);
    }
  }

  private void replaceChildren(
      long rootId,
      Platform platform,
      String rootSourceKey,
      String thumb,
      List<DownloadedAsset> assets,
      long now) {
    resourceDao.deleteByParentId(rootId);
    for (int i = 0; i < assets.size(); i++) {
      DownloadedAsset asset = assets.get(i);
      if (asset.mediaReference().isBlank()) {
        continue;
      }
      int index = i + 1;
      CardType childType = asset.mediaType() == MediaType.VIDEO ? CardType.VIDEO : CardType.PHOTO;
      String marker = asset.livePhoto() || asset.mediaType() == MediaType.VIDEO ? "#live:" : "#photo:";
      insertMediaChild(
          rootId,
          platform,
          childType,
          thumb,
          asset.mediaReference(),
          context.getString(R.string.download_child_photo, index),
          composeChildSourceKey(rootSourceKey, marker, index),
          now);
    }
  }

  private void upsertSingleImageChild(
      long rootId,
      Platform platform,
      String childSourceKey,
      String thumb,
      String reference,
      MediaType mediaType,
      long now) {
    String safeSourceKey = childSourceKey == null ? "" : childSourceKey;
    ResourceEntity child = resourceDao.getByParentIdAndSourceKey(rootId, platform, safeSourceKey);
    int photoNumber = Math.max(1, SourceKey.imageLeafIndex(childSourceKey) + 1);
    CardType childType = mediaType == MediaType.VIDEO ? CardType.VIDEO : CardType.PHOTO;
    if (child == null) {
      child =
          new ResourceEntity(
              platform,
              rootId,
              childType.getIconResId(),
              context.getString(R.string.download_child_photo, photoNumber),
              childType,
              now,
              0,
              true);
      child.sourceKey = safeSourceKey;
    } else {
      child.platform = platform;
      child.createTime = now;
      child.type = childType;
      child.imageResId = childType.getIconResId();
      child.text = context.getString(R.string.download_child_photo, photoNumber);
    }
    child.thumbnailUrl = thumb;
    child.downloadPath = reference;
    if (child.id == 0) {
      resourceDao.insert(child);
    } else {
      resourceDao.update(child);
    }
  }

  private int countExpectedChildren(List<DownloadedAsset> assets) {
    if (assets.isEmpty()) {
      return 0;
    }
    int count = 0;
    for (DownloadedAsset asset : assets) {
      if (!asset.mediaReference().isBlank()) {
        count += 1;
      }
    }
    return Math.max(1, count);
  }

  private void insertMediaChild(
      long rootId,
      Platform platform,
      CardType type,
      String thumb,
      String reference,
      String text,
      String sourceKey,
      long now) {
    if (reference == null || reference.isBlank()) {
      return;
    }
    ResourceEntity child =
        new ResourceEntity(
            platform, rootId, type.getIconResId(), text, type, now, 0, true);
    child.thumbnailUrl = thumb;
    child.downloadPath = reference;
    child.sourceKey = sourceKey;
    resourceDao.insert(child);
  }

  private String composeChildSourceKey(String rootSourceKey, String marker, int number) {
    if (rootSourceKey == null || rootSourceKey.isBlank()) {
      return "";
    }
    return rootSourceKey + marker + number;
  }

  private CardType normalizeRootType(CardType type) {
    return type == CardType.COLLECTION ? CardType.COLLECTION : CardType.ALBUM;
  }

  private Platform resolvePlatform(ResourceItem item, AwemeProfile profile) {
    if (profile != null && profile.platform() != null) {
      return profile.platform();
    }
    if (item != null && item.platform() != null) {
      return item.platform();
    }
    return Platform.DOUYIN;
  }

  private record DownloadedAsset(
      MediaType mediaType, String mediaReference, boolean livePhoto) {}
}
