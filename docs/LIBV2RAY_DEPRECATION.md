# Аудит отказа от legacy `libv2ray.aar` и `libhev-socks5-tunnel.so` (R-08)

Дата аудита: 2026-12-25 (ветка `feat/v1.2.0`).  
Цель: оценить фактическую экономию размера APK, карту зависимостей, главные блокеры и риски перед возможным удалением legacy-стека (`libv2ray.aar` / `libgojni.so` + `libhev-socks5-tunnel.so`) в релизе **v1.3.0**.

> **Статус (v1.3.0, Этап 1):** Удаление выполнено. `libv2ray.aar` (`libgojni.so`), `libhev-socks5-tunnel.so`, `XrayCoreEngine` и `TProxyService` полностью удалены; `ServerPingTester` переведён на `:xray` AIDL (`VelaEngine.measureDelay`), `PROXY_ONLY` поддержан напрямую в `VelaEngine.StartProxyOnly`. Исторический аудит ниже сохранён для справки.
>
> **Важно (архив v1.2.0):** В v1.2.0 `libv2ray.aar` и `libhev-socks5-tunnel.so` ещё не удалялись.

---

## 1. Точные замеры веса

### 1.1. Входные архивы (`app/libs/`)

| Архив | Размер файла | `classes.jar` (несж. / сж.) | Содержимое `jni/` |
| --- | --- | --- | --- |
| `app/libs/libv2ray.aar` | `60 285 958` Б (**57.49 MiB**) | `3 957` Б / `3 363` Б | `arm64-v8a`: `33.26 MiB` (`11.69 MiB` сж.); `armeabi-v7a`: `32.59 MiB` (`12.36 MiB` сж.); `x86`: `32.56 MiB`; `x86_64`: `35.60 MiB` |
| `app/libs/vela-tun.aar` *(целевой)* | `26 074 135` Б (**24.87 MiB**) | `12 064` Б / `10 564` Б | `arm64-v8a`: `36.78 MiB` (`12.22 MiB` сж.); `armeabi-v7a`: `35.13 MiB` (`12.64 MiB` сж.) |
| `app/libs/libbox.aar` *(sing-box)* | `74 556 705` Б (**71.10 MiB**) | `83 553` Б / `73 057` Б | `arm64-v8a`: `50.38 MiB` (`16.90 MiB` сж.); `armeabi-v7a`: `47.13 MiB` (`17.37 MiB` сж.) |

### 1.2. Фактический вес в собранных debug APK (`useLegacyPackaging = true`)

| ABI / APK | Общий размер APK | `libgojni.so` (несж. / сж.) | `libhev-socks5-tunnel.so` (несж. / сж.) | Суммарный вклад legacy-стека в APK |
| --- | --- | --- | --- | --- |
| `arm64-v8a` (`app-arm64-v8a-debug.apk`) | `80 271 676` Б (**76.55 MiB**) | `34 870 608` Б (**33.26 MiB**) / `13 145 366` Б (**12.54 MiB**) | `351 984` Б (**0.34 MiB**) / `164 609` Б (**0.16 MiB**) | **12.70 MiB** в APK (**33.60 MiB** на диске устройства после установки) |
| `armeabi-v7a` (`app-armeabi-v7a-debug.apk`) | `81 790 081` Б (**78.00 MiB**) | `34 167 900` Б (**32.59 MiB**) / `13 995 553` Б (**13.35 MiB**) | `242 860` Б (**0.23 MiB**) / `140 523` Б (**0.13 MiB**) | **13.48 MiB** в APK (**32.82 MiB** на диске устройства после установки) |

Для сравнения — прочие `.so` в APK:
- `libbox.so`: `18.25 MiB` сж. (`arm64-v8a`) / `18.73 MiB` сж. (`armeabi-v7a`)
- `libvelatunjni.so`: `13.45 MiB` сж. (`arm64-v8a`) / `14.01 MiB` сж. (`armeabi-v7a`)
- `libvela_core.so`: `0.96 MiB` сж. (`arm64-v8a`) / `0.77 MiB` сж. (`armeabi-v7a`)

### 1.3. Оценка размера release APK после удаления

С учётом сжатия `.so` внутри APK (`useLegacyPackaging = true`):
- **`arm64-v8a`:** экономия **~12.70 MiB** (сжатый APK) и **~33.60 MiB** при установке на устройство.
- **`armeabi-v7a`:** экономия **~13.48 MiB** (сжатый APK) и **~32.82 MiB** при установке на устройство.
- Репозиторий / CI-кэш: экономия **~57.5 MiB** (`libv2ray.aar`) и ускорение CI/сборки за счёт исключения шага скачивания/strip `libv2ray.aar`.
- Ожидаемый размер подписанного release APK после R8/minify + удаления legacy-стека: **~58–62 MiB** (вместо текущих ~71–75 MiB с legacy-ядром) и **~92 MiB** распакованных нативных библиотек вместо ~125 MiB.

