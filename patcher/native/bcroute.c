// libbcroute.so — грузится в процесс 2GIS, перехватывает слой маршрута ядра
// (dgis::map_routing::RouteMapObjectSource::add_object / replace_all_objects) и ищет в объекте маршрута геометрию.
#define _GNU_SOURCE
#include <jni.h>
#include <link.h>
#include <dlfcn.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <time.h>
#include <android/log.h>

#define TAG "BC_Route"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

// Адреса функций и vtable не зашиты: их находит locate.c по лог-строкам и RTTI-именам (см. docs/PORTING.md).
#include "locate.h"

static uintptr_t g_base;
static int g_o1 = 0x50, g_o2 = 0x90; // путь до вектора точек (7.32); уточняется поиском по графу
static JavaVM *g_vm; static jclass g_cls; static jmethodID g_onRoute;

static char g_dir[256] = "/data/data/ru.dublgis.dgismobile/files/bcroute";

// ------------------------------------------------------------------ читаемые диапазоны памяти
typedef struct { uintptr_t a, b; } range_t;
static range_t g_ranges[8192]; static int g_nranges;
static void load_ranges(void) {
    FILE *f = fopen("/proc/self/maps", "r"); if (!f) return;
    char line[512]; g_nranges = 0;
    while (fgets(line, sizeof line, f) && g_nranges < 8192) {
        unsigned long a, b; char perm[5];
        if (sscanf(line, "%lx-%lx %4s", &a, &b, perm) == 3 && perm[0] == 'r') { g_ranges[g_nranges].a = a; g_ranges[g_nranges].b = b; g_nranges++; }
    }
    fclose(f);
}
static int readable(uintptr_t p, size_t n) {
    for (int i = 0; i < g_nranges; i++) if (p >= g_ranges[i].a && p + n <= g_ranges[i].b) return 1;
    return 0;
}

// ------------------------------------------------------------------ дамп графа
#define NODE 0x400
#define MAXNODES 4000
static uintptr_t g_seen[MAXNODES]; static int g_nseen;
static int seen(uintptr_t p) { for (int i = 0; i < g_nseen; i++) if (g_seen[i] == p) return 1; return 0; }

static __attribute__((unused)) void scan_coords(uintptr_t p, size_t n, int depth, const char *what) {
    // double lat/lon рядом (Москва-ориентир не зашиваем: широта 40..70, долгота 20..180)
    for (size_t o = 0; o + 16 <= n; o += 8) {
        double a = *(double *)(p + o), b = *(double *)(p + o + 8);
        if (((a > 40 && a < 70 && b > 19 && b < 180) || (b > 40 && b < 70 && a > 19 && a < 180)) && a != (long)a)
            LOGI("cand %s d=%d %lx+%zx: %.6f %.6f", what, depth, (unsigned long)p, o, a, b);
    }
}

static int is_ll(double a, double b) { return a > 40 && a < 70 && b > 19 && b < 180 && a != (long)a; }

static void dump_graph(FILE *out, uintptr_t root, int maxdepth) {
    static uintptr_t q[MAXNODES]; static int qd[MAXNODES], qp[MAXNODES], qo[MAXNODES]; int h = 0, t = 0;
    q[t] = root; qd[t] = 0; qp[t] = -1; qo[t++] = 0; g_nseen = 0;
    while (h < t && g_nseen < MAXNODES) {
        int me = h; uintptr_t p = q[h]; int d = qd[h++];
        if (seen(p) || !readable(p, NODE)) continue;
        g_seen[g_nseen++] = p;
        if (out) { uint64_t hdr[2] = {p, ((uint64_t)d << 32) | NODE}; fwrite(hdr, 8, 2, out); fwrite((void *)p, 1, NODE, out); }
        // массив точек: >=4 пар lat/lon с шагом 24 байта
        for (size_t o = 0; o + 24 * 4 <= NODE; o += 8) {
            int k = 0;
            while (o + 24 * k + 16 <= NODE && is_ll(*(double *)(p + o + 24 * k), *(double *)(p + o + 24 * k + 8))) k++;
            if (k >= 4) {
                char path[256] = ""; int n = me;
                while (n >= 0 && qp[n] >= 0) { char tmp[256]; snprintf(tmp, sizeof tmp, "+%x>%s", qo[n], path); strcpy(path, tmp); n = qp[n]; }
                // конец вектора: в родителе сразу после указателя на этот узел
                uintptr_t end = 0;
                if (qp[me] >= 0) end = *(uintptr_t *)(q[qp[me]] + qo[me] + 8) & 0x00FFFFFFFFFFFFFFull;
                if (d == 2 && qp[me] >= 0 && qp[qp[me]] >= 0) { g_o1 = qo[qp[me]]; g_o2 = qo[me]; }
                LOGI("POINTS d=%d path=%s node=%lx first@+%zx k>=%d end=%lx (%ld bytes) first=%.6f,%.6f",
                     d, path, (unsigned long)p, o, k, (unsigned long)end, (long)(end - p),
                     *(double *)(p + o), *(double *)(p + o + 8));
                break;
            }
        }
        if (d >= maxdepth) continue;
        for (size_t o = 0; o < NODE; o += 8) {
            uintptr_t v = *(uintptr_t *)(p + o) & 0x00FFFFFFFFFFFFFFull; // без тега MTE/TBI
            if (v > 0x10000 && (v & 7) == 0 && t < MAXNODES && readable(v, 16)) { q[t] = v; qd[t] = d + 1; qp[t] = me; qo[t++] = (int)o; }
        }
    }
}

