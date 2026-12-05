# To GIS with love — передача знаний (состояние на 0.3.2, 2026-12-05)

Этот файл для новой рабочей сессии: что уже устроено и проверено, где код, как гонять стенд и на какие грабли уже
наступали. Это срез «как сейчас». История решений и замеры — в [DEVLOG.md](DEVLOG.md); он хронологический, и часть
путей там устарела. Перенос на новую версию 2GIS описан в [PORTING.md](PORTING.md), установка для пользователя — в
[README](../README.md).

---

## 1. Что это и в каком состоянии

- Проект — патч 2GIS для Android (ReVanced `.rvp` или `patcher/patch.py`) и своё приложение для часов Wear OS.
  - На часах: карта с зумом и прокруткой, линия маршрута (в том числе пешеходного и общественного транспорта),
    стрелка «куда смотрю», подсказки манёвров.
  - Без интернета карту рисует движок 2GIS на телефоне по офлайн-данным.
- Репозиторий публичный: `github.com/AlekseyKapustyanenko/To-GIS-with-love`.
  - Релизы собирает CI по тегу `v*` (`.github/workflows/build.yml`).
  - Последний релиз — **v0.3.2**, коммит `74f293c`.
- Установка для пользователя — только телефон, без ПК:
  - ReVanced Manager 2.6 → патч по URL `…/releases/latest/download/to-gis-with-love.json`;
  - патчим 2GIS ключом Manager;
  - 2GIS сам ставит приложение на часы (ADB по Wi‑Fi), дальше обновляет его по Bluetooth.
- **Проверено:** на эмуляторах всё, на реальном moto g85 (Android 16) — патч в Manager и уведомление об
  установке на часы.
- **Не проверено:** Galaxy Watch 5 — сопряжение по коду (TLS) и весь путь на реальных часах.

**Нельзя (публичный репозиторий, правила проекта):**
- коммитить APK 2GIS, декомпилированный код, ключи (`keys/` в .gitignore), скриншоты 2GIS. Единственное
  исключение, одобренное владельцем, — `docs/media/watch-demo.webp`;
- использовать встроенные API-ключи 2GIS;
- использовать фирменные шрифты 2GIS (берём Roboto/DejaVu).

Прочие правила работы:
- Демо снимаем в Дубае.
- Коммит и пуш — только по просьбе владельца.

---

## 2. Как это устроено (актуальная архитектура)

```
ТЕЛЕФОН: пропатченный 2GIS (ru.dublgis.dgismobile, подпись ключом Manager/пользователя)
 ├─ основной процесс 2GIS
 │   ├─ Tgwl.onCreate → System.loadLibrary("bcroute") → BcRoute.init         (render-dgis/.../dgis)
 │   │    libbcroute.so (patcher/native): хуки в libv4android.so → геометрия маршрута → /bc/route
 │   ├─ штатный «2GIS для часов» v3: манёвры /notification/*  (сам 2GIS шлёт их своему компаньону)
 │   └─ WatchSetup (через 20 с): есть ли часы без приложения / со старой версией → уведомление + ярлык
 ├─ процесс :bcrender  (наш, в манифесте — patcher/manifest-additions.xml)
 │   ├─ WatchListenerService — принимает /r/* от часов
 │   ├─ RenderService + CarEngine — клиент движка Android Auto → JPEG-кадры /r/frame/... на часы
 │   └─ WatchSetupActivity — установка приложения на часы по ADB (libadb-android)
 └─ процесс :androidauto_engine  (штатный движок Android Auto 2GIS)
     └─ libbcroute.so/camera.c: ищет камеру движка в памяти → files/bcroute/cam

ЧАСЫ: companion/wear (пакет тоже ru.dublgis.dgismobile — так работает Data Layer, подпись та же)
 ├─ MapView — своя тайловая карта (тайлы tile{0..3}.maps.2gis.com, 512px retina, кэш, предзагрузка)
 ├─ PhoneMapController/FrameView (код из render-wear) — режим «карта с телефона» (кадры движка)
 ├─ ModePolicy — Авто / Только тайлы / Только офлайн
 ├─ nav/* — манёвры из v3, маршрут /bc/route, позиция (свой GPS часов, FusedLocation)
 └─ update/* — приём обновления каналом /tgwl/apk и установка через PackageInstaller
```

### Модули `companion/` — что живое, а что запасное

