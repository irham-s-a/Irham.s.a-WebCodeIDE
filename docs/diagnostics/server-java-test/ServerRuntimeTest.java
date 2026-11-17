package com.foxdebug.server;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.apache.cordova.*;
import org.json.*;

public class ServerRuntimeTest {
  static String get(int port, String path, long[] elapsedMs, int[] status) throws Exception {
    long t0 = System.nanoTime();
    HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
    c.setConnectTimeout(5000); c.setReadTimeout(60000);
    int code = c.getResponseCode(); status[0] = code;
    InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
    ByteArrayOutputStream bo = new ByteArrayOutputStream(); byte[] buf = new byte[4096]; int n;
    while (in != null && (n = in.read(buf)) > 0) bo.write(buf, 0, n);
    elapsedMs[0] = (System.nanoTime() - t0) / 1_000_000;
    return bo.toString("UTF-8");
  }

  public static void main(String[] args) throws Exception {
    final int port = 18899;
    final NanoHTTPDWebserver server = new NanoHTTPDWebserver(port, new android.content.Context());
    final CallbackContext cb = new CallbackContext();
    final ScheduledExecutorService js = Executors.newScheduledThreadPool(1);   // satu thread "JS"
    final Random rnd = new Random(7);
    cb.sink = r -> {
      JSONObject req = (JSONObject) r.message;
      final String id = req.optString("requestId"), path = req.optString("path");
      if (path.startsWith("/hang")) return;                        // JS tidak pernah menjawab
      js.schedule(() -> {
        try {
          if (path.startsWith("/bad")) { server.exchange.complete(id, "bukan-objek"); return; }
          JSONObject resp = new JSONObject().put("status", 200).put("body", "OK:" + path);
          if (!path.startsWith("/nohdr")) resp.put("headers", new JSONObject().put("Content-Type", "text/plain"));
          server.exchange.complete(id, resp);
        } catch (Exception e) { e.printStackTrace(); }
      }, rnd.nextInt(40), TimeUnit.MILLISECONDS);
    };
    server.onRequestCallbackContext = cb;
    server.start();
    Thread.sleep(300);

    ExecutorService clients = Executors.newFixedThreadPool(160);
    List<Future<String>> normal = new ArrayList<>(), hang = new ArrayList<>(), bad = new ArrayList<>(), nohdr = new ArrayList<>();
    final AtomicLong maxNormalMs = new AtomicLong();
    for (int i = 0; i < 6; i++) { final int k = i; hang.add(clients.submit(() -> { long[] t = new long[1]; int[] s = new int[1]; String b = get(port, "/hang/" + k, t, s); return s[0] + "|" + t[0] + "|" + b; })); }
    Thread.sleep(200);
    for (int i = 0; i < 150; i++) { final int k = i; normal.add(clients.submit(() -> { long[] t = new long[1]; int[] s = new int[1]; String b = get(port, "/asset/" + k + ".js", t, s); maxNormalMs.accumulateAndGet(t[0], Math::max); return s[0] + "|" + b; })); }
    for (int i = 0; i < 4; i++) { final int k = i; bad.add(clients.submit(() -> { long[] t = new long[1]; int[] s = new int[1]; String b = get(port, "/bad/" + k, t, s); return s[0] + "|" + b; })); }
    for (int i = 0; i < 4; i++) { final int k = i; nohdr.add(clients.submit(() -> { long[] t = new long[1]; int[] s = new int[1]; String b = get(port, "/nohdr/" + k, t, s); return s[0] + "|" + b; })); }

    int okNormal = 0; for (int i = 0; i < normal.size(); i++) if (normal.get(i).get(60, TimeUnit.SECONDS).equals("200|OK:/asset/" + i + ".js")) okNormal++;
    System.out.println("aset normal 200 & isi benar : " + okNormal + "/150   (terlambat terlama: " + maxNormalMs.get() + " ms, walau 6 permintaan lain menggantung)");
    int badOk = 0; for (Future<String> f : bad) { String r = f.get(60, TimeUnit.SECONDS); if (r.startsWith("500|")) badOk++; }
    System.out.println("jawaban tidak valid -> 500   : " + badOk + "/4 (bukan koneksi putus)");
    int nhOk = 0; for (Future<String> f : nohdr) { if (f.get(60, TimeUnit.SECONDS).startsWith("200|OK")) nhOk++; }
    System.out.println("jawaban tanpa header -> 200  : " + nhOk + "/4");
    System.out.println("(menunggu 6 permintaan yang tak pernah dijawab sampai batas waktu...)");
    int h504 = 0; long maxHang = 0;
    for (Future<String> f : hang) { String[] p = f.get(90, TimeUnit.SECONDS).split("\\|", 3); if (p[0].equals("504") && p[2].contains("tidak menjawab")) h504++; maxHang = Math.max(maxHang, Long.parseLong(p[1])); }
    System.out.println("tak dijawab -> 504 + pesan   : " + h504 + "/6 setelah " + maxHang + " ms");
    System.out.println("sisa entri di ResponseExchange: " + server.exchange.pendingCount());
    server.stop(); js.shutdownNow(); clients.shutdownNow(); System.exit(0);
  }
}
