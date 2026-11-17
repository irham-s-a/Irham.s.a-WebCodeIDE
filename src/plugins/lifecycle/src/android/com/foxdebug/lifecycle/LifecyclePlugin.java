package com.foxdebug.lifecycle;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.view.ViewGroup;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.cordova.CallbackContext;
import org.apache.cordova.CordovaInterface;
import org.apache.cordova.CordovaPlugin;
import org.apache.cordova.CordovaWebView;
import org.json.JSONArray;

/**
 * Mencatat siklus hidup app dan memulihkan layar hitam.
 *
 * <ul>
 *   <li>onRenderProcessGone: proses renderer WebView mati -> catat, buat ulang Activity.
 *   <li>Pemeriksaan kesehatan di onResume bila app berada di latar belakang cukup lama.
 *   <li>Dialog yang dapat disalin hanya muncul bila ada kejadian abnormal.
 * </ul>
 */
public class LifecyclePlugin extends CordovaPlugin {

  private static final String TAG = "WebCodeLifecycle";

  /** Jeda minimum di latar belakang sebelum pemeriksaan kesehatan dijalankan. */
  private static final long HEALTH_MIN_GAP_MS = 20_000L;
  /** Batas waktu jawaban probe JavaScript. */
  private static final long PROBE_TIMEOUT_MS = 4_000L;
  /** Jeda antar percobaan probe. */
  private static final long PROBE_RETRY_MS = 2_000L;
  /** Pemulihan otomatis paling sering satu kali per jangka ini (seumur proses). */
  private static final long RECOVER_MIN_INTERVAL_MS = 20_000L;
  /** Berapa baris log ditampilkan di dialog otomatis. */
  private static final int DIALOG_LINES = 40;
  /** Ukuran maksimum log yang dikirim ke JavaScript. */
  private static final int JS_LOG_CHARS = 32 * 1024;

  /**
   * Probe: mengembalikan "h=1|0;r=1|0|-;b=1|0".
   * h = elemen header halaman utama ada, r = requestAnimationFrame dari probe
   * sebelumnya sempat berjalan ("-" bila belum ada probe sebelumnya), b = body ada.
   */
  private static final String PROBE_JS =
    "(function(){try{" +
    "var r='-';" +
    "if(typeof window.__wcTick0==='number'){" +
    "r=((window.__wcTick||0)>=window.__wcTick0)?'1':'0';}" +
    "window.__wcTick0=Date.now();" +
    "requestAnimationFrame(function(){window.__wcTick=Date.now();});" +
    "var h=document.querySelector('wc-page#root > header')?'1':'0';" +
    "var b=document.body?'1':'0';" +
    "return 'h='+h+';r='+r+';b='+b;" +
    "}catch(e){return 'err:'+e;}})()";

  /** Waktu pemulihan terakhir; statis karena instance plugin ikut dibuat ulang. */
  private static long lastRecoverAt = 0L;

  private final Handler handler = new Handler(Looper.getMainLooper());
  private Activity activity;
  private LifecycleLog log;
  private ComponentCallbacks2 callbacks;
  private long pausedAt = 0L;
  private int checkToken = 0;
  private int failCount = 0;

  @Override
  public void initialize(CordovaInterface cordova, CordovaWebView webView) {
    super.initialize(cordova, webView);
    activity = cordova.getActivity();
    int pid = Process.myPid();
    log = new LifecycleLog(activity.getFilesDir(), pid);

    // Proses sebelumnya mati tanpa DESTROY? (dimatikan sistem / crash / swipe dari recent)
    String last = log.lastLine();
    if (last != null) {
      String[] t = last.split(" ");
      // format: <tanggal> <jam> pid=N EVENT ...
      if (t.length >= 4 && t[2].startsWith("pid=")) {
        String lastPid = t[2].substring(4);
        String lastEvent = t[3];
        if (!lastEvent.equals("DESTROY") && !lastPid.equals(String.valueOf(pid))) {
          log.add("PREV_PROC_DIED", "last=" + lastEvent + " lastpid=" + lastPid);
        }
      }
    }

    log.add("INIT", deviceInfo());
    registerCallbacks();

    final String pending = log.takePending();
    if (pending != null) {
      handler.postDelayed(
        () ->
          showLogDialog(
            "Tampilan dipulihkan",
            "Penyebab: " + pending + "\n\n" + log.tail(DIALOG_LINES),
            false
          ),
        1500L
      );
    }
  }

  private String deviceInfo() {
    StringBuilder sb = new StringBuilder();
    sb.append("model=").append(Build.MODEL);
    sb.append(" sdk=").append(Build.VERSION.SDK_INT);
    try {
      if (Build.VERSION.SDK_INT >= 26) {
        android.content.pm.PackageInfo pkg = WebView.getCurrentWebViewPackage();
        if (pkg != null) {
          sb.append(" webview=").append(pkg.packageName).append('/').append(pkg.versionName);
        }
      }
    } catch (Throwable ignored) {
      // informasi tambahan saja
    }
    return sb.toString();
  }

