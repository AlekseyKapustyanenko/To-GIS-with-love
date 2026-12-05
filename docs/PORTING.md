# Новая версия 2GIS

Адреса функций в `libv4android.so` (нативное ядро 2GIS) меняются с каждой сборкой, поэтому они нигде не записаны:
`libbcroute.so` находит их сама при первом запуске (`patcher/native/locate.c`) и кэширует по build-id библиотеки.
Признаки, по которым идёт поиск, обычно переживают обновления:

| Что | Как ищется |
|---|---|
| `RouteMapObjectSource::add_object`, `replace_all_objects`, `clear`, `remove_object`, `replace_object` | по лог-строке (`"RouteMapObjectSource::add_object: "` …): единственная функция, которая загружает её адрес (ADRP+ADD), начало — пролог `stp x29, x30, [sp, #-N]!` |
| слот `create_zenith_route_data` | vtable `N4dgis11map_routing22ZenithRouteDataFactoryE` по RTTI-имени, слот 2 |
| камера движка | vtable `N4dgis3map8clippers21CameraPositionClipperE` по RTTI-имени |

Зашиты только смещения полей внутри объектов: путь до геометрии маршрута (`0x40` — метод vtable, `0x90` — вектор
точек) и до камеры (`0x8`, `0x380`). Неверные значения не ломают 2GIS — данные не пройдут проверку и будут отброшены.

## Проверить новую сборку

```sh
python3 patcher/patch.py info --deep 2GIS.apk    # pip install pyelftools numpy
```

`patcher/locate.py` повторяет правила `locate.c` по файлу. Все строки нашлись — патчите и проверяйте на телефоне:

- `adb logcat -s BC_Locate BC_Route` → `located in … ms: add=…` и `hooks: add=0x… repl=0x…` (без `0x0`);
- построить пешеходный маршрут — на часах появляется линия;
- режим «офлайн» на часах → `adb logcat -s BC_Cam` → `camera: clipper=… pos <lat>,<lon> z=…` с правдоподобными
  координатами и зумом.

Всё работает — добавьте `patcher/profiles/<версия>.toml` (скопируйте существующий: `version`, `lib_sha256` из
`patch.py info`, `[expect]` из `info --deep`) и пришлите pull request'ом: версия станет «проверенной».

## Если что-то не нашлось

Инструменты в `tools/re/` (Python 3, `pip install pyelftools capstone numpy`), библиотеку берите из своего APK:
`unzip -p 2GIS.apk lib/arm64-v8a/libv4android.so > lib.so`.

| Скрипт | Что делает |
|---|---|
| `xref.py lib.so "строка"` | код, который ссылается на строку (ADRP+ADD) |
| `vtable.py lib.so <RTTI-имя>` | vtable класса по mangled-имени (с учётом `.relr.dyn`) и адреса её слотов |
| `vtname.py lib.so <адрес>` | обратное: имя класса по адресу vtable |
| `a64dis.py lib.so <адрес> [n]` | дизассемблер (capstone) |
| `route_dump.py` | разбор дампов графа объектов маршрута |

- **Лог-строка изменилась или пропала.** Найдите новую строку того же метода (`xref.py`, соседние строки в
  `.rodata`) и поправьте таблицу в `locate.c` и `ROUTE_STRINGS` в `locate.py`.
- **Строку грузят несколько функций** (компилятор продублировал код). Нужен дополнительный признак — например,
  вторая строка того же метода.
- **Слот фабрики сдвинулся** (`vtable.py` покажет больше трёх функций). Поправьте индекс слота в обоих файлах.
- **Линии нет, хотя хуки стоят** — поменялась раскладка объекта маршрута. Смотрите дизассемблер
  `create_zenith_route_data` (`a64dis.py`): какой метод vtable он зовёт и по какому смещению берёт вектор точек;
  `route_dump.py` по дампам помогает найти путь до массива координат.
- **Камера не находится** — сверьте `0x8`/`0x380` в `camera.c` на живом процессе.
- **`patch.py apply` не нашёл место вставки в `Application.onCreate`** — проверьте `GrymMobileApplication.smali`
  в декоде apktool и регулярку `ONCREATE_RE` в `patch.py`.
