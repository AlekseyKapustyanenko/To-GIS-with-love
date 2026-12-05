// Поиск мест перехвата в libv4android.so по признакам, которые переживают пересборку 2GIS:
//
//  - методы RouteMapObjectSource — по их лог-строкам ("RouteMapObjectSource::add_object: " …): ищем в коде пару
//    ADRP+ADD, которая загружает адрес строки, и от неё идём назад до пролога функции `stp x29, x30, [sp, #-N]!`;
//  - vtable — по RTTI-имени класса: строка имени → typeinfo (указатель на имя) → vtable (указатель на typeinfo).
//    Библиотека уже загружена и релоцирована, так что указатели в памяти — готовые абсолютные адреса.
//
// Найденное пишется в files/bcroute/addr-<build-id> — при следующих запусках перебора нет.
// Ничего не нашлось или нашлось неоднозначно — соответствующий перехват просто не ставится.
#define _GNU_SOURCE
#include "locate.h"
#include <android/log.h>
#include <elf.h>
#include <stdio.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#define LTAG "BC_Locate"
#define LLOG(...) __android_log_print(ANDROID_LOG_INFO, LTAG, __VA_ARGS__)
#define LWARN(...) __android_log_print(ANDROID_LOG_WARN, LTAG, __VA_ARGS__)

typedef struct { uintptr_t a, b; int x, w; } seg_t;
static seg_t g_seg[16]; static int g_nseg;
static uintptr_t g_base;
static char g_bid[48];

void bc_lib_set(const struct dl_phdr_info *info) {
    g_base = info->dlpi_addr; g_nseg = 0; g_bid[0] = 0;
    for (int i = 0; i < info->dlpi_phnum && g_nseg < 16; i++) {
        const ElfW(Phdr) *ph = &info->dlpi_phdr[i];
        if (ph->p_type == PT_LOAD) {
            seg_t *s = &g_seg[g_nseg++];
            s->a = g_base + ph->p_vaddr; s->b = s->a + ph->p_memsz;
            s->x = (ph->p_flags & PF_X) != 0; s->w = (ph->p_flags & PF_W) != 0;
        } else if (ph->p_type == PT_NOTE) {
            uintptr_t p = g_base + ph->p_vaddr, e = p + ph->p_memsz;
            while (p + 12 <= e) {
                const ElfW(Nhdr) *n = (const ElfW(Nhdr) *)p;
                uintptr_t name = p + 12, desc = name + ((n->n_namesz + 3) & ~3u);
                if (n->n_type == NT_GNU_BUILD_ID && n->n_descsz <= 20)
                    for (unsigned k = 0; k < n->n_descsz; k++) sprintf(g_bid + 2 * k, "%02x", ((unsigned char *)desc)[k]);
                p = desc + ((n->n_descsz + 3) & ~3u);
            }
        }
    }
}

uintptr_t bc_lib_base(void) { return g_base; }

int bc_in_text(uintptr_t p) {
    for (int i = 0; i < g_nseg; i++) if (g_seg[i].x && p >= g_seg[i].a && p < g_seg[i].b) return 1;
    return 0;
}

static const seg_t *text_seg(void) { for (int i = 0; i < g_nseg; i++) if (g_seg[i].x) return &g_seg[i]; return NULL; }

// ------------------------------------------------------------------ строки
/** Адрес строки s (начало строки: перед ней '\0'; exact — после неё тоже '\0'). Первое вхождение, как в tools/re. */
static uintptr_t find_str(const char *s, int exact) {
    char pat[160]; size_t n = strlen(s);
    if (n + 2 > sizeof pat) return 0;
    pat[0] = 0; memcpy(pat + 1, s, n); pat[n + 1] = 0;
    size_t pn = n + 1 + (exact ? 1 : 0);
    for (int i = 0; i < g_nseg; i++) {
        if (g_seg[i].w) continue; // строки — в сегменте только для чтения (вместе с кодом)
        void *r = memmem((void *)g_seg[i].a, g_seg[i].b - g_seg[i].a, pat, pn);
        if (r) return (uintptr_t)r + 1;
    }
    return 0;
}

// ------------------------------------------------------------------ код
#define PROLOGUE(w) (((w) & 0xFFC07FFFu) == 0xA9807BFDu) // stp x29, x30, [sp, #-N]!

static uintptr_t func_start(uintptr_t pc, uintptr_t lo) {
    for (uintptr_t p = pc & ~(uintptr_t)3; p >= lo && pc - p < 0x40000; p -= 4) {
        if (!PROLOGUE(*(uint32_t *)p)) continue;
        // pac/bti перед прологом — тоже часть начала функции
        while (p - 4 >= lo) {
            uint32_t q = *(uint32_t *)(p - 4);
            if (q == 0xd503233f || q == 0xd503245f || q == 0xd50324df || q == 0xd503241f) p -= 4; else break;
        }
        return p;
    }
    return 0;
}

