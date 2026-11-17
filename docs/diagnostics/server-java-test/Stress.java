package com.foxdebug.server;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public class Stress {
  // ---- desain LAMA (salinan logika Acode): HashMap + Thread.sleep(1) tanpa batas waktu ----
  static Object oldWait(HashMap<String,Object> responses, String id) {
    while (!responses.containsKey(id)) { try { Thread.sleep(1); } catch (InterruptedException e) {} }
    return responses.get(id);
  }

  public static void main(String[] a) throws Exception {
    int N = 400;
    // ===== Skenario 1: semua dijawab, banyak thread menunggu bersamaan =====
    ResponseExchange ex = new ResponseExchange();
    ExecutorService pool = Executors.newFixedThreadPool(N);
    List<Future<Object>> fs = new ArrayList<>();
    List<String> ids = new ArrayList<>();
    for (int i = 0; i < N; i++) {
      final String id = "r" + i; ids.add(id);
      final CompletableFuture<Object> f = ex.expect(id);
      fs.add(pool.submit(() -> ex.await(id, f, 5000)));
    }
    Collections.shuffle(ids);                       // jawaban datang acak, dari satu thread "Cordova"
    for (String id : ids) { ex.complete(id, "ok:" + id); if (Math.random() < 0.3) Thread.sleep(1); }
    int ok = 0; for (int i = 0; i < N; i++) if (("ok:r" + i).equals(fs.get(i).get(10, TimeUnit.SECONDS))) ok++;
    System.out.println("BARU  skenario 1 (semua dijawab, acak): " + ok + "/" + N + " benar, tersisa di map=" + ex.pendingCount());

    // ===== Skenario 2: sebagian permintaan TIDAK pernah dijawab (mis. JS macet / error) =====
    ExecutorService pool2 = Executors.newFixedThreadPool(N);
    List<Future<Object>> g = new ArrayList<>();
    for (int i = 0; i < N; i++) {
      final String id = "q" + i;
      final CompletableFuture<Object> f = ex.expect(id);
      g.add(pool2.submit(() -> ex.await(id, f, 800)));
      if (i % 4 != 0) ex.complete(id, "ok");        // 25% tidak pernah dijawab
    }
    Thread.sleep(3000);
    int answered = 0, timedOut = 0, hung = 0;
    for (Future<Object> f : g) { if (!f.isDone()) { hung++; continue; } Object r = f.get(); if (r == null) timedOut++; else answered++; }
    System.out.println("BARU  skenario 2 (25% tak dijawab): dijawab=" + answered + " habis-waktu(504)=" + timedOut + " MENGGANTUNG=" + hung + " tersisa di map=" + ex.pendingCount());

    // ===== LAMA, skenario yang sama =====
    HashMap<String,Object> old = new HashMap<>();
    ExecutorService pool3 = Executors.newFixedThreadPool(N);
    List<Future<Object>> h = new ArrayList<>();
    for (int i = 0; i < N; i++) {
      final String id = "q" + i;
      h.add(pool3.submit(() -> oldWait(old, id)));
      if (i % 4 != 0) synchronized (old) { old.put(id, "ok"); }
    }
    Thread.sleep(3000);
    int a2 = 0, hung2 = 0;
    for (Future<Object> f : h) { if (f.isDone()) a2++; else hung2++; }
    System.out.println("LAMA  skenario 2 (25% tak dijawab): dijawab=" + a2 + " MENGGANTUNG=" + hung2 + " | map tidak pernah dibersihkan, ukuran=" + old.size());
    System.exit(0);
  }
}
