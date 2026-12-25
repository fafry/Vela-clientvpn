# Аудит поддержки WireGuard и AmneziaWG (Vela VPN v1.4.0)

Дата аудита: `2026-12-26`  
Базовый коммит: `0438521` (поверх `main` `dc4a09c`, `v1.3.0`)

## 1. Итоги аудита ядер

| Компонент | Версия | Стандартный WireGuard | AmneziaWG (`Jc/Jmin/Jmax/S1/S2/H1..H4`) |
| --- | --- | --- | --- |
| `vela-tun-core` (`xray-core`) | `github.com/xtls/xray-core v1.260327.0` | Поддерживается (`outbounds` с `protocol: "wireguard"`) | **Не поддерживается** |
| `app/libs/libbox.aar` (`sing-box`) | `libbox-android-2.1.6` (`sing-box (devel)`, маркеры до `1.14.0`) | Поддерживается (`endpoints` с `type: "wireguard"`, см. ниже) | **Не поддерживается** |

### 1.1. `vela-tun-core` (`xray-core v1.260327.0`)

Проверка исходного кода `infra/conf/wireguard.go` и `proxy/wireguard/*.go`:

- Поддерживаемые поля `settings`:
  - `secretKey` (32-байтный ключ, base64 или hex),
  - `address` (список CIDR, напр. `["10.0.0.2/32", "fd00::2/128"]`),
  - `peers[]`: `publicKey`, `preSharedKey`, `endpoint`, `keepAlive`, `allowedIPs`,
  - `mtu` (по умолчанию `1420`),
  - `workers`,
  - `reserved` (0 или 3 байта),
  - `domainStrategy` (`ForceIP`, `ForceIPv4`, `ForceIPv6`, `ForceIPv4v6`, `ForceIPv6v4`),
  - `noKernelTun: true` (принудительный userspace gVisor стек; поля `kernelMode` в `xray-core v1.260327.0` нет).
- `streamSettings` и `mux` для WireGuard не используются.
- Параметры AmneziaWG (`Jc`, `Jmin`, `Jmax`, `S1`, `S2`, `H1..H4`) отсутствуют полностью.

### 1.2. `libbox.aar 2.1.6` (`sing-box`)

Проверка бинарного образа `jni/arm64-v8a/libbox.so`:

- В бинарник скомпилированы обе регистрации:
  - `github.com/sagernet/sing-box/include.registerWireGuardOutbound` (`LegacyWireGuardOutboundOptions`, помечена как `legacy wireguard outbound` / `wireguard-outbound`, ссылка миграции `sing-box.sagernet.org/migration/#migrate-wireguard-outbound-to-endpoint`),
  - `github.com/sagernet/sing-box/include.registerWireGuardEndpoint` (`WireGuardEndpointOptions`, официальный формат `sing-box 1.11+` в секции `endpoints`).
- В `v1.4.0` генераторы `rust-core/src/singbox_config.rs` и `ConfigBuilder.kt` переведены с устаревшего `outbounds` (`type: "wireguard"`) на актуальный формат `endpoints`:
  ```json
  {
    "endpoints": [
      {
        "type": "wireguard",
        "tag": "proxy-out",
        "address": ["10.0.0.2/32"],
        "private_key": "...",
        "mtu": 1420,
        "peers": [
          {
            "address": "wg.example.com",
            "port": 51820,
            "public_key": "...",
            "pre_shared_key": "...",
            "allowed_ips": ["0.0.0.0/0", "::/0"],
            "persistent_keepalive_interval": 25,
            "reserved": [1, 2, 3]
          }
        ]
      }
    ],
    "outbounds": [
      { "type": "direct", "tag": "direct-out" },
      { "type": "block", "tag": "block-out" }
    ]
  }
  ```
- Признаки поддержки AmneziaWG (`amneziawg`, `JunkPacketCount`, `InitPacketJunkSize`) отсутствуют полностью.

## 2. Fail-safe поведение в v1.4.0 (защита от «вечного handshake»)

