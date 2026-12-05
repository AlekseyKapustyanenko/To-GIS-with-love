#!/usr/bin/env python3
"""
To GIS with love — патч 2GIS для часов.

    patcher/patch.py apply 2GIS.apk [-o 2GIS-tgwl.apk]   пропатчить свой APK 2GIS и подписать своим ключом
    patcher/patch.py kit [--out DIR]                      собрать «набор» (наши dex/smali + libbcroute.so)
    patcher/patch.py apply --revanced 2GIS.apk            то же через revanced-cli и наш патч .rvp
    patcher/patch.py rvp                                  собрать патч ReVanced: patcher/build/to-gis-with-love.rvp
    patcher/patch.py sign IN.apk OUT.apk                  только переподписать (тем же ключом, что и часы)
    patcher/patch.py info 2GIS.apk [--deep]               версия 2GIS; --deep — проверить, найдутся ли места перехвата

Что делает apply (см. README):
  1) по SHA-256 lib/arm64-v8a/libv4android.so узнаёт версию (patcher/profiles — проверенные версии;
     другие тоже патчатся, но с предупреждением);
  2) вшивает libbcroute.so (перехват линии маршрута и камеры движка; места перехвата библиотека находит сама
     при запуске — по лог-строкам и RTTI-именам, см. docs/PORTING.md);
  3) вшивает наш код (модуль companion/render-dgis: мост маршрута BcRoute и трансляция карты движка на часы
     в процессе :bcrender) и прописывает его в манифест;
  4) вшивает приложение для часов, подписанное тем же ключом: 2GIS сам предложит поставить его на часы
     (ADB по Wi‑Fi) и обновлять (по Bluetooth);
  5) собирает APK и подписывает ключом keys/release.jks (одинаковая подпись нужна Wear Data Layer).
Сам 2GIS в репозитории не хранится и не распространяется: каждый патчит APK, скачанный сам.

Нужно: Java 17+, apktool (APKTOOL_JAR или .tools/apktool/apktool.jar), Android build-tools (zipalign, apksigner).
Для сборки набора ещё: Android SDK + Gradle (companion/), Android NDK (ANDROID_NDK_HOME).
"""
import argparse, glob, hashlib, os, re, shutil, subprocess, sys, tempfile, tomllib, zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PROFILES = os.path.join(ROOT, "patcher", "profiles")
NATIVE = os.path.join(ROOT, "patcher", "native")
DEFAULT_KIT = os.path.join(ROOT, "patcher", "build", "kit")
RVP = os.path.join(ROOT, "patcher", "build", "to-gis-with-love.rvp")
REVANCED_CLI = ("6.0.0", "https://github.com/ReVanced/revanced-cli/releases/download/v6.0.0/revanced-cli-6.0.0-all.jar",
                "c25549bc17d59d2eb94fa5f86e60e9b77a02772ca88f7050f8f1276f923a9958")
RVP_PATCH = "To GIS with love"
RVP_WEAR_OPTION = "Приложение для часов"
LIB_IN_APK = "lib/arm64-v8a/libv4android.so"


def die(msg):
    sys.exit("patch.py: " + msg)


def run(cmd, **kw):
    shown = [os.path.basename(c) if i == 0 else ("pass:***" if c.startswith("pass:") else c) for i, c in enumerate(cmd)]
    print("  $", " ".join(shown), flush=True)
    subprocess.run(cmd, check=True, **kw)


# ------------------------------------------------------------------ инструменты

def sdk_dir():
    for c in (os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT"), "/opt/android-sdk",
              os.path.join(ROOT, ".tools", "android-sdk"), os.path.expanduser("~/Android/Sdk")):
        if c and os.path.isdir(os.path.join(c, "build-tools")):
            return c
    die("не найден Android SDK (ANDROID_HOME) с build-tools")


def build_tool(name):
    found = shutil.which(name)
    if found:
        return found
    bts = sorted(glob.glob(os.path.join(sdk_dir(), "build-tools", "*", name)))
    if not bts:
        die(f"не найден {name} (Android build-tools)")
    return bts[-1]


