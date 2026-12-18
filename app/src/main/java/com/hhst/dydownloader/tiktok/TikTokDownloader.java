package com.hhst.dydownloader.tiktok;

import android.util.Log;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hhst.dydownloader.douyin.AwemeProfile;
import com.hhst.dydownloader.douyin.MediaType;
import com.hhst.dydownloader.downloader.AccountPageSession;
import com.hhst.dydownloader.model.AccountPage;
import com.hhst.dydownloader.model.Platform;
import com.hhst.dydownloader.util.Cookies;
import com.hhst.dydownloader.util.HostAllowList;
import com.hhst.dydownloader.util.JsonUrls;
import com.hhst.dydownloader.util.ShareUrls;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

public final class TikTokDownloader {
  private static final String TAG = "TikTokDownloader";
  private static final String DETAIL_API = "https://www.tiktok.com/api/item/detail/";
  private static final String ACCOUNT_LIST_API = "https://www.tiktok.com/api/post/item_list/";
  private static final String COLLECTION_LIST_API = "https://www.tiktok.com/api/mix/item_list/";
  private static final int DEFAULT_MAX_PAGES = 500;
  private static final int MAX_CONSECUTIVE_EMPTY_PAGES = 5;
  private static final int ACCOUNT_PAGE_SIZE = 16;
  private static final int COLLECTION_PAGE_SIZE = 30;
  private static final List<String> TRUSTED_SHARE_HOSTS = List.of("tiktok.com");
  // Must match the UA used for signing (the X-Dynosaur 0x30 field fingerprints the User-Agent)
  private static final String DEFAULT_USER_AGENT =
      "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) "
          + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/146.0.0.0 Safari/537.36";
  private static final String DEFAULT_REFERER = "https://www.tiktok.com/explore";

  private final OkHttpClient httpClient;
  private final ObjectMapper objectMapper;
  private final DeviceIdResolver deviceIdResolver;
  private final String defaultCookie;
  private final AccountPageSession accountSession = new AccountPageSession();
  private volatile String cachedDeviceId = "";
  private volatile String cachedCookieAdditions = "";

  public TikTokDownloader(String cookie) {
    this(defaultClient(), cookie);
  }

  public TikTokDownloader(OkHttpClient httpClient, String cookie) {
    this.httpClient = httpClient;
    this.objectMapper = new ObjectMapper();
    this.deviceIdResolver = new DeviceIdResolver(httpClient);
    this.defaultCookie = Cookies.normalize(cookie);
  }

  public static boolean isTrustedShareUrl(String url) {
    return HostAllowList.matches(url, TRUSTED_SHARE_HOSTS);
  }

  public static boolean isAccountLink(String text) {
    if (text == null) {
      return false;
    }
    String normalized = text.toLowerCase(Locale.ROOT);
    return normalized.contains("tiktok.com/@")
        && !normalized.contains("/video/")
        && !normalized.contains("/photo/")
        && !normalized.contains("/collection/")
        && !normalized.contains("/playlist/");
  }

  public static boolean isMixLink(String text) {
    if (text == null) {
      return false;
    }
    String normalized = text.toLowerCase(Locale.ROOT);
    return normalized.contains("/collection/")
        || normalized.contains("/playlist/")
        || normalized.contains("collectionid=")
        || normalized.contains("playlistid=");
  }

  private static OkHttpClient defaultClient() {
    return new OkHttpClient.Builder()
        .followRedirects(true)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build();
  }

  @SafeVarargs
  private static <T> Optional<T> firstPresent(Optional<T>... candidates) {
    for (Optional<T> candidate : candidates) {
      if (candidate != null && candidate.isPresent()) {
        return candidate;
      }
    }
    return Optional.empty();
  }

  public AwemeProfile collectWorkInfo(String shareLink) throws IOException {
    return collectWorkInfo(shareLink, defaultCookie);
  }

