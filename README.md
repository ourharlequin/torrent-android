# Торрент — клиент для Android (CMF Phone 1, arm64, Android 12+)

Kotlin + Jetpack Compose, движок libtorrent4j. Инструменты лежат в `C:\Users\ourha\android-dev`.

Сборка (PowerShell):

    $env:JAVA_HOME='C:\Users\ourha\android-dev\jdk'; $env:GRADLE_USER_HOME='C:\Users\ourha\android-dev\gradle-home'
    .\gradlew assembleRelease          # телефон
    .\gradlew assembleRelease -Px86    # эмулятор

APK: `app/build/outputs/apk/release/app-release.apk`. Перед выпуском обновления увеличить `versionCode`.

`release.jks` и `keystore.properties` — ключ подписи. Без них обновление не встанет поверх установленного приложения. В git не попадают, нужна резервная копия.