def apktool():
    jar = os.environ.get("APKTOOL_JAR") or os.path.join(ROOT, ".tools", "apktool", "apktool.jar")
    if os.path.isfile(jar):
        return ["java", "-jar", jar]
    if shutil.which("apktool"):
        return ["apktool"]
    die("не найден apktool: укажите APKTOOL_JAR или запустите tools/setup.sh")


def ndk_clang():
    cands = [os.environ.get("ANDROID_NDK_HOME"), os.environ.get("NDK"), *sorted(glob.glob(os.path.join(sdk_dir(), "ndk", "*"))),
             *sorted(glob.glob(os.path.expanduser("~/ndk/android-ndk-*")))]
    for c in cands:
        if c:
            cl = glob.glob(os.path.join(c, "toolchains/llvm/prebuilt/*/bin/aarch64-linux-android30-clang"))
            if cl:
                return cl[0]
    die("не найден Android NDK (ANDROID_NDK_HOME)")


# ------------------------------------------------------------------ профили

def load_profiles():
    out = []
    for f in sorted(glob.glob(os.path.join(PROFILES, "*.toml"))):
        with open(f, "rb") as fh:
            out.append(tomllib.load(fh))
    return out


def lib_sha256(apk):
    with zipfile.ZipFile(apk) as z:
        try:
            return hashlib.sha256(z.read(LIB_IN_APK)).hexdigest()
        except KeyError:
            die(f"в {apk} нет {LIB_IN_APK}: нужен полный (не split) APK 2GIS для arm64")


def profile_for(apk):
    """Профиль проверенной версии или None."""
    h = lib_sha256(apk)
    return next((p for p in load_profiles() if p["app"]["lib_sha256"] == h), None)


# ------------------------------------------------------------------ набор (kit)

def build_lib(out):
    os.makedirs(os.path.dirname(out), exist_ok=True)
    run([ndk_clang(), "-shared", "-fPIC", "-O2", "-Wall", "-o", out,
         *(os.path.join(NATIVE, f) for f in ("bcroute.c", "locate.c", "camera.c", "stub.S")), "-llog", "-ldl"])


def build_kit(out):
    print("== сборка набора →", out)
    shutil.rmtree(out, ignore_errors=True)
    os.makedirs(out)
    comp = os.path.join(ROOT, "companion")
    gradlew = os.path.join(comp, "gradlew" + (".bat" if os.name == "nt" else ""))
    run([gradlew, "-q", ":render-dgis:assembleRelease", ":wear:assembleRelease"], cwd=comp)
    embed = os.path.join(comp, "render-dgis/build/outputs/apk/release/render-dgis-release.apk")
    # приложение для часов (вшивается в 2GIS и переподписывается ключом пользователя при apply)
    wear_dir = os.path.join(comp, "wear/build/outputs/apk/release")
    shutil.copy(os.path.join(wear_dir, "wear-release.apk"), os.path.join(out, "wear.apk"))
    import json
    meta = json.load(open(os.path.join(wear_dir, "output-metadata.json")))["elements"][0]
    open(os.path.join(out, "wear.properties"), "w").write(f"versionCode={meta['versionCode']}\nversionName={meta['versionName']}\n")
    # нативные библиотеки зависимостей (ADB-клиент: conscrypt, spake2)
    with zipfile.ZipFile(embed) as z:
        for n in z.namelist():
            if n.startswith("lib/") and n.endswith(".so"):
                dst = os.path.join(out, "jni", *n.split("/")[1:])
                os.makedirs(os.path.dirname(dst), exist_ok=True)
                open(dst, "wb").write(z.read(n))
    # smali храним zip-архивом: R8 даёт классам имена, различающиеся только регистром (Q и q), а набор может лежать
    # на ФС без учёта регистра (Windows/macOS) — распакованные файлы затёрли бы друг друга.
    with tempfile.TemporaryDirectory() as t:
        run([*apktool(), "d", "-f", "-r", "-o", os.path.join(t, "e"), embed])
        with zipfile.ZipFile(os.path.join(out, "smali.zip"), "w", zipfile.ZIP_DEFLATED) as z:
            for sd in glob.glob(os.path.join(t, "e", "smali*")):
                for f in sorted(glob.glob(os.path.join(sd, "**", "*.smali"), recursive=True)):
                    rel = os.path.relpath(f, sd).replace(os.sep, "/")
                    # AIDL движка ru.dublgis.car — родные классы 2GIS, наши копии не нужны
                    if not rel.startswith("ru/dublgis/"):
                        z.write(f, rel)
    build_lib(os.path.join(out, "lib", "arm64-v8a", "libbcroute.so"))
    print("== набор готов")


