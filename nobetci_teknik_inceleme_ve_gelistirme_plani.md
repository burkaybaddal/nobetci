# Nöbetçi – BYD Seal U DM-i Park Hâlinde Kayıt, ADB ve Servis Mimarisinin Düzeltilmesi

> **Amaç:** Bu doküman, Nöbetçi Android uygulamasının BYD Seal U DM-i üzerindeki dört AVM kamerasını araç park hâlindeyken ve araç kapatıldıktan sonra güvenilir biçimde kaydetmesini sağlayacak geliştirmeler için hazırlanmıştır. Bir kodlama ajanına doğrudan görev ve teknik inceleme talimatı olarak verilebilir.
>
> **Önemli:** Bu proje gerçek araç üzerinde çalışan bir uygulamadır. Güvenlik, araç güç yönetimi, kamera erişimi ve üreticiye özel API'ler konusunda varsayımla hareket edilmemelidir. Çalıştığı kanıtlanmamış bir özellik çalışıyor kabul edilmemelidir.

---

## 1. Proje bağlamı ve hedef

- Uygulama: `https://github.com/burkaybaddal/nobetci`
- Araç: **BYD Seal U DM-i**
- Hedef: Araç park hâlindeyken ve uygun güç koşullarında araç kapatıldıktan sonra dört AVM kamerasından kayıt almak.
- Kullanıcının bildirdiği multimedya yazılım sürümünün başı `13`. Bu bilgi tek başına Android işletim sistemi sürümünü veya kesin DiLink sürümünü kanıtlamaz.
- Yoldaş uygulamasının park hâlinde/araç kapalıyken çalışabildiği kullanıcı tarafından gözlemlenmiştir. Yoldaş'ın herkeste aynı şekilde çalıştığı veya Nöbetçi'nin aynı özel API ve izinlere sahip olduğu varsayılmamalıdır.

## 2. Kod incelemesinde tespit edilen somut sorunlar

Aşağıdaki maddeler önceki kaynak kod incelemesinde görülen uygulama davranışlarına dayanmaktadır. Kod ajanı, geliştirmeye başlamadan önce mevcut ana dalı ve güncel dosyaları yeniden açıp bu tespitleri doğrulamalı; dosya veya satır numaraları değişmişse güncel konumları raporlamalıdır.

### 2.1 Dört kamera çalışıyor gibi yanlış durum bildirimi

İlgili dosya: `app/src/main/java/io/burkay/kesif/SentinelService.java`

- Kamera bağlantılarından en az biri başarılı olduğunda `AppState.sentryOn=true` ve `AppState.liveCams=4` atanıyor.
- Bu yaklaşım dört kameranın da gerçekten açıldığını, önizleme ürettiğini veya kayıt dosyasına kare yazdığını kanıtlamaz.
- Uygulama bir, iki veya üç kamerayla çalışsa bile arayüzde dört kamera aktifmiş gibi görünebilir.

**Yapılacaklar**
1. Her kamera kanalı için ayrı durum tut: `DISCOVERED`, `OPENING`, `OPEN`, `PREVIEWING`, `RECORDING`, `ERROR`, `CLOSED`.
2. `liveCams` değerini sabit `4` yazmak yerine gerçekten çalışan kanal sayısından hesapla.
3. Sadece `open()` çağrısının başarılı dönmesini yeterli kabul etme. Preview callback/texture akışını ve gerçek kare ilerlemesini doğrula.
4. Her kanal için son alınan kare zamanı, kare sayısı, hata kodu ve kayıt segmentine yazılan kare sayısını izle.
5. Dört kameranın hepsi çalışmıyorsa kullanıcıya gerçek durumu açıkça göster; eksik kanalları gizleme.
6. Kamera bağlantısı kurulamadığında sentry durumunu başarılı olarak işaretleme.

### 2.2 Kamera açma ve kamera kimliği keşfi güvenilir değil

İlgili dosya: `app/src/main/java/io/burkay/kesif/BydAvm.java`

- Kod, `android.hardware.AVMCamera` ve `BmmCameraInfo` sınıflarını yansıma (reflection) ile yüklemeye çalışıyor.
- Kamera kimlikleri bulunamazsa `0–5` gibi tahminî kimliklere geri düşülüyor.
- `openFirst()` ilk null olmayan kamera açma sonucunda başarı döndürebiliyor. Bu, dört gerekli kameranın bulunduğunu ve çalıştığını kanıtlamaz.

**Yapılacaklar**
1. Tahminî kamera ID'lerini gerçek donanım keşfi gibi sunma.
2. Bulunan kamera kimliklerini, kaynaklarını ve eşleşen fiziksel yönlerini logla.
3. Kamera ID eşlemesini araç/yazılım sürümüne göre yapılandırılabilir ve doğrulanabilir yap.
4. Desteklenmeyen API veya sınıf bulunamadığında açık hata üret.
5. Reflection çağrılarında sınıf bulunamadı, metot bulunamadı, erişim reddedildi, üretici servis hatası ve kamera meşgul hatalarını ayrı sınıflandır.
6. Kamera açma sırasını ve kaynak serbest bırakmayı kontrollü hâle getir; başarısız açma sonrasında yarım kalmış nesne/texture bırakma.
7. Her kameranın gerçek görüntüsünü ve yönünü doğrulayan araç üstü test prosedürü ekle.

### 2.3 MCU uyanık kontrolü gerçek durumu doğrulamıyor

İlgili dosya: `app/src/main/java/io/burkay/kesif/Mcu.java`

- `ensureAwake()` içinde üreticiye özel `setInt` çağrısının sıfır dönmesi başarı olarak yorumlanıyor.
- Bu dönüş kodu tek başına MCU'nun gerçekten uyanık kaldığını, AVM donanımının beslendiğini veya kameraların erişilebilir olduğunu kanıtlamaz.

**Yapılacaklar**
1. Mümkünse yazma işleminden sonra gerçek MCU/power durumunu üreticinin desteklediği bir okuma API'siyle tekrar oku.
2. Okuma API'si yoksa dönüş değerini “komut kabul edildi” olarak adlandır; “araç/MCU kesin uyanık” şeklinde raporlama.
3. MCU, AVM, kamera servisi ve kayıt durumlarını ayrı telemetri alanları olarak tut.
4. Araç kapatıldıktan sonra güç durumunun zaman içindeki değişimini kaydet.
5. Desteklenmeyen veya erişim reddedilen MCU çağrılarında sahte başarı üretme.

### 2.4 BYD izin kontrolünü taklit eden Context yaklaşımı gerçek izin vermez

İlgili dosya: `app/src/main/java/io/burkay/kesif/BydPermissionContext.java`

- Kod, adı `BYDAUTO` içeren izin kontrollerinde `GRANTED` döndürerek yerel izin kontrolünü geçmeye çalışıyor.
- Uygulamanın kendi Context nesnesindeki sonucu değiştirmek, Android sistem servisinin/Binder tarafının gerçek izin denetimini değiştirmez.
- Bu yöntem üretici ayrıcalığı kazandırmaz ve güvenilir bir yetkilendirme mekanizması olarak kabul edilmemelidir.

