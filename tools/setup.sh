#!/bin/bash
# Восстановление окружения. Всё ставится в <project>/.tools, чтобы пережить потерю sandbox.
# Повторный запуск идемпотентен (уже скачанное пропускается).
set -e
P="$(cd "$(dirname "$0")/.." && pwd)"
T="$P/.tools"; mkdir -p "$T"
DL="$T/.dl"; mkdir -p "$DL"

# --- JDK 21 (Temurin) ---
if [ ! -x "$T/jdk/bin/java" ]; then
  curl -sL -o "$DL/jdk.tgz" "https://api.adoptium.net/v3/binary/latest/21/ga/linux/x64/jdk/hotspot/normal/eclipse"
  # tar прямо на смонтированную папку хоста падает на метаданных каталогов → через /tmp
  X=$(mktemp -d); tar xzf "$DL/jdk.tgz" -C "$X" --strip-components=1
  rm -rf "$T/jdk"; cp -r "$X" "$T/jdk"; rm -rf "$X"
fi
export JAVA_HOME="$T/jdk"; export PATH="$JAVA_HOME/bin:$PATH"
java -version 2>&1 | head -1

# --- jadx ---
if [ ! -x "$T/jadx/bin/jadx" ]; then
  JV=$(curl -s https://api.github.com/repos/skylot/jadx/releases/latest | python3 -c 'import sys,json;print(json.load(sys.stdin)["tag_name"].lstrip("v"))')
  curl -sL -o "$DL/jadx.zip" "https://github.com/skylot/jadx/releases/download/v$JV/jadx-$JV.zip"
  mkdir -p "$T/jadx" && unzip -qo "$DL/jadx.zip" -d "$T/jadx" && chmod +x "$T/jadx/bin/"*
fi

# --- apktool ---
mkdir -p "$T/apktool"
if [ ! -f "$T/apktool/apktool.jar" ]; then
  AV=$(curl -s https://api.github.com/repos/iBotPeaches/Apktool/releases/latest | python3 -c 'import sys,json;print(json.load(sys.stdin)["tag_name"].lstrip("v"))')
  curl -sL -o "$T/apktool/apktool.jar" "https://github.com/iBotPeaches/Apktool/releases/download/v$AV/apktool_$AV.jar"
fi
printf '#!/bin/sh\nexec java -jar "%s/apktool/apktool.jar" "$@"\n' "$T" > "$T/apktool/apktool"; chmod +x "$T/apktool/apktool"

# --- Gradle (для сборки companion/) ---
GV=8.10.2
if [ ! -x "$T/gradle/bin/gradle" ]; then
  curl -sL -o "$DL/gradle.zip" "https://services.gradle.org/distributions/gradle-$GV-bin.zip"
  X=$(mktemp -d); unzip -q "$DL/gradle.zip" -d "$X"; rm -rf "$T/gradle"; cp -r "$X/gradle-$GV" "$T/gradle"; rm -rf "$X"
fi

# --- Android SDK (cmdline-tools + platform-tools + build-tools + platforms) ---
SDK="$T/android-sdk"; mkdir -p "$SDK"
if [ ! -x "$SDK/cmdline-tools/latest/bin/sdkmanager" ]; then
  CT=$(curl -s https://dl.google.com/android/repository/repository2-1.xml | grep -o 'commandlinetools-linux-[0-9]*_latest.zip' | head -1)
  curl -sL -o "$DL/ct.zip" "https://dl.google.com/android/repository/$CT"
  rm -rf "$SDK/cmdline-tools"; mkdir -p "$SDK/cmdline-tools"
  unzip -qo "$DL/ct.zip" -d "$SDK/cmdline-tools" && mv "$SDK/cmdline-tools/cmdline-tools" "$SDK/cmdline-tools/latest"
fi
# путь без пробела: часть Android-инструментов не любит пробелы
sudo ln -sfn "$SDK" /opt/android-sdk
export ANDROID_HOME=/opt/android-sdk
SM=/opt/android-sdk/cmdline-tools/latest/bin/sdkmanager
yes | "$SM" --licenses >/dev/null 2>&1 || true
"$SM" "platform-tools" "build-tools;35.0.0" "platforms;android-35" "platforms;android-34" | grep -v '^\[' | tail -3
# Эмулятор и system images не ставим: в sandbox нет /dev/kvm, а 2GIS собран только под ARM.
# При необходимости:  sdkmanager "emulator" "system-images;android-34;android-wear;x86_64"

# --- переменные окружения для всех shell-сессий sandbox ---
if ! grep -q 'better-companerro-env' /etc/sandbox-persistent.sh 2>/dev/null; then
  cat >> /etc/sandbox-persistent.sh <<EOF
# better-companerro-env
export JAVA_HOME="$T/jdk"
export ANDROID_HOME=/opt/android-sdk
export ANDROID_SDK_ROOT=/opt/android-sdk
export PATH="\$JAVA_HOME/bin:\$PATH:/opt/android-sdk/cmdline-tools/latest/bin:/opt/android-sdk/platform-tools:/opt/android-sdk/build-tools/35.0.0:$T/jadx/bin:$T/apktool:$T/gradle/bin"
[ -e /opt/android-sdk ] || sudo ln -sfn "$SDK" /opt/android-sdk 2>/dev/null
EOF
fi
rm -rf "$DL"
echo SETUP_DONE
