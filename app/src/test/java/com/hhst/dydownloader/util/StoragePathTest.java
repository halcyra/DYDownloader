package com.hhst.dydownloader.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class StoragePathTest {
  @Test
  public void normalizeRelativeDirHandlesMixedSeparatorsAndTraversalSegments() {
    assertEquals("Creator/Sub/bad name",
        StoragePath.normalizeRelativeDir("/../Creator /..//Sub\\bad:name"));
    assertEquals("", StoragePath.normalizeRelativeDir(null));
  }

  @Test
  public void sanitizeNamesAlsoCleansFallbacks() {
    assertEquals("fallback name", StoragePath.sanitizeSegment("...", "../fallback/name"));
    assertEquals("fallback name.jpg", StoragePath.sanitizeFileName("...", "../fallback/name.jpg"));
    assertEquals("", StoragePath.sanitizeSegment("...", ".."));
  }

  @Test
  public void expandFileNameTemplate_doesNotExpandPlaceholdersInsideMetadata() {
    assertEquals(
        "A{desc}_Price $5 {id}_123",
        StoragePath.expandFileNameTemplate(
            "{author}_{desc}_{id}", "A{desc}", "Price $5 {id}", "2026-09-26", "123"));
  }

  @Test
  public void sanitizeSegment_doesNotSplitEmojiAtTruncationBoundary() {
    String prefix = "中".repeat(38);
    String title = prefix + "\uD83C\uDDF3\uD83C\uDDFF" + "山水".repeat(10);

    String sanitized = StoragePath.sanitizeSegment(title, "Work");

    assertEquals(prefix + "_" + StoragePath.stableToken(title), sanitized);
    assertTrue(sanitized.length() <= 48);
    assertTrue(StandardCharsets.UTF_8.newEncoder().canEncode(sanitized));
  }

  @Test
  public void sanitizeFileName_doesNotSplitEmojiAndPreservesExtension() {
    String prefix = "a".repeat(82);
    String baseName = prefix + "\uD83D\uDE00" + "tail".repeat(8);

    String sanitized = StoragePath.sanitizeFileName(baseName + ".jpg", "fallback.jpg");

    assertEquals(prefix + "_" + StoragePath.stableToken(baseName) + ".jpg", sanitized);
    assertTrue(sanitized.length() <= 96);
    assertTrue(StandardCharsets.UTF_8.newEncoder().canEncode(sanitized));
  }

  @Test
  public void shortenWithHash_keepsSupplementaryCharactersValidAtEveryBoundary() {
    String title = "山水\uD83C\uDDF3\uD83C\uDDFF\uD83D\uDE00\uD842\uDFB7".repeat(12);

    for (int limit = 24; limit <= 96; limit++) {
      String shortened = StoragePath.shortenWithHash(title, limit);

      assertTrue("Invalid Unicode at limit " + limit,
          StandardCharsets.UTF_8.newEncoder().canEncode(shortened));
      assertTrue(shortened.length() <= limit);
      assertTrue(shortened.endsWith("_" + StoragePath.stableToken(title)));
    }
  }

  @Test
  public void sanitizeNames_cleansUnpairedSurrogatesFromMetadataAndFallbacks() {
    assertEquals("标题 \uD83D\uDE00 结尾",
        StoragePath.sanitizeSegment("标题\uD83C \uD83D\uDE00 \uDDFF结尾", "fallback"));
    assertEquals("photo.jpg",
        StoragePath.sanitizeFileName("photo.jpg\uD83C", "fallback.jpg"));
    assertEquals("fallback.jpg",
        StoragePath.sanitizeFileName("\uDDFF", "\uD83Cfallback.jpg\uDDFF"));
    assertEquals("作者/作品 \uD83D\uDE00",
        StoragePath.normalizeRelativeDir("作者\uD83C/作品 \uD83D\uDE00\uDDFF"));
  }

  @Test
  public void sanitizeNames_preservesCompleteEmojiWithoutShortening() {
    String title = "\uD83C\uDDF3\uD83C\uDDFF 新西兰 \uD83D\uDE00\uD842\uDFB7";

    assertEquals(title, StoragePath.sanitizeSegment(title, "fallback"));
    assertEquals(title + ".jpg",
        StoragePath.sanitizeFileName(title + ".jpg", "fallback.jpg"));
  }

  @Test
  public void expandFileNameTemplate_defaultsToDescription() {
    assertEquals(
        "分享日常",
        StoragePath.expandFileNameTemplate(null, "作者", "分享日常", "2026-09-19", "709384"));
  }

  @Test
  public void expandFileNameTemplate_expandsAllPlaceholders() {
    assertEquals(
        "作者_分享日常_2026-09-19_709384",
        StoragePath.expandFileNameTemplate(
            "{author}_{desc}_{date}_{id}", "作者", "分享日常", "2026-09-19", "709384"));
  }

  @Test
  public void expandFileNameTemplate_collapsesSeparatorsLeftByEmptyPlaceholders() {
    assertEquals(
        "分享日常_709384",
        StoragePath.expandFileNameTemplate("{author}_{desc}_{id}", "", "分享日常", "", "709384"));
  }

  @Test
  public void expandFileNameTemplate_keepsUnknownPlaceholdersVerbatim() {
    assertEquals(
        "{title}_分享日常",
        StoragePath.expandFileNameTemplate("{title}_{desc}", "作者", "分享日常", "2026", "709"));
  }
}
