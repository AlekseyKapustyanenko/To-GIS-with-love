// Поиск нужных мест в libv4android.so прямо в процессе — без адресов, привязанных к версии 2GIS.
#pragma once
#include <link.h>
#include <stdint.h>

enum { BC_ROUTE = 1, BC_CAMERA = 2 };

typedef struct {
    // функции dgis::map_routing::RouteMapObjectSource (абсолютные адреса)
    uintptr_t add, repl_all, clear, remove, repl_one;
    uintptr_t create_slot; // слот create_zenith_route_data в vtable ZenithRouteDataFactory
    uintptr_t clipper_vt;  // address point vtable dgis::map::clippers::CameraPositionClipper
} bc_addrs_t;

/** Запомнить загруженную libv4android.so (вызывать из колбэка dl_iterate_phdr). */
void bc_lib_set(const struct dl_phdr_info *info);
uintptr_t bc_lib_base(void);
/** Адрес внутри исполняемого сегмента библиотеки. */
int bc_in_text(uintptr_t p);
/**
 * Найти адреса группы want (BC_ROUTE | BC_CAMERA). Результат кэшируется в dir по build-id библиотеки:
 * полный перебор кода (~160 МБ, 1–2 с) — один раз на версию 2GIS. Возвращает маску найденных групп.
 */
unsigned bc_locate(const char *dir, unsigned want, bc_addrs_t *out);
/** Первые 4 инструкции можно перенести в трамплин: это начало функции и в них нет PC-относительных команд. */
int bc_hookable(uintptr_t fn);
