package com.hhst.dydownloader.douyin;

import android.util.Log;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

public final class MobileClient {
  private static final String TAG = "MobileClient";

  public interface DeviceStore {
    String load();

    void save(String value);
  }

  private static final String[] REGISTER_URLS = {
    "https://ichannel.snssdk.com/service/2/device_register/",
    "https://log.snssdk.com/service/2/device_register/"
  };
  private static final String[] DETAIL_HOSTS = {
    "https://api.amemv.com", "https://aweme.snssdk.com"
  };
  private static final String FALLBACK_DEVICE_ID = "1844297994865065";
  private static final String FALLBACK_INSTALL_ID = "1844297994869161";
  private static final String APP_ID = "1128";
  private static final String VERSION_CODE = "380700";
  private static final String VERSION_NAME = "38.7.0";
  private static final String USER_AGENT =
      "com.ss.android.ugc.aweme/380700 (Linux; U; Android 15; zh_CN; "
          + "SM-A5560; Build/AP3A.240905.015.A2)";
  private static final MediaType JSON_MEDIA_TYPE =
      MediaType.get("application/json; charset=utf-8");
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final int MAX_DEVICE_ATTEMPTS = 2;

  private static volatile MobileDevice cachedDevice;
  private static volatile DeviceStore deviceStore;

  private MobileClient() {}

  public static void setDeviceStore(DeviceStore store) {
    deviceStore = store;
  }

  static void resetDeviceCache() {
    cachedDevice = null;
  }

  static Optional<JsonNode> fetchAwemeDetail(
      OkHttpClient client, ObjectMapper mapper, String awemeId) {
    if (awemeId == null || awemeId.isBlank()) {
      return Optional.empty();
    }
    for (int attempt = 0; attempt < MAX_DEVICE_ATTEMPTS; attempt++) {
      MobileDevice device = ensureDevice(client, mapper);
      boolean rejectedByDevice = false;
      for (String host : DETAIL_HOSTS) {
        Map<String, String> params = buildBaseParams(device);
        params.put("aweme_id", awemeId.trim());
        params.put("is_guest_mode", "0");
        params.put("minor_status", "0");
        String query = encodeQuery(params);
        Request request = buildSignedGet(host + "/aweme/v1/aweme/detail/", query);
        try (Response response = client.newCall(request).execute()) {
          ResponseBody bodyObj = response.body();
          String body = bodyObj != null ? bodyObj.string().trim() : "";
          if (response.isSuccessful() && body.isEmpty()) {
            rejectedByDevice = true;
            continue;
          }
          if (!response.isSuccessful() || body.isEmpty()) {
            continue;
          }
          JsonNode root = mapper.readTree(body);
          JsonNode detail = root.path("aweme_detail");
          if (root.path("status_code").asInt(0) == 0 && detail.isObject() && !detail.isEmpty()) {
            return Optional.of(detail);
          }
        } catch (IOException | RuntimeException e) {
          Log.d(TAG, "Mobile detail attempt failed for " + host, e);
        }
      }
      if (!rejectedByDevice) {
        break;
      }
      evictDevice(device);
    }
    return Optional.empty();
  }

  private static synchronized MobileDevice ensureDevice(OkHttpClient client, ObjectMapper mapper) {
    if (cachedDevice != null) {
      return cachedDevice;
    }
    DeviceStore store = deviceStore;
    if (store != null) {
      MobileDevice persisted = parseDevice(store.load());
      if (persisted != null) {
        cachedDevice = persisted;
        return persisted;
      }
    }
    for (String registerUrl : REGISTER_URLS) {
      String cdid = UUID.randomUUID().toString();
      String openudid = randomHex16();
      String body = buildRegisterPayload(cdid, openudid);
      Request request =
          new Request.Builder()
              .url(registerUrl)
              .post(RequestBody.create(body, JSON_MEDIA_TYPE))
              .header("User-Agent", "com.ss.android.ugc.aweme/" + VERSION_CODE)
              .build();
      try (Response response = client.newCall(request).execute()) {
        ResponseBody bodyObj = response.body();
        if (!response.isSuccessful() || bodyObj == null) {
          continue;
        }
        JsonNode root = mapper.readTree(bodyObj.string());
        String deviceId = root.path("device_id_str").asText("").trim();
        String installId = root.path("install_id_str").asText("").trim();
        if (isNonZeroId(deviceId) && isNonZeroId(installId)) {
          MobileDevice registered = new MobileDevice(deviceId, installId, cdid, openudid);
          cachedDevice = registered;
          if (store != null) {
            store.save(serializeDevice(registered));
          }
          return registered;
        }
      } catch (IOException | RuntimeException e) {
        Log.d(TAG, "Device register attempt failed for " + registerUrl, e);
      }
    }
    cachedDevice =
        new MobileDevice(
            FALLBACK_DEVICE_ID,
            FALLBACK_INSTALL_ID,
            UUID.randomUUID().toString(),
            randomHex16());
    return cachedDevice;
  }

  private static synchronized void evictDevice(MobileDevice device) {
    if (cachedDevice == device) {
      cachedDevice = null;
    }
    DeviceStore store = deviceStore;
    if (store != null) {
      MobileDevice persisted = parseDevice(store.load());
      if (persisted != null && persisted.equals(device)) {
        store.save("");
      }
    }
  }

