// Камера движка Android Auto (процесс :androidauto_engine) → файл files/bcroute/cam, чтобы :bcrender прикладывал её
// к каждому кадру, а часы рисовали поверх кадра свою линию маршрута и стрелку «куда смотрю».
//
// Где лежит (адреса — из профиля версии, см. patcher/profiles и docs/PORTING.md): объект dgis::map::clippers::CameraPositionClipper
// (vtable address point = base+0x1485b2a8) хранит на +8 указатель на объект камеры X, а в X по +0x380 —
// CameraPosition {double lat; double lon; float zoom; float tilt; double bearing}.
// Экземпляр клиппера ищем перебором резидентной памяти по указателю на vtable (один раз за запуск движка).
#include <android/log.h>
#include <math.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>

#define CTAG "BC_Cam"
#define CLOG(...) __android_log_print(ANDROID_LOG_INFO, CTAG, __VA_ARGS__)

#define OFF_CLIPPER_VT BC_CLIPPER_VTABLE
#define CLIPPER_CAM BC_CLIPPER_CAM
#define CAM_POS BC_CAM_POS

typedef struct { uintptr_t a, b; } region_t;
static region_t g_rg[8192]; static int g_nrg;

static void load_maps(void) {
    FILE *f = fopen("/proc/self/maps", "r"); if (!f) return;
    char line[512]; g_nrg = 0;
    while (fgets(line, sizeof line, f) && g_nrg < 8192) {
        unsigned long a, b; char perm[8];
        if (sscanf(line, "%lx-%lx %7s", &a, &b, perm) != 3) continue;
        if (perm[0] != 'r' || perm[1] != 'w') continue;
        if (strstr(line, "/dev/") || strstr(line, "[vvar]") || strstr(line, "gralloc") || strstr(line, "dmabuf")) continue;
        g_rg[g_nrg].a = a; g_rg[g_nrg].b = b; g_nrg++;
    }
    fclose(f);
}

static int readable(uintptr_t p, size_t n) {
    for (int i = 0; i < g_nrg; i++) if (p >= g_rg[i].a && p + n <= g_rg[i].b) return 1;
    return 0;
}

typedef struct { double lat, lon; float zoom, tilt; double bearing; } campos_t;

static int valid(const campos_t *c) {
    return c->lat > -85 && c->lat < 85 && c->lon >= -180 && c->lon <= 180 && !(c->lat == 0 && c->lon == 0)
        && c->zoom > 1.0f && c->zoom < 23.0f && c->tilt >= 0.0f && c->tilt <= 85.0f && fabs(c->bearing) <= 720.0;
}

static uintptr_t g_vt, g_clipper, g_cam;

/** Перебор резидентных страниц (mincore): адресное пространство движка ~31 ГБ, почти всё — резерв. */
static void find_clipper(void) {
    static unsigned char vec[4096];
    load_maps();
    for (int i = 0; i < g_nrg && !g_cam; i++)
        for (uintptr_t c = g_rg[i].a; c < g_rg[i].b && !g_cam; c += 4096ul * 4096) {
            uintptr_t ce = c + 4096ul * 4096; if (ce > g_rg[i].b) ce = g_rg[i].b;
            if (mincore((void *)c, ce - c, vec) != 0) continue;
            for (uintptr_t pg = c; pg < ce && !g_cam; pg += 4096) {
                if (!(vec[(pg - c) >> 12] & 1)) continue;
                for (uintptr_t p = pg; p < pg + 4096; p += 8) {
                    if (*(uintptr_t *)p != g_vt || !readable(p + CLIPPER_CAM, 8)) continue;
                    uintptr_t x = *(uintptr_t *)(p + CLIPPER_CAM);
                    if ((x & 7) || !readable(x + CAM_POS, sizeof(campos_t))) continue;
                    campos_t cp; memcpy(&cp, (void *)(x + CAM_POS), sizeof cp);
                    if (!valid(&cp)) continue;
                    g_clipper = p; g_cam = x;
                    CLOG("camera: clipper=%lx cam=%lx pos %.6f,%.6f z=%.3f tilt=%.2f bearing=%.2f", (unsigned long)p, (unsigned long)x,
                         cp.lat, cp.lon, cp.zoom, cp.tilt, cp.bearing);
                    break;
                }
            }
        }
}

static void *cam_worker(void *arg) {
    const char *dir = (const char *)arg;
    char path[320], tmp[330];
    snprintf(path, sizeof path, "%s/cam", dir); snprintf(tmp, sizeof tmp, "%s/cam.tmp", dir);
    campos_t last = {0};
    unsigned seq = 0;
    int miss = 0;
    sleep(3);
    for (;;) {
        if (!g_cam) {
            find_clipper();
            if (!g_cam) { if (miss++ < 3) CLOG("camera not found yet"); sleep(2); continue; }
        }
        campos_t cp;
        // Объект мог быть освобождён (перезапуск карты) — тогда vtable на месте клиппера уже не наша
        if (*(volatile uintptr_t *)g_clipper != g_vt || *(volatile uintptr_t *)(g_clipper + CLIPPER_CAM) != g_cam) {
            CLOG("camera lost, rescanning"); g_cam = 0; continue;
        }
        memcpy(&cp, (void *)(g_cam + CAM_POS), sizeof cp);
        if (!valid(&cp)) { usleep(50000); continue; }
        if (memcmp(&cp, &last, sizeof cp) != 0) {
            last = cp; seq++;
            FILE *f = fopen(tmp, "w");
            if (f) {
                fprintf(f, "%u,%.7f,%.7f,%.4f,%.3f,%.3f\n", seq, cp.lat, cp.lon, cp.zoom, cp.tilt, cp.bearing);
                fclose(f); rename(tmp, path);
            }
        }
        usleep(40000);
    }
    return NULL;
}

void bc_camera_start(uintptr_t base, const char *dir) {
    char cmd[256] = {0};
    FILE *f = fopen("/proc/self/cmdline", "r"); if (!f) return;
    fread(cmd, 1, sizeof cmd - 1, f); fclose(f);
    if (!strstr(cmd, "androidauto_engine")) return;
    g_vt = base + OFF_CLIPPER_VT;
    CLOG("engine process: camera export → %s/cam", dir);
    pthread_t t; pthread_create(&t, NULL, cam_worker, (void *)dir); pthread_detach(t);
}