| Модуль | Что | Статус |
|---|---|---|
| `wear` | Приложение для часов. Подтягивает исходники `render-wear` через `sourceSets` | **основное** |
| `render-wear` | Код режима «карта с телефона» для часов (`PhoneMapController`, `FrameView`, `FrameCam`, `Link`, `ModePolicy`) | используется внутри `wear` |
| `render-dgis` | Код, вшиваемый внутрь 2GIS: `BcRoute`, `Tgwl`, `watchsetup/*`, `DgisNav`, плюс копия исходников `render-phone` без UI | **основное**. APK не ставится, из него берётся dex |
| `render-phone` | Отдельное телефонное приложение `ru.bettercompanion.render` для стокового 2GIS + AIDL `ru.dublgis.car.*` | запасной вариант; AIDL и `CarEngine`/`RenderService` переиспользует `render-dgis` |
| `render-common` | `RenderProtocol` — пути `/r/*` | общий |
| `hybrid-wear` | Старый «2GIS Карта+» (`ru.bettercompanion.render`, `HybridActivity`) | **устарел**. Не путать с `wear` (см. §5) |

Сборка набора: `python3 patcher/patch.py kit`, затем `python3 patcher/patch.py rvp`.
- Результат — `patcher/build/to-gis-with-love.rvp`.
- `patcher/build/kit/wear.apk` — release-сборка часов, подписанная `keys/release.jks` (в CI — одноразовым
  ключом). Перед вшиванием её всегда переподписывают ключом, которым подписан 2GIS.
- Версия приложения для часов — `companion/wear/build.gradle.kts` (`versionCode`/`versionName`). По ней
  телефон решает, предлагать ли обновление: capability `tgwl_ver_<versionCode>`.

### ReVanced-патч (`revanced/`)
- bytecode-патч «To GIS with love» ставит `Tgwl.onCreate(this)` в начало `GrymMobileApplication.onCreate()`.
- resource-патч добавляет `lib/arm64-v8a/*`, `assets/tgwl/wear.apk` + `wear.properties`, манифест и capability
  `bc_render_phone`.
- Опция «Приложение для часов» (путь к APK):
  - пусто — патч сам подписывает вшитый `wear.apk` ключом Manager (`ManagerKey`, `ApkUtils.signApk`);
  - **при патче через revanced-cli на ПК опцию нужно передать**, иначе часы в APK не попадут, `WatchSetup` молча
    выходит и уведомления не будет. Это проверено на собственном опыте.

---

## 3. Режим «карта с телефона» = движок Android Auto 2GIS

Это «эмуляция Android Auto»: телефон притворяется головным устройством автомобиля, только без Android Auto.

**Как работает**
1. В 2GIS есть экспортированный сервис `ru.dublgis.car.NavigationService` в процессе `:androidauto_engine`. Он
   не проверяет вызывающего.
2. `CarEngine` (`render-phone/.../CarEngine.kt`) биндится к нему по AIDL-копиям `INavigationService` /
   `ICarServiceCallback` (коды транзакций сохранены). Порядок вызовов:
   `registerCallback` → `setCarContext` → `carServiceStarted/Resumed` → `setSurface(ImageReader W×H, dpi)` →
   `setVisible/StableArea`.
3. Движок рисует векторную карту 2GIS (POI, пробки, позиция) прямо в наш Surface.
   - **Формат ImageReader — RGBX_8888**: с RGBA кадров нет.
   - Работает на офлайн-данных 2GIS.
4. `RenderService` (процесс `:bcrender`) сжимает кадр в JPEG и шлёт на часы `/r/frame/<seq>/<gestureId>/<limits>/<lat,lon,zoom,tilt,bearing>`.
   - Управление потоком через ACK: не больше 2 кадров в полёте.
   - Во время жеста и 1,5 с после — до 12 fps (q50), в покое 1 fps (q80).
5. Часы шлют жесты (пути — `render-common/RenderProtocol.kt`):

   | Путь | Что делает в движке |
   |---|---|
   | `/r/scroll` | `onScroll` |
   | `/r/scale` | `onScale(fx, fy, factor)` |
   | `/r/fling` | инерция |
   | `/r/recenter` | «Где я»: заново отдаём поверхность, движок центрируется на позиции, **масштаб не меняет** |
   | `/r/camera lat,lon` | показать место (переход из тайлов) |
   | `/r/intent` | URI для движка |
   | `/r/start`, `/r/stop` | начать и закончить трансляцию |

   Прогноз жеста на часах: кадр сдвигается и масштабируется локально, пока не придёт кадр с этим `gestureId`.