Ранее (коммит `0438521`) при запуске узла с AWG-параметрами `VpnLaunchHelper.prepareNodeLaunch` лишь писал предупреждение в лог и всё равно запускал туннель без обфускации, из-за чего клиент зависал в бесконечных попытках handshake.

В `v1.4.0`:
- Парсинг (`.conf`, `wg://`, `wireguard://`, `amneziawg://`, `awg://`), хранение в Room, бэкапы (`BackupManager`), редактирование базовых полей и экспорт в стандартный `.conf` / QR-код работают для обоих протоколов (WG и AWG).
- При попытке **запуска** AWG-узла (`spec.hasAmneziaWgParams == true`) `VpnLaunchHelper.prepareNodeLaunch` и `prepareChainLaunch` немедленно завершаются с понятным исключением `AmneziaWgUnsupportedException`, а UI показывает статус ошибки вместо вечного подключения.
- `ServerPingTester` не делает бессмысленный TCP-пинг UDP-порта:
  - для обычного WireGuard используется `BoundXrayDelayClient` (`:xray` AIDL `measureDelay` на Xray WireGuard-конфиге);
  - для AWG `isStatelessPingSupported(spec)` возвращает `false`, замер пропускается без краша и без статуса «недоступен».
- `DiagnosticReportSanitizer` редактирует `wg://`, `wireguard://`, `amneziawg://`, `awg://`, а также `PrivateKey`, `PresharedKey`, `secretKey`, `pre_shared_key`, `presharedKey`.

## 3. План подключения `amneziawg-go` (следующий этап)

Чтобы сохранить изоляцию процессов (`:vpn` без Go-рантаймов) и состав ровно из 3 `.so` (`libvela_core.so`, `libvelatunjni.so`, `libbox.so`), оптимальный путь интеграции `amneziawg-go`:

1. **Встроить `github.com/amnezia-vpn/amneziawg-go` внутрь `vela-tun-core` (`libvelatunjni.so`, процесс `:xray`)** — не добавлять 4-ю `.so` библиотеку:
   - Добавить `amneziawg-go` в `vela-tun-core/go.mod` (проверить совместимость версий `golang.zx2c4.com/wireguard` и `gvisor.dev/gvisor` — при конфликте изолировать через отдельный `go` пакет или `replace` / netstack adapter).
   - Реализовать лёгкий UAPI/IPC-драйвер (`awg_engine.go`), принимающий `tunFd` + JSON-конфиг с `secretKey`, `address`, `peers`, `mtu`, `jc`, `jmin`, `jmax`, `s1`, `s2`, `h1..h4` и использующий `protect(fd)` через существующий `TunCallbacks`.
   - Для AmneziaWG 1.5/2.0 дополнительно учесть `I1..I5` (signature packets) в `ProxyOutboundSpec`, `rust-core/src/model.rs` и `WireGuardConfCodec`.
2. **Обновить `VpnLaunchHelper` и `ServerPingTester`:**
   - Снять блокировку `AmneziaWgUnsupportedException` после появления `StartAmneziaWg` в `velatun.aar` (с feature-flag / проверкой версии ядра).
   - Реализовать `MeasureAmneziaWgDelay` через временный `gvisor` userspace-стек внутри `:xray` (по аналогии с `MeasureDelay`).
3. **Проверить размер APK и память:**
   - Измерить прирост `libvelatunjni.so` для `arm64-v8a` и `armeabi-v7a` (цель: не выходить за текущий бюджет, без лишнего `libgojni.so`).
   - Проверить совместимость с Android 15 (16 KB page alignment) и KeepAlive/Doze на реальном устройстве.
4. **Тесты:**
   - Go unit-тесты на UAPI-генерацию и handshake с локальным `amneziawg-go` loopback-пиром (включая `Jc/Jmin/Jmax/S1/S2/H1..H4`).
   - Проверить отсутствие утечек `private_key` / `preshared_key` в логах `velatun` и `DiagnosticReportSanitizer`.
