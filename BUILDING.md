# Сборка BMS Monitor EU

Исходники Android-приложения находятся в `app/src/main`, тесты — в `app/src/test`. Пакет приложения: `com.bms.monitor.eu`. Минимальная версия Android — 7.0 / API 24; целевое устройство проверенной сборки — штатное ГУ с Android 9 / API 28.

## Обычная сборка

Потребуются JDK 17, Android SDK Platform 35 и Build Tools 35.0.0. Укажите путь к SDK через `ANDROID_HOME` либо локальный `local.properties` с параметром `sdk.dir`. Файл `local.properties` не хранится в Git. Gradle Wrapper включён в репозиторий; при первой сборке нужен доступ к серверам зависимостей.

Windows PowerShell, из корня проекта:

```powershell
.\gradlew.bat testDebugUnitTest lintDebug assembleDebug
```

Linux / macOS:

```sh
sh ./gradlew testDebugUnitTest lintDebug assembleDebug
```

Debug APK появится в `app/build/outputs/apk/debug/app-debug.apk`. Он подписан локальным debug-ключом и не может обновить APK из Releases, подписанный другим ключом. Для экспериментов с отдельной установкой можно использовать другой `applicationId`.

`assembleRelease` создаёт неподписанный APK в `app/build/outputs/apk/release/`. Для распространения его нужно подписать собственным ключом. Ключ опубликованных релизов в репозиторий не входит.

## Скрипт выпуска для Windows

`build_eu.ps1` использует подготовленный локальный инструментарий. По умолчанию он ищется в `../tmp/android-build-tools`; другой каталог задаётся параметром `-ToolchainRoot`. Ожидается структура:

```text
<ToolchainRoot>/
  jdk-17.0.21.1+2/
  gradle-8.13/
  sdk/                 # platforms/android-35, build-tools/35.0.0
  sdk-user/
  gradle-user/
```

```powershell
.\build_eu.ps1 -ToolchainRoot C:\AndroidToolchain
```

Скрипт запускает тесты, lint и release-сборку, создаёт при необходимости локальный ключ в `.signing/`, подписывает APK и проверяет подпись v1/v2/v3, включая API 28. Результат и сведения о подписи записываются в `dist/`. `-Offline` подходит только при уже загруженных зависимостях. Каталог `.signing/` содержит секреты и исключён из Git и архива исходников.

## Архив исходников

```powershell
python package_sources.py
```

Архив и `source-manifest.json` создаются в `dist/`. Скрипт исключает ключи подписи, локальные настройки, кеши, результаты сборки и внутренние записи разработки.

## Проверки версии 1.6-eu

На компьютере выпуска пройдены 42 теста; Android lint: 0 ошибок, 12 предупреждений. Проверены подписи APK и отрисовка на API 28 при 190 и 240 dpi. Поведение чтения на автомобиле подтверждено владельцем для конфигурации из основного README. Это не проверка совместимости с другими автомобилями и не обещание идентичного бинарного файла при самостоятельной сборке.
