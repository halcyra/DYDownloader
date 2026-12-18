package com.hhst.dydownloader.douyin;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class WebSignGeneratorTest {

  /** Fixed vectors compared byte-for-byte against the upstream Python implementation (DouK-Downloader). */
  @Test
  public void sign_matchesUpstreamReferenceVector() {
    String signed =
        WebSignGenerator.sign(
            "aid=6383&uifid=test_uifid&count=10&a_bogus=AbC123", "test_uifid", 1788848901L);
    assertEquals(
        "aid=6383&uifid=test_uifid&count=10&a_bogus=AbC123&timestamp=1788848901"
            + "&x-secsdk-web-signature=78cb958affede27d03041b4ae627219a",
        signed);
  }

  @Test
  public void normalizeQuery_reencodesQueryLikeNativeSigner() {
    String normalized =
        WebSignGenerator.normalizeQuery("keyword=hello+world&uifid=test_uifid&a_bogus=sig%2Bwith%2Fchars");
    assertEquals(
        "keyword=hello%2Bworld&uifid=test_uifid&a_bogus=sig%2Bwith%2Fchars", normalized);
  }

  @Test
  public void normalizeQuery_preservesUnreservedCharacters() {
    assertEquals("a=1-._~b", WebSignGenerator.normalizeQuery("a=1-._~b"));
  }
}
