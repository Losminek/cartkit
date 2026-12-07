# Sestavení Android aplikace

Použijte JDK 21, Android SDK s platformou 37.1 a build-tools 36.0.0. Nastavte `JAVA_HOME` a `ANDROID_HOME` na své instalace. Gradle spouštějte přes wrapper z kořene repozitáře.

```bash
./gradlew --no-daemon --no-build-cache --dependency-verification strict \
  :shared:jvmTest :shared:verifyCommonMainNakupyDatabaseMigration :shared:testAndroidHostTest :shared:lint \
  testDebugUnitTest lintDebug assembleDebug assembleDev assembleRelease
```

Výstup release je `androidApp/build/outputs/apk/release/androidApp-release-unsigned.apk`. K lokální kontrole vydání budete potřebovat Python 3.11 nebo novější, Bash, GNU coreutils, jq a GitHub CLI. [Podpis a kontrola vydání](distribuce.md)