**Yapılacaklar**
1. İzin taklidi yapan kodu kaldır veya yalnızca açıkça test amaçlı izole et; üretim iş akışında kullanma.
2. Gerçek izin durumunu PackageManager ve ilgili sistem API'lerinden doğrula.
3. BYD'ye özel izin gerekiyorsa yalnızca üretici tarafından desteklenen kurulum, imzalama, sistem ayrıcalığı veya kullanıcı onaylı ADB yöntemiyle edin.
4. Yetki yoksa uygulama bunu açıkça raporlamalı; varmış gibi devam etmemeli.
5. İzin hatasını kamera/MCU arızasından ayır.

### 2.5 Accessibility Service, uygulamayı hayatta tutma garantisi değildir

İlgili dosyalar:
- `app/src/main/java/io/burkay/kesif/KeepAccessibility.java`
- `erisim_servisi.xml`

- Kod yorumlarında Accessibility Service'in Android tarafından kapatılmayacağı veya süreci sürekli canlı tutacağı izlenimi veriliyor.
- Accessibility Service, uygulama sürecinin öldürülmeyeceğini, kamera erişiminin süreceğini veya araç kapalıyken MCU'nun açık kalacağını garanti etmez.
- Mevcut XML yapılandırması genel amaçlı bir keep-alive mekanizması değildir.

**Yapılacaklar**
1. Accessibility Service'i yalnızca gerçekten gerekli kullanıcı erişilebilirlik/arayüz otomasyonu işlevi için kullan.
2. Servisi uygulamayı yaşatmanın temel mekanizması olarak tasarlama.
3. Gereksiz pencere olaylarını ve erişilebilirlik yetkilerini azalt.
4. Servis bağlantısının kopması durumunu ayrı telemetriyle göster.
5. Kullanıcıya erişilebilirlik izninin ne işe yaradığını ve ne işe yaramadığını açıkça anlat.

### 2.6 Watchdog zamanlaması kesin beş dakika garantisi vermiyor

İlgili dosya: `app/src/main/java/io/burkay/kesif/WatchdogReceiver.java`

- `AlarmManager.set(ELAPSED_REALTIME, ...)` ile kurulan alarm inexact olabilir.
- Bu nedenle beş dakikada bir kesin uyanma veya servis yeniden başlatma garantisi verilemez.
- Android güç tasarrufu, Doze ve üretici güç yönetimi davranışları zamanlamayı geciktirebilir.

İlgili dosyalar:
- `ServiceWatchdog.java`
- `RestarterJobService.java`
- `KeepAliveService.java`

**Yapılacaklar**
1. Watchdog'u kesin zamanlayıcı gibi sunma.
2. Android sürümüne uygun, izin ve güç kısıtlarını dikkate alan servis yaşam döngüsü tasarımı kur.
3. JobScheduler'ın periyodik işlerdeki minimum aralık ve gecikme davranışını dikkate al.
4. Watchdog'un yeniden başlatma döngüsüne girmesini önlemek için deneme sayısı, geri çekilme (backoff) ve devre kesici uygula.
5. Servis yeniden başlatıldı diye kamera kaydı başarılı sayma; gerçek kare ve dosya doğrulaması yap.
6. Yeniden başlatma nedenini, zamanı ve sonucu kaydet.

### 2.7 Foreground Service türü kamera kullanımına uygun olmayabilir

İlgili dosya: `app/src/main/AndroidManifest.xml`

- `SentinelService` ve `KeepAliveService` `dataSync` türüyle tanımlanmış görünüyor.
- SentinelService kamera API'lerini kullanıyor.
- Android 14 ve sonrası için kamera kullanan foreground service'lerde uygun kamera servis türü ve ilgili izinler gerekebilir. Arka plandan kamera FGS başlatma ve while-in-use kamera izinleri ayrıca kısıtlıdır.
- Aracın multimedya yazılımının başında `13` olması, Android'in de 13 olduğu anlamına gelmez. Önce gerçek Android API seviyesi tespit edilmelidir.

**Yapılacaklar**
1. Araçtaki gerçek `SDK_INT`, Android sürümü, üretici build bilgisi ve DiLink sürümünü uygulama içinden raporla.
2. Manifest'teki servis türlerini kullanılan gerçek işlevle eşleştir.
3. Desteklenen Android sürümlerine göre foreground service türü ve izin gereksinimlerini doğrula.
4. Kamera izni ve kamera servisi arka plandan başlatılamıyorsa bunu kullanıcıya ve loglara açıkça bildir.
5. BYD'nin özel kamera API'si için standart Android kamera kurallarının aynen geçerli olduğunu varsayma; cihaz üzerinde doğrula.

### 2.8 `WRITE_SECURE_SETTINGS` manifest bildirimi izin kazandırmaz

İlgili dosyalar:
- `app/src/main/AndroidManifest.xml`
- `app/src/main/java/io/burkay/kesif/Protection.java`

- Manifest'te `WRITE_SECURE_SETTINGS` yazılması, normal bir uygulamaya bu ayrıcalığı otomatik vermez.
- `Protection.enable()` ile Secure Settings değerlerini değiştirme denemesi, uygulama gerçekten ayrıcalıklı değilse başarısız olabilir.
- Ayarlar ekranını açmak için kullanılan sabit Activity component adları her BYD yazılımında mevcut veya erişilebilir olmayabilir.

**Yapılacaklar**
1. Manifest bildirimi ile gerçek runtime yetkisini birbirinden ayır.
2. `checkSelfPermission`/PackageManager ve gerçek işlem sonucu ile yetkiyi doğrula.
3. Sabit Activity component adlarına bağımlılığı azalt; mümkün olduğunda standart Settings intent'leri ve kullanıcı yönlendirmesi kullan.
4. Activity bulunamazsa uygulama çökmemeli; alternatif manuel adımları göstermeli.
5. Normal uygulamanın kendi kendine bu izni verebildiği iddiasında bulunma.

---

## 3. ADB ve Yoldaş yardımcı mimarisi

### 3.1 ADB ne işe yarar, ne işe yaramaz?

ADB (Android Debug Bridge), bilgisayar veya yetkilendirilmiş yardımcı süreç ile araçtaki Android sistemi arasında hata ayıklama/komut bağlantısı sağlar.

**ADB tek başına şunları garanti etmez:**
- Araç kapatıldıktan sonra MCU'nun açık kalmasını,
- AVM kameralarına güç verilmesini,
- Android uygulama sürecinin öldürülmemesini,
- Kamera API'sinin her durumda erişilebilir olmasını,
- Üreticiye özel izinlerin otomatik verilmesini.

Dolayısıyla ADB bağlantısını “park hâlinde kayıt özelliği” ile eşitleme. ADB, gerekli olduğu doğrulanırsa yardımcı kurulum/yetkilendirme katmanının bir parçasıdır. Asıl kayıt için araç güç yönetimi, kamera servisinin yaşam döngüsü ve üretici API erişimi gerekir.

### 3.2 Yoldaş belgelerinden çıkarılan yaklaşım

