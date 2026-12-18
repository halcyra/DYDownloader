package com.hhst.dydownloader.model;

import com.hhst.dydownloader.douyin.AwemeProfile;
import java.util.List;

/** A null cursor marks the end. An unchanged cursor lets the user retry a stalled page. */
public record AccountPage(String accountId, List<AwemeProfile> profiles, String nextCursor) {}