# ------------------------------------------------------------------ ReVanced

def revanced_cli():
    """revanced-cli (fat jar: в нём и revanced-patcher, против него компилируется наш патч) — скачивается один раз."""
    ver, url, sha = REVANCED_CLI
    jar = os.path.join(ROOT, ".tools", "revanced", f"revanced-cli-{ver}-all.jar")
    if not os.path.isfile(jar):
        import urllib.request
        os.makedirs(os.path.dirname(jar), exist_ok=True)
        print("== скачиваю revanced-cli", ver)
        urllib.request.urlretrieve(url, jar + ".part")
        if hashlib.sha256(open(jar + ".part", "rb").read()).hexdigest() != sha:
            os.remove(jar + ".part")
            die("revanced-cli: контрольная сумма не совпала")
        os.replace(jar + ".part", jar)
    return jar


def build_rvp(kit, out=RVP):
    if not os.path.isdir(kit):
        build_kit(kit)
    cli = revanced_cli()
    print("== сборка патча ReVanced →", out)
    # extension: наш код одним dex (из того же smali, что вшивает apply)
    rve = os.path.join(kit, "extensions", "tgwl.rve")
    os.makedirs(os.path.dirname(rve), exist_ok=True)
    with tempfile.TemporaryDirectory() as t:
        with zipfile.ZipFile(os.path.join(kit, "smali.zip")) as z:
            z.extractall(t)
        run(["java", "-cp", cli, os.path.join(ROOT, "revanced", "tools", "Smali2Dex.java"), t, rve])
    comp = os.path.join(ROOT, "companion")
    gradlew = os.path.join(comp, "gradlew" + (".bat" if os.name == "nt" else ""))
    run([gradlew, "-q", "-p", os.path.join(ROOT, "revanced"), f"-PrevancedCli={cli}", f"-Pkit={os.path.abspath(kit)}", "jar"])
    os.makedirs(os.path.dirname(out), exist_ok=True)
    shutil.copy(os.path.join(ROOT, "revanced", "build", "libs", "to-gis-with-love.rvp"), out)
    # ReVanced Manager на телефоне грузит патчи из dex, а не из .class: кладём рядом classes.dex (как плагин ReVanced)
    with tempfile.TemporaryDirectory() as t:
        lib = [a for p in sorted(glob.glob(os.path.join(sdk_dir(), "platforms", "android-*", "android.jar")))[-1:]
               for a in ("--lib", p)]
        jar = shutil.copy(out, os.path.join(t, "patch.jar"))  # d8 судит о типе входа по расширению
        run([build_tool("d8"), "--release", "--min-api", "26", *lib, "--classpath", cli, "--output", t, jar])
        with zipfile.ZipFile(out, "a") as z:
            z.write(os.path.join(t, "classes.dex"), "classes.dex")
    print("== патч готов:", out)