  private static String serializeDevice(MobileDevice device) {
    return device.deviceId()
        + "|"
        + device.installId()
        + "|"
        + device.cdid()
        + "|"
        + device.openUdid();
  }

  private static MobileDevice parseDevice(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    String[] parts = raw.trim().split("\\|", 4);
    if (parts.length != 4
        || !isNonZeroId(parts[0])
        || !isNonZeroId(parts[1])
        || parts[2].isBlank()
        || parts[3].isBlank()) {
      return null;
    }
    return new MobileDevice(parts[0], parts[1], parts[2], parts[3]);
  }

  private static Request buildSignedGet(String baseUrl, String query) {
    long nowSeconds = System.currentTimeMillis() / 1000L;
    return new Request.Builder()
        .url(baseUrl + "?" + query)
        .get()
        .header("User-Agent", USER_AGENT)
        .header("X-Gorgon", XGorgonGenerator.sign(query, nowSeconds))
        .header("X-Khronos", String.valueOf(nowSeconds))
        .header("sdk-version", "2")
        .header("passport-sdk-version", "203226")
        .build();
  }

  private static Map<String, String> buildBaseParams(MobileDevice device) {
    long nowMs = System.currentTimeMillis();
    Map<String, String> params = new LinkedHashMap<>();
    params.put("aid", APP_ID);
    params.put("app_name", "aweme");
    params.put("version_code", VERSION_CODE);
    params.put("version_name", VERSION_NAME);
    params.put("device_platform", "android");
    params.put("os", "android");
    params.put("os_version", "15");
    params.put("os_api", "35");
    params.put("ssmix", "a");
    params.put("language", "zh");
    params.put("channel", "channel_aweme");
    params.put("device_type", "SM-A5560");
    params.put("device_brand", "samsung");
    params.put("resolution", "1080*2400");
    params.put("dpi", "420");
    params.put("host_abi", "arm64-v8a");
    params.put("manifest_version_code", VERSION_CODE);
    params.put("update_version_code", VERSION_CODE);
    params.put("ac", "wifi");
    params.put("app_type", "normal");
    params.put("device_id", device.deviceId());
    params.put("iid", device.installId());
    params.put("cdid", device.cdid());
    params.put("openudid", device.openUdid());
    params.put("ts", String.valueOf(nowMs / 1000L));
    params.put("_rticket", String.valueOf(nowMs));
    return params;
  }

  private static String buildRegisterPayload(String cdid, String openudid) {
    long nowMs = System.currentTimeMillis();
    return "{"
        + "\"magic_tag\":\"ss_app_log\","
        + "\"header\":{"
        + "\"display_name\":\"抖音\","
        + "\"update_version_code\":"
        + VERSION_CODE
        + ","
        + "\"manifest_version_code\":"
        + VERSION_CODE
        + ","
        + "\"aid\":"
        + APP_ID
        + ","
        + "\"channel\":\"channel_aweme\","
        + "\"package\":\"com.ss.android.ugc.aweme\","
        + "\"app_version\":\""
        + VERSION_NAME
        + "\","
        + "\"version_code\":"
        + VERSION_CODE
        + ","
        + "\"sdk_version\":\"3.10.0\","
        + "\"os\":\"Android\","
        + "\"os_version\":\"15\","
        + "\"os_api\":35,"
        + "\"device_model\":\"SM-A5560\","
        + "\"device_brand\":\"samsung\","
        + "\"device_manufacturer\":\"samsung\","
        + "\"cpu_abi\":\"arm64-v8a\","
        + "\"resolution\":\"2400x1080\","
        + "\"dpi\":420,"
        + "\"language\":\"zh\","
        + "\"region\":\"CN\","
        + "\"tz_name\":\"Asia/Shanghai\","
        + "\"tz_offset\":28800,"
        + "\"cdid\":\""
        + cdid
        + "\","
        + "\"openudid\":\""
        + openudid
        + "\""
        + "},"
        + "\"_gen_time\":"
        + nowMs
        + "}";
  }

  private static String encodeQuery(Map<String, String> params) {
    StringBuilder sb = new StringBuilder();
    for (Map.Entry<String, String> entry : params.entrySet()) {
      if (sb.length() > 0) {
        sb.append('&');
      }
      sb.append(urlEncodeUtf8(entry.getKey()))
          .append('=')
          .append(urlEncodeUtf8(entry.getValue() == null ? "" : entry.getValue()));
    }
    return sb.toString();
  }

  private static String urlEncodeUtf8(String value) {
    try {
      return URLEncoder.encode(value, StandardCharsets.UTF_8.name());
    } catch (UnsupportedEncodingException e) {
      throw new IllegalStateException(e);
    }
  }

  private static boolean isNonZeroId(String id) {
    if (id == null || id.isEmpty()) {
      return false;
    }
    for (int i = 0; i < id.length(); i++) {
      if (id.charAt(i) != '0') {
        return true;
      }
    }
    return false;
  }

  private static String randomHex16() {
    byte[] bytes = new byte[8];
    RANDOM.nextBytes(bytes);
    StringBuilder sb = new StringBuilder(16);
    for (byte b : bytes) {
      sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
      sb.append(Character.forDigit(b & 0xF, 16));
    }
    return sb.toString();
  }

  record MobileDevice(String deviceId, String installId, String cdid, String openUdid) {}
}
