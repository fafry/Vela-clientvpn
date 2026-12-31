# Vela VPN — Публикация в IzzyOnDroid и план для F-Droid

Документ описывает аудит зависимостей, меры по воспроизводимости сборки, подготовку метаданных `fastlane/`, шаблон заявки в **IzzyOnDroid** и дорожную карту попадания в основной репозиторий **F-Droid**.

> **Лицензия:** в корень репозитория добавлен официальный текст лицензии **GNU GPL v3.0** (`LICENSE`), совместимый с `sing-box` (GPL-3.0), `amneziawg-go` (MIT) и `xray-core` (MPL-2.0).

---

## 1. Аудит зависимостей и трекеров

Проверка `app/build.gradle.kts`, `settings.gradle.kts` и `gradle/libs.versions.toml` (версия `1.4.2`, `versionCode = 9`):

| Категория | Статус | Подробности |
| --- | --- | --- |
| Google Play Services (`com.google.android.gms`) | **Отсутствует** | Ни одной зависимости |
| Firebase (`com.google.firebase`) | **Отсутствует** | Ни одной зависимости |
| Google Play Core / Billing (`com.google.android.play`) | **Отсутствует** | Ни одной зависимости |
| Аналитика / Crashlytics / Ads | **Отсутствует** | Нет Sentry, Amplitude, AppMetrica, Firebase Crashlytics, AdMob |
| `com.google.dagger:hilt-android` | OK (OSS) | Apache-2.0, DI-фреймворк |
| `com.google.zxing:core` | OK (OSS) | Apache-2.0, локальная генерация и чтение QR |
| `androidx.*`, `org.jetbrains.kotlinx.*`, `okhttp3` | OK (OSS) | Apache-2.0 (`google()` используется только для AndroidX/AGP/Compose) |
| `app/libs/vela-tun.aar` (`libvelatunjni.so`) | OK (из исходников) | Собирается из `vela-tun-core/` (`go 1.26.0`, `xray-core`, `amneziawg-go`, `sing-tun`) |
| `app/src/main/jniLibs/*/libvela_core.so` | OK (из исходников) | Собирается из `rust-core/` (Rust, `--locked`) |
| `app/libs/libbox.aar` (`libbox.so`) | **Prebuilt AAR** | `net.clever-vpn:libbox-android:2.1.6` с Maven Central, проверяется по SHA-256 и очищается от `go/*`. **Блокер для основного F-Droid**, допустим для IzzyOnDroid |

Примечание по `settings.gradle.kts`:
- Репозитории: `google()` (ограничен в `pluginManagement` на `com.android.*`, `com.google.*`, `androidx.*`), `mavenCentral()`, `gradlePluginPortal()`, `flatDir { dirs("app/libs") }`.
- `app/libs` используется только для `libbox.aar` и `vela-tun.aar`.

---

## 2. Гигиена и воспроизводимость сборки

1. **Google Dependency Info Block удалён:**
   В `app/build.gradle.kts` внутри `android { ... }`:
   ```kotlin
   dependenciesInfo {
       includeInApk = false
       includeInBundle = false
   }
   ```
   Это исключает зашифрованный блок `com.android.stamp` / protobuf-список зависимостей Google из APK и AAB.

2. **Отключение VCS metadata в release APK:**
   В `app/build.gradle.kts` внутри `buildTypes.release`:
   ```kotlin
   vcsInfo {
       include = false
   }
   ```
   Убирает из release-сборки файл `assets/version-control-info.textproto` с привязкой к git-хешу.

3. **Очистка абсолютных путей хоста в нативных `.so`:**
   - **Rust (`libvela_core.so`):** в `.github/workflows/release.yml` и `scripts/build_rust.ps1` добавлен `--remap-path-prefix` для каталога репозитория, `CARGO_HOME` и `RUSTUP_HOME`, а локальный скрипт переведён на `cargo ndk ... --release --locked`.
   - **Go (`libvelatunjni.so`):** в `.github/workflows/release.yml` и `scripts/build_vela_tun.ps1` используется `go build -trimpath "-ldflags=-s -w -buildid= -checklinkname=0"`, а также добавлен `CGO_CFLAGS` с `-ffile-prefix-map` для сгенерированных `gobind/*.c`.

