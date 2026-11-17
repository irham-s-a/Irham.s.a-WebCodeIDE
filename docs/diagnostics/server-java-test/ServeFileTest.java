package com.foxdebug.server;
import androidx.documentfile.provider.DocumentFile;
import fi.iki.elonen.NanoHTTPD;
import java.util.*;
public class ServeFileTest {
  static void check(boolean c,String m){ if(!c){System.out.println("FAIL: "+m);System.exit(1);} System.out.println("ok: "+m);}
  static DocumentFile f(String uri,long len,long mod){ return new DocumentFile(){ public long length(){return len;} public long lastModified(){return mod;} public android.net.Uri getUri(){return android.net.Uri.parse(uri);} }; }
  public static void main(String[] a) throws Exception {
    NanoHTTPDWebserver s = new NanoHTTPDWebserver(18991, new android.content.Context());
    // ETag asli dihitung sama seperti server
    String etagOk = Integer.toHexString(("file:///a.css"+1000L+""+3L).hashCode());
    String etagZero = Integer.toHexString(("file:///b.css"+0L+""+3L).hashCode());
    Map<String,String> h = new HashMap<>();
    NanoHTTPD.Response r = s.serveFile(h, f("file:///a.css",3,1000L), "text/css");
    check(r.getStatus()==NanoHTTPD.Response.Status.OK, "tanpa If-None-Match -> 200");
    h.put("if-none-match", etagOk);
    r = s.serveFile(h, f("file:///a.css",3,1000L), "text/css");
    check(r.getStatus()==NanoHTTPD.Response.Status.NOT_MODIFIED, "lastModified valid + ETag cocok -> 304");
    h.put("if-none-match", etagZero);
    r = s.serveFile(h, f("file:///b.css",3,0L), "text/css");
    check(r.getStatus()==NanoHTTPD.Response.Status.OK, "lastModified=0 + ETag cocok -> TETAP 200 (bukan 304 basi)");
    h.clear();
    r = s.serveFile(h, f("file:///missing.css",3,5L), "text/css");
    check(r.getStatus()==NanoHTTPD.Response.Status.NOT_FOUND, "berkas hilang -> 404, status="+r.getStatus());
    System.out.println("SEMUA LULUS");
  }
}