  private String memInfo() {
    try {
      ActivityManager am = (ActivityManager) activity.getSystemService(
        Context.ACTIVITY_SERVICE
      );
      if (am == null) return "mem=?";
      ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
      am.getMemoryInfo(mi);
      return (
        "avail=" + (mi.availMem / (1024 * 1024)) + "MB low=" + mi.lowMemory
      );
    } catch (Throwable t) {
      return "mem=?";
    }
  }

  private static String trimLevelName(int level) {
    switch (level) {
      case 5:
        return "RUNNING_MODERATE";
      case 10:
        return "RUNNING_LOW";
      case 15:
        return "RUNNING_CRITICAL";
      case 20:
        return "UI_HIDDEN";
      case 40:
        return "BACKGROUND";
      case 60:
        return "MODERATE";
      case 80:
        return "COMPLETE";
      default:
        return String.valueOf(level);
    }
  }

  private void registerCallbacks() {
    callbacks =
      new ComponentCallbacks2() {
        @Override
        public void onTrimMemory(int level) {
          log.add("TRIM", "level=" + trimLevelName(level) + " " + memInfo());
        }

        @Override
        public void onConfigurationChanged(Configuration newConfig) {
          // tidak dicatat: terlalu berisik
        }

        @Override
        public void onLowMemory() {
          log.add("LOW_MEMORY", memInfo());
        }
      };
    try {
      activity.getApplicationContext().registerComponentCallbacks(callbacks);
    } catch (Throwable t) {
      Log.e(TAG, "Gagal mendaftarkan ComponentCallbacks2", t);
      callbacks = null;
    }
  }

  // --- siklus hidup -------------------------------------------------------

  @Override
  public void onStart() {
    log.add("START", null);
  }

  @Override
  public void onStop() {
    log.add("STOP", null);
  }

  @Override
  public void onPause(boolean multitasking) {
    pausedAt = SystemClock.elapsedRealtime();
    checkToken++; // batalkan pemeriksaan yang sedang berjalan
    log.add("PAUSE", "multitasking=" + multitasking);
  }

  @Override
  public void onResume(boolean multitasking) {
    long gap = pausedAt == 0L ? 0L : SystemClock.elapsedRealtime() - pausedAt;
    log.add("RESUME", "gap=" + (gap / 1000) + "s");
    if (gap >= HEALTH_MIN_GAP_MS) startHealthCheck(gap);
  }

  @Override
  public void onDestroy() {
    checkToken++;
    handler.removeCallbacksAndMessages(null);
    log.add(
      "DESTROY",
      "finishing=" +
      activity.isFinishing() +
      " changingConfig=" +
      activity.isChangingConfigurations()
    );
    if (callbacks != null) {
      try {
        activity.getApplicationContext().unregisterComponentCallbacks(callbacks);
      } catch (Throwable ignored) {
        // sudah terlepas
      }
      callbacks = null;
    }
  }

  // --- renderer mati --------------------------------------------------------

  @Override
  public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
    // Hanya WebView utama milik Cordova; WebView lain (preview, browser) punya klien sendiri.
    if (webView == null || view != webView.getView()) return false;