typedef struct { const char *str; uintptr_t page; uint32_t lo; uintptr_t fn; int bad; } xref_t;

/** Один проход по коду: для каждой строки — функция, которая её загружает (должна быть единственной). */
static void xref_scan(xref_t *t, int nt) {
    const seg_t *s = text_seg(); if (!s) return;
    for (uintptr_t p = s->a; p + 32 <= s->b; p += 4) {
        uint32_t i = *(const uint32_t *)p;
        if ((i & 0x9F000000u) != 0x90000000u) continue; // ADRP
        int64_t imm = (int64_t)((((i >> 5) & 0x7FFFF) << 2) | ((i >> 29) & 3));
        if (imm & (1 << 20)) imm -= (1 << 21);
        uintptr_t page = (p & ~(uintptr_t)0xFFF) + (uintptr_t)(imm << 12);
        for (int k = 0; k < nt; k++) {
            if (t[k].page != page) continue;
            uint32_t rd = i & 31;
            for (int j = 1; j < 8; j++) {
                uint32_t a = *(const uint32_t *)(p + 4 * j);
                if ((a & 0xFF800000u) == 0x91000000u && ((a >> 5) & 31) == rd && ((a >> 10) & 0xFFF) == t[k].lo) {
                    uintptr_t f = func_start(p, s->a);
                    if (!f) t[k].bad = 1;
                    else if (t[k].fn && t[k].fn != f) t[k].bad = 1; // строку грузят разные функции — не угадываем
                    else t[k].fn = f;
                    break;
                }
            }
        }
    }
}

int bc_hookable(uintptr_t fn) {
    if (!bc_in_text(fn) || !bc_in_text(fn + 12)) return 0;
    const uint32_t *w = (const uint32_t *)fn;
    int prologue = 0;
    for (int k = 0; k < 4; k++) {
        uint32_t i = w[k];
        if (PROLOGUE(i)) prologue = 1;
        if ((i & 0x1F000000u) == 0x10000000u) return 0;  // ADR/ADRP
        if ((i & 0x7C000000u) == 0x14000000u) return 0;  // B/BL
        if ((i & 0x7E000000u) == 0x34000000u) return 0;  // CBZ/CBNZ/TBZ/TBNZ
        if ((i & 0xFF000010u) == 0x54000000u) return 0;  // B.cond
        if ((i & 0x3B000000u) == 0x18000000u) return 0;  // LDR (literal)
    }
    return prologue;
}

// ------------------------------------------------------------------ RTTI
static int word_in(uintptr_t v, int want_x) {
    for (int i = 0; i < g_nseg; i++) if ((!want_x || g_seg[i].x) && v >= g_seg[i].a && v < g_seg[i].b) return 1;
    return 0;
}

/** Address point vtable класса по mangled-имени (N4dgis…E). 0 — не найдено или неоднозначно. */
static uintptr_t find_vtable(const char *mangled) {
    uintptr_t name = find_str(mangled, 1);
    if (!name) return 0;
    uintptr_t found = 0;
    for (int i = 0; i < g_nseg; i++) {
        if (!g_seg[i].w) continue;
        for (uintptr_t p = (g_seg[i].a + 7) & ~(uintptr_t)7; p + 8 <= g_seg[i].b; p += 8) {
            if (*(uintptr_t *)p != name || p - 8 < g_seg[i].a) continue;
            uintptr_t ti = p - 8; // typeinfo: {vptr, name, …}
            for (int j = 0; j < g_nseg; j++) {
                if (!g_seg[j].w) continue;
                for (uintptr_t q = (g_seg[j].a + 15) & ~(uintptr_t)7; q + 16 <= g_seg[j].b; q += 8) {
                    // vtable: {offset_to_top = 0, typeinfo, fn0, fn1, …}; address point — на fn0
                    if (*(uintptr_t *)q != ti || *(intptr_t *)(q - 8) != 0 || !word_in(*(uintptr_t *)(q + 8), 1)) continue;
                    if (found && found != q + 8) return 0;
                    found = q + 8;
                }
            }
        }
    }
    return found;
}

// ------------------------------------------------------------------ кэш
static const char *const NAMES[] = {"add", "repl_all", "clear", "remove", "repl_one", "create_slot", "clipper_vt"};
#define NF 7
static uintptr_t *field(bc_addrs_t *a, int k) { return &((uintptr_t *)a)[k]; }

static void cache_path(char *buf, size_t n, const char *dir) { snprintf(buf, n, "%s/addr-%s", dir, g_bid[0] ? g_bid : "nobid"); }