---

## 2. Полная карта вызовов в кодовой базе

### Kotlin / Java
| Файл | Зависимость | Назначение |
| --- | --- | --- |
| `app/src/main/java/com/v2ray/ang/service/TProxyService.kt` | `libhev-socks5-tunnel.so` | JNI-хост для `hev-socks5-tunnel`, генератор YAML, константы `DEFAULT_TUN_MTU`/`IPV4`/`IPV6`. |
| `app/src/main/java/com/velavpn/client/core/vpn/XrayCoreEngine.kt` | `libv2ray.Libv2ray`, `CoreController`, `CoreCallbackHandler`, `TProxyService` | Резервный движок `XRAY_HEV` (SOCKS5 + `hev-socks5-tunnel`) и `PROXY_ONLY` через `Libv2ray`. |
| `app/src/main/java/com/velavpn/client/core/vpn/XrayWorkerService.kt` | `TProxyService` (константы), `XrayCoreEngine` | Фолбэк при ошибке запуска `VelaTunCoreEngine` -> `XrayCoreEngine`. |
| `app/src/main/java/com/velavpn/client/core/vpn/ServerPingTester.kt` | `libv2ray.Libv2ray` | **Главный блокер:** `measureXrayOutboundDelay()` вызывает `System.loadLibrary("gojni")` + `Libv2ray.measureOutboundDelay(...)` прямо в UI-процессе! |
| `app/src/main/java/go/Seq.java` | `libgojni.so` / `libbox.so` | Process-aware загрузчик Go-рантайма (`:singbox` -> `libbox.so`, `:xray` / main -> `libgojni.so`). |
| `app/src/main/java/com/velavpn/client/data/prefs/AppPrefsStore.kt` | `XrayTunEngine.HEV_SOCKS5` | Переключатель выбора TUN-движка. |
| `app/src/main/java/com/velavpn/client/core/vpn/VpnLaunchHelper.kt`, `FailoverRuntimeHelper.kt` | `XrayTunEngine.HEV_SOCKS5` | Проверка необходимости локального SOCKS5 inbound для `hev-socks5-tunnel`. |
| `app/src/main/java/com/velavpn/client/ui/screens/TunnelSettingsScreen.kt`, `SettingsSubscreens.kt` | `XrayTunEngine.HEV_SOCKS5`, текст | Отображение переключателя и статуса фолбэка. |

### Тесты, Gradle, скрипты и CI
- Тесты: `MultiCoreTest.kt`, `ReleaseReadinessFixesTest.kt`, `V110Stage2Tests.kt` (вызовы `TProxyService.buildHevTunnelYaml`).
- Сборка/CI: `app/build.gradle.kts` (`pickFirsts += "**/libgojni.so"`), `scripts/fetch_cores.ps1`, `scripts/build_vela_tun.ps1` (изоляция `velatunjni`), `.github/workflows/ci.yml`, `.github/workflows/release.yml`, `app/proguard-rules.pro` (`-keep class libv2ray.**`, `-keep class com.v2ray.ang.service.TProxyService`).

---

## 3. Анализ главных блокеров и рисков

### 3.1. Главный блокер: `ServerPingTester.measureXrayOutboundDelay`
Сейчас `ServerPingTester` **загружает `libgojni.so` прямо в главный UI-процесс** (`System.loadLibrary("gojni")`). При удалении `libv2ray.aar`:
1. `ServerPingTester` нужно перевести на **`VelaEngine.measureDelay`** через существующий **`IVpnEngineWorker.measureDelay(configJson, testUrl)`** в изолированном процессе `:xray` (`XrayWorkerService`).
2. Дополнительный архитектурный выигрыш: **полное удаление Go-рантайма из UI-процесса** (экономия ~25–40 МБ RAM в основном процессе и исключение риска конфликтов `go.Seq`!).
3. Необходимо поддержать сценарий «VPN отключён, пользователь нажал "Пинг всех"» — временный `bindService` к `XrayWorkerService` с корректным таймаутом и `unbindService` по завершении пачки проверок (без старта `VpnService`).