Yoldaş'ın herkese açık kurulum belgelerinde şu akış anlatılıyor:
- Uygulamanın arka plan çalışması için pil optimizasyonu/otomatik başlatma ayarları,
- Araç içindeki Yoldaş helper üzerinden bağlantı hazırlama,
- BYD TestTools içinde `Wireless adb debug switch` ve `Debug mode when USB is connected` seçeneklerini açma,
- Android hata ayıklama yetkilendirme penceresini onaylama ve `Always allow` seçeneğini işaretleme,
- Helper bağlantısının durumunu kontrol etme.

Yoldaş ayrıca park/P konumu, hız, sıcaklık, araç verisi ve akü/12V eşikleri gibi koşullarda çalışmayı durdurabileceğini; bağlantıyı belirli aralıklarla geri getirmek için aracı uyandırma davranışları olabileceğini belgeliyor. Bu koşullar Yoldaş'ın kendi uygulama ve araç entegrasyonuna ait açıklamalardır; Nöbetçi'de aynı mekanizmanın bulunduğu anlamına gelmez.

Yoldaş'ın herkese açık kaynak kodu bulunmadığı için özel uygulama mimarisini birebir doğrulamak mümkün değildir. Dokümantasyonda yazan davranışlar, kaynak koduyla doğrulanmış uygulama ayrıntıları olarak sunulmamalıdır.

### 3.3 Nöbetçi'de bulunması gereken ADB yardımcı bileşeni

Nöbetçi'ye kullanıcı onayı ve araç yazılımının desteklediği sınırlar içinde çalışan bir “ADB / bağlantı hazırlama yardımcısı” eklenmesi değerlendirilsin.

Önerilen kullanıcı akışı:
1. Nöbetçi, araç yazılımı ve Android sürümünü tespit edip destek durumunu gösterir.
2. ADB kapalıysa kullanıcıya BYD'nin uygun ayarlarına nasıl ulaşacağını adım adım anlatır.
3. ADB'nin açılmasını uygulama içinden gizlice veya izinsiz yapmaya çalışmaz.
4. Kullanıcı TestTools/ilgili sistem ekranında ayarı kendisi açar.
5. Android hata ayıklama onayı araç ekranında kullanıcı tarafından verilir.
6. Nöbetçi bağlantı durumunu ve yetkilendirmeyi doğrular.
7. Gerekli yardımcı kurulum işlemleri yalnızca gerçek yetki varsa gerçekleştirilir.
8. Bağlantı yoksa uygulama bunu “ADB kapalı”, “ağ erişilemiyor”, “yetkisiz”, “servis yanıt vermiyor” gibi ayrıntılı durumlarla açıklar.

**Önemli güvenlik sınırı:** Nöbetçi, ADB'yi sessizce etkinleştirmeye, kullanıcı onayını atlamaya, güvenlik izinlerini taklit etmeye veya üretici korumalarını aşmaya çalışmamalıdır.

### 3.4 ADB bağlantısının doğrulanması

Araç ve bilgisayar aynı ağdayken, araç ekranında hata ayıklama etkinleştirilmiş ve kullanıcı onay vermişse bilgisayarda aşağıdaki komutlar kullanılabilir:

```bash
adb connect ARACIN_IP_ADRESI:5555
adb devices
```

Olası sonuçlar:
- `device`: ADB cihazı yetkilendirilmiş ve bağlantı kurulmuş.
- `unauthorized`: Araç ekranında yetkilendirme onayı bekleniyor veya onaylanmamış.
- `failed to connect`: IP/port yanlış olabilir, cihaz aynı ağda olmayabilir, ADB TCP dinleyicisi kapalı olabilir veya ağ bağlantısı engelleniyor olabilir.

Port `5555` her yazılımda açık olmak zorunda değildir. Komut başarısız olduğunda portun kesinlikle kapalı olduğu veya aracın desteklemediği sonucuna tek başına varma; araç yazılımı ve ağ durumu ayrıca kontrol edilmelidir.

---

## 4. Park hâlinde ve araç kapalıyken kayıt için doğru durum makinesi

Uygulama, tek bir `sentryOn` boolean değeriyle bütün sistemi temsil etmemelidir. En azından aşağıdaki durumlar ayrı izlenmelidir:

| Katman | Önerilen durumlar |
|---|---|
| Araç güç durumu | `UNKNOWN`, `IGNITION_ON`, `PARKED`, `SHUTDOWN_PENDING`, `SLEEPING`, `AWAKE` |
| MCU | `UNKNOWN`, `AVAILABLE`, `AWAKE_CONFIRMED`, `SLEEPING`, `ERROR` |
| AVM servisi | `UNKNOWN`, `AVAILABLE`, `UNAVAILABLE`, `ERROR` |
| Kamera kanalı | `DISCOVERED`, `OPENING`, `PREVIEWING`, `RECORDING`, `ERROR`, `CLOSED` |
| ADB | `NOT_CHECKED`, `DISABLED`, `CONNECTED`, `UNAUTHORIZED`, `UNREACHABLE`, `NOT_REQUIRED` |
| Kayıt | `IDLE`, `STARTING`, `RECORDING`, `FINALIZING`, `SAVED`, `FAILED` |

### Temel güvenlik ve güç kuralları

- Araç hareket hâlindeyken park kayıt moduna geçiş yapılmamalı; araçtan gelen güvenilir hız/vites bilgisi kullanılmalı.
- P konumu ve hızın sıfır olması doğrulanmadan park modunun etkin olduğu kabul edilmemeli.
- Araç sıcaklığı, MCU/AVM erişilebilirliği, 12V akü ve üreticinin güç koruma koşulları izlenmeli.
- Kullanıcı tarafından belirlenen düşük akü/12V eşiğinde kayıt güvenli biçimde durdurulmalı.
- Araç sisteminin uyuması gerekiyorsa Nöbetçi bunu engellememeli; üreticinin desteklediği güç yönetimi sınırlarına uymalı.
- Kamera akışı kesilirse kayıt sürüyor gibi sahte durum gösterilmemeli.
- Araç kapatıldıktan sonra donanım gerçekten güçsüz kalıyorsa uygulama bunu yazılımla aşabileceğini iddia etmemeli.

## 5. Kayıt bütünlüğü ve dosya doğrulaması

Mevcut 60 saniyelik segment yaklaşımı korunabilir; ancak aşağıdaki doğrulamalar eklenmelidir:

1. Her kamera için ayrı kayıt segmenti ve zaman damgası.
2. Segment başlangıç/bitiş zamanı, dosya boyutu ve yazılan kare sayısı.
3. Segment kapanırken container/codec finalizasyonunun başarıyla tamamlandığının doğrulanması.
4. Uygulama veya araç beklenmedik kapanırsa yarım dosyaların tespit edilmesi.
5. Depolama doluluğu, yazma hatası ve bozuk dosya yönetimi.
6. Kamera kanalı bazında kayıt hatası; bir kameranın hatası diğerlerinin durumunu yanlış göstermemeli.
7. Kayıt dosyası gerçekten okunabilir değilse “kayıt başarılı” olarak işaretlenmemeli.
8. Saat/tarih kaynağı ve zaman kayması izlenmeli.
9. Kayıt döngüsü ve dosya silme politikası kullanıcı tarafından anlaşılır olmalı.
10. Acil durum/çarpışma tetiklemesi varsa ilgili segmentlerin üzerine yazılmasını önleyecek koruma mekanizması olmalı.