4. **Фиксация версий инструментов в `.github/workflows/release.yml`:**
   - `LIBBOX_VERSION = "2.1.6"` + `LIBBOX_SHA256 = "fd9fa989910637df97d1eae1d6048236c179ede3f2cfd2a404f842d615e50dad"`.
   - `GOMOBILE_VERSION = "v0.0.0-20261202152028-1141fba19917"`.
   - Go фиксируется через `go-version-file: vela-tun-core/go.mod` (`go 1.26.0`).
   - Java фиксируется на Temurin `17`.
   - Рекомендация на следующий релиз: дополнительно зафиксировать точную версию Rust toolchain в `dtolnay/rust-toolchain` (вместо плавающего `@stable`) и конкретную версию Android NDK (вместо выбора последней установленной).

5. **Имена релизных APK и шаблон IzzyOnDroid:**
   В `release.yml` публикуются:
   - `Vela-v<versionName>-arm64-v8a.apk`
   - `Vela-v<versionName>-armeabi-v7a.apk`
   - `SHA256SUMS.txt`

   Рекомендуемый шаблон для IzzyOnDroid (`apk_url` / авто-обновление по GitHub Releases):
   - Для `arm64-v8a`: `Vela-v.*-arm64-v8a\.apk` (или явный выбор `arm64-v8a` при нескольких ABI-сплитах).
   - Для `armeabi-v7a`: `Vela-v.*-armeabi-v7a\.apk`.
   - Оба APK подписаны одним релизным сертификатом (`CN=Vela`, проверяется в `release.yml` через `apksigner verify --print-certs`) и содержат ровно 3 нативных ядра: `libvela_core.so`, `libvelatunjni.so`, `libbox.so`.

6. **Опциональный флаг для инструментальных тестов:**
   В `app/build.gradle.kts` добавлен `-PvelaUniversalDebugApk=true`: отключает ABI-сплиты **только** для non-release (debug) сборки, чтобы запускать `connectedDebugAndroidTest` на эмуляторе `x86_64`. При обычной сборке (`false` по умолчанию) поведение сплитов `arm64-v8a` / `armeabi-v7a` не меняется.

---

## 3. Метаданные `fastlane/` и скриншоты

Создана структура `fastlane/metadata/android/` для локалей `en-US` и `ru-RU`:
- `title.txt` (≤ 30 символов)
- `short_description.txt` (≤ 80 символов)
- `full_description.txt` (≤ 4000 символов)
- `changelogs/9.txt` (≤ 500 символов, соответствует `versionCode = 9`)
- `en-US/images/icon.png` (512×512 RGB PNG, отрендерена из `ic_launcher_foreground.png` поверх `#060807`)

### Какие скриншоты положить в `fastlane/metadata/android/en-US/images/phoneScreenshots/`
Добавьте **2–6 вертикальных PNG-скриншотов с реального телефона** (например, `1.png` … `4.png`, рекомендуется 1080×2400 или 1080×1920, без персональных данных, реальных IP, ключей и URL подписок) в теме **«Изумрудная OLED»**:
1. Главный экран (`Home`) с крупной кнопкой подключения и карточкой выбранного сервера (например, с тестовым/заглушечным узлом).
2. Список серверов (`Servers`) с тёмными бейджами флагов, фильтрами протоколов (`VLESS`, `HY2`, `WG/AWG`) и пингом.
3. Экран маршрутизации / Split Tunneling 2.0 с пресетами и профилями.
4. Экран настроек / диагностики (Always-On/Lockdown, Kill Switch, настройка HWID).

После добавления удалите `.gitkeep` (или оставьте рядом — он не мешает fastlane).

---

## 4. Оценка Anti-Features (IzzyOnDroid / F-Droid)

| Anti-Feature | Применимо? | Пояснение |
| --- | --- | --- |
| `Tracking` / `Ads` | **Нет** | Нет аналитики, телеметрии, рекламы и SDK сбора данных |
| `NonFreeDep` / `NonFreeAdd` | **Нет** | Нет GMS/Firebase и проприетарных SDK |
| `NonFreeNet` | **Скорее нет / на усмотрение ревьюера** | Vela VPN — универсальный клиент без привязки к проприетарному сервису; пользователь сам добавляет серверы (по аналогии с WireGuard, NekoBox, v2rayNG). При этом трафик проходит через сторонние серверы, которые пользователь выбирает сам |
| `UpstreamNonFree` | **Нет** | Исходные коды Vela, `xray-core`, `amneziawg-go`, `sing-box`, `rust-core` открыты |
| Prebuilt binary (`libbox.aar`) | **Замечание для F-Droid** | В IzzyOnDroid допускается проверенный релизный APK из GitHub Releases, но **для основного F-Droid** потребуется полная сборка `libbox.aar` из исходников `sagernet/sing-box` |
| `REQUEST_INSTALL_PACKAGES` | **Пояснить в заявке** | Используется только для встроенной проверки обновлений с GitHub Releases с fail-closed проверкой `SHA256SUMS.txt`. Для F-Droid/IzzyOnDroid рекомендуется предусмотреть flavour без self-updater (или оставить по согласованию с мейнтейнером) |