  public AwemeProfile collectWorkInfo(String shareLink, String cookie)
      throws IOException {
    if (shareLink == null || shareLink.trim().isEmpty()) {
      throw new IllegalArgumentException("shareLink is blank");
    }
    ResolvedShareLink resolved = resolveShareLink(shareLink, cookie);
    String itemId = resolveItemId(shareLink, resolved.resolvedUrl());
    JsonNode item = resolveWorkItem(itemId, resolved.resolvedUrl(), resolved.normalizedCookie());
    return mapItemToProfile(item);
  }

  public List<AwemeProfile> collectAccountWorksInfo(String accountShareLink)
      throws IOException {
    return collectAccountWorksInfo(accountShareLink, defaultCookie);
  }

  public List<AwemeProfile> collectAccountWorksInfo(String accountShareLink, String cookie)
      throws IOException {
    if (accountShareLink == null || accountShareLink.trim().isEmpty()) {
      throw new IllegalArgumentException("accountShareLink is blank");
    }
    ResolvedShareLink resolved = resolveShareLink(accountShareLink, cookie);
    String secUid =
        resolveSecUid(accountShareLink, resolved.resolvedUrl(), resolved.normalizedCookie());
    DeviceCookieContext deviceContext = ensureDeviceId(resolved.normalizedCookie());
    List<JsonNode> items =
        fetchAccountItemList(secUid, deviceContext.deviceId(), deviceContext.cookie());
    return mapItemList(items);
  }

  public AccountPage loadAccountPage(String link, String accountId, String cursor)
      throws IOException {
    if (accountId == null) {
      ResolvedShareLink resolved = resolveShareLink(link, defaultCookie);
      accountId = resolveSecUid(link, resolved.resolvedUrl(), defaultCookie);
    }
    DeviceCookieContext device = ensureDeviceId(defaultCookie);
    String id = accountId;
    return accountSession.load(
        cursor, ACCOUNT_PAGE_SIZE, device.cookie(),
        (position, count, cookie) -> requestAccountPage(id, device.deviceId(), cookie, position, count));
  }

  private AccountPage requestAccountPage(
      String accountId, String deviceId, String cookie, String cursor, int count) throws IOException {
    JsonNode data = fetchAccountPage(accountId, deviceId, cookie, cursor, count);
    List<JsonNode> items = new ArrayList<>();
    if (!data.path("itemList").isNull() || !data.hasNonNull("hasMore")) {
      appendUniqueItems(data.path("itemList"), items, new LinkedHashSet<>(), "account");
    }
    String next = null;
    if (!data.hasNonNull("hasMore")) {
      next = cursor;
    } else if (parseHasMore(data.path("hasMore"))) {
      next = parseCursor(data.path("cursor"), cursor);
      if ("0".equals(next)) next = cursor;
    }
    return new AccountPage(accountId, mapItemList(items), next);
  }

  public List<AwemeProfile> collectMixWorksInfo(String mixShareLink)
      throws IOException {
    return collectMixWorksInfo(mixShareLink, defaultCookie);
  }

  public List<AwemeProfile> collectMixWorksInfo(String mixShareLink, String cookie)
      throws IOException {
    if (mixShareLink == null || mixShareLink.trim().isEmpty()) {
      throw new IllegalArgumentException("mixShareLink is blank");
    }
    ResolvedShareLink resolved = resolveShareLink(mixShareLink, cookie);
    String collectionId =
        resolveCollectionId(mixShareLink, resolved.resolvedUrl(), resolved.normalizedCookie());
    DeviceCookieContext deviceContext = ensureDeviceId(resolved.normalizedCookie());
    List<JsonNode> items =
        fetchCollectionItemList(collectionId, deviceContext.deviceId(), deviceContext.cookie());
    return mapItemList(items);
  }