def apply_revanced(apk, out, kit):
    if not os.path.isfile(RVP):
        build_rvp(kit)
    with tempfile.TemporaryDirectory() as t:
        wear = os.path.join(t, "wear.apk")
        sign(os.path.join(kit, "wear.apk"), wear)  # тем же ключом, что и 2GIS ниже
        patched = os.path.join(t, "patched.apk")
        # revanced-cli подписывает всегда и понимает только свой формат хранилища (BKS) — даём ему одноразовый ключ
        # во временном каталоге, а затем переподписываем нашим keys/release.jks (пароль не попадает в командную строку).
        run(["java", "-Xmx6g", "-jar", revanced_cli(), "patch", "-p", RVP, "-b", "--exclusive",
             "-O", f"{RVP_WEAR_OPTION}={wear}", "-e", RVP_PATCH,
             "--keystore", os.path.join(t, "throwaway.keystore"), "-t", os.path.join(t, "rv"), "-o", patched, apk])
        sign(patched, out)
        shutil.copy(wear, re.sub(r"\.apk$", "", out) + "-wear.apk")


# ------------------------------------------------------------------ вставки в декодированный APK

ONCREATE_HOOK = '''
    # To GIS with love: libbcroute.so (перехват маршрута и камеры движка) + мост к часам; ошибки глотает сам
    invoke-static {p0}, Lru/bettercompanion/dgis/Tgwl;->onCreate(Landroid/content/Context;)V
'''

def manifest_additions():
    """Содержимое <application> из patcher/manifest-additions.xml (общий файл с патчем ReVanced)."""
    x = open(os.path.join(ROOT, "patcher", "manifest-additions.xml"), encoding="utf-8").read()
    start = re.search(r"<application\s[^>]*>", x).end()  # не «<application>» из комментария
    return "\n" + x[start:x.rindex("</application>")].strip("\n") + "\n"


def replace_once(s, old, new, what):
    n = s.count(old)
    if n != 1:
        die(f"{what}: место вставки найдено {n} раз(а) — эта сборка 2GIS устроена иначе (docs/PORTING.md)")
    return s.replace(old, new, 1)


APPLICATION = "ru/dublgis/dgismobile/GrymMobileApplication.smali"
ONCREATE_RE = re.compile(r"^\.method public onCreate\(\)V\n\s*\.(?:locals|registers) \d+\n", re.M)


def patch_tree(d, kit):
    # 1) нативная библиотека
    lib = os.path.join(kit, "lib", "arm64-v8a", "libbcroute.so")
    if not os.path.isfile(lib):
        die(f"в наборе нет {lib} — пересоберите: patch.py kit")
    shutil.copy(lib, os.path.join(d, "lib", "arm64-v8a", "libbcroute.so"))

    for abi in os.listdir(os.path.join(kit, "jni")) if os.path.isdir(os.path.join(kit, "jni")) else []:
        if os.path.isdir(os.path.join(d, "lib", abi)):
            for so in glob.glob(os.path.join(kit, "jni", abi, "*.so")):
                shutil.copy(so, os.path.join(d, "lib", abi))

    # приложение для часов: 2GIS сам предложит установить/обновить его (WatchSetup)
    assets = os.path.join(d, "assets", "tgwl"); os.makedirs(assets, exist_ok=True)
    shutil.copy(os.path.join(kit, "wear.properties"), assets)
    sign(os.path.join(kit, "wear.apk"), os.path.join(assets, "wear.apk"))

    # 2) наш код — в новый dex (smali_classesN)
    n = 2
    while os.path.isdir(os.path.join(d, f"smali_classes{n}")):
        n += 1
    with zipfile.ZipFile(os.path.join(kit, "smali.zip")) as z:
        z.extractall(os.path.join(d, f"smali_classes{n}"))

    # 3) вызов из Application.onCreate
    apps = glob.glob(os.path.join(d, "smali*", APPLICATION))
    if len(apps) != 1:
        die("не найден " + APPLICATION)
    s = open(apps[0]).read()
    m = list(ONCREATE_RE.finditer(s))
    if len(m) != 1:
        die(f"Application.onCreate: найдено {len(m)} раз(а) — эта сборка 2GIS устроена иначе (docs/PORTING.md)")
    open(apps[0], "w").write(s[:m[0].end()] + ONCREATE_HOOK + s[m[0].end():])

    # 4) манифест: сервисы процесса :bcrender
    mf = os.path.join(d, "AndroidManifest.xml")
    s = open(mf).read()
    fgs = '<uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>'
    if "FOREGROUND_SERVICE_SPECIAL_USE" not in s:
        s = replace_once(s, fgs, fgs + '\n    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE"/>', "манифест")
    i = s.rindex("</application>")
    open(mf, "w").write(s[:i] + manifest_additions() + "    " + s[i:])

    # 5) capability, по которой часы находят телефон с картой
    arr = os.path.join(d, "res", "values", "arrays.xml")
    a = open(arr).read()
    item = "<item>verify_remote_2gis_phone_app</item>"
    open(arr, "w").write(replace_once(a, item, item + "\n        <item>bc_render_phone</item>", "arrays.xml"))


