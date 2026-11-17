package com.foxdebug.server;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Serah-terima jawaban antara thread server (NanoHTTPD) dan JavaScript.
 *
 * Irham.s.a WebCode IDE (v0.7.1). Menggantikan HashMap biasa + perulangan
 * `Thread.sleep(1)` milik Acode, yang punya tiga kelemahan:
 *  1. tanpa batas waktu: satu permintaan yang tidak pernah dijawab JS
 *     menggantung selamanya (browser menunggu terus, aset lain ikut macet);
 *  2. jawaban tidak pernah dihapus dari map (kebocoran memori);
 *  3. HashMap tidak aman dipakai banyak thread sekaligus.
 *
 * Kelas ini murni Java (tanpa Android) supaya bisa diuji di JVM.
 */
final class ResponseExchange {

  private final ConcurrentHashMap<String, CompletableFuture<Object>> pending =
    new ConcurrentHashMap<>();

  /** Didaftarkan SEBELUM permintaan diteruskan ke JavaScript. */
  CompletableFuture<Object> expect(String requestId) {
    CompletableFuture<Object> future = new CompletableFuture<>();
    pending.put(requestId, future);
    return future;
  }

  /**
   * Dipanggil saat JavaScript mengirim jawaban.
   * @return false jika tidak ada yang menunggu (jawaban terlambat/ganda).
   */
  boolean complete(String requestId, Object response) {
    CompletableFuture<Object> future = pending.get(requestId);
    return future != null && future.complete(response);
  }

  /** Membatalkan pendaftaran (mis. gagal meneruskan permintaan ke JS). */
  void cancel(String requestId) {
    pending.remove(requestId);
  }

  /**
   * Menunggu jawaban sampai batas waktu.
   * @return jawaban, atau null jika habis waktu atau gagal.
   */
  Object await(
    String requestId,
    CompletableFuture<Object> future,
    long timeoutMillis
  ) throws InterruptedException {
    try {
      return future.get(timeoutMillis, TimeUnit.MILLISECONDS);
    } catch (TimeoutException | ExecutionException e) {
      return null;
    } finally {
      pending.remove(requestId);
    }
  }

  int pendingCount() {
    return pending.size();
  }
}