  private ResolvedShareLink resolveShareLink(String shareLink, String cookie) {
    String normalizedCookie = Cookies.normalize(cookie);
    Optional<String> extractedUrl = ShareUrls.firstUrl(shareLink);
    if (extractedUrl.isPresent() && !isTrustedShareUrl(extractedUrl.get())) {
      throw new IllegalArgumentException("Unsupported share link host");
    }
    String rawUrl = extractedUrl.orElse(shareLink.trim());
    String resolvedUrl = resolveFinalUrl(rawUrl, normalizedCookie);
    if (ShareUrls.firstUrl(resolvedUrl).isPresent() && !isTrustedShareUrl(resolvedUrl)) {
      throw new IllegalArgumentException("Unsupported resolved share link host");
    }
    return new ResolvedShareLink(normalizedCookie, resolvedUrl);
  }

  private String resolveFinalUrl(String url, String cookie) {
    try {
      Request request =
          requestBuilder(url, cookie)
              .get()
              .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
              .build();
      try (Response response = httpClient.newCall(request).execute()) {
        return response.request().url().toString();
      }
    } catch (Exception ignored) {
      return url;
    }
  }

  private synchronized DeviceCookieContext ensureDeviceId(String cookie)
      throws IOException {
    String normalizedCookie = Cookies.normalize(cookie);
    String mergedCookie = mergeCookies(normalizedCookie, cachedCookieAdditions);
    String deviceId = cachedDeviceId;
    if (!deviceId.isBlank()) {
      return new DeviceCookieContext(deviceId, mergedCookie);
    }
    DeviceIdResolver.Result result;
    try {
      result = deviceIdResolver.resolve(DEFAULT_USER_AGENT, mergedCookie);
    } catch (IOException e) {
      throw new IOException("Failed to resolve TikTok device_id", e);
    }
    cachedDeviceId = result.deviceId() == null ? "" : result.deviceId().trim();
    cachedCookieAdditions =
        result.cookieAdditions() == null ? "" : result.cookieAdditions().trim();
    mergedCookie = mergeCookies(mergedCookie, cachedCookieAdditions);
    if (cachedDeviceId.isBlank()) {
      throw new IOException("Cannot resolve TikTok device_id");
    }
    return new DeviceCookieContext(cachedDeviceId, mergedCookie);
  }

  private JsonNode resolveWorkItem(String itemId, String resolvedUrl, String cookie)
      throws IOException {
    Optional<JsonNode> itemFromHtml = fetchItemDetailFromHtmlIfPresent(itemId, resolvedUrl, cookie);
    if (itemFromHtml.isPresent()) {
      return itemFromHtml.get();
    }
    DeviceCookieContext deviceContext = ensureDeviceId(cookie);
    return fetchItemDetail(itemId, deviceContext);
  }

  private JsonNode fetchItemDetail(String itemId, DeviceCookieContext deviceContext)
      throws IOException {
    String msToken = extractCookieField(deviceContext.cookie(), "msToken");
    Map<String, String> params = buildBaseParams(deviceContext.deviceId());
    params.put("itemId", itemId);
    String query = RequestSigner.sign(params, DEFAULT_USER_AGENT, msToken);
    String apiUrl = DETAIL_API + "?" + query;

    JsonNode item;
    try {
      Request request =
          requestBuilder(apiUrl, deviceContext.cookie())
              .get()
              .header("Accept", "*/*")
              .build();
      try (Response response = httpClient.newCall(request).execute()) {
        ResponseBody body = response.body();
        String payload = body != null ? body.string() : "";
        JsonNode root = objectMapper.readTree(payload);
        item = root.path("itemInfo").path("itemStruct");
      }
    } catch (IOException | RuntimeException e) {
      throw new IOException("Failed to fetch TikTok item detail", e);
    }
    if (item.isMissingNode() || item.isNull() || item.isEmpty()) {
      throw new IOException("TikTok item detail payload is empty");
    }
    return item;
  }

