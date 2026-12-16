## Pembaruan, Shizuku, dan root {#updates}

Karsa memperbarui dirinya sendiri dari rilis Karsa di GitHub. Setelan untuk pembaruan ada di **Update dan penginstalan**.

Beberapa fitur memerlukan izin yang hanya diberikan Android melalui adb (Android Debug Bridge). Karsa dapat memperolehnya melalui Shizuku, atau melalui root pada perangkat yang di-root. Setelan untuk root ada di **Shizuku dan root**.

### Rilis stabil dan build pengembangan {#updates-channels}

Karsa diterbitkan dalam dua jenis build:

- Rilis stabil, dinamai berdasarkan versi, seperti Karsa 0.6.0. Rilis ini tersedia di [halaman rilis Karsa](https://github.com/starkrush123/Karsa/releases).
- Build pengembangan, dibuat dari setiap perubahan pada Karsa. Build ini mendapatkan perubahan lebih cepat daripada rilis stabil, tetapi pengujiannya lebih sedikit.

Setiap build memiliki nomor build yang meningkat di setiap perubahan. **Update dan penginstalan** > **Periksa pembaruan** menampilkan versi dan nomor build Karsa yang terinstal, seperti "Versi 0.6.1, build 1234".

Karsa menawarkan build mana pun yang lebih baru, baik build pengembangan maupun rilis stabil.

### Memeriksa pembaruan {#updates-check}

1. Buka **Update dan penginstalan**.
2. Pilih **Periksa pembaruan**.

Karsa menampilkan "Memeriksa pembaruan", lalu salah satu dari berikut ini:

- "Karsa sudah versi terbaru".
- Dialog **Karsa build** *nomor* **tersedia**, berisi perubahan di build baru. Untuk rilis stabil, perubahannya berupa catatan rilis. Untuk build pengembangan, berupa perubahan sejak build yang terinstal. Pilih **Instal** untuk menginstalnya, atau **Batal**.
- "Tidak dapat memeriksa pembaruan", saat GitHub tidak dapat dijangkau. Coba lagi nanti.

Saat build pengembangan baru sedang dipublikasikan, pemeriksaan menunggunya dan mencoba lagi, hingga satu menit.

### Pemeriksaan pembaruan otomatis {#updates-automatic}

Di ponsel, buka **Update dan penginstalan**. **Periksa pembaruan secara otomatis** dan **Instal pembaruan secara otomatis** aktif secara default. Karsa memeriksa build terbaru sekitar sekali sehari melalui jaringan tanpa batas kuota, biasanya Wi-Fi. Pemeriksaan ini mencakup build pengembangan. Android dapat menundanya sampai jaringan tersedia.

Karsa mengunduh pembaruan lalu menunggu sampai ponsel tidak digunakan dan layar mati untuk menginstalnya. Karsa berhenti sebentar selama penginstalan.

Jika ponsel memerlukan persetujuan, Karsa menampilkan dialog di atas aplikasi yang sedang Anda gunakan saat layar tidak terkunci. Ini bisa terjadi pada ponsel Xiaomi dengan MIUI atau HyperOS. Pilih **Instal sekarang** untuk membuka penginstal, **Lihat perubahan** untuk membaca catatan rilis, atau **Nanti** untuk menunda pengingat setidaknya sehari. Jika Android meminta izin penginstalan, berikan izin lalu pilih **Periksa pembaruan** untuk melanjutkan.

Nonaktifkan **Instal pembaruan secara otomatis** untuk menerima notifikasi saja. Izinkan Karsa menampilkan notifikasi. Nonaktifkan **Periksa pembaruan secara otomatis** untuk memeriksa secara manual.

### Menginstal pembaruan {#updates-install}

1. Ketuk notifikasi **Pembaruan Karsa tersedia**, atau pilih **Instal** pada dialog **Periksa pembaruan**.
2. Pada kali pertama, Android membuka setelan yang mengizinkan Karsa menginstal aplikasi, dan Karsa menampilkan "Izinkan Karsa menginstal aplikasi, lalu coba perbarui lagi". Aktifkan setelan tersebut, kembali, dan ulangi langkah 1.
3. Karsa menampilkan progres unduhan di notifikasi: persentase, serta sisa waktu setelah beberapa detik, seperti "40%, 1 menit 20 detik tersisa". Saat Anda memulai unduhan dari **Periksa pembaruan**, Karsa juga menampilkan dialog progres unduhan berisi bilah progres dan tombol **Sembunyikan** agar unduhan lanjut di latar belakang.
4. Setelah unduhan selesai pada Android 12 ke atas, Karsa menginstal pembaruan tanpa membuka dialog penginstalan saat sistem mengizinkan pembaruan senyap. Pada Android versi lebih lama, pada perangkat Xiaomi dengan MIUI atau HyperOS, atau saat sistem menolak sesi pembaruan senyap, Karsa menampilkan dialog **Instal pembaruan Karsa** di atas layar saat ini. Pilih **Instal** untuk membuka penginstal sistem, lalu konfirmasi pembaruan di sana.

Karsa akan dimulai ulang dengan build baru dan setelan yang sama. Jika penginstal sistem tidak terbuka, misalnya karena layar mati saat mengunduh atau sistem memblokir pop-up dari latar belakang, ketuk notifikasi **Pembaruan Karsa telah diunduh**. Notifikasi ini hilang setelah 10 menit.

Karsa hanya menginstal build Karsa yang ditandatangani dengan kunci Karsa. Jika file yang diunduh bukan build resmi, Karsa menampilkan "Unduhan bukan build dari aplikasi ini, sehingga tidak diinstal". Jika koneksi terputus, Karsa mencoba ulang hingga lima kali dan melanjutkan unduhan dari titik berhenti. Jika unduhan tetap gagal, Karsa menampilkan "Tidak dapat mengunduh pembaruan". Menginstal ulang build yang sama sebelum Karsa dimulai ulang akan melanjutkan unduhan tersebut.

Build Karsa yang Anda kompilasi sendiri ditandatangani dengan kunci yang berbeda. Android tidak dapat menginstal rilis Karsa di atas build tersebut, begitu pula sebaliknya. Hapus instalan salah satunya sebelum menginstal yang lain.

Di jam tangan, lihat [](#devices-watch-updates).

### Tampak terinstal dari Google Play {#updates-play-installer}

Beberapa aplikasi, seperti sebagian aplikasi perbankan, menonaktifkan layanan aksesibilitas yang dicatat Android sebagai terinstal dari sumber selain Google Play. **Update dan penginstalan** > **Tampak terinstal dari Google Play** membuat Android mencatat Google Play sebagai penginstal Karsa, agar aplikasi-aplikasi tersebut tetap membiarkan Karsa aktif. Setelan ini nonaktif secara default dan memerlukan Shizuku atau root.

Saat Anda mengaktifkan setelan ini, Karsa menginstal ulang APK-nya sendiri melalui Shizuku dengan menetapkan Google Play sebagai penginstalnya. Karsa akan dimulai ulang selama proses instalasi, sehingga ucapan berhenti sejenak. Aplikasi dan setelannya tetap sama. Hanya informasi penginstal yang dilaporkan ke aplikasi lain yang berubah. Namun, aplikasi tetap bisa mengetahui dengan cara lain bahwa Karsa tidak diinstal dari Google Play.

Selama setelan ini aktif:

- Karsa menginstal pembaruan melalui Shizuku agar Google Play tetap tercatat sebagai penginstal. Jika gagal, Karsa menginstal pembaruan menggunakan dialog penginstalan Android.
- Jika ada sesuatu yang mencatat penginstal lain, misalnya pembaruan yang diinstal saat Shizuku tidak berjalan, Karsa mencatat ulang Google Play saat Shizuku kembali mengizinkan Karsa. Sampai saat itu, setelan menampilkan "Aktif, tetapi Google Play belum tercatat sebagai penginstal. Karsa akan mengaturnya saat Shizuku tersedia."

Menonaktifkan setelan ini mengembalikan catatan penginstal ke nilai sebelumnya.

Tanpa Shizuku, setelan tidak dapat mengubah penginstal. Tindakan **Salin perintah** pada setelan ini menyalin perintah adb yang melakukan hal yang sama dari komputer. Jalankan perintah itu di folder yang berisi `karsa.apk`:

```
adb install -r -i com.android.vending karsa.apk
```

Untuk mengembalikan catatan penginstal sebagai instalasi biasa, jalankan `adb install -r karsa.apk`.

### Shizuku {#updates-shizuku}

[Shizuku](https://shizuku.rikka.app) adalah aplikasi yang menjalankan perintah untuk aplikasi lain dengan izin adb. Saat Shizuku berjalan dan mengizinkan Karsa, Karsa dapat memberikan izin kepada dirinya sendiri yang biasanya hanya diberikan Android melalui adb, serta menjalankan perintah yang hanya dapat dijalankan adb. Karsa memerlukan Shizuku versi 11 atau lebih baru.

#### Menyiapkan Shizuku {#updates-shizuku-setup}

1. Instal Shizuku dan jalankan, sesuai petunjuk di aplikasi Shizuku. Pada Android 11 dan lebih baru, Shizuku dapat dijalankan dengan debugging nirkabel tanpa komputer. Pada perangkat yang di-root, Shizuku juga dapat dijalankan dengan root.
2. Aktifkan Karsa, atau nonaktifkan lalu aktifkan kembali jika sudah aktif.
3. Saat Karsa dimulai ketika Shizuku sedang berjalan, Shizuku menampilkan dialog untuk mengizinkan Karsa. Pilih izinkan.

Karsa hanya meminta izin ke Shizuku satu kali secara otomatis. Setelah itu, dialog Shizuku terbuka saat Anda mengaktifkan fitur yang memerlukan Shizuku. Jika Anda sempat menolak Karsa dan memilih untuk tidak ditanya lagi, izinkan Karsa melalui aplikasi Shizuku.

Shizuku yang dijalankan lewat debugging nirkabel atau adb akan berhenti saat perangkat dimulai ulang. Jalankan kembali di aplikasi Shizuku.

#### Fitur yang menggunakan Shizuku atau root {#updates-shizuku-features}

Tanpa Shizuku atau root, fitur-fitur berikut tidak tersedia atau bekerja secara terbatas, sebagaimana dijelaskan di bab masing-masing:

- **Sentuhan** > **Perbaiki eksplorasi sentuhan yang macet**, aktif secara default, memerlukan izin DUMP untuk memperbaiki eksplorasi sentuhan ketika Android membiarkan sentuhan tertahan. Tanpa izin ini, Karsa hanya memberi tahu bahwa eksplorasi sentuhan mungkin macet. Lihat [](#touch).
- **Output audio** > **Speaker saat jauh dari telinga** memerlukan izin untuk mengelola panggilan. Memerlukan Android 12 atau lebih baru. Lihat [](#sound).
- **Output audio** > **Setel ulang audio aksesibilitas setelah panggilan** hanya bekerja melalui Shizuku atau root. Memerlukan Android 13 atau lebih baru. Lihat [](#sound).
- **Tombol volume** > **Pintasan tombol volume saat layar mati** hanya bekerja melalui Shizuku, bukan root. Lihat [](#buttons).
- **Ringkasan** > **Gunakan ringkasan Karsa** membaca dan membuka aplikasi terbaru melalui Shizuku atau root. Tanpa keduanya, ringkasan sistem yang akan terbuka. Alt+Tab, membuka aplikasi di layar terpisah, serta perintah **Aplikasi lebih lama** dan **Aplikasi lebih baru** juga memerlukan Shizuku atau root. Lihat [](#display).
- Sakelar pada panel setelan cepat Karsa, seperti Wi-Fi, Bluetooth, data seluler, dan mode pesawat, serta kontrol kecerahan, putar otomatis, cahaya malam, redup ekstra, warna, dan ukuran tampilan. Tanpa Shizuku atau root, beberapa sakelar akan membuka setelan sistem. Lihat [](#display).
- Histori papan klip hanya dapat menambahkan teks yang disalin di aplikasi lain melalui Shizuku atau root, dengan **Tambahkan salinan dari aplikasi lain** di **Setelan** histori. Lihat [](#typing).
- Gboard memutar umpan balik tombolnya sendiri, seperti **Bergetar saat tombol ditekan**, saat Anda menjelajahi tombolnya. Fitur ini hanya bekerja melalui Shizuku atau root. Lihat [](#typing).
- Perintah yang menjalankan pintasan aksesibilitas milik layanan aksesibilitas lain. Lihat [](#commands).
- Perintah **Kotak aplikasi** dan **Kotak sistem**, serta **Tambahkan kotak sistem** di setelan panel setelan cepat. Tanpa Shizuku atau root, kotak hanya berfungsi jika ada di setelan cepat sistem, dan **Tambahkan kotak sistem** mencari kotak di setelan cepat sistem. Lihat [](#commands-categories) dan [](#display-quick-settings).
- Pintasan aplikasi yang ditambahkan aplikasi saat berjalan, dan pintasan yang hanya boleh dibuka oleh aplikasi layar utama, hanya dicantumkan melalui Shizuku atau root. Lihat [](#gestures-app-shortcuts).
- Skrip dan makro yang menekan tombol atau mengetik teks saat tidak ada kolom teks, serta langkah makro yang mengubah kontrol setelan cepat di atas. Lihat [](#scripts) dan [](#macros).
- **Update dan penginstalan** > **Tampak terinstal dari Google Play**. Lihat [](#updates-play-installer).

Saat Karsa dimulai dengan Shizuku atau root diizinkan, Karsa memberikan kepada dirinya sendiri izin yang dibutuhkan oleh fitur-fitur yang telah Anda aktifkan.

#### Memberikan izin dengan adb {#updates-adb}

Tanpa Shizuku, setelan yang memerlukan izin adb menampilkan perintah adb di deskripsinya, dan tindakan **Salin perintah** menyalin perintah tersebut ke papan klip. Jalankan perintah dari komputer dengan adb, saat perangkat terhubung dan debugging USB atau debugging nirkabel aktif, lalu kembali ke setelan tersebut.

Perintah-perintah tersebut adalah:

- Untuk **Perbaiki eksplorasi sentuhan yang macet**:

  ```
  adb shell pm grant io.github.starkrush123.karsa android.permission.DUMP
  ```

- Untuk **Speaker saat jauh dari telinga**:

  ```
  adb shell appops set io.github.starkrush123.karsa MANAGE_ONGOING_CALLS allow
  ```

- Untuk memindahkan pintasan aksesibilitas dari Backtalk Aaron. Lihat [](#getting-started-backtalk).

  ```
  adb shell pm grant io.github.starkrush123.karsa android.permission.WRITE_SECURE_SETTINGS
  ```

**Setel ulang audio aksesibilitas setelah panggilan** tidak memiliki izin yang dapat diberikan lewat adb. Tanpa Shizuku, setelan ini menampilkan perintah adb yang menyetel ulang output audio aksesibilitas sekali saja, untuk saat ucapan terdengar dari lubang suara ponsel setelah panggilan. Perintah tersebut menyebut APK yang terinstal, jadi salin perintah itu lagi setelah Karsa diperbarui.

### Menggunakan root sebagai pengganti Shizuku {#updates-root}

Pada perangkat yang di-root, Karsa dapat menjalankan perintahnya dengan root alih-alih Shizuku. Aktifkan **Shizuku dan root** > **Gunakan root sebagai pengganti Shizuku**. Setelan ini nonaktif secara default.

Karsa kemudian menjalankan perintah melalui `su` sebagai pengguna shell, yaitu pengguna yang dipakai adb dan Shizuku. Pengelola root di perangkat, seperti Magisk atau KernelSU, menampilkan dialog untuk memberikan akses root ke Karsa. Fitur yang memerlukan Shizuku akan menggunakan root saat setelan ini aktif, kecuali **Pintasan tombol volume saat layar mati**, yang tidak ditampilkan dalam mode root. Jika `su` tidak memberikan akses root, ringkasan dan layar terpisah akan mengucapkan "Tidak ada akses root".

Catatan: Jika `su` pada perangkat tidak dapat menjalankan perintah sebagai pengguna shell, Karsa menjalankannya sebagai root. Menambahkan salinan dari aplikasi lain ke riwayat papan klip dan sakelar hotspot tidak akan berfungsi dalam kondisi tersebut.