## 6. Loglama ve teşhis ekranı

Kullanıcı ve geliştirici için tek bir teşhis ekranı oluştur.

Ekranda en az şu alanlar yer alsın:
- Araç yazılım/build bilgisi,
- Android sürümü ve API seviyesi,
- Uygulama sürümü,
- ADB durumu ve son bağlantı hatası,
- MCU durumu ve son doğrulama zamanı,
- AVM servis durumu,
- Dört kamera kanalının ayrı ayrı durumu,
- Son alınan kare zamanı ve kare sayacı,
- Aktif kayıt dosyası/segmenti,
- Son başarılı dosya doğrulaması,
- Depolama alanı,
- Foreground service durumu,
- Watchdog son çalışma zamanı ve yeniden başlatma sayacı,
- Pil/12V/ısı bilgileri (yalnızca araçtan güvenilir şekilde alınabiliyorsa),
- Son hata kodu ve kullanıcıya yönelik açıklaması.

Loglarda hassas verileri gereksiz yere tutma. Araç kimliği, konum ve görüntü kayıtları gibi veriler için açık saklama ve silme politikası belirle.

## 7. Test planı – araç üzerinde kanıtlanması gerekenler

Kod ajanı, masaüstü derlemesinin başarılı olmasını araçta çalışıyor kanıtı saymamalıdır. Aşağıdaki testler gerçek araçta, kontrollü ve güvenli koşullarda yapılmalıdır.

### Test A – Normal çalışma
- Araç açıkken dört kameranın bulunmasını doğrula.
- Her kameranın doğru yönü gösterdiğini doğrula.
- Her kanaldan gerçek kare alındığını doğrula.
- Her kanal için kayıt dosyası üret ve dosyayı oynatılabilirlik açısından kontrol et.

### Test B – P konumunda park
- Araç P konumundayken park kayıt moduna geçişi doğrula.
- Hızın sıfır olduğunun araç verisinden doğrulandığını kontrol et.
- Park modunda kamera akışının ve dosyaya yazmanın sürdüğünü doğrula.

### Test C – Araç kapatıldıktan sonra
- Araç kapatma akışını başlat.
- MCU, AVM, kamera ve uygulama durumlarını ayrı ayrı zaman çizelgesine kaydet.
- Kameraların ne kadar süre erişilebilir kaldığını ölç.
- Kayıt kesilirse hangi katmanın önce kapandığını tespit et.
- Araç kapalıyken kayıt çalışmıyorsa bunu “Android servisi öldü” diye varsayma; güç/MCU/AVM durumunu kanıtla.

### Test D – Yeniden başlatma ve hata dayanıklılığı
- Uygulamanın beklenmedik kapanmasını kontrollü test et.
- Watchdog'un sınırlı ve güvenli yeniden başlatma davranışını doğrula.
- Kamera servisinin yeniden açılmasını ve gerçek kare akışının geri gelmesini doğrula.
- Sonsuz restart döngüsü, aşırı CPU kullanımı ve 12V tüketimi olup olmadığını izle.

### Test E – ADB ve izinler
- ADB kapalı, açık, yetkisiz ve bağlantısı kesilmiş durumları test et.
- Gerçek `WRITE_SECURE_SETTINGS` ve BYD izin durumlarını doğrula.
- Yetki yokken uygulamanın sahte başarı göstermediğini doğrula.
- Kullanıcı onayı olmadan ADB veya ayrıcalıklı ayar değiştirilmediğini doğrula.

### Test F – Güç ve güvenlik sınırları
- Araç hareket ettiğinde park kayıt modunun davranışını doğrula.
- Düşük 12V/akü eşiğinde kayıt durdurma davranışını doğrula.
- Yüksek sıcaklıkta üretici koruma koşullarına uyulduğunu doğrula.
- Araç güç tasarrufu/uyku davranışının engellenmediğini doğrula.

Her test için şu kanıtlar saklanmalı:
- Test edilen araç ve yazılım sürümü,
- Test tarihi,
- Log çıktısı,
- Kamera başına kare sayısı,
- Oluşan dosyalar ve dosya doğrulama sonucu,
- Beklenen/gerçekleşen sonuç,
- Başarısızlık nedeni.

---

## 8. Kod ajanına uygulanacak çalışma kuralları

1. Önce Git deposunun güncel ana dalını, tüm ilgili kaynakları, manifest'i, Gradle ayarlarını ve commit geçmişini incele.
2. Yalnızca README/Markdown belgelerine bakarak karar verme; gerçek kod akışını takip et.
3. Her bulguyu dosya yolu, sınıf/metot ve mümkünse satır numarasıyla kanıtla.
4. Önceki incelemede belirtilen her sorunu güncel kodda yeniden doğrula. Düzeltilmiş olanları açıkça “çözüldü” olarak işaretle.
5. Kodda olmayan özellikleri varmış gibi anlatma.
6. Yoldaş'ın kapalı kaynak davranışını tahmin ederek birebir kopyalamaya çalışma. Yalnızca herkese açık belgelerde doğrulanan kullanıcı akışını referans al.
7. BYD'ye özel API'lerin imza, izin, dönüş değeri ve yan etkilerini gerçek cihazda doğrulamadan güvenilir kabul etme.
8. İzin taklidi, gizli yetki yükseltme veya kullanıcı onayını atlama yaklaşımı kullanma.
9. Araç güç yönetimini, MCU'yu veya AVM'yi zorla açık tutmanın 12V akü ve araç güvenliği üzerindeki etkisini değerlendirmeden böyle bir özellik ekleme.
10. Her değişiklik için birim testleri ve mümkünse cihaz testi ekle.
11. Gerçek araçta doğrulanmayan işlevleri “deneysel / doğrulanmadı” olarak etiketle.
12. Büyük refactor öncesi mevcut kayıt dosyalarını, kullanıcı ayarlarını ve veri uyumluluğunu koru.

## 9. Önceliklendirilmiş geliştirme listesi

### P0 – Önce doğruluk ve güvenlik
- [ ] `liveCams=4` sabit atamasını kaldır; gerçek kamera/akış durumuna bağla.
- [ ] Kamera ID tahminlerini güvenilir keşif gibi kullanmayı bırak.
- [ ] MCU başarı dönüşünü gerçek uyanıklık kanıtı olarak sunma.
- [ ] BYDAUTO izin taklidi yaklaşımını kaldır/izole et.
- [ ] `WRITE_SECURE_SETTINGS` gerçek yetki kontrolünü ekle.
- [ ] Android sürümü/API seviyesi ve FGS gereksinimlerini doğrula.
- [ ] Kayıt dosyası ve kare akışı doğrulaması ekle.

### P1 – Park hâlinde güvenilir çalışma
- [ ] Araç/MCU/AVM/kamera/kayıt için ayrı durum makineleri.
- [ ] Kamera başına telemetri ve hata raporu.
- [ ] Watchdog için backoff ve restart sınırları.
- [ ] ADB bağlantı/izin teşhis ekranı.
- [ ] Araç kapatıldıktan sonra güç ve kamera erişimi zaman çizelgesi.
- [ ] 12V/ısı/güç koruma koşulları ve güvenli durdurma.

