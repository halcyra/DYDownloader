package com.hhst.dydownloader.douyin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class XGorgonGeneratorTest {
  @Test
  public void sign_matchesPythonReferenceVectors() {
    assertEquals(
        "0404d0e40001e2cbddb91704a5760372721ccf34c4228935c163",
        XGorgonGenerator.sign("aid=1128&aweme_id=7714981929652644977", 1796301000L));
    assertEquals(
        "0404d0e400013bb92eff9eae917c0615f996cf34c422893561f2",
        XGorgonGenerator.sign(
            "aid=1128&sec_user_id=MS4wLjABAAAA", 1796301005L, "body=1", "sid=abc"));
  }

  @Test
  public void sign_produces52HexCharsWithV0404Prefix() {
    String sig = XGorgonGenerator.sign("", 1700000000L);
    assertEquals(52, sig.length());
    assertTrue(sig.startsWith("0404d0e40001"));
    assertTrue(sig.matches("[0-9a-f]{52}"));
  }
}