    boolean crashed = false;
    int priority = -1;
    try {
      crashed = detail.didCrash();
      priority = detail.rendererPriorityAtExit();
    } catch (Throwable ignored) {
      // tetap catat
    }
    log.add(
      "RENDERER_GONE",
      "didCrash=" + crashed + " priority=" + priority + " " + memInfo()
    );
    return recover(
      "proses renderer WebView mati (" +
      (crashed ? "crash" : "dimatikan sistem, kemungkinan kehabisan memori") +
      ")"
    );
  }

  /**
   * Buat ulang Activity. Mengembalikan true bila pemulihan dijalankan; false bila
   * ditolak (terlalu sering) sehingga sistem menangani sendiri.
   */
  private boolean recover(String reason) {
    long now = SystemClock.elapsedRealtime();
    if (lastRecoverAt != 0L && now - lastRecoverAt < RECOVER_MIN_INTERVAL_MS) {
      log.add("RECOVER_SKIPPED", "terlalu sering; reason=" + reason);
      return false;
    }
    lastRecoverAt = now;
    log.add("RECOVER", reason);
    log.setPending(reason);
    activity.runOnUiThread(() -> {
      try {
        activity.recreate();
      } catch (Throwable t) {
        log.add("RECOVER_FAILED", String.valueOf(t));
      }
    });
    return true;
  }

  // --- pemeriksaan kesehatan -----------------------------------------------

  private void startHealthCheck(long gapMs) {
    final int token = ++checkToken;
    failCount = 0;
    log.add("HEALTH_START", "gap=" + (gapMs / 1000) + "s " + memInfo());
    runProbe(token, 1);
  }

  private void runProbe(final int token, final int attempt) {
    if (token != checkToken) return;
    final AtomicBoolean answered = new AtomicBoolean(false);
    final Runnable timeout = () -> {
      if (answered.compareAndSet(false, true)) onProbeResult(token, attempt, null);
    };
    handler.postDelayed(timeout, PROBE_TIMEOUT_MS);
    try {
      webView
        .getEngine()
        .evaluateJavascript(
          PROBE_JS,
          value ->
            handler.post(() -> {
              if (answered.compareAndSet(false, true)) {
                handler.removeCallbacks(timeout);
                onProbeResult(token, attempt, value);
              }
            })
        );
    } catch (Throwable t) {
      if (answered.compareAndSet(false, true)) {
        handler.removeCallbacks(timeout);
        onProbeResult(token, attempt, "err:" + t);
      }
    }
  }

  private void scheduleRetry(final int token, final int next) {
    handler.postDelayed(() -> runProbe(token, next), PROBE_RETRY_MS);
  }

  private void onProbeResult(int token, int attempt, String value) {
    if (token != checkToken) return;
    boolean failed = value == null || value.equals("null") || value.contains("err:");
    if (failed) {
      failCount++;
      log.add("HEALTH_FAIL", "attempt=" + attempt + " value=" + value);
      if (failCount >= 2) {
        recover("pemeriksaan kesehatan: JavaScript tidak menjawab (" + value + ")");
        return;
      }
      scheduleRetry(token, attempt + 1);
      return;
    }
    boolean header = value.contains("h=1");
    if (header) {
      log.add("HEALTH_OK", "attempt=" + attempt + " " + value);
      return;
    }
    boolean rafDead = value.contains("r=0");
    if (attempt >= 2) {
      if (rafDead) {
        log.add("HEALTH_FAIL", "attempt=" + attempt + " header hilang, rAF mati " + value);
        recover("pemeriksaan kesehatan: halaman kosong dan tidak merender (" + value + ")");
      } else {
        log.add("HEALTH_WARN", "attempt=" + attempt + " header hilang, rAF hidup " + value);
      }
      return;
    }
    log.add("HEALTH_WARN", "attempt=" + attempt + " header belum ada " + value);
    scheduleRetry(token, attempt + 1);
  }

  // --- dialog ----------------------------------------------------------------

  private void showLogDialog(
    final String title,
    final String body,
    final boolean offerRecreate
  ) {
    activity.runOnUiThread(() -> {
      if (activity.isFinishing()) return;
      try {
        int pad = (int) (16 * activity.getResources().getDisplayMetrics().density);
        TextView text = new TextView(activity);
        text.setText(body);
        text.setTextIsSelectable(true);
        text.setTextSize(11);
        text.setTypeface(Typeface.MONOSPACE);
        text.setPadding(pad, pad, pad, pad);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(
          text,
          new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
          )
        );
        AlertDialog.Builder b = new AlertDialog.Builder(activity)
          .setTitle(title)
          .setView(scroll)
          .setPositiveButton("Salin", (d, w) -> {
            ClipboardManager cm = (ClipboardManager) activity.getSystemService(
              Context.CLIPBOARD_SERVICE
            );
            if (cm != null) {
              cm.setPrimaryClip(ClipData.newPlainText("lifecycle", title + "\n\n" + body));
              Toast.makeText(activity, "Log disalin", Toast.LENGTH_SHORT).show();
            }
          })
          .setNegativeButton("Tutup", null);
        if (offerRecreate) {
          b.setNeutralButton("Muat ulang tampilan", (d, w) -> manualRecreate());
        }
        b.show();
      } catch (Throwable t) {
        Log.e(TAG, "Tidak bisa menampilkan dialog", t);
      }
    });
  }

  private void manualRecreate() {
    log.add("RECOVER_MANUAL", null);
    activity.runOnUiThread(() -> activity.recreate());
  }

  // --- API JavaScript ----------------------------------------------------------

  @Override
  public boolean execute(String action, JSONArray args, CallbackContext callbackContext) {
    switch (action) {
      case "getLog":
        {
          String all = log.readAll();
          if (all.length() > JS_LOG_CHARS) all = all.substring(all.length() - JS_LOG_CHARS);
          callbackContext.success(all);
          return true;
        }
      case "showLog":
        {
          String all = log.tail(200);
          showLogDialog(
            "Log siklus hidup",
            all.isEmpty() ? "(log kosong)" : all,
            true
          );
          callbackContext.success();
          return true;
        }
      case "recreate":
        manualRecreate();
        callbackContext.success();
        return true;
      case "clearLog":
        log.clear();
        callbackContext.success();
        return true;
      default:
        return false;
    }
  }
}