#define STRIDE 24
#define MAXPTS 20000
static double g_pts[MAXPTS * 2];

static __attribute__((unused)) int points_at(uintptr_t obj, int o1, int o2, int verbose) {
    if (!readable(obj + o1, 8)) return -1;
    uintptr_t a = *(uintptr_t *)(obj + o1) & 0x00FFFFFFFFFFFFFFull;
    if (!readable(a + o2, 16)) return -1;
    uintptr_t b = *(uintptr_t *)(a + o2) & 0x00FFFFFFFFFFFFFFull, e = *(uintptr_t *)(a + o2 + 8) & 0x00FFFFFFFFFFFFFFull;
    if (e < b || (e - b) % STRIDE || (e - b) / STRIDE < 2 || (e - b) / STRIDE > MAXPTS || !readable(b, e - b)) {
        LOGW("points_at: route=%lx begin=%lx end=%lx bytes=%ld readable=%d", (unsigned long)a, (unsigned long)b, (unsigned long)e,
             (long)(e - b), b ? readable(b, 16) : 0);
        return -1;
    }
    int n = (int)((e - b) / STRIDE);
    for (int i = 0; i < n; i++) {
        double la = *(double *)(b + i * STRIDE + 8), lo = *(double *)(b + i * STRIDE + 16);
        if (!(la > -90 && la < 90 && lo > -180 && lo <= 180) || (la == 0 && lo == 0)) { LOGW("bad pt %d/%d: %f %f", i, n, la, lo); return -1; }
        g_pts[i * 2] = la; g_pts[i * 2 + 1] = lo;
    }
    return n;
}

