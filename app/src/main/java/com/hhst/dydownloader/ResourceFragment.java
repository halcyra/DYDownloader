package com.hhst.dydownloader;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.hhst.dydownloader.adapter.ResourceAdapter;
import com.hhst.dydownloader.db.AppDatabase;
import com.hhst.dydownloader.db.ResourceDao;
import com.hhst.dydownloader.db.ResourceEntity;
import com.hhst.dydownloader.douyin.AwemeProfile;
import com.hhst.dydownloader.douyin.DouyinDownloader;
import com.hhst.dydownloader.douyin.MediaType;
import com.hhst.dydownloader.manager.DownloadPermission;
import com.hhst.dydownloader.manager.DownloadQueue;
import com.hhst.dydownloader.manager.DownloadTask;
import com.hhst.dydownloader.manager.SourceKeyUtils;
import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.model.Platform;
import com.hhst.dydownloader.model.ResourceItem;
import com.hhst.dydownloader.share.ResourceProbeRouter;
import com.hhst.dydownloader.share.ShareLinkResolver;
import com.hhst.dydownloader.share.ShareLinkResolver.LinkKind;
import com.hhst.dydownloader.tiktok.TikTokDownloader;
import com.hhst.dydownloader.util.MediaSourceUtils;
import com.hhst.dydownloader.util.StoragePathUtils;
import com.hhst.dydownloader.util.StorageReferenceUtils;
import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

