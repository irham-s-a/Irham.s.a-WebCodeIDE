package com.foxdebug.lifecycle;

import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Log siklus hidup berbasis berkas. Satu baris per kejadian:
 * {@code 2026-11-17 14:03:22.123 pid=1234 EVENT detail}.
 * Dibatasi ~64 KB: bila melewati batas, hanya ekor terbaru yang disimpan.
 */
final class LifecycleLog {

  private static final String TAG = "WebCodeLifecycle";
  static final int MAX_BYTES = 64 * 1024;
  private static final int KEEP_BYTES = 48 * 1024;

  private final File file;
  private final File pendingFile;
  private final int pid;
  private final SimpleDateFormat format = new SimpleDateFormat(
    "yyyy-MM-dd HH:mm:ss.SSS",
    Locale.US
  );

  LifecycleLog(File dir, int pid) {
    this.file = new File(dir, "lifecycle.log");
    this.pendingFile = new File(dir, "lifecycle.pending");
    this.pid = pid;
  }

  synchronized void add(String event, String detail) {
    String line =
      format.format(new Date()) +
      " pid=" +
      pid +
      " " +
      event +
      (detail == null || detail.isEmpty() ? "" : " " + detail) +
      "\n";
    Log.i(TAG, line.trim());
    try (FileOutputStream out = new FileOutputStream(file, true)) {
      out.write(line.getBytes(StandardCharsets.UTF_8));
    } catch (IOException e) {
      Log.e(TAG, "Gagal menulis log", e);
      return;
    }
    if (file.length() > MAX_BYTES) trim();
  }

  private void trim() {
    try {
      String all = readAll();
      byte[] bytes = all.getBytes(StandardCharsets.UTF_8);
      if (bytes.length <= KEEP_BYTES) return;
      String tail = new String(
        bytes,
        bytes.length - KEEP_BYTES,
        KEEP_BYTES,
        StandardCharsets.UTF_8
      );
      int nl = tail.indexOf('\n');
      if (nl >= 0) tail = tail.substring(nl + 1);
      try (FileOutputStream out = new FileOutputStream(file, false)) {
        out.write(tail.getBytes(StandardCharsets.UTF_8));
      }
    } catch (IOException e) {
      Log.e(TAG, "Gagal memangkas log", e);
    }
  }

  synchronized String readAll() {
    if (!file.exists()) return "";
    try (FileInputStream in = new FileInputStream(file)) {
      byte[] data = new byte[(int) Math.min(file.length(), MAX_BYTES * 2L)];
      int off = 0;
      while (off < data.length) {
        int n = in.read(data, off, data.length - off);
        if (n < 0) break;
        off += n;
      }
      return new String(data, 0, off, StandardCharsets.UTF_8);
    } catch (IOException e) {
      Log.e(TAG, "Gagal membaca log", e);
      return "";
    }
  }

  /** Beberapa baris terakhir (untuk dialog), maksimum {@code lines}. */
  String tail(int lines) {
    String all = readAll();
    if (all.isEmpty()) return "";
    String[] parts = all.split("\n");
    int from = Math.max(0, parts.length - lines);
    StringBuilder sb = new StringBuilder();
    for (int i = from; i < parts.length; i++) sb.append(parts[i]).append('\n');
    return sb.toString();
  }

  /** Baris terakhir yang tidak kosong, atau null. */
  String lastLine() {
    String t = tail(1).trim();
    return t.isEmpty() ? null : t;
  }

  synchronized void clear() {
    //noinspection ResultOfMethodCallIgnored
    file.delete();
  }

  /** Tandai bahwa dialog laporan harus muncul pada pembuatan Activity berikutnya. */
  synchronized void setPending(String reason) {
    try (FileOutputStream out = new FileOutputStream(pendingFile, false)) {
      out.write(reason.getBytes(StandardCharsets.UTF_8));
    } catch (IOException e) {
      Log.e(TAG, "Gagal menulis penanda", e);
    }
  }

  /** Ambil lalu hapus penanda; null bila tidak ada. */
  synchronized String takePending() {
    if (!pendingFile.exists()) return null;
    String reason = null;
    try (FileInputStream in = new FileInputStream(pendingFile)) {
      byte[] data = new byte[(int) Math.min(pendingFile.length(), 4096L)];
      int n = in.read(data);
      reason = new String(data, 0, Math.max(n, 0), StandardCharsets.UTF_8);
    } catch (IOException e) {
      Log.e(TAG, "Gagal membaca penanda", e);
    }
    //noinspection ResultOfMethodCallIgnored
    pendingFile.delete();
    return reason == null || reason.isEmpty() ? "tidak diketahui" : reason;
  }
}