  private Optional<JsonNode> fetchItemDetailFromHtmlIfPresent(
      String itemId, String resolvedUrl, String cookie) {
    try {
      String html = fetchSharePageHtml(resolvedUrl, cookie);
      Optional<String> itemStructJson = LinkParser.extractItemStructJson(html, itemId);
      if (itemStructJson.isEmpty()) {
        return Optional.empty();
      }
      JsonNode item = objectMapper.readTree(itemStructJson.get());
      if (!item.isObject() || item.path("id").asText("").isBlank()) {
        return Optional.empty();
      }
      return Optional.of(item);
    } catch (IOException | RuntimeException ignored) {
      return Optional.empty();
    }
  }

  private String resolveItemId(String sourceText, String resolvedUrl) {
    return LinkParser.extractItemId(resolvedUrl)
        .or(() -> LinkParser.extractItemId(sourceText))
        .orElseThrow(() -> new IllegalArgumentException("Cannot extract itemId from shareLink"));
  }

  private String resolveSecUid(String sourceText, String resolvedUrl, String cookie)
      throws IOException {
    Optional<String> secUid =
        firstPresent(extractSecUidFromUrl(resolvedUrl), extractSecUidFromUrl(sourceText));
    if (secUid.isEmpty() && (isAccountLink(resolvedUrl) || isAccountLink(sourceText))) {
      secUid = LinkParser.extractSecUidFromHtml(fetchPageHtml(resolvedUrl, cookie));
    }
    return requireResolvedValue(secUid, "Cannot extract secUid from share link");
  }

  private String resolveCollectionId(String sourceText, String resolvedUrl, String cookie)
      throws IOException {
    Optional<String> collectionId =
        firstPresent(
            LinkParser.extractCollectionId(resolvedUrl),
            LinkParser.extractCollectionId(sourceText),
            extractQueryValue(resolvedUrl, "collectionId"),
            extractQueryValue(sourceText, "collectionId"),
            extractQueryValue(resolvedUrl, "collectionid"),
            extractQueryValue(sourceText, "collectionid"),
            extractQueryValue(resolvedUrl, "playlistId"),
            extractQueryValue(sourceText, "playlistId"),
            extractQueryValue(resolvedUrl, "playlistid"),
            extractQueryValue(sourceText, "playlistid"));
    if (collectionId.isEmpty() && (isMixLink(resolvedUrl) || isMixLink(sourceText))) {
      collectionId = LinkParser.extractCollectionId(fetchPageHtml(resolvedUrl, cookie));
    }
    return requireResolvedValue(collectionId, "Cannot extract collectionId from share link");
  }

  private Optional<String> extractSecUidFromUrl(String text) {
    return firstPresent(extractQueryValue(text, "secUid"), extractQueryValue(text, "sec_uid"));
  }

  private String requireResolvedValue(Optional<String> value, String errorMessage)
      throws IOException {
    return value
        .map(String::trim)
        .filter(current -> !current.isEmpty())
        .orElseThrow(() -> new IOException(errorMessage));
  }

  private Optional<String> extractQueryValue(String text, String key) {
    if (text == null || text.isBlank() || key == null || key.isBlank()) {
      return Optional.empty();
    }
    String query;
    try {
      query = URI.create(text.trim()).getRawQuery();
    } catch (IllegalArgumentException ignored) {
      return Optional.empty();
    }
    if (query == null || query.isBlank()) {
      return Optional.empty();
    }
    for (String part : query.split("&")) {
      if (part == null || part.isBlank()) {
        continue;
      }
      int separator = part.indexOf('=');
      String currentKey = separator >= 0 ? part.substring(0, separator) : part;
      if (!key.equals(currentKey)) {
        continue;
      }
      String encodedValue = separator >= 0 ? part.substring(separator + 1) : "";
      if (encodedValue.isBlank()) {
        return Optional.empty();
      }
      try {
        return Optional.of(URLDecoder.decode(encodedValue, StandardCharsets.UTF_8.name()));
      } catch (UnsupportedEncodingException | IllegalArgumentException e) {
        Log.w(TAG, "Cannot URL-decode query value for " + key, e);
        return Optional.empty();
      }
    }
    return Optional.empty();
  }