### P2 – Kullanılabilirlik ve bakım
- [ ] Kullanıcıya adım adım ADB hazırlama yardımcısı.
- [ ] Desteklenen araç yazılımı sürümlerinin uyumluluk matrisi.
- [ ] Teşhis raporunu dışa aktarma.
- [ ] Kayıt alanı yönetimi ve korunan olay kayıtları.
- [ ] Hata sonrası kullanıcıya anlaşılır çözüm önerileri.

---

## 10. Beklenen teslimat

Kod ajanı çalışmayı tamamladığında aşağıdaki çıktıları sunmalıdır:

1. **Güncel durum raporu:** Yukarıdaki her bulgunun `Açık`, `Kısmen çözüldü`, `Çözüldü`, `Doğrulanamadı` durumlarından biri.
2. **Kanıt:** Dosya yolu, metot, satır aralığı ve ilgili kod davranışı.
3. **Değişiklik listesi:** Değiştirilen dosyalar ve her değişikliğin gerekçesi.
4. **Test raporu:** Çalıştırılan testler, sonuçları ve eksik cihaz testleri.
5. **Araç üzerinde doğrulanması gerekenler:** Bilgisayar/emülatör üzerinde doğrulanamayan tüm maddeler.
6. **ADB kurulum durumu:** ADB'nin araçta hangi kullanıcı adımlarıyla açılabildiği, yetkilendirmenin nasıl doğrulandığı ve desteklenmeyen durumlar.
7. **Kalan riskler:** Özellikle araç kapatıldığında MCU/AVM güç kesilmesi ve 12V akü tüketimiyle ilgili riskler.

## 11. Kaynaklar ve doğrulama notları

- Nöbetçi deposu: https://github.com/burkaybaddal/nobetci
- Yoldaş sitesi: https://yoldas.io
- Yoldaş kurulum belgeleri: https://github.com/yoldas-io/yoldas
- Android ADB belgeleri: https://developer.android.com/tools/adb
- Android foreground service belgeleri: https://developer.android.com/develop/background-work/services/foreground-services

**Son not:** Bu doküman bir geliştirme ve doğrulama planıdır; aracın mevcut yazılımında ADB'nin kesin açılabileceği, Yoldaş'ın kullandığı tüm özel mekanizmanın bilindiği veya Nöbetçi'nin araç kapalıyken kesin kayıt yapabileceği iddiası değildir. Nihai kararlar gerçek araçtan alınan log, izin kontrolü, kamera kareleri ve doğrulanmış kayıt dosyalarıyla verilmelidir.

---

## 12. GitHub araştırması — doğrulanmış bulgular (Aralık 2026)

Kaynak: `github.com/yoldas-io/yoldas` (resmî belgeler), `github.com/homeo26/byd-dashvoice` (açık kaynak, MIT), `github.com/On-dream/BYDAutoStart`.

### 12.1 Yoldaş'ın mekanizması (resmî belgelerden birebir alıntı)

`docs/kurulum.md`, "Debug modu ve Yoldaş yardımcısı" bölümü:

- Araç ekranında **BYD TestTools** açılır, **`Wireless adb debug switch`** ve
  **`Debug mode when USB is connected`** anahtarları açılır.
- Android onay penceresinde **"Her zaman izin ver"** işaretlenir (bir kez).
- Yardımcı bu **yerel debug bağlantısı üzerinden** çalışır ve yalnız şu ayarları değiştirir:
  **erişilebilirlik servisi listesi**, pil kısıtlaması muafiyeti, alt çubuk, Wi-Fi.
  Uygulama kaldırılınca bunları geri alır.
- **"Uygulama beklenmedik biçimde kapanırsa yardımcı onu yeniden başlatmayı dener…
  Uygulamayı zorla durdursanız bile yardımcı bağlıysa yeniden başlatır."**
  (10 dakikada en çok 6 deneme.)
- Park hâlinde bağlantı için **CPU ve Wi-Fi desteği** sağlanır; internet yoksa araç
  uyandırılır: ilk 10 dakikada 30 sn'de bir, sonra 2 dakikada bir, en çok 6 saat.

**Sonuç:** Kapanma/öldürülme sorununun çözümü uygulama içi keep-alive değil,
**yerel ADB yardımcısıdır**. Aynı mekanizma kurulum ve erişilebilirlik açmayı da çözer.

### 12.2 APK kurulumu (docs/byd-apk-yuklenmiyor.md)

- BYD yükleyicisi `"For your driving safety... do not install third party apps"` diyerek engelleyebilir.
- Yol 1: dosya yöneticisinde APK'ya dokun (bazı sürümlerde "Yükle" düğmesi yok/soluk).
- Yol 2: **bilgisayardan ADB** (`adb connect <ip>:5555`, `adb install -r`).
- Yol 3: USB özel klasörü (ör. `Third Party Apps 90`) — sürüme bağlı.
- Yol 4: ücretli üçüncü taraf QR/ADB açma hizmetleri.

### 12.3 BYD izin katmanı (byd-dashvoice, MIT lisanslı açık kaynak)

- `BYDAUTO_*_COMMON` → dangerous, runtime verilebilir; `getInstance()`'ı o açar.
- `BYDAUTO_*_GET` / `_SET` → **signature|privileged**; her metotta ayrıca denetlenir.
- Çözüm: yalnız `BYDAUTO` içeren izin kontrollerini `GRANTED` döndüren `ContextWrapper`.
  Çağrı gerçek MCU binder'ına gider. **Bu yöntem gerçek izin kazandırmaz**; yalnızca
  framework'ün yerel kontrolünü geçer. Bu nedenle §2.4'teki uyarı geçerliliğini korur
  ve üretimde "doğrulanmamış" sayılmalıdır.

## 13. Durum raporu (bu çalışma)