# ------------------------------------------------------------------ подпись

def keystore():
    ks = os.environ.get("TGWL_KEYSTORE") or os.path.join(ROOT, "keys", "release.jks")
    pw = os.environ.get("TGWL_KEY_PASS") or os.environ.get("BC_KEY_PASS") or "bettercompanion"
    alias = os.environ.get("TGWL_KEY_ALIAS", "bc")
    if not os.path.isfile(ks):
        os.makedirs(os.path.dirname(ks), exist_ok=True)
        run(["keytool", "-genkeypair", "-keystore", ks, "-alias", alias, "-keyalg", "RSA", "-keysize", "4096",
             "-validity", "36500", "-storepass", pw, "-keypass", pw, "-dname", "CN=To GIS with love, O=Personal"])
        print(f"Создан ключ {ks}. Сохраните бэкап: без него обновить приложения не получится.")
    return ks, pw, alias


def sign(src, dst):
    ks, pw, alias = keystore()
    with tempfile.TemporaryDirectory() as t:
        aligned = os.path.join(t, "aligned.apk")
        run([build_tool("zipalign"), "-f", "-p", "4", src, aligned])
        run([build_tool("apksigner"), "sign", "--ks", ks, "--ks-key-alias", alias, "--ks-pass", "pass:" + pw,
             "--key-pass", "pass:" + pw, "--v1-signing-enabled", "false", "--v2-signing-enabled", "true",
             "--v3-signing-enabled", "true", "--out", dst, aligned])
    if os.path.exists(dst + ".idsig"):
        os.remove(dst + ".idsig")
    out = subprocess.run([build_tool("apksigner"), "verify", "--print-certs", dst], capture_output=True, text=True, check=True).stdout
    print("".join(l + "\n" for l in out.splitlines() if "SHA-256" in l), end="")


def export_bks(out):
    """Тот же ключ в формате BKS — для импорта в ReVanced Manager (Настройки → Import & export → Keystore)."""
    ks, pw, alias = keystore()
    if os.path.exists(out):
        die(f"{out} уже существует")
    # BouncyCastle (провайдер BKS) есть внутри revanced-cli; пароль передаём через окружение, не в командной строке
    run(["keytool", "-importkeystore", "-srckeystore", ks, "-srcalias", alias, "-destkeystore", out,
         "-deststoretype", "BKS", "-destalias", alias, "-providerpath", revanced_cli(),
         "-providerclass", "org.bouncycastle.jce.provider.BouncyCastleProvider", "-noprompt",
         "-srcstorepass:env", "TGWL_KP", "-srckeypass:env", "TGWL_KP",
         "-deststorepass:env", "TGWL_KP", "-destkeypass:env", "TGWL_KP"], env={**os.environ, "TGWL_KP": pw})
    print(f"== {out}: импортируйте его в ReVanced Manager, имя (alias) «{alias}», пароль — как у {os.path.basename(ks)}.\n"
          "   Это копия вашего закрытого ключа: не публикуйте её и удалите с телефона после импорта.")


# ------------------------------------------------------------------ команды

