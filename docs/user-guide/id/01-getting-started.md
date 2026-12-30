## Memulai {#getting-started}

Karsa adalah pembaca layar untuk Android. Karsa membacakan apa yang ada di layar dengan text-to-speech, memutar suara dan getaran, serta mengubah cara kerja gerakan sentuh agar Anda dapat menggunakan perangkat tanpa melihat layar. Karsa juga dapat menampilkan layar di penampil braille serta menerima masukan dari keyboard braille di layar atau keyboard fisik.

### Perangkat dan versi Android {#getting-started-devices}

Karsa berjalan di:

- Ponsel dan tablet dengan Android 8 atau yang lebih baru.
- Jam tangan Wear OS. Lihat [](#devices-watch).
- Android TV dan Google TV. Lihat [](#devices-tv).

Beberapa fitur memerlukan versi Android yang lebih baru, dan beberapa memerlukan Shizuku atau root, yang memberi Karsa izin yang hanya diberikan Android melalui adb. Bagian yang menjelaskan fitur tersebut akan menyebutkannya. Lihat [](#updates-shizuku).

### Menginstal Karsa {#getting-started-install}

Karsa diterbitkan sebagai file APK di [halaman rilis Karsa](https://github.com/starkrush123/Karsa/releases/latest). `karsa.apk` untuk ponsel, tablet, dan TV, sedangkan `karsa-wear.apk` untuk jam tangan.

Untuk menginstal Karsa di ponsel atau tablet:

1. Di ponsel, buka [rilis terbaru](https://github.com/starkrush123/Karsa/releases/latest) di browser.
2. Unduh `karsa.apk`.
3. Buka file yang telah diunduh.
4. Jika Android meminta izin, izinkan browser atau pengelola file untuk menginstal aplikasi, lalu kembali dan buka file itu lagi.
5. Pilih **Instal**.

Karsa terinstal sebagai aplikasi terpisah dengan setelannya sendiri, berdampingan dengan pembaca layar lain yang ada di perangkat. Setelah itu, Karsa menginstal pembaruannya sendiri. Lihat [](#updates).

Catatan: Di Android 13 dan yang lebih baru, Android dapat memblokir layanan aksesibilitas yang diinstal dari browser atau pengelola file. Jika Karsa tidak dapat diaktifkan di setelan aksesibilitas, buka info aplikasi untuk Karsa di setelan Android, buka menu **Lainnya**, lalu pilih **Izinkan setelan yang dibatasi**. Nama item ini bisa berbeda di beberapa ponsel.

### Mengaktifkan Karsa {#getting-started-turn-on}

Nonaktifkan pembaca layar lain sebelum Anda mengaktifkan Karsa. Jika pembaca layar lain masih menggunakan Jelajahi dengan sentuhan saat Karsa mulai atau saat Karsa sedang aktif, Karsa akan dijeda dan menampilkan dialog. Setelah Anda menonaktifkan atau menjeda pembaca layar lain, Karsa menunggu sejenak agar Jelajahi dengan sentuhan selesai dilepas lalu mulai secara otomatis.

1. Buka aplikasi **Setelan** Android.
2. Buka **Aksesibilitas**. Di beberapa ponsel, Karsa berada di subbagian seperti **Aplikasi terinstal** atau **Aplikasi yang didownload**.
3. Pilih **Karsa**.
4. Aktifkan tombol pengalihnya, lalu konfirmasi.

Karsa mengucapkan "Karsa aktif". Pada saat pertama kali, Karsa membuka dialog tata letak gerakan lalu menanyakan apakah Anda ingin membuka tutorial. Lihat [](#getting-started-first-start).

#### Mengaktifkan dan menonaktifkan Karsa dengan pintasan aksesibilitas {#getting-started-shortcut}

Android dapat mengaktifkan dan menonaktifkan Karsa dengan pintasan aksesibilitas, seperti menahan kedua tombol volume selama beberapa detik, atau tombol aksesibilitas. Untuk mengaturnya, buka **Setelan** > **Aksesibilitas** > **Karsa** di setelan Android dan aktifkan pintasan untuk Karsa. Pintasan yang tersedia bergantung pada versi Android dan ponsel.

### Yang terjadi pada saat pertama kali {#getting-started-first-start}

Saat pertama kali Karsa diaktifkan, dialog berikut terbuka secara berurutan:

1. Dialog **Pilih gerakan**, di perangkat dengan layar sentuh. Lihat [](#getting-started-gesture-layout).
2. Dialog **Selamat datang di Karsa**, dengan pilihan **Mulai tutorial** dan **Lewati**. Lihat [](#getting-started-tutorial).

Jika Anda sebelumnya menggunakan versi Karsa yang lebih lama, Karsa akan membuka halaman tentang fitur baru dari pembaruan tersebut, bukan tutorial. Lihat [](#getting-started-new-features).

Jika Backtalk Aaron terinstal, Karsa terlebih dahulu menyalin setelan dan label khususnya. Lihat [](#getting-started-backtalk).

#### Memilih tata letak gerakan {#getting-started-gesture-layout}

Dialog **Pilih gerakan** memiliki dua tombol:

- **Gerakan Karsa**: gerakan default Karsa. Geseran dua jari diteruskan ke aplikasi, yang menggunakannya untuk menggulir.
- **Gerakan VoiceOver**: gerakan yang menyerupai VoiceOver di iPhone. Geseran dua jari menjalankan perintah Karsa, seperti membaca dari bagian atas layar.

Menutup dialog tanpa memilih akan memilih gerakan Karsa. Jika Anda keluar dari dialog dengan Layar utama, dialog terbuka lagi saat Karsa dimulai berikutnya. Setelah Anda memilih tata letak, Karsa menanyakan apakah Anda ingin membuka tutorial, yang mengajarkan gerakan dari tata letak pilihan Anda.

Untuk mengubah tata letak nanti, buka **Gerakan** > **Tata letak gerakan**. Lihat [](#gestures).

#### Tutorial Karsa {#getting-started-tutorial}

Tutorial Karsa mengajarkan gerakan dasar melalui pelajaran yang Anda praktikkan langsung di layar. Saat pertama kali Karsa diaktifkan, pilih **Mulai tutorial** untuk membukanya, atau **Lewati** untuk langsung menggunakan Karsa. Menutup dialog tanpa memilih tombol juga melewati tutorial. Untuk membukanya lagi nanti, buka **Bantuan & masukan** > **Tutorial Karsa**, atau gunakan perintah **Buka tutorial**.

Tutorial ini memiliki 16 pelajaran dalam lima bab:

- **Dasar-dasar**: Selamat datang, Jelajahi dengan sentuhan, Berpindah antar-item, Mengaktifkan item, Menjeda ucapan.
- **Membaca**: Kontrol pembacaan, Judul, Membaca terus-menerus.
- **Kontrol dan teks**: Menggulir daftar, Penggeser, Tindakan, Mengetik.
- **Berpindah-pindah**: Kembali, Layar utama, dan notifikasi, Menu Karsa, Perintah yang berguna.
- **Latihan**: Latihan gerakan.

Setiap pelajaran memberikan satu instruksi, menunggu sampai Anda melakukannya dengan gerakan Anda sendiri, lalu memberikan instruksi berikutnya. Instruksi adalah item pertama setelah nama pelajaran. Karsa mengucapkan setiap instruksi, juga saat audio lain sedang diputar. Jika tidak ada gerakan atau sentuhan selama 25 detik, Karsa mengulanginya, paling banyak tiga kali. Instruksi menyebutkan gerakan yang ditetapkan untuk setiap tindakan di setelan gerakan Anda. Jika suatu tindakan tidak memiliki gerakan, langkah tersebut memberi tahu Anda, dan **Lewati langkah** melanjutkan tanpa langkah itu.

Saat suatu pelajaran selesai, Karsa menyebutkan gerakan mana yang memulai pelajaran berikutnya dan memindahkan fokus ke **Pelajaran berikutnya**, diikuti nama pelajaran tersebut. Pelajaran terakhir memiliki **Selesaikan tutorial**.

Di dalam pelajaran, gerakan yang biasanya membuat Anda keluar dari tutorial, seperti Kembali, Layar utama, aplikasi terbaru, dan notifikasi, tidak keluar dari tutorial. Karsa mengucapkan apa yang akan dilakukan gerakan tersebut. Menonaktifkan ucapan dan menjeda Karsa bekerja dengan cara yang sama. Kembali tetap menutup keyboard dan menu. Untuk memilih pelajaran lain atau keluar dari tutorial, gunakan **Daftar isi**, yang mencantumkan semua pelajaran, menunjukkan mana yang sudah selesai, dan membuka pelajaran mana pun. **Tutup tutorial** di dalam **Daftar isi** menutup tutorial.

Tutorial terbuka kembali pada pelajaran yang sedang Anda ikuti, atau pada pelajaran berikutnya jika pelajaran tersebut sudah selesai.

Di **Latihan gerakan**, setiap gerakan mengucapkan nama gerakan dan perintah yang ditetapkan padanya, tanpa menjalankan perintah tersebut. Berpindah ke item berikutnya dan sebelumnya serta mengaktifkan tetap berfungsi agar Anda dapat mencapai **Akhiri latihan**. Untuk membuka pelajaran ini secara langsung, gunakan **Bantuan & masukan** > **Berlatih gerakan**, atau **Berlatih gerakan** di bagian atas layar **Gerakan**.

Catatan: Tutorial hanya menerima gerakan yang dikenali oleh Karsa. Jika **Kelola gerakan di Karsa** nonaktif di **Setelan developer**, Android yang mengenali gerakan, dan gerakan navigasi Android dapat keluar dari tutorial. Pelajaran tentang penggeser dan tindakan memerlukan **Kontrol pembacaan** > **Ubah kontrol pembacaan secara otomatis**, yang aktif secara default.

#### Tutorial keyboard {#getting-started-keyboard-tutorial}

Pada perangkat dengan keyboard fisik dan tanpa layar sentuh, Karsa membuka **Tutorial keyboard Karsa** saat pertama kali dimulai sebagai gantinya. Tutorial ini mengajarkan pintasan keyboard dari peta tombol Anda dalam 15 pelajaran, termasuk **Daftar pintasan keyboard**, **Mode penjelajahan** untuk halaman web, dan **Latihan keyboard**. Saat perangkat memiliki layar sentuh sekaligus keyboard fisik, **Tutorial Karsa** membuka dialog berisi **Tutorial gerakan sentuh** dan **Tutorial keyboard**. Lihat [](#keyboards).

Jam tangan dan TV memiliki tutorialnya sendiri. Lihat [](#devices).

#### Halaman fitur baru {#getting-started-new-features}

Setelah pembaruan yang menambahkan fitur, Karsa membuka halaman yang menjelaskan fitur-fitur tersebut saat Karsa dimulai berikutnya.

### Gerakan dasar {#getting-started-basics}

Berikut adalah gerakan dari tata letak Karsa. Tata letak VoiceOver menetapkan sebagian gerakan secara berbeda. Untuk melihat semua gerakan default, lihat [](#appendix-gestures). Untuk mengubah gerakan, lihat [](#gestures).

- **Jelajahi dengan sentuhan**: Gerakkan satu jari di layar. Karsa membacakan item di bawah jari Anda.
- **Pindah ke item berikutnya atau sebelumnya**: Geser ke kanan atau geser ke kiri.
- **Aktifkan item**: Ketuk dua kali di mana saja di layar. Ketuk dua kali lalu tahan untuk menyentuh lama item tersebut.
- **Gulir**: Geser ke atas atau ke bawah dengan dua jari. Karsa juga menggulir daftar saat Anda menggeser melewati item terakhir di layar.
- **Hentikan ucapan**: Ketuk dengan dua jari. Ketuk lagi dengan dua jari untuk melanjutkan. Ketuk dua kali dengan tiga jari untuk menonaktifkan atau mengaktifkan ucapan.
- **Kontrol pembacaan**: Geser ke bawah dengan tiga jari, atau putar dua jari searah jarum jam di layar, untuk memilih kontrol pembacaan berikutnya, seperti **Kata**, **Judul**, atau **Kecepatan bicara**. Geser ke atas dengan tiga jari, atau putar dua jari berlawanan arah jarum jam, untuk kontrol pembacaan sebelumnya. Lalu geser ke bawah atau ke atas untuk berpindah menurut item yang dipilih atau mengubah setelan yang dipilih. Lihat [](#reading).
- **Menu Karsa**: Ketuk dengan tiga jari, geser ke atas lalu ke kanan, atau geser ke bawah lalu ke kanan. Lihat [](#commands).
- **Kembali**: Geser ke bawah lalu ke kiri, atau usap bolak-balik dengan dua jari.
- **Layar utama**: Geser ke atas lalu ke kiri, atau geser ke atas dari tepi bawah.
- **Aplikasi terbaru**: Geser ke kiri lalu ke atas.
- **Notifikasi**: Geser ke kanan lalu ke bawah.
- **Telusuri layar**: Geser ke kiri lalu ke bawah.

Untuk cara Karsa membaca dan cara berpindah melalui teks, daftar, dan halaman web, lihat [](#reading) dan [](#web).

### Membuka setelan Karsa {#getting-started-settings}

Untuk membuka setelan Karsa, lakukan salah satu langkah berikut:

- Buka **Karsa** di daftar aplikasi perangkat. Ikon aplikasi membuka setelan baik saat Karsa aktif maupun nonaktif, sehingga Anda dapat mengubah setelan sebelum mengaktifkan Karsa.
- Pilih **Setelan Karsa** di menu Karsa.
- Di setelan Android, buka **Aksesibilitas** > **Karsa** > **Setelan**.

Di bagian atas setelan Karsa, **Setelan aksesibilitas** berada tepat di bawah bilah pencarian agar Anda dapat langsung membuka setelan aksesibilitas Android untuk mengaktifkan atau menonaktifkan Karsa maupun mengatur pintasan. Bagian lainnya mengelompokkan setelan ke dalam menu utama seperti **Ucapan**, **Audio**, **Perintah**, dan **Menu dan kontrol**.

Layar setelan utama mencantumkan layar setelan berikut: Ucapan, Panjang respons, Suara dan getaran, Output audio, Sentuhan, Gerakan, Pintasan keyboard, Tombol volume, Perintah, Kontrol pembacaan, Menu Karsa, Menu kustom, Makro, Perintah suara, Navigasi, Mengetik, Braille, Tampilan, Notifikasi, Terjemahan, Deskripsi gambar dan layar, Layanan AI, Skrip, Label khusus, Setelan cepat, Ringkasan, Jeda dan nonaktifkan, Profil setelan, Cadangkan dan pulihkan, Update dan penginstalan, Shizuku dan root, Bantuan & masukan, dan Setelan developer. Beberapa layar tidak ditampilkan di jam tangan dan TV, atau di perangkat yang tidak memiliki perangkat keras yang diperlukan fitur tersebut.

#### Mencari setelan {#getting-started-search}

**Cari pengaturan**, di bagian atas layar setelan utama, tetap berada di tempatnya saat daftar digulir dan mencari setelan serta perintah di seluruh layar setelan.

1. Aktifkan **Cari pengaturan** lalu ketik satu kata atau lebih.
2. Tunggu sebentar atau tekan Cari di keyboard. Daftar di bawah langsung menampilkan hasil yang cocok dan Karsa mengumumkan jumlah hasilnya.
3. Pilih salah satu hasil.

Pencarian mencocokkan judul setelan, deskripsi, jalur menu, pilihan daftar, dan perintah pada bahasa yang aktif. Huruf besar/kecil dan aksen diabaikan, hasil yang persis cocok atau diawali kata pencarian tampil lebih dulu, dan salah ketik ringan tetap dapat dikenali. Setiap hasil menampilkan judul serta layar dan kategori yang mengarah ke sana, seperti **Ucapan** > **Menghentikan ucapan**. Memilih suatu setelan akan membuka layarnya dengan setelan tersebut difokuskan. Memilih suatu perintah akan membukanya di **Perintah**. Aktifkan **Hapus pencarian** untuk kembali ke daftar setelan lengkap.

Layar **Gerakan** dan **Pintasan keyboard** masing-masing memiliki bilah pencarian sendiri di bagian atas yang menyaring gerakan atau pintasan secara langsung menurut nama, kategori, atau perintah yang ditetapkan.

Saat layanan AI atau AI di perangkat sudah siap, tombol **Tanya Karsa AI** muncul di sisi kanan **Cari pengaturan**. Aktifkan tombol itu, atau tekan Cari saat tidak ada pengaturan lokal yang cocok, untuk membuka **Asisten Karsa**. Anda bisa mengetik atau mengucapkan pertanyaan tentang Karsa dan memintanya mengubah pengaturan secara langsung. Setiap perubahan disertai tombol **Urungkan**. Di jam tangan, popup asisten hanya menerima input suara. Anda dapat memilih layanan dan model terpisah di **Layanan AI** > **Layanan AI untuk asisten pengaturan**.

### Panduan pengguna {#getting-started-user-guide}

Panduan ini dibuka dari **Bantuan & masukan** > **Panduan pengguna** di setelan Karsa. Panduan diawali daftar isi, dan tautan di dalam teks mengarah ke bagian yang disebutkannya. Panduan ditampilkan dalam bahasa Karsa. Bab yang belum diterjemahkan ke bahasa tersebut ditampilkan dalam bahasa Inggris.

Sebagian besar layar setelan Karsa memiliki **Bantuan** di bilah aplikasi, setelah judul layar. **Bantuan** membuka bagian panduan ini tentang layar tersebut. Tautan di bagian itu ke bagian lain membuka bagian tersebut, dan **Kembali ke daftar isi** membuka seluruh panduan.

### Pindah dari Backtalk Aaron {#getting-started-backtalk}

Karsa menggantikan Backtalk Aaron, yang tidak lagi menerima pembaruan. Build terakhir Backtalk Aaron menawarkan Karsa sebagai pembaruan, dengan notifikasi atau dialog **Backtalk Aaron sekarang menjadi Karsa**.

1. Di Backtalk Aaron, ketuk notifikasi pembaruan, atau pilih **Periksa pembaruan**, lalu **Instal**.
2. Karsa terinstal berdampingan dengan Backtalk Aaron, dan setelan aksesibilitas Android terbuka.
3. Aktifkan Karsa. Karsa menyalin setelan dan label khusus dari Backtalk Aaron, lalu Backtalk Aaron menonaktifkan dirinya sendiri.
4. Ketuk notifikasi **Setelan disalin dari Backtalk Aaron** untuk menghapus instalan Backtalk Aaron.

Karsa menerima rilis stabil maupun build pengembangan, mana pun yang lebih baru. Lihat [](#updates-channels).

Model AI di perangkat tidak ikut disalin. Unduh kembali model tersebut di Karsa. Lihat [](#descriptions). Jika Anda menggunakan keyboard braille, aktifkan kembali untuk Karsa. Lihat [](#braille).

Jika Anda menggunakan pintasan aksesibilitas, berikan Karsa izin untuk mengubah setelan aman sebelum Anda mengaktifkannya. Karsa kemudian memindahkan pintasan aksesibilitas dan keyboard braille dari Backtalk Aaron ke dirinya sendiri. Dari komputer, jalankan:

```
adb shell pm grant io.github.starkrush123.karsa android.permission.WRITE_SECURE_SETTINGS
```

Tanpa izin ini, atur kembali pintasan untuk Karsa di setelan aksesibilitas Android.

Untuk menggunakan file setelan yang diekspor dari Backtalk, lihat [](#profiles).