### 3.2. Режим `PROXY_ONLY` без `libv2ray`
Сейчас `XrayCoreEngine` обслуживает `TunnelMode.PROXY_ONLY` (без TUN fd). Перед удалением `libv2ray.aar` необходимо убедиться, что `VelaEngine` в `vela-tun-core/` умеет стартовать в режиме `PROXY_ONLY` (только локальные SOCKS5/HTTP inbound, `tunFd < 0`), не открывая gVisor TUN.

### 3.3. Риск отказа от `hev-socks5-tunnel` на Android 8–9 / нестандартных прошивках
- `libhev-socks5-tunnel.so` занимает всего **0.13–0.16 MiB** сжатым в APK — основная экономия (**98.8%!**) идёт от удаления **`libv2ray.aar` / `libgojni.so`**, а не от `hev-socks5-tunnel`.
- На слабых устройствах с Android 8–9 (2 ГБ RAM) или агрессивных OEM-прошивках C-реализация `hev-socks5-tunnel` остаётся полезным аварийным фолбэком с минимальным расходом памяти (причём `gVisor` в `VelaTUN` на некоторых старых ядрах/прошивках может потреблять заметно больше RAM).
- Поэтому в v1.3.0 **выгоднее сначала удалить `libv2ray.aar` / `libgojni.so`** (переведя `XrayCoreEngine` или отказавшись от `XRAY_HEV` фолбэка только после полевого тестирования `VelaTUN` на API 26–28), либо оставить минималистичный `hev-socks5-tunnel` только если Xray умеет запускаться через `vela-tun.aar` в SOCKS5-режиме.

---

## 4. Пошаговый план миграции (v1.3.0)

1. **Проверить `PROXY_ONLY` и `measureDelay` в `vela-tun-core/`:**
   - Добавить режим `StartProxyOnly(configJson)` (или поддержку `tunFd == -1`) в `vela-tun-core/engine.go` + Go unit-тесты.
   - Убедиться, что `measureDelay` безопасно работает параллельно (пул воркеров или ограниченный семафор в `:xray`).
2. **Мигрировать `ServerPingTester` на `:xray` AIDL:**
   - Добавить в `XrayWorkerService` вызов `VelaEngine.measureDelay` даже без активного туннеля.
   - В `ServerPingTester` убрать `import libv2ray.Libv2ray` и `System.loadLibrary("gojni")`, биндиться к `XrayWorkerService` на время замера.
3. **Полевая валидация `VelaTUN` (1–2 недели беты):**
   - Проверить стабильность `VelaTUN` (gVisor) на Android 8/9 (2 ГБ RAM), Android 12–15, в режимах `TUN_ONLY`, `TUN_AND_PROXY`, `PROXY_ONLY`, `Always-On` + `Lockdown`.
   - Собрать телеметрию (частота срабатывания фолбэка на `hev-socks5-tunnel`).
4. **Удаление `libv2ray.aar` (+ опционально `hev-socks5-tunnel`):**
   - Удалить `libv2ray.aar` из `scripts/fetch_cores.ps1`, `.github/workflows/ci.yml`, `.github/workflows/release.yml`, `app/build.gradle.kts` (`pickFirsts`).
   - Убрать `libv2ray.**` из `app/proguard-rules.pro`.
   - Удалить `XrayCoreEngine` (или перевести на `VelaTunCoreEngine` SOCKS5 mode) и `TProxyService` (если фолбэк `hev-socks5-tunnel` также признан ненужным).
   - Вынести `DEFAULT_TUN_MTU`, `DEFAULT_TUN_IPV4`, `DEFAULT_TUN_IPV6` в `VelaVpnService` (уже сделано в v1.2.0 Stage 1).

---

## 5. Вердикт для v1.3.0

- **v1.2.0:** **NO-GO** (не удалять — сначала завершить этап стабилизации единого `:vpn` + `Always-On` + `VelaTUN`).
- **v1.3.0:** **CONDITIONAL GO** — целесообразно удалить **`libv2ray.aar` (`libgojni.so`)** (**экономия ~12.5–13.4 MiB в APK и ~33 MiB после установки + устранение Go-рантайма из UI-процесса**) **при выполнении 2 обязательных условий**:
  1. `ServerPingTester` полностью переведён на `IVpnEngineWorker.measureDelay` (`VelaEngine`) в `:xray`.
  2. Подтверждён стабильный `PROXY_ONLY` режим и отсутствие частых фолбэков `VelaTUN` на тестовом парке Android 8–15.
- **`libhev-socks5-tunnel.so`** сам по себе даёт лишь **0.13–0.16 MiB** экономии, поэтому его судьбу стоит решать вместе с `libv2ray.aar`: удалять, только если `VelaTUN` полностью заменит его без регрессий по RAM/стабильности.