static void cache_load(const char *dir, bc_addrs_t *a) {
    char path[320]; cache_path(path, sizeof path, dir);
    FILE *f = fopen(path, "r"); if (!f) return;
    char k[32]; unsigned long v;
    while (fscanf(f, "%31s %lx", k, &v) == 2)
        for (int i = 0; i < NF; i++) if (!strcmp(k, NAMES[i]) && v) *field(a, i) = g_base + v;
    fclose(f);
}

static void cache_save(const char *dir, bc_addrs_t *a) {
    char path[320], tmp[330]; cache_path(path, sizeof path, dir);
    snprintf(tmp, sizeof tmp, "%s.%d", path, (int)getpid());
    FILE *f = fopen(tmp, "w"); if (!f) return;
    for (int i = 0; i < NF; i++) if (*field(a, i)) fprintf(f, "%s %lx\n", NAMES[i], (unsigned long)(*field(a, i) - g_base));
    fclose(f); rename(tmp, path);
}

static unsigned have(const bc_addrs_t *a) {
    unsigned m = 0;
    if (a->add && a->repl_all && a->clear && a->remove && a->repl_one && a->create_slot) m |= BC_ROUTE;
    if (a->clipper_vt) m |= BC_CAMERA;
    return m;
}

unsigned bc_locate(const char *dir, unsigned want, bc_addrs_t *out) {
    memset(out, 0, sizeof *out);
    if (!g_base) return 0;
    cache_load(dir, out);
    unsigned got = have(out);
    if ((got & want) == want) { LLOG("addresses from cache (build-id %s)", g_bid); return got; }

    struct timespec t0, t1; clock_gettime(CLOCK_MONOTONIC, &t0);
    if ((want & BC_ROUTE) && !(got & BC_ROUTE)) {
        xref_t t[] = {
            {"RouteMapObjectSource::add_object: "}, {"RouteMapObjectSource::replace_all_objects: "},
            {"RouteMapObjectSource::clear"}, {"RouteMapObjectSource::remove_object: "},
            {"RouteMapObjectSource::replace_object: old_object: "},
        };
        int nt = sizeof t / sizeof *t, ok = 1;
        for (int k = 0; k < nt; k++) {
            uintptr_t s = find_str(t[k].str, 0);
            if (!s) { LWARN("строка не найдена: %s", t[k].str); ok = 0; }
            t[k].page = s & ~(uintptr_t)0xFFF; t[k].lo = s & 0xFFF;
        }
        if (ok) xref_scan(t, nt);
        uintptr_t *dst[] = {&out->add, &out->repl_all, &out->clear, &out->remove, &out->repl_one};
        for (int k = 0; k < nt; k++) {
            if (t[k].fn && !t[k].bad) *dst[k] = t[k].fn;
            else LWARN("функция не найдена: %s", t[k].str);
        }
        // ZenithRouteDataFactory: {~dtor, ~dtor(deleting), create_zenith_route_data}
        uintptr_t vt = find_vtable("N4dgis11map_routing22ZenithRouteDataFactoryE");
        if (vt && word_in(*(uintptr_t *)vt, 1) && word_in(*(uintptr_t *)(vt + 8), 1) && word_in(*(uintptr_t *)(vt + 16), 1))
            out->create_slot = vt + 16;
        else LWARN("vtable ZenithRouteDataFactory не найдена");
    }
    if ((want & BC_CAMERA) && !out->clipper_vt) {
        out->clipper_vt = find_vtable("N4dgis3map8clippers21CameraPositionClipperE");
        if (!out->clipper_vt) LWARN("vtable CameraPositionClipper не найдена");
    }
    clock_gettime(CLOCK_MONOTONIC, &t1);
    got = have(out);
    LLOG("located in %ld ms (build-id %s): add=%lx repl_all=%lx clear=%lx remove=%lx repl_one=%lx create_slot=%lx clipper_vt=%lx",
         (long)((t1.tv_sec - t0.tv_sec) * 1000 + (t1.tv_nsec - t0.tv_nsec) / 1000000), g_bid,
         out->add ? (unsigned long)(out->add - g_base) : 0, out->repl_all ? (unsigned long)(out->repl_all - g_base) : 0,
         out->clear ? (unsigned long)(out->clear - g_base) : 0, out->remove ? (unsigned long)(out->remove - g_base) : 0,
         out->repl_one ? (unsigned long)(out->repl_one - g_base) : 0, out->create_slot ? (unsigned long)(out->create_slot - g_base) : 0,
         out->clipper_vt ? (unsigned long)(out->clipper_vt - g_base) : 0);
    cache_save(dir, out);
    return got;
}
