# Uji Java server preview (bukti perbaikan v0.7.1)

- `Stress.java`: membandingkan desain lama (HashMap + Thread.sleep tanpa batas waktu) dengan `ResponseExchange`. Hasil: lama = 100 thread menggantung selamanya dan 300 entri tertimbun; baru = semua dijawab atau 504, map bersih.
- `ServerRuntimeTest.java`: menjalankan `NanoHTTPDWebserver` sungguhan dengan 150 permintaan paralel + 6 permintaan yang tak pernah dijawab. Hasil: 150/150 aset normal terlayani, jawaban tidak valid -> 500, tak dijawab -> 504 setelah 20 detik, map bersih.

Cara menjalankan (butuh JDK 17): ambil `NanoHTTPD.java` 2.3.1 (tag `nanohttpd-project-2.3.1`) dan sumber `org.json` (stleary/JSON-java, tag 20231013) dari GitHub, siapkan stub kecil untuk `android.util.Log`, `android.content.Context`, `org.apache.cordova.*`, lalu `javac` semuanya dengan `ResponseExchange.java`, `NanoHTTPDWebserver.java` dan berkas uji. Detail ada di `docs/versions/v0.7.1.md`.

## v0.7.3: `ServeFileTest.java`
Menjalankan `NanoHTTPDWebserver.serveFile` sungguhan dengan `DocumentFile` palsu: ETag valid + cocok -> 304; `lastModified()==0` + ETag cocok -> tetap 200 (bukan 304 basi); berkas hilang -> 404 (dulu 403). Butuh tambahan stub `android.net.Uri`, `android.content.Context/ContentResolver`, `android.util.Log`, `androidx.documentfile.provider.DocumentFile` dan `org.json` asli (stleary/JSON-java tag 20231013, sumber di `src/main/java/org/json`).