6. **Камера движка через AIDL недоступна.** Её достаёт `patcher/native/camera.c`:
   - перебирает память в `:androidauto_engine`;
   - находит vtable `dgis::map::clippers::CameraPositionClipper` (через RTTI в рантайме, `locate.c`);
   - объект клиппера `+8` → камера `+0x380 {double lat, lon; float zoom, tilt; double bearing}`;
   - пишет `files/bcroute/cam`, `:bcrender` дописывает камеру в путь кадра.
7. По этой камере часы (`FrameCam`, Web Mercator, мир = 256·2^zoom·dpi/160 px) рисуют поверх кадра свою линию
   маршрута (пешеходного и общественного транспорта) и стрелку компаса. Сам движок умеет только автомобильные
   маршруты, это зашито в ядре.

**Жёсткие ограничения 2GIS (обойти нельзя, проверено)**
- **Основной 2GIS и движок не живут одновременно** (native run_lock).
  - Движок при старте убивает процесс с именем ровно `ru.dublgis.dgismobile`. `:bcrender` живёт, потому что это
    другой процесс.
  - Открыли 2GIS на телефоне → нам приходит `continueCarMessage()` → отпускаем движок. Часы пишут «2GIS открыт на
    телефоне. Нажмите…».
  - Идёт навигация 2GIS (видно по его уведомлению, `DgisNav.kt`) → движок сами не запускаем: маршрут бы прервался.
- Холодный старт движка — около 10 с до первого кадра.
- В процессе движка `BcRoute` отключён: там маршруты автомобильные.
- Масштаб движка в тех же единицах, что и у тайлов. При первом запуске движок открывается с зумом ≈16,86
  (`PhoneMapController.HOME_ZOOM`). Между запусками движок **помнит** зум, поэтому стартовый зум нельзя брать из
  первого кадра.

**Выбор режима на часах (`ModePolicy`, Авто)**

| Условие | Режим |
|---|---|
| идёт маршрут 2GIS | тайлы |
| нет телефона | тайлы |
| движок заблокирован (2GIS открыт) | тайлы |
| нет интернета и >25% видимых тайлов нет в кэше | телефон (офлайн-карта) |
| иначе | тайлы |

- Автопереключение — не чаще раза в 5 с.
- В меню режимы называются «Авто: тайлы/офлайн», «Только тайлы», «Только офлайн».

---

## 4. Часы: поведение UI (что уже сделано, чтобы не переделывать)

- Безель — зум.
  - В тайлах шаг ≈0,5 уровня; `SCROLL,1` — отдалить, `SCROLL,-1` — приблизить.
  - Масштаб по умолчанию — `DEFAULT_ZOOM = 15.0` (`MainActivity`), с ним карта открывается.
- Свайп — прокрутка, щипок — зум, долгий тап — переключить вращение («по направлению» / «север сверху»).
- Кнопка ≡ справа открывает меню: «Найти меня», вращение, режим карты. Кнопка синеет, когда карта ушла от позиции.
- **Двойной тап — «найти меня» (0.3.2)**: позиция и стандартный масштаб одной анимацией (`MapView.flyHome`).
  - Карта крупнее стандарта: сначала отдаление, потом путь; мельче: сначала путь, потом приближение. Фазы
    перекрываются. Порядок выбрал владелец.
  - Путь длиннее ~1,5 экрана: по дороге карта дополнительно отдаляется («горка»), иначе под пролётом пустой фон
    без тайлов.
  - Длительность 1–2,2 с.
  - `GestureDetector` присылает `onDown` и на втором касании двойного тапа, поэтому в `onDown` полёт **не
    отменять**.
  - В режиме движка: `PhoneMapController.recenter(resetZoom = true)` — масштаб `scale()` к 16,86 плюс
    `/r/recenter`; при отдалении сначала масштаб, потом «Где я», при приближении наоборот (пауза 350 мс).
- Плашка с часами внизу, панель манёвра над ней. Иконки манёвров свои (`tools/icons/gen_icons.py`, Material
  Symbols).
- Отладочные extras для `MainActivity`:

  | Extra | Что делает |
  |---|---|
  | `--es mode auto\|tiles\|phone` | режим карты |
  | `--es route <encoded polyline 1e-6>` | тестовый маршрут |
  | `--ef heading <deg>` | подмена компаса |
  | `--es icon <ключ>` | показать панель манёвра |

---

## 5. Стенд: эмуляторы на Windows-хосте, управление из sandbox