static void send_points(int n) {
    if (!g_vm || !g_cls || !g_onRoute) return;
    JNIEnv *env = NULL;
    if ((*g_vm)->GetEnv(g_vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK &&
        (*g_vm)->AttachCurrentThreadAsDaemon(g_vm, &env, NULL) != JNI_OK) return;
    jdoubleArray arr = (*env)->NewDoubleArray(env, n * 2);
    if (n > 0) (*env)->SetDoubleArrayRegion(env, arr, 0, n * 2, g_pts);
    (*env)->CallStaticVoidMethod(env, g_cls, g_onRoute, arr);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    (*env)->DeleteLocalRef(env, arr);
}

static pthread_mutex_t g_mx = PTHREAD_MUTEX_INITIALIZER;
static int g_dumps;
static __attribute__((unused)) void dump(const char *kind, uintptr_t obj) {
    pthread_mutex_lock(&g_mx);
    if (g_dumps < 12) {
        load_ranges();
        char path[320]; snprintf(path, sizeof path, "%s/%s_%02d.bin", g_dir, kind, g_dumps++);
        FILE *f = fopen(path, "wb");
        dump_graph(f, obj, 4); if (f) fclose(f);
        LOGI("dump %s obj=%lx nodes=%d -> %s", kind, (unsigned long)obj, g_nseen, path);
    }
    pthread_mutex_unlock(&g_mx);
}

// ------------------------------------------------------------------ перехват
typedef void (*fn2)(void *, void *);
static fn2 orig_add, orig_repl;

// Геометрию берём так же, как сам движок в ZenithRouteDataFactory::create_zenith_route_data (7.32):
//   holder = obj->vtable[0x40/8](obj); route = *holder; geometry = vector<{u64, lat, lon}> по route+0x90.
// Раскладка объектов меняется реже адресов; если поменяется — extract() отбросит мусор (проверка точек).
#define VOFF_ROUTE 0x40
#define ROUTE_GEOM 0x90
static int extract(uintptr_t obj) {
    pthread_mutex_lock(&g_mx);
    load_ranges();
    int n = -1;
    if (readable(obj, 8)) {
        uintptr_t vptr = *(uintptr_t *)obj & 0x00FFFFFFFFFFFFFFull;
        if (readable(vptr + VOFF_ROUTE, 8)) {
            uintptr_t fn = *(uintptr_t *)(vptr + VOFF_ROUTE);
            // getter должен лежать в коде libv4android (защита от мусора вместо объекта)
            if (bc_in_text(fn)) {
                uintptr_t holder = ((uintptr_t (*)(uintptr_t))fn)(obj);
                if (readable(holder, 8)) {
                    uintptr_t route = *(uintptr_t *)holder & 0x00FFFFFFFFFFFFFFull;
                    if (readable(route + ROUTE_GEOM, 16)) n = -2;
                    if (n == -2) {
                        // points_at ждёт obj+o1 → указатель; здесь route уже известен — читаем вектор напрямую
                        uintptr_t b = *(uintptr_t *)(route + ROUTE_GEOM) & 0x00FFFFFFFFFFFFFFull;
                        uintptr_t e = *(uintptr_t *)(route + ROUTE_GEOM + 8) & 0x00FFFFFFFFFFFFFFull;
                        n = -1;
                        if (e > b && (e - b) % STRIDE == 0 && (e - b) / STRIDE >= 2 && (e - b) / STRIDE <= MAXPTS && readable(b, 16) && readable(e - 16, 16)) {
                            n = (int)((e - b) / STRIDE);
                            for (int i = 0; i < n; i++) {
                                double la = *(double *)(b + i * STRIDE + 8), lo = *(double *)(b + i * STRIDE + 16);
                                if (!(la > -90 && la < 90 && lo > -180 && lo <= 180)) { LOGW("bad pt %d/%d", i, n); n = -1; break; }
                                g_pts[i * 2] = la; g_pts[i * 2 + 1] = lo;
                            }
                        } else LOGW("geom: route=%lx b=%lx e=%lx", (unsigned long)route, (unsigned long)b, (unsigned long)e);
                    }
                }
            }
        }
    }
    pthread_mutex_unlock(&g_mx);
    return n;
}

// Слоёв маршрута несколько (поиск, навигация, мини-карта). Каждый рисуемый объект маршрута держим
// «слабой ссылкой» на его control block (libc++ __shared_weak_count: +8 shared_owners, +16 weak_owners):
// объект жив, пока shared_owners != -1. Показываем последний живой; живых нет — маршрута нет.
#define MAXE 32
static struct { uintptr_t obj, ctrl; unsigned seq; } g_e[MAXE];
static unsigned g_seq; static int g_sentEmpty = 1; static uintptr_t g_shown; static long g_emptySince;

static int alive(int i) { return g_e[i].obj && __atomic_load_n((long *)(g_e[i].ctrl + 8), __ATOMIC_ACQUIRE) >= 0; }
static void release(int i) {
    uintptr_t c = g_e[i].ctrl;
    // Новый маршрут (перестроение) аллокатор часто кладёт по адресу умершего: «уже показан» сбрасываем
    if (g_e[i].obj == g_shown) g_shown = 0;
    g_e[i].obj = 0; g_e[i].ctrl = 0;
    if (__atomic_fetch_sub((long *)(c + 16), 1, __ATOMIC_ACQ_REL) == 0) {
        void (**vt)(uintptr_t) = *(void (***)(uintptr_t))c;
        vt[4](c); // __on_zero_shared_weak: освободить control block
    }
}

static void publish_locked(void) {
    int best = -1;
    for (int i = 0; i < MAXE; i++) {
        if (g_e[i].obj && !alive(i)) { release(i); continue; }
        if (g_e[i].obj && (best < 0 || g_e[i].seq > g_e[best].seq)) best = i;
    }
    // Пусто бывает и на миг (поиск → навигация: объект поиска умер, навигационный ещё не создан) —
    // снимаем маршрут с часов, только если пусто дольше 10 с
    if (best < 0) {
        struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts);
        if (!g_emptySince) g_emptySince = ts.tv_sec;
        if (!g_sentEmpty && ts.tv_sec - g_emptySince >= 10) { send_points(0); g_sentEmpty = 1; g_shown = 0; }
        return;
    }
    g_emptySince = 0;
    if (g_e[best].obj == g_shown) return;
    int n = extract(g_e[best].obj);
    if (n > 0) { send_points(n); g_sentEmpty = 0; g_shown = g_e[best].obj; }
}