  private JsonNode fetchAccountPage(
      String secUid, String deviceId, String cookie, String cursor, int count)
      throws IOException {
    Map<String, String> params = buildBaseParams(deviceId);
    params.put("secUid", secUid);
    params.put("count", String.valueOf(count));
    params.put("cursor", cursor);
    params.put("coverFormat", "2");
    params.put("post_item_list_request_type", "0");
    params.put("needPinnedItemIds", "true");
    params.put("video_encoding", "dash");

    return fetchItemPage(ACCOUNT_LIST_API, params, cookie, "account");
  }

  private List<JsonNode> fetchAccountItemList(String secUid, String deviceId, String cookie)
      throws IOException {
    String cursor = "0";
    boolean hasMore = true;
    int pageCount = 0;
    int emptyStreak = 0;
    String lastCursor = null;
    List<JsonNode> items = new ArrayList<>();
    LinkedHashSet<String> seenItemIds = new LinkedHashSet<>();

    while (hasMore && pageCount < DEFAULT_MAX_PAGES) {
      JsonNode pageData = fetchAccountPage(secUid, deviceId, cookie, cursor, ACCOUNT_PAGE_SIZE);
      int newItems = appendUniqueItems(pageData.path("itemList"), items, seenItemIds, "account");
      emptyStreak = newItems == 0 ? emptyStreak + 1 : 0;
      hasMore = parseHasMore(pageData.path("hasMore"));
      String nextCursor = parseCursor(pageData.path("cursor"), cursor);
      pageCount++;
      if (hasMore
          && (emptyStreak >= MAX_CONSECUTIVE_EMPTY_PAGES
              || cursor.equals(nextCursor)
              || (lastCursor != null && lastCursor.equals(nextCursor)))) {
        break;
      }
      lastCursor = cursor;
      cursor = nextCursor;
    }

    return Collections.unmodifiableList(items);
  }

  private List<JsonNode> fetchCollectionItemList(
      String collectionId, String deviceId, String cookie)
      throws IOException {
    String cursor = "0";
    boolean hasMore = true;
    int pageCount = 0;
    int emptyStreak = 0;
    String lastCursor = null;
    List<JsonNode> items = new ArrayList<>();
    LinkedHashSet<String> seenItemIds = new LinkedHashSet<>();

    while (hasMore && pageCount < DEFAULT_MAX_PAGES) {
      Map<String, String> params = buildBaseParams(deviceId);
      params.put("count", String.valueOf(COLLECTION_PAGE_SIZE));
      params.put("cursor", cursor);
      params.put("collectionId", collectionId);
      params.put("sourceType", "113");

      JsonNode pageData = fetchItemPage(COLLECTION_LIST_API, params, cookie, "collection");
      int newItems = appendUniqueItems(pageData.path("itemList"), items, seenItemIds, "collection");
      emptyStreak = newItems == 0 ? emptyStreak + 1 : 0;
      hasMore = parseHasMore(pageData.path("hasMore"));
      String nextCursor = parseCursor(pageData.path("cursor"), cursor);
      pageCount++;
      if (hasMore
          && (emptyStreak >= MAX_CONSECUTIVE_EMPTY_PAGES
              || cursor.equals(nextCursor)
              || (lastCursor != null && lastCursor.equals(nextCursor)))) {
        break;
      }
      lastCursor = cursor;
      cursor = nextCursor;
    }

    return Collections.unmodifiableList(items);
  }

