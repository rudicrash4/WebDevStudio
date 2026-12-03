# WebDev Studio

**Local Web Development Environment untuk Android** — impor proyek web dari penyimpanan HP,
jalankan lewat HTTP server / Node.js bawaan aplikasi, lalu uji di browser internal (WebView)
atau browser eksternal. Tanpa Termux, tanpa upload ke internet.

- Kotlin · Jetpack Compose · Material 3 (dark theme utama) · Coroutines · Storage Access Framework
- Output: `app-debug.apk` dari GitHub Actions (tidak perlu Android Studio)

> **Status:** APK dibangun lewat GitHub Actions dan sudah dijalankan di perangkat (Static Hosting, deteksi Node.js terbukti).
> Yang masih perlu diverifikasi di perangkat: `npm --version` / `npm install` (jika gagal, **Settings → Runtime Node.js**
> kini menampilkan galat asli dari npm), binding native Vite 8 di Android. Lihat [Keterbatasan](#keterbatasan).

## Fitur

| Area | Implementasi |
|---|---|
| Import folder | `ACTION_OPEN_DOCUMENT_TREE` + `takePersistableUriPermission` (read-only) |
| Import ZIP | Ringkasan arsip, ekstraksi ke penyimpanan aplikasi, proteksi **ZIP Slip**, batas ukuran/jumlah file |
| Analisis proyek | Membaca isi `package.json` (deps, scripts), `vite.config.*`, `index.html`, file `.wasm`, manifest/service worker → HTML, JS, TS, React, Vue, Vite, Three.js, Node/Express, PWA, WebAssembly |
| Mode hosting | **Static** (tanpa Node), **Development** (Vite/framework dev server), **Backend** (Node/Express), atau "tidak didukung" dengan penjelasan |
| Static HTTP server | GET/HEAD, Range (206/416), MIME benar (ES module, `application/wasm`, glb, font, mp4/mp3…), ETag/304, redirect folder, bind `127.0.0.1`, anti directory-traversal, SPA fallback (opsional) |
| Node.js runtime | Binary `node` + `npm` Android arm64 sungguhan (lihat bawah), `npm install`, `npm run <script>`, Vite, Express, stdout/stderr langsung ke Server Console |
| Browser internal | Toolbar ringkas satu baris (✕, alamat, ⟳, ⋮) yang menghormati status bar/navigation bar; menu ⋮: back/forward, ukuran layar, DevTools, layar penuh, mode desktop, JS on/off, hapus cache, buka eksternal; DevTools sebagai **panel bawah** (CONSOLE · NETWORK · SERVER · ERRORS); file picker, video fullscreen |
| Editor live | Ikon pensil di toolbar browser membuka editor kode di bawah (potret) atau di samping (landscape) preview: pilih file, ketik, simpan otomatis → halaman Static memuat ulang, Vite lewat HMR |
| Landscape web | Menu ⋮ → Landscape: web dirender sebagai layar landscape walau perangkat potret (view diputar 90°, `screen.orientation`/`window.orientation`/`screen.width·height` dan `orientation.lock()` dipalsukan agar web mendeteksi landscape); pada preset perangkat, lebar/tinggi ditukar. UI utama memakai navigation rail di landscape |
| Ukuran layar | Preset ponsel/tablet/laptop/desktop + ukuran kustom (px CSS), putar, skala otomatis agar muat; UA desktop otomatis untuk lebar ≥ 900 |
| Editor kode | Ketuk file di Explorer untuk mengedit (pewarnaan sintaks JS/TS/JSON/HTML/CSS, nomor baris, undo/redo, baris tombol karakter cepat); buat file/folder, ganti nama, hapus lewat menu ⋮; perubahan SAF ditulis ke folder asli (butuh izin tulis — impor ulang folder lama sekali) dan disalin ke workspace Node agar HMR melihatnya |
| Data web | Menu browser: **Hapus data web** (cache, service worker, Cache API, localStorage, IndexedDB, cookie). Setelah file diubah di editor, halaman Static dimuat ulang otomatis tanpa cache/service worker lama (opsi: hapus semua data) |
| GitHub Uploader | Tab **GitHub**: pilih file (banyak) dan/atau folder apa pun → satu commit ke repo (link .git + username + token). **Git LFS** untuk file besar: batas MB + daftar ekstensi; aplikasi menghitung SHA-256, memakai LFS batch API (upload + verify), mengunggah pointer dan memperbarui `.gitattributes`. Tanpa LFS file > 25 MB dilewati |
| GitHub (proyek) | Hubungkan dengan Personal Access Token (disimpan terenkripsi Android Keystore); unggah proyek sebagai satu commit lewat Git Data API ke repo yang ada/baru; melewati file yang tidak berubah; mengecualikan `node_modules`, `.git`, `.env*`, `*.pem`, `*.key`; tidak menghapus file di repo |
| Developer tools | Console (console.*, exception, resource error), Network Monitor (server + fetch/XHR), Error Viewer (tipe, pesan, file, baris, stack) |
| Server Manager | START / STOP / RESTART / PREVIEW, status **RUNNING hanya setelah port benar-benar menerima koneksi TCP** |
| Lifecycle | Foreground Service + notifikasi + tombol "Stop semua"; semua proses anak (mis. esbuild) dihentikan saat Stop / app di-swipe |
| Multi-proyek | SQLite; port tetap per proyek (origin WebView konsisten → IndexedDB / Cache API / Service Worker bertahan); maks. 2 server Node bersamaan |
| Compatibility Test | Halaman uji bawaan: JS, ES Modules, WebGL, WebAssembly (+MIME), Canvas, IndexedDB, Cache API, Service Worker, WebSocket, Web Audio, video, pointer, multitouch, fullscreen, file picker |

## Arsitektur

```
app/src/main/java/id/webdev/studio/
├── MainActivity.kt, WebDevApp.kt
├── ui/            Theme, Screens (Home, Project Manager, Servers, Settings, dialog import), AppViewModel
├── explorer/      File Explorer (pohon lazy, ukuran file, viewer teks, refresh) — read-only
├── browser/       BrowserScreen (WebView + DevTools panels)
├── projects/      ProjectAnalyzer, ZipImporter, WorkspaceSync
├── fs/            ProjectFs (SafFs, FileFs, SubFs, AssetFs), MimeTypes
├── server/        StaticHttpServer, ServerManager
├── runtime/       NodeRuntime, ScriptResolver, ProcessRunner (+ pembunuh pohon proses)
├── developer/     DevToolsBus + skrip monitor yang disuntikkan ke halaman
├── data/          Model, SQLite (ProjectDb), SettingsStore
└── services/      ServerService (foreground)
```

### Cara kerja

1. **Import** → folder (SAF) atau ZIP. Aplikasi hanya *membaca*; file proyek tidak pernah diubah.
2. **Analisis** → deteksi teknologi dari isi file, tentukan mode hosting.
3. **Static**: `StaticHttpServer` membaca file lewat `ProjectFs` (SAF `DocumentsContract`, bukan path biasa).
4. **Development/Backend**: Node.js tidak bisa membaca URI SAF, jadi proyek **disalin inkremental** ke
   `filesDir/workspaces/<id>` (tanpa `node_modules`/`.git`), lalu `npm install` dan server dijalankan di sana.
   Folder asli Anda tetap utuh. Perubahan di folder asli ikut tersalin setiap kali START.
5. Script dari `package.json` **dibaca**, bukan diasumsikan bernama `dev`. Karena Android tidak punya
   `/usr/bin/env` (shebang `#!/usr/bin/env node` gagal), `ScriptResolver` menerjemahkan `vite` →
   `node node_modules/vite/bin/vite.js` dan memecah `a && b`. Argumen `--host 127.0.0.1 --port N --strictPort`
   ditambahkan untuk Vite/webpack-dev-server/Next/Astro; framework lain menerima env `PORT`/`HOST`.
6. Status menjadi RUNNING hanya setelah koneksi TCP ke port berhasil; port dibaca juga dari log server.

## Cara memakai

1. **Home → IMPORT PROJECT → Select Project Folder** (atau Import ZIP).
2. Di **Projects**, ketuk **START HOSTING**.
   - Dependency belum ada? Muncul `DEPENDENCIES NOT INSTALLED` → **INSTALL DEPENDENCIES** (output di tab SERVER).
3. **PREVIEW** membuka WebView internal; atau set *Default browser mode = Eksternal* di Settings, lalu
   PREVIEW membuka Chrome ke `http://127.0.0.1:<port>/`. Server tetap hidup di Foreground Service.
4. **STOP** menghentikan server dan seluruh proses turunannya.
5. **Remove** hanya menghapus proyek dari daftar; folder asli tidak dihapus.

## Runtime Node.js

Node harus berupa binary **bionic (Android) arm64** — build Linux biasa (glibc) tidak bisa jalan di Android.
Pendekatan yang dipakai: binary `node` + `npm` dari repositori paket Termux, dijalankan sebagai proses
terpisah (bukan `nodejs-mobile`). Alasannya: `nodejs-mobile` hanya satu instance in-process dan tidak
menyediakan npm/`child_process`, sehingga tidak bisa menjalankan `npm install` + Vite sungguhan.

- **CI** menjalankan `scripts/fetch-node-runtime.py` → `runtime-bundle/assets/node-runtime.tar.xz` (tar + xz, dipangkas dari docs/man/corepack; ±35% lebih kecil dari ZIP) → masuk ke APK sebagai aset. Aplikasi mengekstrak tar.xz/ZIP (deteksi otomatis) dengan ±16 MB RAM.
  Termux memisahkan `npm` dari `nodejs-lts`, jadi **kedua paket dipasang** (alternatif `nodejs | nodejs-lts` tidak menarik Node kedua).
  npm dari Termux diuji dengan `node npm-cli.js --version` memakai node runner CI (npm adalah JS murni); bila gagal/tidak lengkap, versi npm yang kompatibel dengan Node tersebut diambil dari registry (sha512 diverifikasi) dan diuji ulang.
- **Validasi sebelum ZIP dianggap berhasil** (statis, karena runner x86_64 tidak bisa menjalankan binary arm64 bionic):
  bin/node = ELF AArch64; string versi node ada di dalam binary; versi npm dari `package.json`; struktur npm lengkap
  (`npm-cli.js`, `lib/cli.js`, `@npmcli/arborist`); **penutupan library native** (setiap `DT_NEEDED` dari node dan semua `.so`
  yang terjangkau harus ada di bundle atau termasuk library sistem Android); lalu ZIP dibuka ulang dan semuanya dicek lagi.
  Gagal di salah satunya → tidak ada ZIP, skrip exit 1, build APK **tetap lanjut** tanpa runtime (Static Hosting berfungsi).
  `node --version` / `npm --version` yang sesungguhnya dijalankan di perangkat (Settings → Runtime Node.js).
- Uji logika skrip: `python3 scripts/fetch-node-runtime.py --self-test` (23 pengecekan offline; juga dijalankan di CI).
- Di **Settings → Runtime Node.js**: *Pasang dari APK*, atau *Impor ZIP* (ZIP berisi `bin/node`, `lib/…`).
  Setelah dipasang, aplikasi menjalankan `node --version` dan `npm --version`; baru dianggap **SIAP** jika berhasil.
- `targetSdk = 28` **disengaja**: Android 10+ (targetSdk ≥ 29) melarang `exec` file di direktori data aplikasi,
  padahal npm memerlukan eksekusi binary native (mis. esbuild). Ini pendekatan Termux. Konsekuensi: APK ini
  untuk sideload, bukan Play Store.

## Keterbatasan

- **Verifikasi di perangkat masih berjalan** (lihat catatan status di atas). Runtime Node khususnya adalah bagian berisiko tertinggi:
  jalur unduh Termux di CI, `LD_LIBRARY_PATH`, DNS/npm di Android semuanya baru dapat dibuktikan dengan menjalankan APK.
- **Paket npm native**: hanya paket yang menyediakan binary Android (`android-arm64`) atau pure-JS/WASM yang jalan.
  Aplikasi mendeteksi beberapa yang bermasalah (sharp, bcrypt, sqlite3, canvas, node-sass, puppeteer, …) dan
  menjelaskannya, tetapi tidak menjanjikan kompatibilitas universal. Vite 8 memakai binding native (rolldown);
  tersedia tidaknya build Android-nya harus dicek saat `npm install` pada proyek GameCube 4Player.
- `npm install` memakai `--ignore-scripts` secara default (dapat dimatikan di Settings).
- Script npm yang memakai pipa/redirect/subshell (`|`, `>`, `;`, `$(…)`) belum didukung dan ditolak dengan pesan jelas.
- Backend yang mengikat `0.0.0.0` sendiri tidak dapat dipaksa ke `127.0.0.1`.
- PHP/Python/Composer tidak didukung (ditandai "tidak didukung" beserta alasannya).
- Perubahan yang dibuat Node di workspace (mis. hasil build) tidak ditulis balik ke folder asli.
- Ukuran APK bertambah puluhan MB bila runtime Node disertakan.
- Network Monitor: request ke server Node tidak terlihat sisi-server; yang tampil adalah fetch/XHR dan error dari halaman.

## Pembaruan & penandatanganan

Semua build ditandatangani dengan kunci tetap `app/debug.keystore` dan memakai `applicationId` yang sama (`id.webdev.studio`);
`versionCode` = 1000 + nomor run GitHub Actions. Jadi APK baru **memperbarui** yang lama tanpa bentrok dan data (proyek, pengaturan) tetap.
Build lama yang ditandatangani kunci acak CI harus di-uninstall **satu kali**; setelah itu pembaruan berjalan mulus.
Kunci ini kunci debug yang publik di repo — cukup untuk sideload pribadi, bukan untuk distribusi/Play Store.

## Releases

Setiap push ke `main` menjalankan build dan **menerbitkan APK di halaman Releases** (`v<versionName>`, aset `WebDevStudio-v<versionName>.apk`).
Unduh dari https://github.com/rudicrash4/WebDevStudio/releases/latest dan pasang di atas versi lama.

## Build lewat GitHub Actions

1. Push seluruh isi folder ini ke repository GitHub (branch `main`).
2. Tab **Actions → Android Build** berjalan otomatis (atau **Run workflow**; centang/uncentang *bundle_node*).
3. Setelah selesai, unduh artifact **`app-debug.apk`** dari halaman run.

Workflow (`.github/workflows/android-build.yml`): checkout → JDK 17 → **Android SDK** (`sdkmanager`: `platform-tools`,
`platforms;android-35`, `build-tools;35.0.0`, lalu diverifikasi keberadaan `adb`/`android.jar`/`aapt2`; **tidak** meminta paket
`tools` yang sudah tidak ada, dan tidak memakai `android-actions/setup-android`) → (opsional) runtime Node → Gradle
→ `assembleDebug` → verifikasi APK → upload artifact (`app-debug.apk`; laporan build ikut diunggah bila gagal).
Langkah runtime Node `continue-on-error`: bila gagal, APK tetap dibuat dan peringatan tampil di log.
Tidak ada file lokal yang dibutuhkan; Gradle Wrapper (8.14.3) disertakan.

### Build lokal (opsional)

```bash
./gradlew assembleDebug        # hasil: app/build/outputs/apk/debug/app-debug.apk
```

Node di Android: build Termux mencoba membaca `/data/data/com.termux/.../openssl.cnf` (ditolak izin → Node exit 13).
Aplikasi mengarahkan `OPENSSL_CONF` ke berkas kosong miliknya sendiri, serta `OPENSSL_MODULES`/`SSL_CERT_FILE` ke runtime.

## GitHub

Di kartu proyek ketuk ikon unggah → isi **link repo (.git)**, **username**, dan **token** (klasik: scope `repo`; fine-grained: Contents Read/Write) → ikon Ekspor.
Token disimpan terenkripsi; kolom token boleh kosong untuk pemakaian berikutnya. Repo yang belum ada dibuat otomatis (privat) bila username sama dengan pemilik link. Batas: 3000 file per unggahan, 25 MB per file.

## Proyek uji yang dituju

GameCube 4Player (React 19 + Vite 8 + TS + Three.js → Development), YSMParser Web 0.3.6 (HTML+WASM → Static),
RPG 3D Prototype (Three.js; Static atau Development), NES Mario v1.1.1 (PWA → Static). Isi proyek tidak diubah.


## Unggah GitHub tahan-putus (v0.7.0)

- **Latar belakang**: unggahan berjalan lewat foreground service (notifikasi dengan tombol Batalkan, wake lock + Wi-Fi lock). Aplikasi boleh ditinggal/layar mati; pada Android yang agresif menghemat baterai, ketuk "Izinkan" di tab GitHub.
- **Koneksi putus**: aplikasi menunggu jaringan kembali lalu lanjut sendiri (backoff, tanpa batas selama tidak dibatalkan); 5xx dan batas laju GitHub (Retry-After) ditangani. Koneksi macet >90 detik diputus dan diulang.
- **Lanjutkan**: pekerjaan disimpan (sumber + jurnal blob/objek LFS yang sudah selesai). Jika gagal atau aplikasi dimatikan, kartu "Unggahan belum selesai" → ▶ Lanjutkan. Catatan jujur: protokol LFS basic GitHub tidak bisa menyambung sebagian satu file; file yang terputus di tengah diulang dari awal, file lain yang sudah selesai tidak diulang.
- **Git LFS otomatis**: default menyala; file > 25 MB otomatis lewat LFS (pointer + .gitattributes dibuat aplikasi). Label "LFS" tampil per file; pengaturan batas/ekstensi ada di "Pengaturan lanjutan". Batas GitHub: 2 GiB per file.