/** sp — указатель на shared_ptr<IRouteMapObject> {obj, ctrl}. */
static void put_sp(void *sp) {
    if (!sp) return;
    uintptr_t obj = ((uintptr_t *)sp)[0], ctrl = ((uintptr_t *)sp)[1];
    if (!obj || !ctrl) return;
    int fr = -1;
    for (int i = 0; i < MAXE; i++) {
        if (g_e[i].obj == obj) {
            if (g_e[i].ctrl == ctrl) { g_e[i].seq = ++g_seq; return; }
            release(i); // тот же адрес, другой control block — это уже другой объект
        }
        if (!g_e[i].obj && fr < 0) fr = i;
    }
    if (fr < 0) { int old = 0; for (int i = 1; i < MAXE; i++) if (g_e[i].seq < g_e[old].seq) old = i; release(old); fr = old; }
    __atomic_fetch_add((long *)(ctrl + 16), 1, __ATOMIC_RELAXED); // weak-ссылка: control block не освободится
    g_e[fr].obj = obj; g_e[fr].ctrl = ctrl; g_e[fr].seq = ++g_seq;
}

static fn2 orig_remove; typedef void (*fn1)(void *); static fn1 orig_clear;
static pthread_mutex_t g_tab = PTHREAD_MUTEX_INITIALIZER;

static void hook_add(void *self, void *sp) {
    orig_add(self, sp);
    pthread_mutex_lock(&g_tab); put_sp(sp); LOGI("add_object src=%p", self); publish_locked(); pthread_mutex_unlock(&g_tab);
}

static void hook_repl(void *self, void *vec) {
    uintptr_t *v = (uintptr_t *)vec; // std::vector<shared_ptr>: begin, end, cap
    size_t n = v ? (v[1] - v[0]) / 16 : 0;
    uintptr_t first[2] = {0, 0};
    if (n) { first[0] = ((uintptr_t *)v[0])[0]; first[1] = ((uintptr_t *)v[0])[1]; }
    orig_repl(self, vec);
    // Альтернативы при выборе маршрута: первый в списке — выбранный, поднимаем его приоритет
    pthread_mutex_lock(&g_tab); if (n) put_sp(first); LOGI("replace_all_objects src=%p n=%zu", self, n); publish_locked(); pthread_mutex_unlock(&g_tab);
}

static void hook_remove(void *self, void *sp) {
    orig_remove(self, sp);
    pthread_mutex_lock(&g_tab); LOGI("remove_object src=%p", self); publish_locked(); pthread_mutex_unlock(&g_tab);
}


typedef void (*fn3)(void *, void *, void *); static fn3 orig_repl1;
static void hook_repl1(void *self, void *oldsp, void *newsp) {
    uintptr_t o = oldsp ? *(uintptr_t *)oldsp : 0, n = newsp ? *(uintptr_t *)newsp : 0;
    orig_repl1(self, oldsp, newsp);
    pthread_mutex_lock(&g_tab); put_sp(newsp);
    LOGI("replace_object src=%p %lx -> %lx", self, (unsigned long)o, (unsigned long)n); publish_locked(); pthread_mutex_unlock(&g_tab);
}

__attribute__((visibility("hidden"))) void *bc_orig_create;
extern void bc_create_stub(void);
/** Каждый рисуемый маршрут (любой карты, в т.ч. навигации) проходит через фабрику данных отрисовки. */
__attribute__((visibility("hidden"))) void bc_observe_create(void *sp) {
    uintptr_t obj = sp ? *(uintptr_t *)sp : 0;
    if (!obj) return;
    // Данные отрисовки пересоздаются, когда меняется геометрия (перестроение может прийти в тот же объект):
    // читаем точки заново, одинаковые BcRoute.onRoute отбросит сам
    pthread_mutex_lock(&g_tab); g_shown = 0; put_sp(sp); LOGI("create_route_data obj=%lx", (unsigned long)obj); publish_locked(); pthread_mutex_unlock(&g_tab);
}

static void hook_clear(void *self) {
    orig_clear(self);
    pthread_mutex_lock(&g_tab); LOGI("clear src=%p", self); publish_locked(); pthread_mutex_unlock(&g_tab);
}