  private JsonNode fetchItemPage(
      String apiUrl, Map<String, String> params, String cookie, String type)
      throws IOException {
    String msToken = extractCookieField(cookie, "msToken");
    String query = RequestSigner.sign(params, DEFAULT_USER_AGENT, msToken);
    JsonNode root;
    boolean validPayload;
    try {
      Request request =
          requestBuilder(apiUrl + "?" + query, cookie)
              .get()
              .header("Accept", "*/*")
              .build();
      try (Response response = httpClient.newCall(request).execute()) {
        if ("account".equals(type)) {
          accountSession.receive(request, response);
          if (response.code() == 401 || response.code() == 403) {
            throw new AccountPageSession.LoginRequiredException("TikTok account access denied");
          }
        }
        ResponseBody body = response.body();
        String payload = body != null ? body.string() : "";
        root = objectMapper.readTree(payload);
        validPayload = response.isSuccessful() && root != null && root.isObject()
            && root.path("statusCode").asInt(0) == 0;
      }
    } catch (AccountPageSession.LoginRequiredException | AccountPageSession.RateLimitException denied) {
      throw denied;
    } catch (IOException | RuntimeException e) {
      throw new IOException("Failed to fetch TikTok " + type + " list", e);
    }
    if (!validPayload) {
      throw new IOException("TikTok " + type + " list payload is invalid");
    }
    return root;
  }

  private int appendUniqueItems(
      JsonNode itemList, List<JsonNode> target, LinkedHashSet<String> seenItemIds, String type)
      throws IOException {
    if (!itemList.isArray()) {
      throw new IOException("TikTok " + type + " itemList is missing");
    }
    int newItemCount = 0;
    for (JsonNode item : itemList) {
      if (!item.isObject()) {
        continue;
      }
      String itemId = item.path("id").asText("").trim();
      if (itemId.isEmpty() || !seenItemIds.add(itemId)) {
        continue;
      }
      target.add(item);
      newItemCount++;
    }
    return newItemCount;
  }

  private List<AwemeProfile> mapItemList(List<JsonNode> items) throws IOException {
    if (items.isEmpty()) {
      return List.of();
    }
    List<AwemeProfile> profiles = new ArrayList<>(items.size());
    for (JsonNode item : items) {
      profiles.add(mapItemToProfile(item));
    }
    return List.copyOf(profiles);
  }

  private String parseCursor(JsonNode cursorNode, String fallback) {
    if (cursorNode == null || cursorNode.isMissingNode() || cursorNode.isNull()) {
      return fallback;
    }
    String cursor = cursorNode.asText("").trim();
    return cursor.isEmpty() ? fallback : cursor;
  }

  private boolean parseHasMore(JsonNode hasMoreNode) {
    if (hasMoreNode == null || hasMoreNode.isMissingNode() || hasMoreNode.isNull()) {
      return false;
    }
    if (hasMoreNode.isBoolean()) {
      return hasMoreNode.asBoolean();
    }
    if (hasMoreNode.isNumber()) {
      return hasMoreNode.asInt(0) != 0;
    }
    String text = hasMoreNode.asText("").trim();
    return "1".equals(text) || "true".equalsIgnoreCase(text);
  }

  private String fetchPageHtml(String url, String cookie) throws IOException {
    try {
      return fetchSharePageHtml(url, cookie);
    } catch (IOException | RuntimeException e) {
      throw new IOException("Failed to fetch TikTok share page", e);
    }
  }

  private String fetchSharePageHtml(String url, String cookie) throws IOException {
    Request request =
        requestBuilder(url, cookie)
            .get()
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .build();
    try (Response response = httpClient.newCall(request).execute()) {
      ResponseBody body = response.body();
      return body != null ? body.string() : "";
    }
  }

  private Map<String, String> buildBaseParams(String deviceId) {
    Map<String, String> params = new LinkedHashMap<>();
    params.put("WebIdLastTime", String.valueOf(System.currentTimeMillis() / 1000L));
    params.put("aid", "1988");
    params.put("app_language", "en");
    params.put("app_name", "tiktok_web");
    params.put("browser_language", "zh-SG");
    params.put("browser_name", "Mozilla");
    params.put("browser_online", "true");
    params.put("browser_platform", "MacIntel");
    params.put("browser_version", "5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/146.0.0.0 Safari/537.36");
    params.put("channel", "tiktok_web");
    params.put("cookie_enabled", "true");
    params.put("data_collection_enabled", "true");
    params.put("device_id", deviceId);
    params.put("device_platform", "web_pc");
    params.put("enable_cache", "true");
    params.put("focus_state", "true");
    params.put("from_page", "user");
    params.put("history_len", "4");
    params.put("is_fullscreen", "false");
    params.put("is_page_visible", "true");
    params.put("language", "en");
    params.put("os", "mac");
    params.put("priority_region", "US");
    params.put("referer", "");
    params.put("region", "US");
    params.put("screen_height", "864");
    params.put("screen_width", "1536");
    params.put("tz_name", "Asia/Shanghai");
    params.put("user_is_login", "true");
    params.put("webcast_language", "en");
    return params;
  }

