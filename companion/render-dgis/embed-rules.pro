# Наши классы — с исходными именами (на них ссылается манифест 2GIS и smali-патчи)
-keep class ru.bettercompanion.** { *; }
# AIDL движка: те же имена, что в 2GIS (при вшивании наши копии выкидываются, используются родные)
-keep class ru.dublgis.car.** { *; }
# ADB-клиент: JNI (conscrypt, spake2) ищет классы по исходным именам; libadb грузит провайдер conscrypt по имени
-keep class org.conscrypt.** { *; }
-keep class io.github.muntashirakon.** { *; }
# Kotlin stdlib и всё прочее — переименовать и перенести в наш пакет
-repackageclasses 'ru.bettercompanion.r8'
-allowaccessmodification
-dontwarn **
-keepattributes Signature,InnerClasses,EnclosingMethod
