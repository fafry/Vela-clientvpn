# Vela

Android VPN-клиент с тёмной OLED-палитрой **Deep Emerald**, двухъядерной архитектурой (**Xray-core** + **sing-box**) и нативным Rust-ядром (`vela_core`).

## Возможности

- **Два VPN-ядра:**
  - `Xray-core` (`vela-tun.aar` с прямым Go/sing-tun gVisor TUN по умолчанию; резервный режим `libv2ray.aar` + `hev-socks5-tunnel`) — `VLESS` (`Reality`, `Vision`, `XHTTP`/`SplitHTTP`, `WebSocket`, `gRPC`, `HTTPUpgrade`, TLS Fragment), `VMess`, `Trojan`, `Shadowsocks` и raw Xray JSON.
  - `sing-box` (`libbox.aar`) — `Hysteria 2` (`obfs=salamander`, `up_mbps`/`down_mbps`, port hopping), raw sing-box JSON и резервный режим.
- **Нативное Rust-ядро (`rust-core/` → `libvela_core.so`):** быстрый парсинг подписок и URI, нормализация JSON, сборка конфигов с защитой от паник на границе JNI.
- **Цепочки прокси (Proxy Chaining):** многоходовые цепочки через `dialerProxy` (Xray) и `detour` (sing-box).
- **Надёжность соединения:** автовыбор узла с минимальной задержкой и автоматическое переключение при обрыве (Auto-Failover).
- **Маршрутизация и Geo-базы:** правила доменов/IP/приложений, импорт профилей `vela://routing/` и `happ://routing/`, менеджер Geo-баз и обновление подписок поверх активного VPN.
- **Резервное копирование:** полный Backup & Restore конфигурации в JSON через SAF и экспорт отдельного узла в QR-код.
- **Производительность:** плавный интерфейс 120 Гц с spring-анимациями, R8-минификация и модуль `:baselineprofile`.

## Стек

- **Android / UI:** Kotlin, Jetpack Compose (Material 3), Navigation/AnimatedContent, `kotlinx-collections-immutable`
- **DI / Данные / Фон:** Hilt, Room, DataStore/SharedPreferences, `kotlinx.serialization`, OkHttp, WorkManager, CameraX + ZXing
- **Ядра и нативный слой:** Rust (`rust-core`, JNI), `Xray-core`, `sing-box`, `hev-socks5-tunnel`

## Подготовка и сборка

1. Скачайте бинарники ядер и нативные зависимости (они исключены из Git):

```powershell
.\scripts\fetch_cores.ps1
```

При необходимости пересоберите Rust-крейт `rust-core` и Go TUN-ядро `vela-tun-core`:

```powershell
.\scripts\build_rust.ps1
.\scripts\build_vela_tun.ps1
```

2. Запустите тесты и соберите APK:

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
.\gradlew.bat assembleRelease
```

С включёнными ABI-сплитами (`arm64-v8a`, `armeabi-v7a`) артефакты помещаются в `app/build/outputs/apk/release/`.
Для релизной подписи используйте `keystore.properties` (или переменные окружения `VELA_KEYSTORE_*`), которые не отслеживаются Git.