---

## 5. Готовый шаблон заявки на добавление в IzzyOnDroid

Репозиторий для issue/MR: `https://gitlab.com/IzzyOnDroid/repo`

```markdown
### App Information
- **App name:** Vela VPN
- **Package ID:** com.velavpn.client
- **Source code:** https://github.com/fafry/Vela-clientvpn
- **Releases:** https://github.com/fafry/Vela-clientvpn/releases
- **License:** GPL-3.0-or-later (`LICENSE` in repository root)
- **Category:** Connectivity / Internet (VPN)
- **Summary:** Open-source Android VPN client with VLESS, Hysteria2, WireGuard & AmneziaWG
- **Fastlane metadata:** Present in `fastlane/metadata/android/` (`en-US`, `ru-RU`, 512x512 `icon.png`; screenshots to be added)

### Build & Privacy Notes
- Zero Google Play Services, zero Firebase, zero analytics, zero ads.
- `dependenciesInfo` (`includeInApk = false`, `includeInBundle = false`) and `vcsInfo.include = false` are enabled in `app/build.gradle.kts`.
- Native cores built from source in CI (`libvela_core.so` from `rust-core/` with `--remap-path-prefix`, `libvelatunjni.so` from `vela-tun-core/` with `-trimpath` and `-ffile-prefix-map`); `libbox.aar` is downloaded from Maven Central with strict SHA-256 verification and stripped of duplicate `go/*` classes.
- Signed release APK splits are published per release:
  - `Vela-v<version>-arm64-v8a.apk`
  - `Vela-v<version>-armeabi-v7a.apk`
  - `SHA256SUMS.txt`
- `REQUEST_INSTALL_PACKAGES` is used exclusively for optional self-updates from GitHub Releases with fail-closed SHA-256 verification against `SHA256SUMS.txt`.
- `QUERY_ALL_PACKAGES` is required strictly for per-app Split Tunneling 2.0.

### Anti-Features
- None known for tracking/ads/non-free deps. (Client-only VPN tool: users provide their own servers/subscriptions.)
```

---

## 6. Инженерный план для основного репозитория F-Droid

Чтобы попасть в основной F-Droid (`fdroiddata`), необходимо выполнить следующие шаги:

1. **Добавить файл `LICENSE`** в корень репозитория (проверив лицензионную совместимость всех зависимостей, особенно `sing-box` GPL-3.0, `amneziawg-go` MIT, `xray-core` MPL-2.0).
2. **Убрать prebuilt `libbox-android-2.1.6.aar`:**
   - Добавить git-submodule или явную загрузку исходного тарбола `sagernet/sing-box` с фиксированным тегом/коммитом и проверкой SHA-256.
   - Собрать `libbox.aar` из исходников через `gomobile bind` / `gobind` с теми же build tags, `-trimpath`, `-buildid=`, и скриптом очистки дублирующих `go/*` классов (аналогично `vela-tun.aar`).
   - Проверить отсутствие `libgojni.so` и конфликтов `go.Seq` с `libvelatunjni.so`, сохранить состав ровно из 3 `.so`: `libvela_core.so`, `libvelatunjni.so`, `libbox.so`.
3. **Подготовить reproducible build recipe для `fdroiddata`:**
   - Зафиксировать точные версии Rust (`dtolnay/rust-toolchain`), Go (`1.26.0`), Android NDK, `buildToolsVersion`, `GOMOBILE_VERSION` и хэши всех исходных тарболов.
   - Добавить `prebuild` шаги сборки `libvela_core.so`, `vela-tun.aar` и `libbox.aar` без обращения к Maven Central за готовыми `.aar`.
   - Проверить воспроизводимость через `fdroid build --verify` / `diffoscope` между двумя независимыми сборками.
4. **Опционально: product flavor `fdroid`:**
   - Вынести self-updater (`REQUEST_INSTALL_PACKAGES`) в flavor `github`, оставив `fdroid` без разрешения на установку сторонних APK (требование F-Droid для чистого UX обновлений через клиент F-Droid).
5. **Скриншоты и описания:**
   - Загрузить 2–6 скриншотов в `fastlane/metadata/android/en-US/images/phoneScreenshots/` (и при желании в `ru-RU/images/phoneScreenshots/`).
   - Поддерживать `changelogs/<versionCode>.txt` для каждого релиза (≤ 500 символов).