  private Request.Builder requestBuilder(String url, String cookie) {
    Request.Builder builder =
        new Request.Builder()
            .url(url)
            .header("User-Agent", DEFAULT_USER_AGENT)
            .header("Referer", DEFAULT_REFERER);
    String normalizedCookie = Cookies.normalize(cookie);
    if (!normalizedCookie.isBlank() && isTrustedShareUrl(url)) {
      builder.header("Cookie", normalizedCookie);
    }
    return builder;
  }

  private AwemeProfile mapItemToProfile(JsonNode item) throws IOException {
    String awemeId = item.path("id").asText("").trim();
    if (awemeId.isEmpty()) {
      throw new IOException("TikTok item id is missing");
    }
    boolean imagePost = isImagePost(item);
    MediaType mediaType = imagePost ? MediaType.IMAGE : MediaType.VIDEO;
    String desc = item.path("desc").asText("");
    long createTime = item.path("createTime").asLong(0L);
    String authorNickname = item.path("author").path("nickname").asText("");
    String authorSecUid = item.path("author").path("secUid").asText("");
    String collectionTitle = resolveCollectionTitle(item);
    List<String> thumbnailUrls =
        imagePost ? collectImageThumbnailUrls(item) : collectVideoThumbnailUrls(item);
    List<String> downloadUrls =
        imagePost ? collectImageDownloadUrls(item) : collectVideoDownloadUrls(item);
    List<MediaType> imageMediaTypes =
        imagePost ? fillImageMediaTypes(downloadUrls.size()) : List.of();
    String thumbnailUrl = thumbnailUrls.isEmpty() ? "" : thumbnailUrls.get(0);
    return new AwemeProfile(
        Platform.TIKTOK,
        awemeId,
        mediaType,
        desc,
        createTime,
        authorNickname,
        authorSecUid,
        collectionTitle,
        thumbnailUrl,
        thumbnailUrls,
        downloadUrls,
        imageMediaTypes);
  }

  private String resolveCollectionTitle(JsonNode item) {
    String title = item.path("collectionTitle").asText("").trim();
    if (!title.isEmpty()) {
      return title;
    }
    title = item.path("collection").path("title").asText("").trim();
    if (!title.isEmpty()) {
      return title;
    }
    return item.path("playlist").path("title").asText("").trim();
  }

  private boolean isImagePost(JsonNode item) {
    JsonNode images = item.path("imagePost").path("images");
    return images.isArray() && !images.isEmpty();
  }

  private List<String> collectImageThumbnailUrls(JsonNode item) {
    LinkedHashSet<String> urls = new LinkedHashSet<>();
    JsonNode images = item.path("imagePost").path("images");
    if (!images.isArray()) {
      return List.of();
    }
    for (JsonNode image : images) {
      JsonUrls.last(image.path("imageURL").path("urlList")).ifPresent(urls::add);
    }
    return List.copyOf(urls);
  }

  private List<String> collectImageDownloadUrls(JsonNode item) {
    LinkedHashSet<String> urls = new LinkedHashSet<>();
    JsonNode images = item.path("imagePost").path("images");
    if (!images.isArray()) {
      return List.of();
    }
    for (JsonNode image : images) {
      JsonUrls.last(image.path("imageURL").path("urlList")).ifPresent(urls::add);
    }
    return List.copyOf(urls);
  }

