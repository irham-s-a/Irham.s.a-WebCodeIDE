package com.foxdebug.browser;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/**
 * Daftar terbatas kegagalan muat halaman di preview dalam app: error jaringan/WebView,
 * respons HTTP 4xx/5xx, dan pesan console. Dikosongkan setiap navigasi baru.
 */
final class PageReport {

  private static final int MAX_ENTRIES = 100;
  private static final int MAX_MESSAGE = 400;

  private final ArrayDeque<String> entries = new ArrayDeque<>();
  private final SimpleDateFormat format = new SimpleDateFormat(
    "HH:mm:ss.SSS",
    Locale.US
  );
  private int dropped = 0;
  private String pageUrl = "";

  synchronized void reset(String url) {
    entries.clear();
    dropped = 0;
    pageUrl = url == null ? "" : url;
  }

  synchronized void add(String kind, String text) {
    if (text == null) text = "";
    if (text.length() > MAX_MESSAGE) text = text.substring(0, MAX_MESSAGE) + "...";
    if (entries.size() >= MAX_ENTRIES) {
      entries.removeFirst();
      dropped++;
    }
    entries.addLast(format.format(new Date()) + " " + kind + " " + text);
  }

  synchronized int size() {
    return entries.size();
  }

  synchronized String render() {
    StringBuilder sb = new StringBuilder();
    sb.append("Halaman: ").append(pageUrl.isEmpty() ? "(belum ada)" : pageUrl).append('\n');
    sb.append("Kejadian: ").append(entries.size());
    if (dropped > 0) sb.append(" (+").append(dropped).append(" lebih lama dibuang)");
    sb.append("\n\n");
    if (entries.isEmpty()) {
      sb.append("Tidak ada error muat, respons 4xx/5xx, atau pesan console pada halaman ini.");
    } else {
      for (String e : entries) sb.append(e).append('\n');
    }
    return sb.toString();
  }
}
