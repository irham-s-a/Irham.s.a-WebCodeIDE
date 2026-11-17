package com.foxdebug.server;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.util.Log;
import androidx.documentfile.provider.DocumentFile;
import fi.iki.elonen.NanoHTTPD;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.URLConnection;
import java.util.HashMap;
import java.util.concurrent.CompletableFuture;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import org.apache.cordova.CallbackContext;
import org.apache.cordova.PluginResult;
import org.json.JSONException;
import org.json.JSONObject;

public class NanoHTTPDWebserver extends NanoHTTPD {

  // Waktu maksimum menunggu jawaban JavaScript sebelum permintaan dijawab 504.
  static final long RESPONSE_TIMEOUT_MS = 20000;

  final ResponseExchange exchange = new ResponseExchange();
  public volatile CallbackContext onRequestCallbackContext;
  Context context;

  public NanoHTTPDWebserver(int port, Context context) {
    super(port);
    this.context = context;
  }

  private String getBodyText(IHTTPSession session) {
    Map<String, String> files = new HashMap<String, String>();
    Method method = session.getMethod();
    if (Method.PUT.equals(method) || Method.POST.equals(method)) {
      try {
        session.parseBody(files);
      } catch (IOException ioe) {
        return "{}";
      } catch (ResponseException re) {
        return "{}";
      }
    }
    // get the POST body
    return files.get("postData");
  }

  /**
   * Create a request object
   * <p>
   * [ "requestId": requestUUID, " body": request.jsonObject ?? "", " headers":
   * request.headers, " method": request.method, " path": request.url.path, "
   * query": request.url.query ?? "" ]
   *
   * @param session
   * @return
   */
  private JSONObject createJSONRequest(String requestId, IHTTPSession session)
    throws JSONException {
    JSONObject jsonRequest = new JSONObject();
    jsonRequest.put("requestId", requestId);
    jsonRequest.put("body", this.getBodyText(session));
    jsonRequest.put("headers", session.getHeaders());
    jsonRequest.put("method", session.getMethod());
    jsonRequest.put("path", session.getUri());
    jsonRequest.put("query", session.getQueryParameterString());
    return jsonRequest;
  }

  private String getContentType(JSONObject responseObject) {
    JSONObject headers = responseObject.optJSONObject("headers");
    if (headers != null && headers.has("Content-Type")) {
      return headers.optString("Content-Type", "text/plain");
    }
    return "text/plain";
  }

  private Response newFixedFileResponse(DocumentFile file, String mime)
    throws FileNotFoundException, IOException {
    Response res;
    res =
      newFixedLengthResponse(
        Response.Status.OK,
        mime,
        getInputStream(file),
        (int) file.length()
      );
    res.addHeader("Accept-Ranges", "bytes");
    return res;
  }