  private List<String> collectVideoThumbnailUrls(JsonNode item) {
    LinkedHashSet<String> urls = new LinkedHashSet<>();
    appendTextUrl(urls, item.path("video").path("cover").asText(""));
    appendTextUrl(urls, item.path("video").path("dynamicCover").asText(""));
    return List.copyOf(urls);
  }

  private List<String> collectVideoDownloadUrls(JsonNode item) {
    List<VideoCandidate> candidates = new ArrayList<>();
    LinkedHashSet<String> uniqueUrls = new LinkedHashSet<>();
    JsonNode bitrateInfo = item.path("video").path("bitrateInfo");
    if (bitrateInfo.isArray()) {
      for (JsonNode bitRate : bitrateInfo) {
        JsonNode playAddr = bitRate.path("PlayAddr");
        Optional<String> url = JsonUrls.last(playAddr.path("UrlList"));
        if (url.isEmpty()) {
          continue;
        }
        candidates.add(
            new VideoCandidate(
                bitRate.path("Bitrate").asLong(0L),
                playAddr.path("DataSize").asLong(0L),
                playAddr.path("Height").asInt(-1),
                playAddr.path("Width").asInt(-1),
                url.get()));
      }
    }
    candidates.sort(
        (left, right) -> {
          int resolution =
              Integer.compare(
                  Math.max(right.height(), right.width()), Math.max(left.height(), left.width()));
          if (resolution != 0) {
            return resolution;
          }
          int bitrate = Long.compare(right.bitrate(), left.bitrate());
          if (bitrate != 0) {
            return bitrate;
          }
          return Long.compare(right.dataSize(), left.dataSize());
        });
    for (VideoCandidate candidate : candidates) {
      uniqueUrls.add(candidate.url());
    }
    if (uniqueUrls.isEmpty()) {
      appendTextUrl(uniqueUrls, item.path("video").path("playAddr").asText(""));
    }
    return List.copyOf(uniqueUrls);
  }

  private List<MediaType> fillImageMediaTypes(int size) {
    if (size <= 0) {
      return List.of();
    }
    List<MediaType> types = new ArrayList<>(size);
    for (int i = 0; i < size; i++) {
      types.add(MediaType.IMAGE);
    }
    return List.copyOf(types);
  }

  private void appendTextUrl(LinkedHashSet<String> urls, String url) {
    if (url != null && !url.isBlank()) {
      urls.add(url.trim());
    }
  }

  private String extractCookieField(String cookie, String name) {
    if (cookie == null || cookie.isBlank() || name == null || name.isBlank()) {
      return "";
    }
    for (String part : cookie.split(";")) {
      String trimmed = part.trim();
      int separator = trimmed.indexOf('=');
      if (separator <= 0) {
        continue;
      }
      String key = trimmed.substring(0, separator).trim();
      if (name.equals(key)) {
        return trimmed.substring(separator + 1).trim();
      }
    }
    return "";
  }

  private String mergeCookies(String baseCookie, String additionalCookie) {
    Map<String, String> pairs = new LinkedHashMap<>();
    appendCookiePairs(pairs, baseCookie);
    appendCookiePairs(pairs, additionalCookie);
    StringBuilder builder = new StringBuilder();
    for (Map.Entry<String, String> entry : pairs.entrySet()) {
      if (builder.length() > 0) {
        builder.append("; ");
      }
      builder.append(entry.getKey()).append('=').append(entry.getValue());
    }
    return builder.toString();
  }

  private void appendCookiePairs(Map<String, String> target, String cookie) {
    if (cookie == null || cookie.isBlank()) {
      return;
    }
    for (String part : cookie.split(";")) {
      String trimmed = part.trim();
      int separator = trimmed.indexOf('=');
      if (separator <= 0) {
        continue;
      }
      target.put(trimmed.substring(0, separator).trim(), trimmed.substring(separator + 1).trim());
    }
  }

  private record ResolvedShareLink(String normalizedCookie, String resolvedUrl) {}

  private record DeviceCookieContext(String deviceId, String cookie) {}

  private record VideoCandidate(long bitrate, long dataSize, int height, int width, String url) {}
}