**Устройства и запуск**
- adb хоста: `adb -H host.docker.internal -P 5037`. Телефон — `emulator-5554` (1080×2400, ru-RU), часы —
  `emulator-5556` (454×454).
- Запуск (на хосте): `tools\windows\start-emulators.cmd [-Phone] [-NoWear] [-ColdBoot] [-Wipe]`.
  - SDK доступен через junction `E:\bc-android-tools`: в пути проекта пробел.
  - Если эмулятор часов «offline» или завис: `-ColdBoot`.

**Связь часов с телефоном**
- Нужны оба проброса:

  ```
  adb -s emulator-5554 forward tcp:5601 tcp:5601
  adb -s emulator-5556 reverse tcp:5601 tcp:5601
  ```

- Проверка: `adb -s emulator-5556 shell dumpsys activity service WearableService | grep 'connected out of'`.
- `adb root/unroot` и `adb tcpip` на часах **сбрасывают reverse 5601** → добавить заново. Если не помогло:
  `am force-stop com.google.android.gms` на часах.

**Приложение на часах**
- Это `ru.dublgis.dgismobile/ru.bettercompanion.wear.MainActivity`.
- На часах-эмуляторе ещё стоит старый `ru.bettercompanion.render` (HybridActivity, плашка «АВТО · тайлы» сверху).
  **Это не наше текущее приложение** — легко открыть по ошибке.

**Своя сборка приложения на часы с сохранением связи**
- Data Layer требует одинаковую подпись на часах и телефоне. Телефонный 2GIS на эмуляторе подписан ключом
  Manager. Поэтому debug-сборку часов надо переподписать тем же ключом:
  1. Вытащить ключ из Manager: `<данные Manager>/app_signing/manager.keystore`, формат BKS, **пустой пароль
     хранилища**, alias `ReVanced`, пароль ключа `ReVanced`.
  2. Собрать: `./gradlew :wear:assembleDebug`, затем `zipalign -p 4`.
  3. Подписать: `apksigner sign --ks Manager.keystore --ks-type BKS --ks-pass pass: --ks-key-alias ReVanced
     --key-pass pass:ReVanced --provider-class org.bouncycastle.jce.provider.BouncyCastleProvider`. Classpath:
     `apksigner.jar` + `revanced-cli-6.0.0-all.jar` (в нём BouncyCastle).
  4. Установить: `adb -s emulator-5556 install -r`.
- После переустановки режим карты сбрасывается в «Авто», а маршрут на часы приходит заново, только когда телефон
  его перестроит. Перезапустить deeplink.

**Установка приложения на часы из 2GIS (экран WatchSetup) на эмуляторах**
- Порт 5557 занят adb-сервером хоста. Поэтому:

  ```
  adb -s emulator-5556 tcpip 5555
  adb -s emulator-5556 forward tcp:5559 tcp:5555
  ```

  В 2GIS адрес подключения — `10.0.2.2:5559`. После этого вернуть reverse 5601.

**Пропатчить 2GIS локально (без Manager), с сохранением данных**

```
java -jar .tools/revanced/revanced-cli-6.0.0-all.jar patch -p patcher/build/to-gis-with-love.rvp -b \
  -e "To GIS with love" -O "Приложение для часов=<wear.apk, подписанный ключом Manager>" \
  --keystore Manager.keystore --keystore-entry-alias ReVanced --keystore-entry-password ReVanced --signer ReVanced \
  -o out.apk sources/2GIS.apk
adb -s emulator-5554 install -r out.apk
```

- Исходный APK: `sources/2GIS.apk`, 7.32.0.641, локальный, в git не входит.
- `-e` и `-O` обязательны: без них часы не попадут в APK (см. §2).

**Геопозиция, маршрут, жесты**
- Тестовая геопозиция на обоих устройствах:

  ```
  cmd location providers set-test-provider-location <gps|fused|network> --location LAT,LON --accuracy 5
  ```

  На часах сначала `appops set com.android.shell android:mock_location allow`.
- Дубай Марина — `25.0777,55.1395`.
- Маршрут на телефоне:
  `am start -a android.intent.action.VIEW -d "dgis://2gis.ru/routeSearch/rsType/car/from/55.1395,25.0777/to/55.274376,25.197197"`
  (Марина → Бурдж-Халифа; в deeplink сначала lon, потом lat).
  - Deeplink, отправленный во время холодного старта 2GIS, теряется.
  - После свежего патча нужно закрыть онбординг (крестик на «Не забудьте авторизоваться»).
