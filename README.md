# Virtualcpu2 Subsystem

Virtual CPU Subsystem'in ikinci sürümü: aynı mimari (Kotlin foreground service, VFS katmanı, C++20/JNI
çekirdek), yeni kurgusal profil ve sanal GPU frekansı. Paket adı `com.vcpu2.subsystem`; ilk sürümle yan
yana kurulabilir.

## Profil (kurgusal)

"Snapdragon 8 Elite Gen 7" diye bir yonga yok. Aşağıdaki değerler bu projenin tanımladığı profildir.

| Alan | Değer |
|---|---|
| SoC modeli | `SM8950`, ARM64-V9.5-A |
| Prime küme | 2 x Oryon-Ultra-v4, 5200 MHz, SCHED_DEADLINE |
| Performans kümesi | 6 x Oryon-Phoenix-v4, 4200 MHz, SCHED_NORMAL |
| Önbellek | L1d / L1i 192 KB, L2 24 MB / 16 MB, L3 (SLC) 48 MB |
| NPU | 90 TFLOPS |
| GPU | Adreno-860, 6800 MHz (`GPU_FREQ=6800MHz`) |

Profil `AdvancedVirtualCpuService.DEFAULT_TOPOLOGY` ve `DEFAULT_CACHE` sabitlerinde durur.

## v1'e göre değişenler

- Cache string'ine zorunlu `GPU_FREQ` anahtarı eklendi (Hz, KHz, MHz veya GHz).
- `VfsCpuInterceptor` artık `/sys/class/kgsl/kgsl-3d0/` altında `gpu_model`, `max_gpuclk`, `gpuclk`,
  `max_clock_mhz`, `min_clock_mhz`, `gpu_busy_percentage` ve `devfreq/{cur_freq,max_freq,min_freq,
  governor,available_frequencies}` dosyalarını da üretir.
- Native çekirdek 2 "GPU slice" iş parçacığı (`vgpu-N`) çalıştırır. Görev döngüleri `GPU_FREQ`'in en hızlı
  CPU kümesine oranını izler ve diğer işçilerle aynı %5 tavanına bağlıdır. Slice'lar L3 bölgesini probe eder
  ve coherency dizinine katılır.
- İstatistik dizisi 21 alana çıktı (`gpuWorkers`, `gpuTicks`, `gpuBusyNs`).
- Uygulama ekranı GPU frekansını ve GPU slice sayaçlarını gösterir.

## Kapsam ve sınırlar

Bu uygulama root'suz çalışır ve sistemi değiştirmez.

- Sanal değerleri yalnızca `VfsCpuInterceptor` ve `VirtualSystemProperties` üzerinden okuyan kod görür.
  Diğer uygulamalar, `getprop`, Ayarlar, CPU-Z ve benchmark uygulamaları gerçek donanımı görmeye devam
  eder. Sistem genelinde değer değiştirmek root veya kernel düzeyinde değişiklik gerektirir; bu proje
  bunu yapmaz ve Android güvenlik kısıtlarını aşmaya çalışmaz.
- 6800 MHz bir profil değeridir. Gerçek GPU'yu hızlandırmaz ve gerçek performansı değiştirmez; yalnızca
  yukarıdaki yollardan okunduğunda ve uygulama ekranında görünür. GPU slice'lar sıradan CPU iş
  parçacıklarıdır.
- `SCHED_DEADLINE`, `SCHED_FIFO` ve `SCHED_RR` için `CAP_SYS_NICE` gerekir. Root'suz cihazda istekler
  reddedilir; merdiven `nice -20`'ye, sonra varsayılan sınıfa düşer. Sonuç uygulama ekranında
  "scheduling classes" satırında görünür.
- Önbellek gecikmeleri simüle edilmez: heap bölgeleri cache string'indeki boyutlarda ayrılır ve host
  donanımının gerçek gecikmesi ölçülür. Her bölgenin yalnızca ilk 8 MiB'ı fiziksel belleğe alınır
  (`kMaxWarmBytes`).
- Her işçi iş parçacığı en fazla %5 görev döngüsüyle çalışır ve mutlak süreye kadar uyur; spin
  beklemeleri sınırlıdır ve `sched_yield()` çağırır.
- Alt süreçler (ProcessBuilder, shell) gerçek çekirdekle konuşur; bu proje onları yakalamaz.

## Yapı

```
app/src/main/java/com/vcpu2/subsystem/
  VirtualConfig.kt                 model, regex ayrıştırıcı, değişmez kayıt defteri
  AdvancedVirtualCpuService.kt     foreground service (specialUse), tek JNI kayıt çağrısı
  VfsCpuInterceptor.kt             /proc/cpuinfo, sysfs CPU ve kgsl GPU yolları için sanal dosya katmanı
  NativeCore.kt                    JNI yüzeyi + istatistik modeli
  BootReceiver.kt                  yeniden başlatmada, yalnızca kullanıcı çalışır bıraktıysa
  MainActivity.kt                  durum ekranı: gerçek ve sanal okuma yan yana
app/src/main/cpp/
  native-core-virtualizer.cpp      C++20 çekirdek (ayrıştırıcı, CPU + GPU işçi havuzu, cache/coherency modeli)
  CMakeLists.txt                   -O3 -flto, log/android/atomic, 16 KB sayfa hizası
tools/host-tests/                  Kotlin ve native çekirdek için host testleri
```

## Derleme

Android Studio veya `gradle :app:assembleDebug` (AGP 8.7.3, compileSdk 35, NDK 26.3, minSdk 26,
yalnızca arm64-v8a). GitHub Actions için `.github/workflows/build-apk.yml` hazır.

## Testler

- Kotlin ayrıştırıcı, kayıt defteri ve VFS (kgsl dosyaları dahil): `tools/host-tests/ParserVfsHarness.kt`.
- Native çekirdek: ASan + UBSan ve TSan altında yaşam döngüsü, istatistik ve memfd testleri
  (`tools/host-tests/run.sh`); JNI sarmalayıcıları gerçek bir JVM içinde test edilir.
- Cihazda (bionic) çalıştırılmadı. Gradle yapılandırması hazırlandı ama bu ortamda derlenemedi.