public class ResourceFragment extends Fragment
    implements ResourceAdapter.OnResourceClickListener,
        ResourceAdapter.SelectionState,
        DownloadQueue.Listener {
  private static final String TAG = "ResourceFragment";
  private static final String STATE_SCREEN_KEY = "state_screen_key";
  private static final String STATE_TITLE = "state_title";
  private static final String STATE_REFERRER = "state_referrer";
  private static final String STATE_SHARE_LINK = "state_share_link";
  private static final String STATE_RESOURCE_ID = "state_resource_id";
  private static final String STATE_RESOURCE_SNAPSHOT = "state_resource_snapshot";
  private static final String STATE_MEDIA_FILTER = "state_media_filter";
  private static final String ARG_SCREEN_KEY = "screen_key";
  private static final String ARG_RESOURCE_ID = "resource_id";
  private static final String ARG_RESOURCE_SNAPSHOT = "resource_snapshot";

  private final Set<String> selectedKeys = new HashSet<>();
  private final DownloadPermission downloadPermission = new DownloadPermission(this);
  private final AtomicBoolean destroyed = new AtomicBoolean(false);
  private final Set<String> queuedKeys = new HashSet<>();
  private final Set<String> completedQueueKeys = new HashSet<>();
  private final Set<String> downloadedKeys = new HashSet<>();
  private final Handler mainHandler = new Handler(Looper.getMainLooper());
  private final List<ResourceItem> allResourceList = new ArrayList<>();
  private List<ResourceItem> resourceList = new ArrayList<>();
  private String title, referrer = ResourceActivity.REFERRER_RESOURCE;
  private String authorNickname = "";
  private String authorSecUserId = "";
  private Platform authorPlatform = Platform.DOUYIN;
  private String screenKey;
  private String snapshotToken;
  private ResourceAdapter adapter;
  private MaterialButtonToggleGroup filterGroup;
  private View actionBar, btnToggleSelectAll, btnDownload, loadingProgress, resourceEmptyView;
  private String shareLink;
  private long resourceId = -1L;
  private ExecutorService loadExecutor;
  private final List<CompletableFuture<ProbeResult>> activeProbeFutures = new ArrayList<>();
  private CompletableFuture<?> resolveFuture;
  private volatile DouyinDownloader activeDouyinDownloader;
  private volatile LinkKind resolvedLinkKind = LinkKind.UNKNOWN;
  private int loadGeneration = 0;
  private int mediaStateGeneration = 0;
  private ExecutorService dbExecutor;
  private ResourceDao resourceDao;
  private MediaFilter mediaFilter = MediaFilter.ALL;

  public static ResourceFragment newInstance(String title, String referrer, Long resourceId) {
    return newInstance(title, referrer, resourceId, null);
  }

  public static ResourceFragment newInstance(
      String title, String referrer, Long resourceId, String shareLink) {
    return newInstance(null, title, referrer, resourceId, shareLink);
  }

  public static ResourceFragment newInstance(
      List<ResourceItem> resourceList, String title, String referrer, Long resourceId) {
    return newInstance(resourceList, title, referrer, resourceId, null);
  }

  public static ResourceFragment newInstance(
      List<ResourceItem> resourceList,
      String title,
      String referrer,
      Long resourceId,
      String shareLink) {
    var fragment = new ResourceFragment();
    var args = new Bundle();
    if (resourceList != null && !resourceList.isEmpty()) {
      args.putString(ARG_SCREEN_KEY, ResourceScreenStore.put(resourceList));
    }
    args.putString("title", title);
    args.putString(ResourceActivity.EXTRA_REFERRER, referrer);
    args.putLong(ARG_RESOURCE_ID, resourceId != null ? resourceId : -1L);
    args.putString("share_link", shareLink);
    fragment.setArguments(args);
    return fragment;
  }

  @Override
  public void onCreate(@Nullable Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    if (savedInstanceState != null) {
      screenKey = savedInstanceState.getString(STATE_SCREEN_KEY);
      title = savedInstanceState.getString(STATE_TITLE);
      referrer = savedInstanceState.getString(STATE_REFERRER, ResourceActivity.REFERRER_RESOURCE);
      shareLink = savedInstanceState.getString(STATE_SHARE_LINK);
      resourceId = savedInstanceState.getLong(STATE_RESOURCE_ID, -1L);
      snapshotToken = savedInstanceState.getString(STATE_RESOURCE_SNAPSHOT);
      mediaFilter = MediaFilter.fromName(savedInstanceState.getString(STATE_MEDIA_FILTER));
      resourceList =
          restoreResourceList(screenKey, snapshotToken);
    } else if (getArguments() != null) {
      screenKey = getArguments().getString(ARG_SCREEN_KEY);
      title = getArguments().getString("title");
      referrer =
          getArguments()
              .getString(ResourceActivity.EXTRA_REFERRER, ResourceActivity.REFERRER_RESOURCE);
      shareLink = getArguments().getString("share_link");
      resourceId = getArguments().getLong(ARG_RESOURCE_ID, -1L);
      snapshotToken = getArguments().getString(ARG_RESOURCE_SNAPSHOT);
      resourceList = restoreResourceList(screenKey, snapshotToken);
    }
    if (resourceList == null) {
      resourceList = new ArrayList<>();
    }
    allResourceList.clear();
    allResourceList.addAll(resourceList);
    if (shouldPersistResourceSnapshot()) {
      persistResourceSnapshot();
    }
    loadExecutor =
        Executors.newFixedThreadPool(
            3,
            r -> {
              Thread t = new Thread(r, "dy-load");
              t.setDaemon(true);
              return t;
            });
    dbExecutor =
        Executors.newSingleThreadExecutor(
            r -> {
              Thread t = new Thread(r, "dy-resource-db");
              t.setDaemon(true);
              return t;
            });
  }

  @Override
  public void onSaveInstanceState(@NonNull Bundle outState) {
    super.onSaveInstanceState(outState);
    outState.putString(STATE_SCREEN_KEY, screenKey);
    outState.putString(STATE_TITLE, title);
    outState.putString(STATE_REFERRER, referrer);
    outState.putString(STATE_SHARE_LINK, shareLink);
    outState.putLong(STATE_RESOURCE_ID, resourceId);
    outState.putString(STATE_MEDIA_FILTER, mediaFilter.name());
    String persistedSnapshotToken = persistResourceSnapshot();
    if (!persistedSnapshotToken.isBlank()) {
      outState.putString(STATE_RESOURCE_SNAPSHOT, persistedSnapshotToken);
    }
  }

  @Override
  public void onDestroyView() {
    loadGeneration++;
    mediaStateGeneration++;
    cancelInFlightLoad();
    if (getActivity() instanceof ResourceActivity activity) {
      activity.setPagingActive(false);
    }
    adapter = null;
    filterGroup = null;
    actionBar = null;
    btnToggleSelectAll = null;
    btnDownload = null;
    loadingProgress = null;
    resourceEmptyView = null;
    super.onDestroyView();
  }

  @Override
  public void onDestroy() {
    destroyed.set(true);
    cancelInFlightLoad();
    if (loadExecutor != null) {
      loadExecutor.shutdownNow();
      loadExecutor = null;
    }
    if (dbExecutor != null) {
      dbExecutor.shutdownNow();
      dbExecutor = null;
    }
    ResourceScreenStore.remove(screenKey);
    if (isRemoving() || (getActivity() != null && getActivity().isFinishing())) {
      ResourceScreenSnapshot.delete(getSnapshotDirectory(), snapshotToken);
    }
    super.onDestroy();
  }

  @Override
  public void onStart() {
    super.onStart();
    DownloadQueue.addListener(this);
  }

  @Override
  public void onStop() {
    DownloadQueue.removeListener(this);
    super.onStop();
  }

  @Override
  public void onQueueChanged(List<DownloadTask> tasks) {
    applyQueueState(tasks, false);
  }

  @Override
  public void onResume() {
    super.onResume();
    if (getActivity() instanceof ResourceActivity activity) {
      if (title != null) {
        activity.setResourceTitle(title);
      }
      updateAuthorEntry();
    }
    refreshQueueState(true);
  }

  @Nullable
  @Override
  public View onCreateView(
      @NonNull LayoutInflater inflater,
      @Nullable ViewGroup container,
      @Nullable Bundle savedInstanceState) {
    return inflater.inflate(R.layout.fragment_resource, container, false);
  }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
    super.onViewCreated(view, savedInstanceState);
    resourceDao = AppDatabase.getDatabase(requireContext()).resourceDao();
    var recyclerView = (RecyclerView) view.findViewById(R.id.recyclerView);
    recyclerView.setLayoutManager(new GridLayoutManager(getContext(), 2));
    adapter = new ResourceAdapter(resourceList, this, this, isFromHome());
    recyclerView.setAdapter(adapter);

    actionBar = view.findViewById(R.id.resourceActionBar);
    filterGroup = view.findViewById(R.id.resourceFilterGroup);
    btnToggleSelectAll = view.findViewById(R.id.btnToggleSelectAll);
    btnDownload = view.findViewById(R.id.btnDownload);
    loadingProgress = view.findViewById(R.id.loadingProgress);
    resourceEmptyView = view.findViewById(R.id.resourceEmptyView);

    if (filterGroup != null) {
      filterGroup.addOnButtonCheckedListener(
          (group, checkedId, isChecked) -> {
            if (!isChecked) {
              return;
            }
            MediaFilter nextFilter = MediaFilter.fromButtonId(checkedId);
            if (nextFilter != mediaFilter) {
              mediaFilter = nextFilter;
              applyResourceFilter();
            }
          });
    }

    btnToggleSelectAll.setOnClickListener(v -> toggleSelectAll());
    btnDownload.setOnClickListener(v -> downloadSelection());
    syncFilterButtons();
    applyResourceFilter();
    refreshQueueState(true);

    if (shareLink != null && allResourceList.isEmpty()) {
      startConcurrentLoading(shareLink);
    } else if (resourceId > 0 && allResourceList.isEmpty()) {
      loadFromDatabaseAsync(resourceId);
    } else {
      loadingProgress.setVisibility(View.GONE);
      updateEmptyView();
    }
  }

  private void startConcurrentLoading(String text) {
    loadingProgress.setVisibility(View.VISIBLE);
    updateEmptyView();
    ExecutorService exec = loadExecutor;
    if (exec == null) {
      loadingProgress.setVisibility(View.GONE);
      return;
    }

    cancelInFlightLoad();

    final int generation = ++loadGeneration;
    ResourceProbeRouter.Plan probePlan = ResourceProbeRouter.plan(text);
    if (!probePlan.supported()) {
      showUnsupportedLink(generation);
      return;
    }
    String cookie = AppPrefs.getCookie(requireContext(), probePlan.platform());
    if (probePlan.platform() == Platform.DOUYIN && probePlan.probeKinds().size() > 1) {
      DouyinDownloader downloader = new DouyinDownloader(cookie);
      activeDouyinDownloader = downloader;
      resolveFuture =
          CompletableFuture.runAsync(
              () -> {
                if (destroyed.get() || generation != loadGeneration) {
                  return;
                }
                String resolvedUrl = "";
                try {
                  resolvedUrl = downloader.resolveShareUrl(text);
                } catch (Exception ignored) {
                }
                if (destroyed.get() || generation != loadGeneration) {
                  return;
                }
                ResourceProbeRouter.Plan refined =
                    resolvedUrl.isBlank()
                        ? ResourceProbeRouter.Plan.unsupported()
                        : ResourceProbeRouter.plan(resolvedUrl);
                ResourceProbeRouter.Plan effectivePlan =
                    refined.supported() && refined.probeKinds().size() == 1 ? refined : probePlan;
                String effectiveText =
                    refined.supported() && refined.probeKinds().size() == 1 ? resolvedUrl : text;
                runProbePlan(effectiveText, effectivePlan, cookie, downloader, exec, generation);
              },
              exec);
      return;
    }
    DouyinDownloader douyinDownloader =
        probePlan.platform() == Platform.DOUYIN ? new DouyinDownloader(cookie) : null;
    activeDouyinDownloader = douyinDownloader;
    runProbePlan(text, probePlan, cookie, douyinDownloader, exec, generation);
  }

  private void runProbePlan(
      String text,
      ResourceProbeRouter.Plan probePlan,
      String cookie,
      DouyinDownloader douyinDownloader,
      ExecutorService exec,
      int generation) {
    resolvedLinkKind = probePlan.kind();
    AtomicBoolean streamedAccount = new AtomicBoolean(false);
    List<CompletableFuture<ProbeResult>> probeFutures =
        createProbeFutures(
            text, probePlan, cookie, douyinDownloader, exec, generation, streamedAccount);
    synchronized (activeProbeFutures) {
      activeProbeFutures.clear();
      activeProbeFutures.addAll(probeFutures);
    }
    AtomicBoolean resolved = new AtomicBoolean(false);
    AtomicInteger completed = new AtomicInteger(0);

    for (CompletableFuture<ProbeResult> probeFuture : probeFutures) {
      probeFuture.whenComplete(
          (result, throwable) -> {
            if (generation != loadGeneration || destroyed.get()) {
              return;
            }
            if (throwable != null) {
              Log.d(TAG, "Probe execution failed", throwable);
            }

            if (result != null && !result.profiles().isEmpty()) {
              if (resolved.compareAndSet(false, true)) {
                cancelOtherProbes(probeFutures, probeFuture);
                boolean incomplete =
                    douyinDownloader != null && douyinDownloader.hasIncompletePagination();
                activeDouyinDownloader = null;
                applyLoadedProfiles(
                    result.profiles(), result.rootType(), generation, incomplete);
              }
              return;
            }

            if (completed.incrementAndGet() != probeFutures.size() || resolved.get()) {
              return;
            }

            boolean incomplete =
                douyinDownloader != null && douyinDownloader.hasIncompletePagination();
            activeDouyinDownloader = null;
            if (streamedAccount.get()) {
              mainHandler.post(
                  () -> {
                    if (destroyed.get() || generation != loadGeneration || !isAdded()) {
                      return;
                    }
                    clearCompletedProbes();
                    if (loadingProgress != null) {
                      loadingProgress.setVisibility(View.GONE);
                    }
                    if (getActivity() instanceof ResourceActivity activity) {
                      activity.setPagingActive(false);
                    }
                    if (incomplete && getContext() != null) {
                      Toast.makeText(
                              getContext(),
                              R.string.resource_partial_load_warning,
                              Toast.LENGTH_LONG)
                          .show();
                    }
                  });
              return;
            }

            AggregatedProfiles aggregated = mergeProbeResults(probeFutures);
            if (aggregated.profiles().isEmpty()) {
              if (aggregated.failed()) {
                showShareLinkLoadFailed(
                    generation, probePlan.platform(), probePlan.kind(), aggregated.error());
              } else {
                showNoWorksFound(generation);
              }
              return;
            }

            if (resolved.compareAndSet(false, true)) {
              applyLoadedProfiles(
                  aggregated.profiles(), aggregated.rootType(), generation, incomplete);
            }
          });
    }
  }

  private List<CompletableFuture<ProbeResult>> createProbeFutures(
      String text,
      ResourceProbeRouter.Plan probePlan,
      String cookie,
      DouyinDownloader douyinDownloader,
      ExecutorService exec,
      int generation,
      AtomicBoolean streamedAccount) {
    if (probePlan.platform() == Platform.TIKTOK) {
      TikTokDownloader downloader = new TikTokDownloader(cookie);
      return submitProbeFutures(
          probePlan.probeKinds(), exec, kind -> probe(kind, text, downloader));
    }
    DouyinDownloader downloader =
        douyinDownloader != null ? douyinDownloader : new DouyinDownloader(cookie);
    boolean allowStreaming = probePlan.probeKinds().size() == 1;
    return submitProbeFutures(
        probePlan.probeKinds(),
        exec,
        kind -> probe(kind, text, cookie, downloader, allowStreaming, generation, streamedAccount));
  }

  private void cancelInFlightLoad() {
    if (resolveFuture != null) {
      resolveFuture.cancel(true);
      resolveFuture = null;
    }
    List<CompletableFuture<ProbeResult>> snapshot;
    synchronized (activeProbeFutures) {
      snapshot = new ArrayList<>(activeProbeFutures);
      activeProbeFutures.clear();
    }
    for (CompletableFuture<ProbeResult> future : snapshot) {
      future.cancel(true);
    }
    DouyinDownloader downloader = activeDouyinDownloader;
    activeDouyinDownloader = null;
    if (downloader != null) {
      downloader.cancel();
    }
  }

  private void clearCompletedProbes() {
    resolveFuture = null;
    synchronized (activeProbeFutures) {
      activeProbeFutures.clear();
    }
  }

  private List<CompletableFuture<ProbeResult>> submitProbeFutures(
      List<LinkKind> probeKinds, ExecutorService exec, ProbeTask probeTask) {
    return probeKinds.stream()
        .map(kind -> CompletableFuture.supplyAsync(() -> probeTask.run(kind), exec))
        .collect(Collectors.toList());
  }

  private ProbeResult probe(
      LinkKind kind,
      String text,
      String cookie,
      DouyinDownloader downloader,
      boolean allowStreaming,
      int generation,
      AtomicBoolean streamedAccount) {
    return switch (kind) {
      case ACCOUNT ->
          probeCollection(
              text,
              "Account probe failed for ",
              share ->
                  downloader.collectAccountWorksInfo(
                      share,
                      cookie,
                      allowStreaming
                          ? pageProfiles -> {
                            streamedAccount.set(true);
                            appendLoadedProfilesPage(pageProfiles, CardType.COLLECTION, generation);
                          }
                          : null));
      case MIX -> probeCollection(text, "Mix probe failed for ", downloader::collectMixWorksInfo);
      case WORK, UNKNOWN ->
          probeWork(text, "Single work probe failed for ", downloader::collectWorkInfo);
    };
  }

  private ProbeResult probe(LinkKind kind, String text, TikTokDownloader downloader) {
    return switch (kind) {
      case ACCOUNT ->
          probeCollection(text, "TikTok account probe failed for ", downloader::collectAccountWorksInfo);
      case MIX ->
          probeCollection(text, "TikTok mix probe failed for ", downloader::collectMixWorksInfo);
      case WORK, UNKNOWN ->
          probeWork(text, "TikTok single work probe failed for ", downloader::collectWorkInfo);
    };
  }

  private ProbeResult probeCollection(String text, String failurePrefix, ProfileListProbe probe) {
    try {
      List<AwemeProfile> result = probe.load(text);
      return new ProbeResult(deduplicateProfiles(result), CardType.COLLECTION, false, null);
    } catch (Exception e) {
      Log.d(TAG, failurePrefix + text, e);
      return ProbeResult.failed(CardType.COLLECTION, e);
    }
  }

  private ProbeResult probeWork(String text, String failurePrefix, ProfileProbe probe) {
    try {
      AwemeProfile result = probe.load(text);
      return new ProbeResult(List.of(result), CardType.ALBUM, false, null);
    } catch (Exception e) {
      Log.d(TAG, failurePrefix + text, e);
      return ProbeResult.failed(CardType.ALBUM, e);
    }
  }

  private void cancelOtherProbes(
      List<CompletableFuture<ProbeResult>> probeFutures,
      CompletableFuture<ProbeResult> winnerFuture) {
    for (CompletableFuture<ProbeResult> future : probeFutures) {
      if (future != winnerFuture) {
        future.cancel(true);
      }
    }
  }

  private AggregatedProfiles mergeProbeResults(List<CompletableFuture<ProbeResult>> probeFutures) {
    List<AwemeProfile> merged = new ArrayList<>();
    CardType rootType = CardType.ALBUM;
    Set<String> seenIds = new HashSet<>();
    boolean failed = false;
    Throwable bestError = null;
    for (CompletableFuture<ProbeResult> future : probeFutures) {
      ProbeResult result;
      try {
        result = future.getNow(null);
      } catch (RuntimeException e) {
        failed = true;
        if (bestError == null) {
          bestError = e.getCause() != null ? e.getCause() : e;
        }
        continue;
      }
      if (result == null) {
        failed = true;
        continue;
      }
      failed |= result.failed();
      if (result.error() != null) {
        if (bestError == null || result.error() instanceof DouyinDownloader.FilterException) {
          bestError = result.error();
        }
      }
      if (result.profiles().isEmpty()) {
        continue;
      }
      if (result.rootType() == CardType.COLLECTION) {
        rootType = CardType.COLLECTION;
      }
      for (AwemeProfile profile : result.profiles()) {
        String profileKey =
            profile == null ? "" : profile.platform().name() + ":" + profile.awemeId();
        if (profile != null && seenIds.add(profileKey)) {
          merged.add(profile);
        }
      }
    }
    return new AggregatedProfiles(merged, rootType, failed, bestError);
  }

  private List<AwemeProfile> deduplicateProfiles(List<AwemeProfile> profiles) {
    if (profiles == null || profiles.isEmpty()) {
      return List.of();
    }
    List<AwemeProfile> deduplicated = new ArrayList<>(profiles.size());
    Set<String> seenIds = new HashSet<>();
    for (AwemeProfile profile : profiles) {
      if (profile == null) {
        continue;
      }
      String profileKey = profile.platform().name() + ":" + profile.awemeId();
      if (seenIds.add(profileKey)) {
        deduplicated.add(profile);
      }
    }
    return deduplicated;
  }

  private void appendLoadedProfilesPage(
      List<AwemeProfile> pageProfiles, CardType rootType, int generation) {
    if (pageProfiles == null || pageProfiles.isEmpty()) {
      return;
    }
    String fallbackTitle = title != null ? title.trim() : "";
    String resultTitle = resolveAccountTitle(pageProfiles, fallbackTitle);
    String downloadGroupDir =
        StoragePathUtils.joinSegments(resolveAccountTitle(pageProfiles, resultTitle));
    List<ResourceItem> pageItems = buildResourceItems(pageProfiles, rootType, downloadGroupDir);
    if (pageItems.isEmpty()) {
      return;
    }
    mainHandler.post(
        () -> {
          if (destroyed.get() || generation != loadGeneration || !isAdded() || getView() == null) {
            return;
          }
          loadingProgress.setVisibility(View.GONE);
          if ((title == null || title.isBlank()) && !resultTitle.isBlank()) {
            title = resultTitle;
          }
          Set<String> existingKeys = new HashSet<>(allResourceList.size());
          for (ResourceItem existing : allResourceList) {
            if (existing != null) {
              existingKeys.add(existing.key());
            }
          }
          for (ResourceItem item : pageItems) {
            if (item != null && existingKeys.add(item.key())) {
              allResourceList.add(item);
            }
          }
          screenKey = ResourceScreenStore.replace(screenKey, allResourceList);
          Bundle args = getArguments();
          if (args != null) {
            args.putString(ARG_SCREEN_KEY, screenKey);
            if (!resultTitle.isBlank()) {
              args.putString("title", title);
            }
          }
          if (getActivity() instanceof ResourceActivity activity) {
            if (title != null && !title.isBlank()) {
              activity.setResourceTitle(title);
            }
            activity.setPagingActive(true);
            syncCommonAuthorFromItems(allResourceList);
            updateAuthorEntry();
          }
          applyResourceFilter();
        });
  }

  private List<ResourceItem> buildResourceItems(
      List<AwemeProfile> profiles, CardType rootType, String downloadGroupDir) {
    List<ResourceItem> items = new ArrayList<>(profiles.size());
    for (AwemeProfile profile : profiles) {
      String desc = profile.desc();
      if (desc == null || desc.isEmpty()) {
        desc = profile.awemeId();
      }
      List<ResourceItem> children = createChildItems(profile, desc, downloadGroupDir);
      boolean isLeaf = children.isEmpty();
      items.add(
          new ResourceItem(
              profile.platform(),
              null,
              -1L,
              rootType.getIconResId(),
              desc,
              profile.authorNickname(),
              rootType,
              profile.createTime() * 1000L,
              Math.max(1, children.size()),
              isLeaf,
              profile.thumbnailUrl(),
              isLeaf ? null : children,
              profile.awemeId(),
              profile.downloadUrls(),
              profile.mediaType() == MediaType.IMAGE,
              "",
              downloadGroupDir,
              profile.authorSecUserId()));
    }
    return items;
  }

  private void applyLoadedProfiles(
      List<AwemeProfile> allProfiles, CardType rootType, int generation, boolean incomplete) {
    if (allProfiles == null || allProfiles.isEmpty()) {
      showNoWorksFound(generation);
      return;
    }

    String resultTitle = resolveLoadedTitle(allProfiles);
    String downloadGroupDir = resolveDownloadGroupDir(allProfiles, resultTitle);
    List<ResourceItem> items = buildResourceItems(allProfiles, rootType, downloadGroupDir);

    List<ResourceItem> displayItems = items;
    if (items.size() == 1
        && !items.get(0).isLeaf()
        && items.get(0).children() != null
        && !items.get(0).children().isEmpty()
        && resolveShareLinkKind() != LinkKind.ACCOUNT) {
      displayItems = items.get(0).children();
    }

    final String finalTitle = resultTitle;
    final List<ResourceItem> finalItems = displayItems;
    mainHandler.post(
        () -> {
          if (destroyed.get() || generation != loadGeneration || !isAdded() || getView() == null) {
            return;
          }
          clearCompletedProbes();
          loadingProgress.setVisibility(View.GONE);
          title = finalTitle;

          Set<String> existingKeys = new HashSet<>(allResourceList.size());
          for (ResourceItem existing : allResourceList) {
            if (existing != null) {
              existingKeys.add(existing.key());
            }
          }
          if (allResourceList.isEmpty() || resolveShareLinkKind() != LinkKind.ACCOUNT) {
            selectedKeys.clear();
            allResourceList.clear();
            allResourceList.addAll(finalItems);
          } else {
            for (ResourceItem item : finalItems) {
              if (item != null && existingKeys.add(item.key())) {
                allResourceList.add(item);
              }
            }
          }
          screenKey = ResourceScreenStore.replace(screenKey, allResourceList);

          Bundle args = getArguments();
          if (args != null) {
            args.putString(ARG_SCREEN_KEY, screenKey);
            args.putString("title", title);
          }

          if (getActivity() instanceof ResourceActivity activity) {
            activity.setResourceTitle(title);
            activity.setPagingActive(false);
            syncCommonAuthorFromItems(allResourceList);
            updateAuthorEntry();
          }
          applyResourceFilter();
          if (incomplete && getContext() != null) {
            Toast.makeText(
                    getContext(), R.string.resource_partial_load_warning, Toast.LENGTH_LONG)
                .show();
          }
        });
  }

  private String resolveLoadedTitle(List<AwemeProfile> allProfiles) {
    if (allProfiles == null || allProfiles.isEmpty()) {
      return getString(R.string.resource_collected_resources);
    }
    if (allProfiles.size() == 1) {
      String desc = allProfiles.get(0).desc();
      return desc != null && !desc.isEmpty() ? desc : getString(R.string.resource_work_detail);
    }
    if (resolveShareLinkKind() == LinkKind.MIX) {
      String collectionTitle = resolveCollectionTitle(allProfiles);
      if (!collectionTitle.isBlank()) {
        return collectionTitle;
      }
    }
    String commonNickname = resolveAccountTitle(allProfiles, "");
    return commonNickname.isBlank()
        ? getString(R.string.resource_collected_resources)
        : commonNickname;
  }

  private LinkKind resolveShareLinkKind() {
    if (resolvedLinkKind != LinkKind.UNKNOWN) {
      return resolvedLinkKind;
    }
    return ShareLinkResolver.resolve(shareLink).kind();
  }

  private String resolveCollectionTitle(List<AwemeProfile> allProfiles) {
    return resolveCollectionTitle(allProfiles, "");
  }

  private String resolveCollectionTitle(List<AwemeProfile> allProfiles, String fallbackTitle) {
    if (allProfiles != null) {
      for (AwemeProfile profile : allProfiles) {
        if (profile != null
            && profile.collectionTitle() != null
            && !profile.collectionTitle().isBlank()) {
          return profile.collectionTitle().trim();
        }
      }
    }
    return fallbackTitle == null ? "" : fallbackTitle.trim();
  }

  private String resolveDownloadGroupDir(List<AwemeProfile> allProfiles, String fallbackTitle) {
    return switch (resolveShareLinkKind()) {
      case MIX -> StoragePathUtils.joinSegments(resolveCollectionTitle(allProfiles, fallbackTitle));
      case ACCOUNT ->
          StoragePathUtils.joinSegments(resolveAccountTitle(allProfiles, fallbackTitle));
      case WORK, UNKNOWN ->
          StoragePathUtils.joinSegments(resolveWorkStorageTitle(allProfiles, fallbackTitle));
    };
  }

  private String resolveAccountTitle(List<AwemeProfile> allProfiles, String fallbackTitle) {
    String commonNickname = resolveCommonAuthorNickname(allProfiles);
    if (!commonNickname.isBlank()) {
      return commonNickname;
    }
    return fallbackTitle == null ? "" : fallbackTitle.trim();
  }

  private String resolveCommonAuthorNickname(List<AwemeProfile> allProfiles) {
    if (allProfiles == null || allProfiles.isEmpty()) {
      return "";
    }
    String commonNickname = allProfiles.get(0).authorNickname();
    if (commonNickname == null || commonNickname.isBlank()) {
      return "";
    }
    for (AwemeProfile profile : allProfiles) {
      if (profile == null || !java.util.Objects.equals(profile.authorNickname(), commonNickname)) {
        return "";
      }
    }
    return commonNickname.trim();
  }

  private String resolveWorkStorageTitle(List<AwemeProfile> allProfiles, String fallbackTitle) {
    if (allProfiles != null && allProfiles.size() == 1) {
      AwemeProfile profile = allProfiles.get(0);
      if (profile != null) {
        String desc = profile.desc();
        if (desc != null && !desc.isBlank()) {
          return desc.trim();
        }
        String awemeId = profile.awemeId();
        if (awemeId != null && !awemeId.isBlank()) {
          return awemeId.trim();
        }
      }
    }
    return fallbackTitle == null ? "" : fallbackTitle.trim();
  }

  private void applyResourceFilter() {
    resourceList.clear();
    for (ResourceItem item : allResourceList) {
      if (matchesCurrentFilter(item)) {
        resourceList.add(item);
      }
    }
    if (adapter != null) {
      adapter.submitList(resourceList);
      adapter.refreshSelectionState();
    }
    refreshDownloadedKeysAsync();
    updateActionButtons();
    syncFilterButtons();
    updateEmptyView();
  }

  private void updateEmptyView() {
    if (resourceEmptyView == null) {
      return;
    }
    boolean isLoading =
        loadingProgress != null && loadingProgress.getVisibility() == View.VISIBLE;
    resourceEmptyView.setVisibility(
        !isLoading && resourceList.isEmpty() ? View.VISIBLE : View.GONE);
  }

  private boolean matchesCurrentFilter(ResourceItem item) {
    if (mediaFilter == MediaFilter.ALL) {
      return true;
    }
    if (item == null) {
      return false;
    }
    return (mediaFilter == MediaFilter.IMAGES) == item.imagePost();
  }

  private void syncFilterButtons() {
    if (filterGroup == null) {
      return;
    }
    int targetButtonId = mediaFilter.buttonId;
    if (filterGroup.getCheckedButtonId() != targetButtonId) {
      filterGroup.check(targetButtonId);
    }
  }

  private void showLoadFailed(int generation, String message) {
    mainHandler.post(
        () -> {
          if (destroyed.get() || generation != loadGeneration || !isAdded() || getView() == null) {
            return;
          }
          clearCompletedProbes();
          loadingProgress.setVisibility(View.GONE);
          updateEmptyView();
          String safeMessage =
              message == null || message.isBlank()
                  ? getString(R.string.resource_no_works_found)
                  : message;
          Toast.makeText(
                  getContext(),
                  getString(R.string.resource_load_failed, safeMessage),
                  Toast.LENGTH_LONG)
              .show();
        });
  }

  private void showUnsupportedLink(int generation) {
    mainHandler.post(
        () -> {
          if (destroyed.get() || generation != loadGeneration || !isAdded() || getView() == null) {
            return;
          }
          clearCompletedProbes();
          loadingProgress.setVisibility(View.GONE);
          updateEmptyView();
          Toast.makeText(getContext(), R.string.invalid_supported_link, Toast.LENGTH_SHORT).show();
        });
  }

  private void showNoWorksFound(int generation) {
    mainHandler.post(
        () -> {
          if (destroyed.get() || generation != loadGeneration || !isAdded() || getView() == null) {
            return;
          }
          clearCompletedProbes();
          loadingProgress.setVisibility(View.GONE);
          updateEmptyView();
          Toast.makeText(getContext(), R.string.resource_no_works_found, Toast.LENGTH_SHORT).show();
        });
  }

  private void showShareLinkLoadFailed(
      int generation, Platform platform, LinkKind kind, Throwable error) {
    if (platform == null) {
      showUnsupportedLink(generation);
      return;
    }
    mainHandler.post(
        () -> {
          if (destroyed.get() || generation != loadGeneration || !isAdded() || getView() == null) {
            return;
          }
          clearCompletedProbes();
          loadingProgress.setVisibility(View.GONE);
          updateEmptyView();
          String platformName =
              getString(
                  platform == Platform.TIKTOK
                      ? R.string.cookies_platform_tiktok
                      : R.string.cookies_platform_douyin);
          String message;
          if (error instanceof DouyinDownloader.FilterException filterEx
              && !filterEx.getFilterReason().isBlank()) {
            message =
                getString(
                    R.string.resource_load_filtered_hint,
                    platformName,
                    filterEx.getFilterReason());
          } else if (kind == LinkKind.ACCOUNT
              && !AppPrefs.hasAuthenticatedCookie(requireContext(), platform)) {
            message = getString(R.string.resource_login_required_hint, platformName);
          } else {
            boolean hasCookie = AppPrefs.hasConfiguredCookie(requireContext(), platform);
            message =
                getString(
                    hasCookie
                        ? R.string.resource_update_cookies_hint
                        : R.string.resource_set_cookies_hint,
                    platformName);
          }
          new MaterialAlertDialogBuilder(requireContext())
              .setTitle(R.string.resource_load_failed_title)
              .setMessage(message)
              .setPositiveButton(
                  R.string.resource_open_cookies,
                  (dialog, which) ->
                      startActivity(new Intent(requireContext(), CookiesActivity.class)))
              .setNegativeButton(R.string.dialog_cancel, null)
              .show();
        });
  }

  private void loadFromDatabaseAsync(long targetResourceId) {
    ExecutorService exec = dbExecutor;
    if (resourceDao == null || exec == null) {
      loadingProgress.setVisibility(View.GONE);
      return;
    }

    loadingProgress.setVisibility(View.VISIBLE);
    updateEmptyView();
    final int generation = ++loadGeneration;
    exec.execute(
        () -> {
          try {
            ResourceEntity target = resourceDao.getById(targetResourceId);
            if (target == null) {
              showLoadFailed(generation, getString(R.string.contents_nonexistent));
              return;
            }

            List<ResourceItem> items;
            if (target.isLeaf) {
              items = List.of(target.toResourceItem());
            } else {
              items =
                  resourceDao.getByParentId(target.id).stream()
                      .map(ResourceEntity::toResourceItem)
                      .sorted(
                          Comparator.comparingInt(this::childDisplayPriority)
                              .thenComparingInt(this::childSequenceOrder)
                              .thenComparing(
                                  Comparator.comparingLong(ResourceItem::createTime).reversed()))
                      .collect(Collectors.toList());
              if (items.isEmpty()) {
                items = List.of(target.toResourceItem());
              }
            }

            List<ResourceItem> finalItems = items;
            mainHandler.post(
                () -> {
                  if (destroyed.get()
                      || generation != loadGeneration
                      || !isAdded()
                      || getView() == null) {
                    return;
                  }
                  loadingProgress.setVisibility(View.GONE);
                  allResourceList.clear();
                  allResourceList.addAll(finalItems);
                  if (target.type != CardType.COLLECTION
                      && target.authorSecUserId != null
                      && !target.authorSecUserId.isBlank()) {
                    authorPlatform = target.platform;
                    authorNickname = target.authorNickname;
                    authorSecUserId = target.authorSecUserId.trim();
                  } else {
                    syncCommonAuthorFromItems(allResourceList);
                  }
                  updateAuthorEntry();
                  screenKey = ResourceScreenStore.replace(screenKey, allResourceList);
                  Bundle args = getArguments();
                  if (args != null) {
                    args.putString(ARG_SCREEN_KEY, screenKey);
                  }
                  applyResourceFilter();
                });
          } catch (Exception e) {
            Log.e(TAG, "Failed loading from database", e);
            showLoadFailed(generation, e.getMessage());
          }
        });
  }

  @Override
  public void onResourceClick(ResourceItem item) {
    if (!(getActivity() instanceof ResourceActivity)) {
      return;
    }
    if (item == null) {
      return;
    }
    if (item.children() != null && !item.children().isEmpty()) {
      if (item.type() != CardType.COLLECTION
          && item.children().size() == 1
          && PreviewActivity.canPreview(item.children().get(0))) {
        PreviewActivity.launch(requireContext(), item.children().get(0), item.children());
        return;
      }
      ((ResourceActivity) getActivity())
          .navigateToChildFragment(item.children(), item.text(), referrer, item.id());
      return;
    }
    if (!item.isLeaf()
        && item.imagePost()
        && item.downloadUrls() != null
        && !item.downloadUrls().isEmpty()) {
      List<ResourceItem> reconstructedChildren = createPhotoItems(item);
      if (reconstructedChildren.size() == 1
          && PreviewActivity.canPreview(reconstructedChildren.get(0))) {
        PreviewActivity.launch(
            requireContext(), reconstructedChildren.get(0), reconstructedChildren);
        return;
      }
      if (!reconstructedChildren.isEmpty()) {
        ((ResourceActivity) getActivity())
            .navigateToChildFragment(reconstructedChildren, item.text(), referrer, item.id());
        return;
      }
    }
    if (PreviewActivity.canPreview(item)) {
      PreviewActivity.launch(requireContext(), item, resourceList);
      return;
    }
    if (item.id() != null && !item.isLeaf()) {
      ((ResourceActivity) getActivity()).navigateTo(item);
      return;
    }
    if (!item.isLeaf()) {
      Toast.makeText(getContext(), R.string.resource_download_to_view, Toast.LENGTH_SHORT).show();
    }
  }

  private void syncCommonAuthorFromItems(List<ResourceItem> items) {
    authorSecUserId = "";
    authorNickname = "";
    authorPlatform = Platform.DOUYIN;
    if (items == null || items.isEmpty()) {
      return;
    }
    String commonSec = null;
    String commonName = "";
    Platform commonPlatform = null;
    for (ResourceItem item : items) {
      if (item == null || item.authorSecUserId() == null || item.authorSecUserId().isBlank()) {
        continue;
      }
      String sec = item.authorSecUserId().trim();
      if (commonSec == null) {
        commonSec = sec;
        commonName = item.authorNickname();
        commonPlatform = item.platform();
      } else if (!Objects.equals(commonSec, sec) || commonPlatform != item.platform()) {
        return;
      }
    }
    if (commonSec != null) {
      authorSecUserId = commonSec;
      authorNickname = commonName;
      authorPlatform = commonPlatform == null ? Platform.DOUYIN : commonPlatform;
    }
  }

  private void updateAuthorEntry() {
    if (!(getActivity() instanceof ResourceActivity activity)) {
      return;
    }
    if (shareLink != null && !shareLink.isBlank() && resolveShareLinkKind() == LinkKind.ACCOUNT) {
      activity.setAuthorEntry(null, null, null);
      return;
    }
    if (authorSecUserId.isBlank()) {
      syncCommonAuthorFromItems(allResourceList);
    }
    activity.setAuthorEntry(authorPlatform, authorNickname, authorSecUserId);
  }

  private List<ResourceItem> createChildItems(
      AwemeProfile profile, String parentTitle, String storageDir) {
    if (profile.mediaType() == MediaType.IMAGE) {
      return createPhotoItems(profile, parentTitle, storageDir);
    }
    return createVideoItems(profile, parentTitle, storageDir);
  }

  private ResourceItem createMediaItem(
      AwemeProfile profile,
      String title,
      CardType type,
      String thumbnailUrl,
      String sourceKey,
      List<String> downloadUrls,
      String storageDir) {
    return new ResourceItem(
        profile.platform(),
        null,
        -1L,
        type.getIconResId(),
        title,
        profile.authorNickname(),
        type,
        profile.createTime() * 1000L,
        0,
        true,
        thumbnailUrl,
        null,
        sourceKey,
        downloadUrls,
        type == CardType.PHOTO,
        "",
        storageDir,
        profile.authorSecUserId());
  }

  private List<ResourceItem> createVideoItems(
      AwemeProfile profile, String parentTitle, String storageDir) {
    if (profile.downloadUrls().isEmpty()) {
      return List.of();
    }
    List<ResourceItem> items = new ArrayList<>(2);
    items.add(
        createMediaItem(
            profile,
            parentTitle,
            CardType.VIDEO,
            profile.thumbnailUrl(),
            profile.awemeId() + "#video",
            profile.downloadUrls(),
            storageDir));
    if (profile.thumbnailUrl() != null && !profile.thumbnailUrl().isBlank()) {
      items.add(
          createMediaItem(
              profile,
              getString(R.string.resource_video_cover_label, parentTitle),
              CardType.PHOTO,
              profile.thumbnailUrl(),
              profile.awemeId() + "#cover",
              List.of(profile.thumbnailUrl()),
              storageDir));
    }
    return items;
  }

  private List<ResourceItem> createPhotoItems(
      AwemeProfile profile, String parentTitle, String storageDir) {
    List<ResourceItem> photoItems = new ArrayList<>();
    int total = Math.max(profile.thumbnailUrls().size(), profile.downloadUrls().size());
    for (int i = 0; i < total; i++) {
      String thumbnailUrl =
          i < profile.thumbnailUrls().size() ? profile.thumbnailUrls().get(i) : "";
      MediaType mediaType = profile.mediaTypeAt(i);
      String photoDesc = getString(R.string.resource_photo_label, parentTitle, i + 1);
      String photoSourceKey = profile.awemeId() + "#photo:" + (i + 1);
      String liveSourceKey = profile.awemeId() + "#live:" + (i + 1);

      List<String> downloadUrls = List.of();
      if (i < profile.downloadUrls().size()) {
        String url = profile.downloadUrls().get(i);
        if (url != null && !url.isBlank()) {
          downloadUrls = List.of(url);
        }
      }
      if (downloadUrls.isEmpty() && thumbnailUrl != null && !thumbnailUrl.isBlank()) {
        downloadUrls = List.of(thumbnailUrl);
      }

      boolean livePhoto = mediaType == MediaType.VIDEO;
      photoItems.add(
          createMediaItem(
              profile,
              photoDesc,
              CardType.PHOTO,
              thumbnailUrl,
              livePhoto ? liveSourceKey : photoSourceKey,
              downloadUrls,
              storageDir));
    }
    return photoItems;
  }

  private List<ResourceItem> createPhotoItems(ResourceItem parentItem) {
    if (parentItem == null
        || parentItem.type() == CardType.PHOTO
        || parentItem.downloadUrls() == null
        || parentItem.downloadUrls().isEmpty()) {
      return List.of();
    }
    List<ResourceItem> photoItems = new ArrayList<>();
    List<String> urls = parentItem.downloadUrls();
    String storageDir = parentItem.storageDir();
    for (int i = 0; i < urls.size(); i++) {
      String photoUrl = urls.get(i);
      String photoDesc = getString(R.string.resource_photo_label, parentItem.text(), i + 1);
      boolean livePhoto = MediaSourceUtils.isLikelyVideoSource(photoUrl);
      String photoSourceKey = parentItem.sourceKey() + "#photo:" + (i + 1);
      String liveSourceKey = parentItem.sourceKey() + "#live:" + (i + 1);
      String thumbnail = parentItem.thumbnailUrl();

      photoItems.add(
          new ResourceItem(
              parentItem.platform(),
              null,
              -1L,
              CardType.PHOTO.getIconResId(),
              photoDesc,
              parentItem.authorNickname(),
              CardType.PHOTO,
              parentItem.createTime(),
              0,
              true,
              livePhoto ? thumbnail : photoUrl,
              null,
              livePhoto ? liveSourceKey : photoSourceKey,
              java.util.List.of(photoUrl),
              true,
              "",
              storageDir,
              parentItem.authorSecUserId()));
    }
    return photoItems;
  }

  @Override
  public void onResourceSelectToggle(ResourceItem item, int position) {
    if (isFromHome() || item == null || isQueued(item)) return;
    if (!selectedKeys.remove(item.key())) selectedKeys.add(item.key());
    if (adapter != null) adapter.notifyItemChanged(position);
    updateActionButtons();
  }

  @Override
  public boolean isSelected(ResourceItem item) {
    return item != null && selectedKeys.contains(item.key());
  }

  @Override
  public boolean isQueued(ResourceItem item) {
    return item != null && queuedKeys.contains(item.key());
  }

  @Override
  public boolean isDownloaded(ResourceItem item) {
    return item != null && downloadedKeys.contains(item.key());
  }

  private void toggleSelectAll() {
    var selectableCount = getSelectableCount();
    boolean shouldSelectAll = getVisibleSelectedCount() < selectableCount;

    if (shouldSelectAll) {
      resourceList.forEach(
          item -> {
            if (item != null && !isQueued(item)) {
              selectedKeys.add(item.key());
            }
          });
    } else {
      resourceList.forEach(item -> selectedKeys.remove(item.key()));
    }
    if (adapter != null) adapter.refreshSelectionState();
    updateActionButtons();
  }

  private void downloadSelection() {
    if (isFromHome() || selectedKeys.isEmpty()) return;
    List<ResourceItem> selectedItems = new ArrayList<>();
    int downloadedCount = 0;
    for (ResourceItem item : resourceList) {
      if (item == null || !selectedKeys.contains(item.key())) {
        continue;
      }
      if (isQueued(item)) {
        continue;
      }
      if (isDownloaded(item) || completedQueueKeys.contains(item.key())) downloadedCount++;
      selectedItems.add(prepareItemForDownload(item));
    }
    if (selectedItems.isEmpty()) return;
    if (downloadedCount > 0) {
      new MaterialAlertDialogBuilder(requireContext())
          .setTitle(R.string.resource_download_again_title)
          .setMessage(
              getResources()
                  .getQuantityString(
                      R.plurals.resource_download_again_message,
                      downloadedCount,
                      downloadedCount))
          .setPositiveButton(
              R.string.resource_download_again_confirm,
              (dialog, which) -> enqueueSelection(selectedItems))
          .setNegativeButton(R.string.dialog_cancel, null)
          .show();
      return;
    }
    enqueueSelection(selectedItems);
  }

  private void enqueueSelection(List<ResourceItem> selectedItems) {
    downloadPermission.runWhenGranted(() -> addSelectionToQueue(selectedItems));
  }

  private void addSelectionToQueue(List<ResourceItem> selectedItems) {
    int added = DownloadQueue.addAll(selectedItems);
    selectedKeys.clear();
    refreshQueueState(true);
    if (added == 0) {
      Toast.makeText(getContext(), R.string.resource_already_in_downloads, Toast.LENGTH_SHORT)
          .show();
    }
  }

  private void refreshQueueState(boolean forceDownloadedRefresh) {
    applyQueueState(DownloadQueue.getTasks(), forceDownloadedRefresh);
  }

  private ResourceItem prepareItemForDownload(ResourceItem item) {
    if (item == null) {
      return null;
    }
    String relativeDir = resolveDownloadStorageDir(item);
    return new ResourceItem(
        item.platform(),
        item.id(),
        item.parentId(),
        item.imageResId(),
        item.text(),
        item.authorNickname(),
        item.type(),
        item.createTime(),
        item.childrenNum(),
        item.isLeaf(),
        item.thumbnailUrl(),
        item.children(),
        item.sourceKey(),
        item.downloadUrls(),
        item.imagePost(),
        item.downloadPath(),
        relativeDir,
        item.authorSecUserId());
  }

  private String resolveDownloadStorageDir(ResourceItem item) {
    if (item == null) {
      return "";
    }
    if (!AppPrefs.shouldUseDownloadSubdirectories(requireContext())) {
      return "";
    }
    if (item.storageDir() != null && !item.storageDir().isBlank()) {
      return item.storageDir();
    }
    return "";
  }

  private ArrayList<ResourceItem> restoreResourceList(String currentScreenKey, String token) {
    ArrayList<ResourceItem> storedItems = ResourceScreenStore.get(currentScreenKey);
    if (!storedItems.isEmpty()) {
      return storedItems;
    }
    ArrayList<ResourceItem> snapshotItems =
        ResourceScreenSnapshot.restore(getSnapshotDirectory(), token);
    if (!snapshotItems.isEmpty()) {
      screenKey = ResourceScreenStore.replace(currentScreenKey, snapshotItems);
    }
    return snapshotItems;
  }

  private boolean shouldPersistResourceSnapshot() {
    return resourceId <= 0 && !allResourceList.isEmpty();
  }

  private String persistResourceSnapshot() {
    if (!shouldPersistResourceSnapshot()) {
      return "";
    }
    snapshotToken =
        ResourceScreenSnapshot.persist(
            getSnapshotDirectory(), snapshotToken == null ? screenKey : snapshotToken, allResourceList);
    if (snapshotToken == null || snapshotToken.isBlank()) {
      return "";
    }
    Bundle args = getArguments();
    if (args != null) {
      args.putString(ARG_RESOURCE_SNAPSHOT, snapshotToken);
    }
    return snapshotToken;
  }

  private File getSnapshotDirectory() {
    return new File(requireContext().getCacheDir(), "resource-screen-snapshots");
  }

  private void applyQueueState(List<DownloadTask> tasks, boolean forceDownloadedRefresh) {
    Set<String> nextQueuedKeys = new HashSet<>();
    Set<String> nextCompletedKeys = new HashSet<>();
    if (tasks != null) {
      for (DownloadTask task : tasks) {
        if (task == null) {
          continue;
        }
        String resourceKey = task.getResourceKey();
        if (resourceKey == null || resourceKey.isBlank()) {
          continue;
        }
        switch (task.getStatus()) {
          case QUEUED, DOWNLOADING -> nextQueuedKeys.add(resourceKey);
          case COMPLETED -> nextCompletedKeys.add(resourceKey);
          case FAILED -> {}
        }
      }
    }

    boolean queuedChanged = !queuedKeys.equals(nextQueuedKeys);
    boolean completedChanged = !completedQueueKeys.equals(nextCompletedKeys);

    if (queuedChanged) {
      queuedKeys.clear();
      queuedKeys.addAll(nextQueuedKeys);
      selectedKeys.removeAll(queuedKeys);
      if (adapter != null) {
        adapter.refreshSelectionState();
      }
    }
    if (completedChanged) {
      completedQueueKeys.clear();
      completedQueueKeys.addAll(nextCompletedKeys);
    }

    if (queuedChanged || forceDownloadedRefresh) {
      updateActionButtons();
    }
    if (forceDownloadedRefresh || completedChanged) {
      refreshDownloadedKeysAsync();
    }
  }

  private void refreshDownloadedKeysAsync() {
    ExecutorService exec = dbExecutor;
    ResourceDao dao = resourceDao;
    if (exec == null) {
      return;
    }

    final int generation = ++mediaStateGeneration;
    final List<ResourceItem> snapshot = new ArrayList<>(resourceList);

    exec.execute(
        () -> {
          Set<String> nextDownloadedKeys;
          if (dao != null) {
            nextDownloadedKeys = ResourceActions.findDownloadedKeys(dao, snapshot);
          } else {
            nextDownloadedKeys = new HashSet<>();
            for (ResourceItem item : snapshot) {
              if (item != null
                  && item.isLeaf()
                  && item.downloadPath() != null
                  && !item.downloadPath().isBlank()
                  && StorageReferenceUtils.exists(null, item.downloadPath())) {
                nextDownloadedKeys.add(item.key());
              }
            }
          }

          mainHandler.post(
              () -> {
                if (destroyed.get() || generation != mediaStateGeneration || !isAdded()) {
                  return;
                }
                downloadedKeys.clear();
                downloadedKeys.addAll(nextDownloadedKeys);
                if (adapter != null) {
                  adapter.refreshSelectionState();
                }
                updateActionButtons();
              });
        });
  }

  private void updateActionButtons() {
    if (isFromHome()) {
      if (actionBar != null) actionBar.setVisibility(View.GONE);
      return;
    }
    if (actionBar != null) actionBar.setVisibility(View.VISIBLE);
    var selectableCount = getSelectableCount();
    long actuallySelected = getVisibleSelectedCount();
    if (btnDownload != null) {
      btnDownload.setEnabled(actuallySelected > 0);
      if (btnDownload instanceof android.widget.Button downloadButton) {
        downloadButton.setText(
            actuallySelected > 0
                ? getString(R.string.download_with_count, actuallySelected)
                : getString(R.string.download));
      }
    }
    if (btnToggleSelectAll != null && btnToggleSelectAll instanceof android.widget.Button) {
      btnToggleSelectAll.setEnabled(selectableCount > 0);
      ((android.widget.Button) btnToggleSelectAll)
          .setText(
              actuallySelected < selectableCount ? R.string.select_all : R.string.unselect_all);
    }
  }

  private long getSelectableCount() {
    return resourceList.stream()
        .filter(item -> item != null && !isQueued(item))
        .count();
  }

  private long getVisibleSelectedCount() {
    return resourceList.stream()
        .filter(item -> item != null && !isQueued(item) && selectedKeys.contains(item.key()))
        .count();
  }

  private boolean isFromHome() {
    return ResourceActivity.REFERRER_HOME.equals(referrer);
  }

  private int childDisplayPriority(ResourceItem item) {
    if (item == null) {
      return Integer.MAX_VALUE;
    }
    return switch (item.type()) {
      case PHOTO -> 0;
      case VIDEO -> 1;
      case ALBUM -> 2;
      case COLLECTION -> 3;
    };
  }

  private int childSequenceOrder(ResourceItem item) {
    if (item == null) {
      return Integer.MAX_VALUE;
    }
    int leafIndex = SourceKeyUtils.imageLeafIndex(item.sourceKey());
    return leafIndex >= 0 ? leafIndex : Integer.MAX_VALUE;
  }

  private enum MediaFilter {
    ALL(R.id.resourceFilterAll),
    IMAGES(R.id.resourceFilterImages),
    VIDEOS(R.id.resourceFilterVideos);

    private final int buttonId;

    MediaFilter(int buttonId) {
      this.buttonId = buttonId;
    }

    static MediaFilter fromButtonId(int buttonId) {
      for (MediaFilter filter : values()) {
        if (filter.buttonId == buttonId) {
          return filter;
        }
      }
      return ALL;
    }

    static MediaFilter fromName(String name) {
      if (name == null || name.isBlank()) {
        return ALL;
      }
      try {
        return MediaFilter.valueOf(name);
      } catch (IllegalArgumentException ignored) {
        return ALL;
      }
    }
  }

  @FunctionalInterface
  private interface ProfileListProbe {
    List<AwemeProfile> load(String text) throws Exception;
  }

  @FunctionalInterface
  private interface ProfileProbe {
    AwemeProfile load(String text) throws Exception;
  }

  @FunctionalInterface
  private interface ProbeTask {
    ProbeResult run(LinkKind kind);
  }

  private record ProbeResult(
      List<AwemeProfile> profiles, CardType rootType, boolean failed, Throwable error) {
    private ProbeResult {
      profiles = profiles == null ? List.of() : List.copyOf(profiles);
      rootType = rootType == null ? CardType.ALBUM : rootType;
    }

    static ProbeResult failed(CardType rootType, Throwable error) {
      return new ProbeResult(List.of(), rootType, true, error);
    }
  }

  private record AggregatedProfiles(
      List<AwemeProfile> profiles, CardType rootType, boolean failed, Throwable error) {
    private AggregatedProfiles {
      profiles = profiles == null ? List.of() : List.copyOf(profiles);
      rootType = rootType == null ? CardType.ALBUM : rootType;
    }
  }
}