  Response serveFile(
    Map<String, String> header,
    DocumentFile file,
    String mime
  ) {
    Response res;
    try {
      // Calculate etag
      long fileLen = file.length();
      String path = file.getUri().toString();
      String etag = Integer.toHexString(
        (path + file.lastModified() + "" + fileLen).hashCode()
      );

      // Support (simple) skipping:
      long startFrom = 0;
      long endAt = -1;
      String range = header.get("range");
      if (range != null) {
	        if (range.startsWith("bytes=")) {
	          range = range.substring("bytes=".length());
	          int minus = range.indexOf('-');
	          try {
	            if (minus > 0) {
	              startFrom = Long.parseLong(range.substring(0, minus));
	              endAt = Long.parseLong(range.substring(minus + 1));
	            }
	          } catch (NumberFormatException error) {
	            Log.w("NanoHTTPDWebserver", "Invalid range header: " + range, error);
	          }
	        }
	      }

      // Berkas dari SAF/content URI sering melapor lastModified() == 0; ETag-nya
      // hanya bergantung pada panjang berkas, jadi suntingan yang panjangnya sama
      // akan dijawab 304 dan browser menampilkan versi lama. ETag tak andal diabaikan.
      boolean etagReliable = file.lastModified() != 0L;

      // get if-range header. If present, it must match etag or else we
      // should ignore the range request
      String ifRange = etagReliable ? header.get("if-range") : null;
      boolean headerIfRangeMissingOrMatching =
        (ifRange == null || etag.equals(ifRange));

      String ifNoneMatch = etagReliable ? header.get("if-none-match") : null;
      boolean headerIfNoneMatchPresentAndMatching =
        ifNoneMatch != null &&
        ("*".equals(ifNoneMatch) || ifNoneMatch.equals(etag));

      if (
        headerIfRangeMissingOrMatching &&
        range != null &&
        startFrom >= 0 &&
        startFrom < fileLen
      ) {
        // range request that matches current etag
        // and the startFrom of the range is satisfiable
        if (headerIfNoneMatchPresentAndMatching) {
          // range request that matches current etag
          // and the startFrom of the range is satisfiable
          // would return range from file
          // respond with not-modified
          res = newFixedLengthResponse(Response.Status.NOT_MODIFIED, mime, "");
          res.addHeader("ETag", etag);
        } else {
          if (endAt < 0) {
            endAt = fileLen - 1;
          }
          long newLen = endAt - startFrom + 1;
          if (newLen < 0) {
            newLen = 0;
          }

          InputStream is = getInputStream(file);
          is.skip(startFrom);

          res =
            newFixedLengthResponse(
              Response.Status.PARTIAL_CONTENT,
              mime,
              is,
              newLen
            );
          res.addHeader("Accept-Ranges", "bytes");
          res.addHeader("Content-Length", "" + newLen);

          String contentRange =
            "bytes " + startFrom + "-" + endAt + "/" + fileLen;
          res.addHeader("Content-Range", contentRange);
          res.addHeader("ETag", etag);
        }
      } else {
        if (
          headerIfRangeMissingOrMatching &&
          range != null &&
          startFrom >= fileLen
        ) {
          // return the size of the file
          // 4xx responses are not trumped by if-none-match
          res =
            newFixedLengthResponse(
              Response.Status.RANGE_NOT_SATISFIABLE,
              NanoHTTPD.MIME_PLAINTEXT,
              ""
            );
          res.addHeader("Content-Range", "bytes */" + fileLen);
          res.addHeader("ETag", etag);
        } else if (range == null && headerIfNoneMatchPresentAndMatching) {
          // full-file-fetch request
          // would return entire file
          // respond with not-modified
          res = newFixedLengthResponse(Response.Status.NOT_MODIFIED, mime, "");
          res.addHeader("ETag", etag);
        } else if (
          !headerIfRangeMissingOrMatching && headerIfNoneMatchPresentAndMatching
        ) {
          // range request that doesn't match current etag
          // would return entire (different) file
          // respond with not-modified

          res = newFixedLengthResponse(Response.Status.NOT_MODIFIED, mime, "");
          res.addHeader("ETag", etag);
        } else {
          // supply the file
          res = newFixedFileResponse(file, mime);
          res.addHeader("Content-Length", "" + fileLen);
          res.addHeader("ETag", etag);
        }
      }
    } catch (Exception e) {
      String message = e.getMessage() == null ? e.toString() : e.getMessage();
      Log.w("NanoHTTPDWebserver", "serveFile gagal: " + message, e);
      // Dulu membandingkan nama kelas lengkap dengan "FileNotFoundException" (selalu
      // salah), sehingga berkas yang tidak ada dijawab 403 alih-alih 404.
      if (e instanceof FileNotFoundException) res =
        newFixedLengthResponse(
          Response.Status.NOT_FOUND,
          NanoHTTPD.MIME_PLAINTEXT,
          message
        ); else res =
        newFixedLengthResponse(
          Response.Status.FORBIDDEN,
          NanoHTTPD.MIME_PLAINTEXT,
          message
        );
    }

    return res;
  }

  /** NanoHTTPD 2.3.1 tidak punya konstanta 504, jadi didefinisikan sendiri. */
  private static final Response.IStatus GATEWAY_TIMEOUT =
    new Response.IStatus() {
      @Override
      public String getDescription() {
        return "504 Gateway Timeout";
      }

      @Override
      public int getRequestStatus() {
        return 504;
      }
    };

  private Response plain(Response.IStatus status, String text) {
    return newFixedLengthResponse(status, "text/plain; charset=utf-8", text);
  }