- Жесты на часах:
  - безель: `cmd input rotaryencoder scroll --axis SCROLL,1`;
  - двойной тап одной командой: `cmd input tap X Y; sleep 0.12; cmd input tap X Y`;
  - меню: тап (390,227); пункт режима (227,311) циклически переключает Авто → Только тайлы → Только офлайн.

**Запись видео**
- `screenrecord --bit-rate 1500000 --time-limit 180`. На 8 Мбит часы тормозят: безель и тапы запаздывают.
- Файл VFR: кадров нет, пока экран стоит. Перед монтажом сделать CFR-копию: `ffmpeg -vf fps=30`.
- GIF для README — webp 340 px с круглой маской, 12 fps, `-quality 40`, около 3 МБ.

**Прочее**
- `pkill -f` в sandbox может убить свою же оболочку.
- `ffmpeg -loop 1` для маски — только вместе с `-t`.
- В sandbox нет `bc` и `ffprobe`; `ffmpeg -i` выводит Duration.
- Офлайн-карты Дубая на эмуляторе нет (673 МБ). Поэтому в режиме «Только офлайн» сама карта пустая, но команды
  движка и камера работают — проверять по логу `BC/PhoneMap`.
- Телефонный эмулятор — user build, root нет.
- Тайлы на часах-эмуляторе грузятся из интернета.

**Отладочные свойства логов**
- Телефон: `setprop log.tag.BC_Cam DEBUG` — камера каждого кадра.
- Часы: `setprop log.tag.BC_NoOverlay DEBUG` — кадр без оверлея.
- Логи по тегам: `BC/PhoneMap`, `BC/RenderService`, `BC/RWLink`, `TGWL_Setup`.

---

## 6. Нативная часть и перенос на новые версии 2GIS (кратко)

- `patcher/native/` (`libbcroute.so`, только arm64-v8a):
  - перехват слоя маршрута в `libv4android.so`: vtable-хук `ZenithRouteDataFactory::create_zenith_route_data` и
    inline-хуки `RouteMapObjectSource`;
  - геометрия: `obj->vtable[0x40](obj)` → `*holder` → `route+0x90` = вектор `{u64, lat, lon}`.
- Адреса ищутся **в рантайме** (`locate.c`: по лог-строкам и RTTI) и кэшируются в
  `files/bcroute/addr-<build-id>`. Зашиты только смещения полей (`0x40`/`0x90` маршрута, `0x8`/`0x380` камеры).
- `patcher/profiles/*.toml` — «проверенные версии». `python3 patcher/patch.py info --deep APK` проверяет новую
  сборку на ПК.
- Быстрая итерация по нативу: `tools/dev/swap-lib.sh` (заменить .so в готовом APK примерно за минуту).
- Инструменты реверса: `tools/re/` (`vtname.py`, `xref.py`, `a64dis.py`, `route_dump.py`).
- Подробности — DEVLOG §7.8, §7.10, §7.12 и PORTING.md.

---

## 7. Окружение sandbox

- `tools/setup.sh` восстанавливает `.tools/` (JDK 21, Android SDK, apktool, jadx) в папке проекта. revanced-cli
  `patch.py` скачивает сам в `.tools/revanced/`. Папка проекта переживает потерю sandbox, остальное — нет.
- Gradle: `cd companion && ./gradlew …` с `JAVA_HOME=.tools/jdk`.
- NDK: в `~/ndk` или через `ANDROID_NDK_HOME`. Хостовая ФС не различает регистр, поэтому NDK и рабочие папки
  apktool держать на диске sandbox.
- GitHub: пуш и `gh` работают через прокси sandbox. `gh auth status` показывает «not logged in» — это нормально.
- Задача CI `build` на теге `v*` сама создаёт релиз: `.rvp`, `.json` для Manager, `wear.apk` и zip патчера.

---

## 8. Открытые вопросы и идеи

- **Galaxy Watch 5:** сопряжение по коду (TLS, spake2) при установке приложения на часы и весь путь на реальных
  часах. На эмуляторе порт сопряжения недоступен.
- **Видео:** в пошаговом видео (собиралось вне репозитория) сцена с картой на часах снята со старым двойным тапом.
- **Режим движка:**
  - при отдалении через `/r/scale` нет «горки» как в тайлах, движок едет к позиции сам;
  - `HOME_ZOOM = 16.86` замерен на эмуляторе 2GIS 7.32. На других версиях может отличаться.
- **Устаревшие модули:** `render-phone`, `hybrid-wear` — запасные. Не удалены, но в релиз не входят.
