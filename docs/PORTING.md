# Перенос на новую версию 2GIS

Патч привязан к конкретной сборке `libv4android.so` (нативное ядро 2GIS): адреса функций и раскладка объектов
меняются от версии к версии. Всё, что зависит от версии, лежит в одном файле — `patcher/profiles/<версия>.toml`.
Код (`patcher/native/*.c`) и скрипт (`patcher/patch.py`) менять обычно не нужно.

Если профиль не подходит, ничего не ломается: `patch.py` откажется собирать APK. А если адрес всё-таки окажется
неверным, библиотека сверит пролог функции и не поставит хук, и 2GIS будет работать как обычно.

## Инструменты

`tools/re/` (Python 3, `pip install pyelftools capstone numpy`):

| Скрипт | Что делает |
|---|---|
| `xref.py lib.so "строка"` | код, который ссылается на строку (ADRP+ADD) — так находятся функции по их лог-сообщениям |
| `vtable.py lib.so <RTTI-имя>` | vtable класса по mangled-имени (с учётом `.relr.dyn`) и адреса её слотов |
| `vtname.py lib.so <адрес>` | обратное: имя класса по адресу vtable |
| `a64dis.py lib.so <адрес> [n]` | дизассемблер (capstone) |
| `route_dump.py` | разбор дампов графа объектов маршрута (режим разведки) |

Библиотеку берите из своего APK: `unzip -p 2GIS.apk lib/arm64-v8a/libv4android.so > lib.so`.

## Шаги

1. **Новый профиль.** Скопируйте последний профиль в `patcher/profiles/<новая версия>.toml`, впишите `version`
   и `lib_sha256` (его печатает `patch.py info 2GIS.apk`).
2. **Слой маршрута** (`[native.route]`): методы `dgis::map_routing::RouteMapObjectSource` —
   `add_object`, `replace_all_objects`, `replace_object`, `remove_object`, `clear`. У них есть лог-строки вида
   `"RouteMapObjectSource::add_object: "` → `xref.py` даёт место в функции, начало функции — ближайший выше пролог
   `stp x29, x30, [sp, #-N]!` (`a64dis.py`). Первые 4 слова пролога запишите в `prologue_*`.
3. **Фабрика геометрии** (`create_slot`, `create_fn`): `vtable.py lib.so N4dgis11map_routing22ZenithRouteDataFactoryE`
   → слот `create_zenith_route_data` и адрес функции в нём. `vt_route` и `geom` — смещения, по которым эта функция
   достаёт маршрут и вектор точек (видно в её дизассемблере). Если поменялись — `route_dump.py` по дампам помогает
   найти путь до массива координат.
4. **Камера движка** (`[native.camera]`): `vtable.py lib.so N4dgis3map8clippers21CameraPositionClipperE` → address
   point (адрес vtable + 16). `clipper_cam` и `cam_pos` проверяются на живом процессе: в логе `BC_Cam` должна появиться
   строка `camera: … pos <lat>,<lon> z=…` с правдоподобными координатами и зумом.
5. **Якоря smali** (`[smali]`): если `patch.py apply` пишет «якорь найден 0 раз», откройте
   `GrymMobileApplication.smali` в декоде apktool и поправьте `oncreate_anchor` (обычно меняется только `.locals N`).
6. **Проверка.** `patch.py kit && patch.py apply 2GIS.apk`, установить, затем:
   - `adb logcat -s BC_Route` → `hooks: add=… repl=…` и `vtable hook create_zenith_route_data ok`;
   - построить пешеходный маршрут — на часах появляется линия;
   - режим «офлайн» на часах → `adb logcat -s BC_Cam` → `camera: clipper=…`.

Пришлите профиль pull request'ом — так новая версия появится у всех.
