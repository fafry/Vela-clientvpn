# Vela

Android VPN-клиент (Android 8.0+, API 26+) с тёмной OLED-палитрой **Deep Emerald**, двухъядерной архитектурой (**Xray-core** + **sing-box**), прямым движком **Vela TUN** и нативным Rust-ядром (`vela_core`).

## Возможности (v1.1.0)

- **Два VPN-ядра + прямой Vela TUN:**
  - `Xray-core` (`vela-tun.aar` с прямым Go/sing-tun gVisor TUN по умолчанию, реальным определением `outbound` и домена в Live Connections и динамическим лимитом памяти Go runtime; резервный режим `libv2ray.aar` + `hev-socks5-tunnel`) — `VLESS` (`Reality`, `Vision`, `XHTTP`/`SplitHTTP`, `WebSocket`, `gRPC`, `HTTPUpgrade`, TLS Fragment), `VMess`, `Trojan`, `Shadowsocks` и `RAW_XRAY` JSON.
  - `sing-box` (`libbox.aar`) — `Hysteria 2` (`obfs=salamander`, `up_mbps`/`down_mbps`, port hopping), `RAW_SINGBOX` JSON и резервный режим.
- **Нативное Rust-ядро (`rust-core/` → `libvela_core.so`):** парсинг подписок и URI, нормализация JSON, сборка конфигов и цепочек с защитой от паник на границе JNI.
- **Цепочки прокси (Proxy Chaining):** многоходовые маршруты через `dialerProxy` (Xray) и `detour` (sing-box).
- **Надёжность и безопасность:**
  - **Мягкий Kill Switch:** удерживает блокирующий blackhole TUN (`0.0.0.0/0`, `::/0`) при сбое ядра, перезапуске или смене узла.
  - **Изоляция локального прокси:** по умолчанию фиксированные `10808`/`10809` отключены; используются случайные loopback-порты и одноразовые учётные данные на каждую сессию.
  - **Автовыбор и Auto-Failover:** реальный пинг (включая UDP/QUIC probe для `HYSTERIA2`) с прерываемыми таймаутами и автоматическим переключением при обрыве.
  - **Приватность HWID:** глобальное и per-subscription управление отправкой `x-hwid` / `x-device-model`.
- **Маршрутизация и Geo-базы:** пресеты (обход локальных сетей/страны, блокировка рекламы), пользовательские правила доменов/IP/приложений, опциональное наложение правил поверх raw JSON (`RAW_XRAY` / `RAW_SINGBOX`), структурная валидация `geoip.dat`/`geosite.dat` и `.srs`, импорт профилей `vela://routing/` и `happ://routing/`.
- **Шифрованные резервные копии и обновления:** экспорт/импорт JSON с паролем (`AES-256-GCM` + `PBKDF2WithHmacSHA256`), сохранение ключей зашифрованных подписок в `EncryptedSharedPreferences`, проверка и установка релизов из GitHub Releases с обязательной fail-closed верификацией `SHA256SUMS.txt`.
- **Производительность:** плавный интерфейс 120 Гц, R8-минификация и модуль `:baselineprofile`.

## Безопасность

Модель угроз, хранение ключей/БД, схема шифрования бэкапов и верификация обновлений описаны в [SECURITY.md](SECURITY.md).

## Стек

- **Android / UI:** Kotlin, Jetpack Compose (Material 3), `kotlinx-collections-immutable`
- **DI / Данные / Фон:** Hilt, Room (с явными миграциями), `EncryptedSharedPreferences`, `kotlinx.serialization`, OkHttp, WorkManager, CameraX + ZXing
- **Ядра и нативный слой:** Rust (`rust-core`, JNI), Go (`vela-tun-core`, `gomobile`), `Xray-core`, `sing-box`, `hev-socks5-tunnel`

## Подготовка и сборка

1. Скачайте бинарники ядер и нативные зависимости (они исключены из Git):

```powershell
.\scripts\fetch_cores.ps1
```

2. Пересоберите нативные модули (`libvela_core.so` и `vela-tun.aar`) для `arm64-v8a` и `armeabi-v7a`:

```powershell
.\scripts\build_rust.ps1
.\scripts\build_vela_tun.ps1
```

3. Проверки и сборка:

```powershell
# Rust
Push-Location rust-core
cargo fmt -- --check
cargo clippy --all-targets -- -D warnings
cargo test --all-targets
Pop-Location

# Go (vela-tun-core)
Push-Location vela-tun-core
go vet ./...
$env:GOOS="android"; $env:GOARCH="arm64"; go vet -tags with_gvisor ./...; Remove-Item Env:GOOS, Env:GOARCH
go test -v -count=1 ./...
Pop-Location

# Android
.\gradlew.bat testDebugUnitTest lintDebug assembleDebug --no-daemon
.\gradlew.bat assembleRelease --no-daemon
```

С включёнными ABI-сплитами (`arm64-v8a`, `armeabi-v7a`) APK помещаются в `app/build/outputs/apk/debug/` и `app/build/outputs/apk/release/`.
Для релизной подписи используйте `keystore.properties` (или переменные окружения `VELA_KEYSTORE_*`), которые не отслеживаются Git.

### Автосборка подписанных релизов (GitHub Actions)

Workflow [`.github/workflows/release.yml`](.github/workflows/release.yml) запускается при push тега `v*.*.*` или вручную (`workflow_dispatch` с параметрами `tag_name` и `dry_run`, по умолчанию `dry_run=true`).
Пайплайн проверяет совпадение тега с `versionName`, прогоняет проверки и сборку `rust-core` и `vela-tun-core`, скачивает `libbox.aar`/`libv2ray.aar` с проверкой SHA-256, подписывает release APK из секретов репозитория (`VELA_KEYSTORE_BASE64`, `VELA_KEYSTORE_PASSWORD`, `VELA_KEY_ALIAS`, `VELA_KEY_PASSWORD`), очищает временный ключ (`if: always()`), проверяет подпись (`apksigner verify --print-certs`) и состав нативных `.so`, формирует `SHA256SUMS.txt` и загружает артефакты (dry-run) либо создаёт **Draft Release**.

Репозиторий: https://github.com/fafry/Vela-clientvpn