  @Override
  public Response serve(IHTTPSession session) {
    final String requestUUID = UUID.randomUUID().toString();
    final String uri = session.getUri();

    CompletableFuture<Object> future = exchange.expect(requestUUID);
    try {
      CallbackContext callback = this.onRequestCallbackContext;
      if (callback == null) {
        exchange.cancel(requestUUID);
        return plain(
          Response.Status.SERVICE_UNAVAILABLE,
          "WebCode IDE: penangan permintaan belum terpasang."
        );
      }
      PluginResult pluginResult = new PluginResult(
        PluginResult.Status.OK,
        this.createJSONRequest(requestUUID, session)
      );
      pluginResult.setKeepCallback(true);
      callback.sendPluginResult(pluginResult);
    } catch (Throwable e) {
      exchange.cancel(requestUUID);
      Log.e("NanoHTTPDWebserver", "Gagal meneruskan permintaan " + uri, e);
      return plain(
        Response.Status.INTERNAL_ERROR,
        "WebCode IDE: gagal meneruskan permintaan " + uri + " ke aplikasi."
      );
    }

    Object answer;
    try {
      answer = exchange.await(requestUUID, future, RESPONSE_TIMEOUT_MS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return plain(Response.Status.INTERNAL_ERROR, "Permintaan dibatalkan.");
    }

    if (answer == null) {
      Log.w(
        "NanoHTTPDWebserver",
        "JavaScript tidak menjawab " + uri + " dalam " + RESPONSE_TIMEOUT_MS + " ms"
      );
      return plain(
        GATEWAY_TIMEOUT,
        "WebCode IDE: aplikasi tidak menjawab permintaan " +
        uri +
        " dalam " +
        (RESPONSE_TIMEOUT_MS / 1000) +
        " detik. Buka aplikasi lalu muat ulang halaman."
      );
    }

    try {
      if (answer instanceof JSONObject) {
        Response response = buildResponse(session, (JSONObject) answer);
        if (response != null) return response;
      }
    } catch (Throwable e) {
      Log.e("NanoHTTPDWebserver", "Jawaban tidak valid untuk " + uri, e);
    }
    return plain(
      Response.Status.INTERNAL_ERROR,
      "WebCode IDE: jawaban tidak valid untuk " + uri
    );
  }

  /** Menyusun Response dari jawaban JavaScript. Tidak pernah melempar. */
  private Response buildResponse(IHTTPSession session, JSONObject responseObject)
    throws JSONException {
    Response response;
    if (responseObject.has("path")) {
      String path = responseObject.getString("path");
      DocumentFile file = getFile(path);
      String mimeType = URLConnection.guessContentTypeFromName(path);
      response = serveFile(session.getHeaders(), file, mimeType);
    } else {
      Response.Status status = Response.Status.lookup(
        responseObject.optInt("status", 200)
      );
      if (status == null) status = Response.Status.INTERNAL_ERROR;
      response =
        newFixedLengthResponse(
          status,
          getContentType(responseObject),
          responseObject.optString("body", "")
        );
    }

    // Server preview untuk pengembangan: browser harus selalu memvalidasi ulang
    // (JavaScript boleh menimpa lewat headers).
    if (response != null) response.addHeader("Cache-Control", "no-cache");

    JSONObject headers = responseObject.optJSONObject("headers");
    if (response != null && headers != null) {
      Iterator<String> keys = headers.keys();
      while (keys.hasNext()) {
        String key = keys.next();
        response.addHeader(key, headers.optString(key, ""));
      }
    }
    return response;
  }

  private DocumentFile getFile(String filePath) {
    Uri fileUri = Uri.parse(filePath);
    DocumentFile documentFile = null;
    if (filePath.matches("file:///(.*)")) {
      File file = new File(fileUri.getPath());
      documentFile = DocumentFile.fromFile(file);
    } else {
      documentFile =
        DocumentFile.fromSingleUri(this.context, Uri.parse(filePath));
    }

    return documentFile;
  }

  private InputStream getInputStream(DocumentFile file)
    throws FileNotFoundException, IOException {
    Uri uri = file.getUri();
    ContentResolver contentResolver = context.getContentResolver();
    return contentResolver.openInputStream(uri);
  }

  private JSONObject getJSONObject(JSONObject ob, String key) {
    JSONObject jsonObject = null;
    try {
      jsonObject = ob.getJSONObject(key);
    } catch (JSONException e) {
      Log.w("NanoHTTPDWebserver", "Missing or invalid JSON object for key: " + key, e);
    }
    return jsonObject;
  }
}