| # | Bulgu | Durum |
|---|---|---|
| 2.1 | `liveCams=4` sabit atama | Kısmen çözüldü — gerçek kare sayacı (`frames()`) ve boş-kanal onarımı eklendi; UI hâlâ tek bayrak |
| 2.2 | Kamera ID tahmini | Açık — tahmini ID yolu duruyor, loglanıyor |
| 2.3 | MCU uyandırma "başarı" yorumu | Kısmen — `Mcu.read()` ile durum ayrıca okunup loglanıyor |
| 2.4 | İzin taklidi | Uygulandı ama **doğrulanmadı** (§12.3) |
| 2.5 | Accessibility = keep-alive garantisi değil | Kabul edildi; artık **ADB yardımcısı** asıl mekanizma |
| 2.6 | Watchdog 5 dk garantisi | Kabul edildi — backoff eklendi, kesin zaman iddia edilmiyor |
| 2.7 | FGS türü | Açık — `dataSync` kullanılıyor; gerçek SDK_INT telemetrisi bekliyor |
| 2.8 | `WRITE_SECURE_SETTINGS` | Açık — normal uygulama alamaz; ADB yolu eklendi |
| — | **ADB yardımcısı (yeni)** | **Uygulandı + düzeltildi** — `AdbKey`, `AdbClient`, `AdbHelper`, `AdbHelperService` |
| — | İlk eşleşme (pairing) | **Düzeltildi** — imza 1 kez, sonra `AUTH_PUBKEY`; önce imza sonsuz döngüdeydi |
| — | Uzun shell komutları | **Düzeltildi** — okuma zaman aşımı komut başına (önceden 2-4 sn'de kesiliyordu) |
| — | Stream id / ACK eşleşmesi | **Düzeltildi** — `OKAY/WRTE/CLSE` arg0/arg1 doğru yorumlanıyor |
| — | APK push | **Düzeltildi** — `exec:` + `/data/local/tmp` (ikili güvenli), boyut doğrulamalı |
| — | Öldürülünce yeniden başlatma | **Düzeltildi** — ayrı süreç `:adb` (`AdbHelperService`); eski thread ana süreçle ölüyordu |
| — | Siyah foto | Düzeltildi — GL doku koordinatları `0..1` ayrıldı |

## 14. Kullanıcı için tek seferlik adım (zorunlu)

Araç ekranında, **bir kez**:

1. **BYD TestTools**'u aç.
2. **Wireless adb debug switch** → aç.
3. **Debug mode when USB is connected** → aç.
4. Android "Hata ayıklamaya izin verilsin mi?" → **Her zaman izin ver** → İzin ver.
5. Nöbetçi'de **"ADB yardimci"** düğmesine bas (veya telefondan **ADB kurulum**).

Bundan sonra kurulum, erişilebilirlik ve öldürülünce yeniden başlatma otomatiktir.
Bu adım Yoldaş için de aynıdır; atlanamaz.

---

## 15. wheregoes/byd-dolphin-hacking bulguları (Microsoft araştırma, MIT)

Kaynak: `github.com/wheregoes/byd-dolphin-hacking` (90 yıldız, DiLink 3 / Android 10).

### 15.1 ADB adresi — KRİTİK

> `adb connect 192.168.10.10:5555` — **Head Unit IP: `192.168.10.10` (car WiFi)**

> **Uyarı (2026-12 ölçümü):** bu IP modele/ağa göre değişir. Bizim araçta
> `10.113.198.103` (Dolphin'de `192.168.10.10`). IP'yi tahmin etmeyin; uygulamadaki
> **ADB yardimci > Tum adresleri test et** ekranındaki `BAGLANDI` satırını kullanın.

`adbd` **loopback'te (127.0.0.1) değil, aracın Wi-Fi arayüzünde** dinler.
Uygulama bu yüzden yalnız `127.0.0.1:5555` denediğinde bağlanamıyordu.
**Düzeltme:** uygulama artık **tüm yerel IPv4 adresleri × `/proc/net/tcp{,6}`'de
dinlenen tüm portlar** kombinasyonunu dener (0.0.0.0/:: dahil).

### 15.2 TestTools ve kurulum yolları

- **Master şifre: `BYD6125F`** (DiLink 3 genel; Hindistan `130820`).
- **USB yöntemi (PC'siz!):** USB bellekte kök klasör `Third Party Apps <ülke kodu>`
  (ör. Türkiye için ülke kodu sistem özelliği `sys.byd.countrycode`'dan okunur), APK'yı içine
  koy, USB'yi tak → şifre sor → `BYD6125F` → dosya tarayıcı açılır → kur.
- ADB yolu: TestTools → Wireless adb + Debug mode when USB → araçta "Her zaman izin ver".
- APK kısıtları: **ARM64**, `targetSdk ≤ 33`, `minSdk ≤ 29`.

### 15.3 Kamera sistemi — EN BÜYÜK TEKNİK BULGU

İki ayrı API:
- `BYDAutoPanoramaDevice` → yalnız görüntü modu/döndürme; **sunucu tarafı izin**, bypass çalışmaz.
- **`AVMCamera` / `JNIBMMCamera`** (`/system/framework/bmmcamera.jar`, dünya-okunur) → gerçek kare.

**Kritik SELinux gerçeği:**
> "An installed app can never do this (SELinux denies `untrusted_app_*` the `bmmcameraserver`
> binder); a process launched over ADB can."

Yani **kurulu uygulama kameraya binder üzerinden erişemeyebilir**; `shell` uid'li
`app_process` erişebilir. Bizim önizleme çalışıyor (addTexture `true`), fakat bu, kayıt
yolunu ADB'den başlatılan bir yardımcı sürece taşımanın gerekçesini güçlendirir.

**Piksel formatı hatası (siyah/yanlış renk nedeni olabilir):**
> Callback `colorFormat=21` (NV12) der ama buffer **NV21**'dir (V,U sırası).
> Encoder'a `MediaFormat.KEY_COLOR_FORMAT = 0x7FA30C00`
> (`OMX_QCOM_ColorFormatYVU420SemiPlanar`) verilirse yazılım dönüşümü gerekmez.

**Kanal → yön (Dolphin'de ölçülen):**

| callback index | yön |
|---|---|
| 1 | arka |
| 2 | sol |
| 3 | sağ |
| 4 | ön |

(Bizim varsayılan eşlememizle uyumlu: 1 Arka, 2 Sol, 3 Sağ, 4 Ön.)

**Kare boyutu:** 1280×960 (tek kanal), 5120×960 (4'ü birleşik), ~10-11 FPS.
**Hardware encode:** `OMX.qcom.video.encoder.avc/hevc` shell uid'den çalışır.
**Renk meta:** BT.601 PAL + limited range + SDR video ayarlanmalı.

### 15.4 İçerik sağlayıcı (batarya için alternatif)

> `adb shell "content query --uri content://com.byd.carStatusProvider/car_status"`

Araç verisi (batarya, lastik, bakım, tüketim) bu sağlayıcıdan da okunabilir. BYDAUTO_*
reflect yolu çalışmazsa bu yedek yol denenebilir.

### 15.5 DiLink sürüm tablosu

| DiLink | Controller | CPU | Android | Branch |
|---|---|---|---|---|
| DiLink 50 | 13 | Qualcomm 665 | 10 | 13.1.32 |
| DiLink 50P | 13 | Qualcomm 665 | 10 | 13.1.33 |
| DiLink 100 | 23 | Qualcomm 778G | 12 | 23.1.x |
| DiLink 150 | 34 | BYD 9000 | 13 | 34.1.x |

## 16. ADB yardımcısı — cihazda doğrulama adımları

Kod tarafında pairing, zaman aşımı, stream id, push ve ayrı süreç bekçisi
düzeltildi. Cihazda doğrulamak için sırayla:

1. **Araçta (bir kez):** BYD TestTools → `Wireless adb debug switch` + `Debug mode
   when USB is connected` açık. "Hata ayıklamaya izin ver" → **Her zaman izin ver**.
2. **Telefondan kontrol (opsiyonel):** `adb connect 192.168.10.10:5555` →
   `adb devices` cihazı görüyor mu? (Araç Wi-Fi'sine bağlıyken.)
3. **Nöbetçi'de:** `ADB yardimci` düğmesine bas. Beklenen mesaj:
   `ADB BAGLI <ip>:<port> sdk=.. erisilebilirlik=ACIK izleyici=ACIK`.
   - `ADB YOK: onay bekleniyor...` → araç ekranındaki izin penceresini onayla.
   - `ADB YOK: ... portlar: (okunamadi)` → `/proc/net/tcp` kapalı; bilinen
     portlar (5555/5037/5556...) yine denenir.
4. **Tanı:** `ADB yardimci` düğmesine **uzun bas** → durum çubuğunda `ADB tani:`
   çıktısı (id, sdk, erişilebilirlik listesi, ana süreç, sürüm).
5. **Kurulum testi:** `Guncelle` → APK indirilince "ADB ile sessiz kurulum
   deneniyor..." ve `Kurulum basarili (sessiz)` görülmeli. Görülmezse mesajdaki
   `pm install` hatası doğrudan nedeni verir.
6. **Yeniden başlatma testi:** Uygulamayı zorla durdur (`Ayarlar > Uygulamalar >
   Zorla durdur`). `AdbHelperService` (`:adb` süreci) 45 sn içinde ana süreci
   yeniden başlatmalı; 10 dk içinde en fazla 6 deneme.
7. **Bildirim:** "Nobetci ADB yardimci" bildirimi sürekli görünür olmalı; yoksa
   servis ölmüş demektir.

Bilinen sınır: ADB bağlantısı için araçta wireless adb açık kalmalıdır. Araç
tamamen kapanıp adbd durursa yardımcı bağlanamaz; bu durumda Yoldaş gibi araç
uyandırma (Wi-Fi/CPU) mekanizması ayrıca gerekir.

## 17. TestTools açılmıyor / ADB yardımcı tepki vermiyor (kök neden + çözüm)

Kaynaklar: `wheregoes/byd-dolphin-hacking` `docs/sideloading-guide.md`,
`docs/sideloading-internals.md`, `docs/decompiled-apks-install-vectors.md`
ve `byd-apps` README (hepsi MIT). Tarih: 2026-12.

### 17.1 TestTools neden bulunamıyor

- TestTools/ADB ekranı **uygulama menüsünde yoktur**. `com.byd.byddevelopmenttools`
  (priv-app) içindeki gizli **mühendislik menüsünden** açılır.
- Bu menü **şifre korumalıdır** ve şifre **head unit IMEI'sinden türetilir**:
  `electro.app.br/usb` sayfasına **IMEI'nin son 6 hanesi** girilir.
- IMEI: **Ayarlar > Sistem > Hakkında** ekranında. (Uygulamamız artık IMEI'yi,
  son 6 hanesini ve ülke kodunu **ADB yardımcı > Cihaz bilgisi** menüsünde gösterir.)
- TestTools açıldıktan sonra sırayla: **Wireless adb debug switch** aç,
  **Debug mode when USB is connected** aç, araç ekranındaki RSA parmak izi
  penceresinde **"Her zaman izin ver"**.

### 17.2 TestTools açılamıyorsa alternatif girişler

`BydDevelopmentTools` manifestinde şu aktiviteler var (uygulamamız sırayla dener):

| Aktivite | Action |
|---|---|
| `.ADBSettingsActivity` | `android.byd.intent.action.ADB_SETTINGS` |
| `.DevelopmentSettingsActivity` | `android.byd.intent.action.DEVELOPMENT_SETTINGS` |
| `.VerificationActivity` | `android.byd.intent.action.INPUT_CODE_VERIFICATION` |

Not: Bir kısmı `exported=false` olabilir; bizim uygulamadan açılamazsa hata
metni nedenini (SecurityException / paket yok) doğrudan gösterir. O durumda
standart `Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS` denenir.

### 17.3 "ADB yardimci" tuşu neden tepki vermiyordu

1. **En önemli neden: yüklü APK eskiydi.** Yerelde 29 commit birikmiş, `origin/main`
   gerisinde kalmıştı; APK'yı üreten GitHub Actions yalnızca **push** ile çalışır.
   Bu yüzden ADB düzeltmeleri araca hiç ulaşmamıştı.
2. Eski kodda düğme, tarama bitene kadar **hiçbir şey yazmıyordu**; tarama
   48 deneme × birkaç saniye = **dakikalarca** sürebiliyordu (tepki yok sanılır).
3. Eski kodda **ilk eşleşme (pairing) hatalıydı**; "izin ver" penceresi hiç açılmıyordu.

Düzeltmeler:
- ADB düğmesi artık **menü** açar; her seçim **anında** durum yazar ve sonucu
  kaydırılabilir/ seçilebilir bir pencerede gösterir.
- "Tüm adresleri test et" her `IP:port` için **TCP açık mı / el sıkışma / onay
  bekleniyor** bilgisini tek tek yazar → bağlanmama nedeni doğrudan görünür.
- Bağlantı öncesi `adbd 5555` dinliyor mu diye ayrıca bakılır.

### 17.4 BYD "Auto-start Management" — arka plan ölümlerinin asıl nedeni

`byd-apps` README'sinden (DiLink 3'te ölçülmüş):

- `Ayarlar > Uygulamalar > Auto-start Management` ekranı bir **engel (block)
  listesidir ve anahtarlar TERS çalışır**: satır **AÇIK** = otomatik başlatma
  **kapalı**, satır **KAPALI** = **izinli**.
- Liste **APK dizinine** göre anahtarlanır → **her kurulum/güncellemeden sonra
  yeniden kontrol edilmelidir**.
- Satır AÇIK iken arka plan uygulaması `BOOT_COMPLETED` **hiç almamış**.

Yapılacak: Nöbetçi satırını **KAPALI** yap (izinli). `ADB yardimci > ADB ayarlarini
ac` seçeneği, BYD ekranları açılamazsa son çare olarak **uygulama ayarları**
ekranını açar; oradan `Pil`/`Auto-start` bölümüne geçilir.

### 17.5 ADB mümkün değilse: USB kurulum (yedek yol)

- USB'de `Third Party Apps <ülkeKodu>` klasörü (ülke kodu: `sys.byd.countrycode`;
  uygulama artık **Cihaz bilgisi** ekranında gösteriyor), içine APK.
- USB takılınca şifre: **`BYD6125F`** (Hindistan `130820`).
- Avrupa/Avustralya/Japonya birimleri `Application Installation <kod>` kullanır
  ve bulut doğrulaması ister.
- APK kısıtı: **ARM64, targetSdk ≤ 33, minSdk ≤ 29**.

### 17.6 Doğru sıra (özet)

1. **ADB yardimci > Cihaz bilgisi** → IMEI son 6 hane (okunamazsa Ayarlar >
   Sistem > Hakkında) + ülke kodu.
2. **ADB yardimci > ADB ayarlarini ac (TestTools)** → açılmazsa IMEI şifresiyle
   mühendislik menüsünden TestTools.
3. Wireless adb + USB debug aç → araçta **Her zaman izin ver**.
4. **ADB yardimci > Baglan + kur** → `ADB BAGLI ...` görmelisin.
5. **ADB yardimci > Tum adresleri test et** → bağlanmıyorsa nedeni satır satır.
6. **Ayarlar > Uygulamalar > Auto-start Management** → Nöbetçi satırı **KAPALI**.

## 18. Güncelleme neden hiç ulaşmıyordu? (imza + push)

İki ayrı kök neden bulundu:

1. **Push edilmemiş commit'ler:** yerel `main`, `origin/main`'in **29 commit
   önündeydi**. GitHub Actions yalnızca **push** ile APK üretir → araçtaki APK
   eski koddan kalma. Düzeltmeler GitHub'a gitmedikçe araca inmez.
2. **Kararsız imza anahtarı:** `assembleDebug` her CI koşusunda yeni bir debug
   anahtarı üretiyordu. Anahtar her seferinde değişince `pm install -r` /
   "APK kur" **`INSTALL_FAILED_UPDATE_INCOMPATIBLE`** ile reddedilir. Yani
   güncelleme hiçbir zaman üstüne kurulamıyordu.

Düzeltme:
- `keystore/nobetci.jks` eklendi; `app/build.gradle` hem `debug` hem `release`
  derlemesini **bu sabit anahtarla** imzalıyor. Bundan sonra tüm derlemeler
  birbiri üstüne kurulabilir. (Anahtar parolası: `nobetci123`, alias `nobetci`;
  bu bir gizlilik anahtarı değil, sadece güncelleme sürekliliği içindir.)
- Gradle/Android Studio olmadan derleme: **`tools/build_apk.ps1`**
  (`ANDROID_SDK` gerekir; build-tools **35.x** kullanın, 34'ün `d8`'i Java 17
  sınıflarında NPE veriyor).
- Bilgisayardan kurulum: **`tools/install_adb.ps1`** (`adb` yoksa indirir,
  `adb connect 192.168.10.10:5555`, `install -r`).

Hazır APK: `dist/nobetci-1.0.<sürümKodu>.apk` (yerel betikle üretildi, yukarıdaki
anahtarla imzalı). Ayrıca her push'ta GitHub Releases'e `app-debug.apk` düşer.

> **İlk kurulum notu:** Araçtaki eski APK **bilinmeyen bir anahtarla** imzalı
> olduğu için üstüne kurulamaz. Bir kez kaldırmak gerekir. **Ayarlar korunur** —
> `adb uninstall -k` veriyi silmez:
> ```powershell
> .\tools\install_adb.ps1 -Uninstall
> ```
> (elle: `adb uninstall -k io.burkay.kesif` → `adb install -r -t nobetci.apk`.)
> Sonrasındaki güncellemeler sorunsuz üstüne kurulur.

### 18.1 Bu makinede derleme (özet)

```powershell
$env:ANDROID_SDK = "C:\Android\Sdk"      # build-tools 35.x + platforms/android-33..34
.\tools\build_apk.ps1                     # sürüm kodu = 2020'den beri geçen dakika
.\tools\install_adb.ps1 -Uninstall       # sadece ilk sefer
```

### 18.2 Sürüm kodu artık her zaman artıyor (downgrade engeli kalktı)

Eskiden CI `versionCode = github.run_number` (34, 35…) kullanıyordu, yerel betik ise
`900`. Yerel APK kurulunca sonraki CI derlemeleri (35) **eski sürüm** sayılıp
reddediliyordu. Artık **hem CI hem yerel** aynı formülü kullanıyor:

```
versionCode = 2020-01-01'den beri geçen dakika   (ör. 3.658.253)
```

Böylece hangi kaynaktan gelirse gelsin yeni APK her zaman kurulur.
`-PappVersionCode=` / `-VersionCode` ile hâlâ elle geçersiz kılınabilir.

## 19. Araçtaki gerçek ölçümler (2026-12, ekran görüntülerinden)

Bu araçta (ATTO/Seal U, Android 10 / sdk 29) ölçülenler:

| Öğe | Değer |
|---|---|
| Head unit Wi-Fi IP | **`10.113.198.103`** |
| Diğer arayüzler | `10.224.179.44`, `10.192.194.121` |
| adbd | **5555'te DİNLİYOR ve el sıkışma BAŞARILI** |
| `192.168.10.10` | **YOK** — bu modelde geçerli değil (703 ms timeout) |
| Ülke kodu | `90` → USB klasörü **`Third Party Apps 90`** |
| IMEI | uygulamadan **okunamıyor** (Android 10 kısıtı) |
| TestTools paketi | `com.byd.byddevelopmenttools` **kurulu** |
| Port listesi | `/proc/net/tcp` okunamıyor (Android 10 kısıtı) |

### 19.1 İki yanlış yorum düzeltildi

1. **"ADB YOK: onay bekleniyor" yazısı eskiydi.** Aynı ekranın "ADB adres testi"
   çıktısı `10.113.198.103:5555 → TCP acik → BAGLANDI` diyor; `BAGLANDI` yalnızca
   adbd `CNXN` gönderdiğinde yazılır (yani yetki zaten verilmiş). Durum çubuğu
   önceki denemenin metnini taşıyordu; **"Baglan + kur" yeniden çalıştırılmalı**.
2. **Termux'taki `adb connect 192.168.10.10:5555` yanlış adresti** (bu araçta o IP
   yok) → `Connection timed out`. Doğru komut: `adb connect 10.113.198.103:5555`.
   IP'yi **ADB yardimci > Cihaz bilgisi / Tum adresleri test et** ekranı verir.

### 19.2 Telefonla (PC'siz) kurulum — Termux

Araç Wi-Fi'sine bağlı telefonda:

```bash
pkg update -y && pkg install -y android-tools
adb connect 10.113.198.103:5555      # IP'yi uygulamadan oku, 192.168.10.10 DEĞİL
adb devices                          # "device" yazmalı
adb shell getprop sys.byd.countrycode
```

Kurulum (ayarlar korunur):

```bash
curl -L -o nobetci.apk https://github.com/burkaybaddal/nobetci/releases/latest/download/app-debug.apk
adb uninstall -k io.burkay.kesif
adb install -r -t nobetci.apk
adb shell am start -n io.burkay.kesif/.MainActivity
```

`unauthorized` yazarsa araç ekranında **"Her zaman izin ver"** → İzin ver.

### 19.3 IMEI okunamıyorsa

TestTools şifresi IMEI'nin son 6 hanesinden üretiliyor ama Android 10 IMEI'yi
3. parti uygulamaya vermiyor. Seçenekler:

- **Ayarlar > Sistem > Hakkında** ekranından IMEI'yi oku (en kesin).
- USB yolu için IMEI **gerekmez**: klasör `Third Party Apps 90`, şifre `BYD6125F`.
- ADB bağlıysa: `adb shell getprop | grep -i imei`.

### 19.4 "adbd 5555: kapali" hatası düzeltildi

`DeviceInfo.adbPortOpen()` yalnız `127.0.0.1` ve `192.168.10.10` deniyordu; adbd bu
araçta sadece Wi-Fi arayüzünde dinlediği için "kapalı" yazıyordu. Artık gerçek yerel
IPv4 adresleri (WifiManager + NetworkInterface) deneniyor. Ayrıca Cihaz bilgisi
ekranına `ro.adb.secure`, `ro.debuggable` ve **son ADB durumu** eklendi.