// Трамплин: 4 исходные инструкции + прыжок назад. Патч: LDR X16,#8; BR X16; .quad hook
static void *make_hook(uintptr_t target, void *hook) {
    if (!target) return NULL;
    if (!bc_hookable(target)) { LOGW("начало функции %lx не подходит для перехвата", (unsigned long)(target - g_base)); return NULL; }
    uint32_t *tr = mmap(NULL, 4096, PROT_READ | PROT_WRITE | PROT_EXEC, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (tr == MAP_FAILED) { LOGW("mmap tramp failed"); return NULL; }
    memcpy(tr, (void *)target, 16);
    tr[4] = 0x58000050; tr[5] = 0xd61f0200; *(uint64_t *)&tr[6] = target + 16;
    __builtin___clear_cache((char *)tr, (char *)(tr + 8));
    uintptr_t page = target & ~(uintptr_t)4095;
    if (mprotect((void *)page, 8192, PROT_READ | PROT_WRITE | PROT_EXEC) != 0) { LOGW("mprotect failed"); return NULL; }
    uint32_t patch[4] = {0x58000050, 0xd61f0200, 0, 0};
    *(uint64_t *)&patch[2] = (uint64_t)(uintptr_t)hook;
    memcpy((void *)target, patch, 16);
    __builtin___clear_cache((char *)target, (char *)target + 16);
    mprotect((void *)page, 8192, PROT_READ | PROT_EXEC);
    return tr;
}

static int find_cb(struct dl_phdr_info *i, size_t s, void *d) {
    (void)s; (void)d;
    if (i->dlpi_name && strstr(i->dlpi_name, "libv4android.so")) { bc_lib_set(i); g_base = i->dlpi_addr; return 1; }
    return 0;
}

static void *worker(void *arg) {
    (void)arg;
    for (int i = 0; i < 600 && !g_base; i++) { dl_iterate_phdr(find_cb, NULL); if (!g_base) usleep(200000); }
    if (!g_base) { LOGW("libv4android.so не загружена"); return NULL; }
    LOGI("libv4android base=%lx", (unsigned long)g_base);
    mkdir(g_dir, 0700);
    char cmd[256] = {0};
    FILE *cf = fopen("/proc/self/cmdline", "r"); if (cf) { fread(cmd, 1, sizeof cmd - 1, cf); fclose(cf); }
    int engine = strstr(cmd, "androidauto_engine") != NULL; // процесс движка Android Auto: ещё и камера
    bc_addrs_t a;
    unsigned got = bc_locate(g_dir, BC_ROUTE | (engine ? BC_CAMERA : 0), &a);
    if (engine) {
        extern void bc_camera_start(uintptr_t, const char *);
        if (got & BC_CAMERA) bc_camera_start(a.clipper_vt, g_dir); else LOGW("камера движка не найдена");
    }
    orig_add = (fn2)make_hook(a.add, (void *)hook_add);
    orig_repl = (fn2)make_hook(a.repl_all, (void *)hook_repl);
    orig_clear = (fn1)make_hook(a.clear, (void *)hook_clear);
    orig_remove = (fn2)make_hook(a.remove, (void *)hook_remove);
    orig_repl1 = (fn3)make_hook(a.repl_one, (void *)hook_repl1);
    if (a.create_slot) {   // виртуальный метод: подменяем указатель в vtable (не код — надёжно и под трансляцией ARM)
        uintptr_t slot = a.create_slot, fn = *(uintptr_t *)slot;
        if (bc_in_text(fn)) {
            bc_orig_create = (void *)fn;
            uintptr_t page = slot & ~(uintptr_t)4095;
            if (mprotect((void *)page, 4096, PROT_READ | PROT_WRITE) == 0) {
                *(uintptr_t *)slot = (uintptr_t)bc_create_stub;
                mprotect((void *)page, 4096, PROT_READ);
                LOGI("vtable hook create_zenith_route_data ok");
            } else LOGW("vtable mprotect failed");
        } else LOGW("vtable slot: %lx не код", (unsigned long)fn);
    }
    LOGI("hooks: add=%p repl=%p clear=%p remove=%p repl1=%p", (void *)orig_add, (void *)orig_repl, (void *)orig_clear,
         (void *)orig_remove, (void *)orig_repl1);
    for (;;) { sleep(2); pthread_mutex_lock(&g_tab); publish_locked(); pthread_mutex_unlock(&g_tab); }
    return NULL;
}

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *r) {
    (void)r;
    g_vm = vm;
    JNIEnv *env;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) == JNI_OK) {
        jclass c = (*env)->FindClass(env, "ru/bettercompanion/dgis/BcRoute");
        if (c) { g_cls = (*env)->NewGlobalRef(env, c); g_onRoute = (*env)->GetStaticMethodID(env, c, "onRoute", "([D)V"); }
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    }
    LOGI("loaded, bridge=%p", (void *)g_onRoute);
    pthread_t t; pthread_create(&t, NULL, worker, NULL); pthread_detach(t);
    return JNI_VERSION_1_6;
}