def cmd_apply(a):
    p = profile_for(a.apk)
    if p:
        print(f"== 2GIS {p['app']['version']}: проверенная версия")
    else:
        print("== Эту сборку 2GIS ещё никто не проверял. Патч соберётся; места перехвата библиотека ищет сама при запуске.\n"
              "   Не найдёт — 2GIS будет работать как обычно, только без линии маршрута/офлайн-карты на часах.\n"
              "   Проверить заранее: patch.py info --deep APK")
    kit = a.kit or DEFAULT_KIT
    if not os.path.isdir(kit):
        build_kit(kit)
    out = a.out or re.sub(r"\.apk$", "", a.apk) + "-tgwl.apk"
    if a.revanced:
        apply_revanced(a.apk, out, kit)
        print("== готово:", out)
        return
    # декодируем на локальный диск (на смонтированной ФС Windows apktool спотыкается о регистр имён)
    with tempfile.TemporaryDirectory() as t:
        d = os.path.join(t, "src")
        run([*apktool(), "d", "-f", "-o", d, a.apk])
        patch_tree(d, kit)
        built = os.path.join(t, "built.apk")
        run([*apktool(), "b", "-o", built, d])
        sign(built, out)
        wear_out = re.sub(r"\.apk$", "", out) + "-wear.apk"
        shutil.copy(os.path.join(d, "assets", "tgwl", "wear.apk"), wear_out)
    print("== готово:", out)
    print("   приложение для часов (тот же ключ; 2GIS и сам предложит его установить):", wear_out)


def cmd_info(a):
    p = profile_for(a.apk)
    print(f"2GIS {p['app']['version']}: проверенная версия" if p else
          f"непроверенная сборка (libv4android sha256 {lib_sha256(a.apk)})")
    if not a.deep:
        return
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import locate
    with tempfile.TemporaryDirectory() as t:
        so = os.path.join(t, "libv4android.so")
        with zipfile.ZipFile(a.apk) as z, open(so, "wb") as f:
            f.write(z.read(LIB_IN_APK))
        found = locate.locate(so)
    for k, v in found.items():
        exp = p and p.get("expect", {}).get(k)
        mark = "" if exp is None else (" ✓" if exp == v else f" ≠ ожидалось {exp:#x}")
        print(f"  {k:12} {v:#x}{mark}" if v else f"  {k:12} НЕ НАЙДЕНО")
    if not all(found.values()):
        sys.exit(1)


def main():
    ap = argparse.ArgumentParser(description="To GIS with love — патч 2GIS для часов")
    sub = ap.add_subparsers(dest="cmd", required=True)
    s = sub.add_parser("apply"); s.add_argument("apk"); s.add_argument("-o", "--out"); s.add_argument("--kit")
    s.add_argument("--revanced", action="store_true", help="патчить через revanced-cli и наш .rvp")
    s.set_defaults(f=cmd_apply)
    s = sub.add_parser("kit"); s.add_argument("--out", default=DEFAULT_KIT); s.set_defaults(f=lambda a: build_kit(a.out))
    s = sub.add_parser("rvp"); s.add_argument("--kit", default=DEFAULT_KIT); s.add_argument("--out", default=RVP)
    s.set_defaults(f=lambda a: build_rvp(a.kit, a.out))
    s = sub.add_parser("sign"); s.add_argument("src"); s.add_argument("dst"); s.set_defaults(f=lambda a: sign(a.src, a.dst))
    s = sub.add_parser("bks", help="ключ подписи в формате для ReVanced Manager")
    s.add_argument("-o", "--out", default=os.path.join(ROOT, "keys", "release.bks")); s.set_defaults(f=lambda a: export_bks(a.out))
    s = sub.add_parser("info"); s.add_argument("apk"); s.add_argument("--deep", action="store_true"); s.set_defaults(f=cmd_info)
    a = ap.parse_args()
    try:
        a.f(a)
    except subprocess.CalledProcessError as e:
        # не печатаем аргументы команды: среди них может быть пароль ключа
        die(f"{os.path.basename(e.cmd[0])} завершился с кодом {e.returncode} (подробности — выше)")


if __name__ == "__main__":
    main()
