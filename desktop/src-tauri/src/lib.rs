pub mod backup;
pub mod commands;
pub mod core_runner;
pub mod diagnostics;
pub mod kill_switch;
pub mod models;
pub mod ping;
pub mod process_list;
pub mod routing;
pub mod service_client;
pub mod storage;
pub mod system_proxy;
pub mod updater;

use commands::AppState;
use core_runner::CoreRunner;
use models::VpnState;
use std::sync::{Arc, Mutex};
use storage::Storage;
use system_proxy::SystemProxyManager;
use tauri::menu::{Menu, MenuItem, PredefinedMenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{Manager, WindowEvent};

fn show_main_window(app: &tauri::AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        let _ = window.show();
        let _ = window.unminimize();
        let _ = window.set_focus();
    }
}

pub fn run() {
    tauri::Builder::default()
        .setup(|app| {
            let app_data_dir = app
                .path()
                .app_data_dir()
                .map_err(|e| format!("failed to resolve app_data_dir: {e}"))?;
            let storage = Storage::new(app_data_dir.clone())?;
            storage.cleanup_stale_ping_files();
            let system_proxy = Arc::new(SystemProxyManager::new(app_data_dir));

            if let Ok(true) = system_proxy.recover_stale_backup() {
                // Recovered silently before UI loads.
            }

            let persisted = storage.load();
            let core = Arc::new(CoreRunner::new(storage.clone(), Arc::clone(&system_proxy)));
            let _ = core.kill_switch.recover_stale_state();
            core.push_log(
                None,
                "info",
                "app",
                &format!(
                    "Vela Desktop v{} готов (Этап 2: TUN + AmneziaWG + Proxy)",
                    env!("CARGO_PKG_VERSION")
                ),
            );

            let http = reqwest::Client::builder()
                .timeout(std::time::Duration::from_secs(20))
                .build()
                .map_err(|e| format!("failed to build http client: {e}"))?;

            app.manage(AppState {
                storage,
                data: Mutex::new(persisted),
                save_lock: Mutex::new(()),
                core,
                http,
            });

            let open_item = MenuItem::with_id(app, "open", "Открыть Vela", true, None::<&str>)?;
            let toggle_item =
                MenuItem::with_id(app, "toggle", "Подключить / Отключить", true, None::<&str>)?;
            let status_item =
                MenuItem::with_id(app, "status", "Статус: Отключено", false, None::<&str>)?;
            let sep = PredefinedMenuItem::separator(app)?;
            let quit_item = MenuItem::with_id(app, "quit", "Выход", true, None::<&str>)?;
            let menu = Menu::with_items(
                app,
                &[&open_item, &toggle_item, &status_item, &sep, &quit_item],
            )?;

            let mut tray_builder = TrayIconBuilder::with_id("vela-tray")
                .menu(&menu)
                .tooltip("Vela Desktop")
                .on_menu_event(|app, event| match event.id.as_ref() {
                    "open" => show_main_window(app),
                    "toggle" => {
                        let handle = app.clone();
                        tauri::async_runtime::spawn(async move {
                            let state = handle.state::<AppState>();
                            if state.core.snapshot().state == VpnState::Connected
                                || state.core.snapshot().state == VpnState::Paused
                            {
                                state.core.stop(Some(&handle)).await;
                            } else {
                                let (srv, exit, settings, prof) = {
                                    let data = state.data.lock().unwrap_or_else(|e| e.into_inner());
                                    let sel = data.selected_server_id.clone();
                                    let s = sel.and_then(|id| {
                                        data.servers.iter().find(|x| x.id == id).cloned()
                                    });
                                    let ex = data.chain_exit_server_id.as_ref().and_then(|id| {
                                        data.servers.iter().find(|x| &x.id == id).cloned()
                                    });
                                    let p =
                                        data.active_routing_profile_id.as_ref().and_then(|id| {
                                            data.routing_profiles
                                                .iter()
                                                .find(|r| &r.id == id)
                                                .cloned()
                                        });
                                    (s, ex, data.settings.clone(), p)
                                };
                                if let Some(server) = srv {
                                    let _ = state
                                        .core
                                        .start(
                                            Some(&handle),
                                            &server,
                                            exit.as_ref(),
                                            &settings,
                                            prof.as_ref(),
                                        )
                                        .await;
                                } else {
                                    show_main_window(&handle);
                                }
                            }
                        });
                    }
                    "quit" => {
                        let state = app.state::<AppState>();
                        state.core.force_cleanup_sync();
                        app.exit(0);
                    }
                    _ => {}
                })
                .on_tray_icon_event(|tray, event| {
                    if let TrayIconEvent::Click {
                        button: MouseButton::Left,
                        button_state: MouseButtonState::Up,
                        ..
                    } = event
                    {
                        show_main_window(tray.app_handle());
                    }
                });

            if let Some(icon) = app.default_window_icon().cloned() {
                tray_builder = tray_builder.icon(icon);
            }
            let _tray = tray_builder.build(app)?;

            Ok(())
        })
        .on_window_event(|window, event| {
            if let WindowEvent::CloseRequested { api, .. } = event {
                let _ = window.hide();
                api.prevent_close();
            }
        })
        .invoke_handler(tauri::generate_handler![
            commands::get_snapshot,
            commands::get_service_status,
            commands::install_tun_service,
            commands::uninstall_tun_service,
            commands::list_running_processes,
            commands::reset_network_emergency,
            commands::get_server_awg_params,
            commands::reveal_server_awg_keys,
            commands::update_server_awg_params,
            commands::import_subscription_url,
            commands::refresh_subscription,
            commands::import_raw_text,
            commands::select_server,
            commands::set_chain_server,
            commands::toggle_favorite,
            commands::update_server_name,
            commands::delete_server,
            commands::delete_subscription,
            commands::connect_vpn,
            commands::disconnect_vpn,
            commands::toggle_pause,
            commands::ping_server,
            commands::ping_servers,
            commands::get_logs,
            commands::clear_logs,
            commands::export_logs_text,
            commands::update_settings,
            commands::set_active_routing_profile,
            commands::export_routing_profile_uri,
            commands::preview_routing_profile,
            commands::import_routing_profile,
            commands::export_backup_json,
            commands::import_backup_json,
            commands::is_backup_encrypted,
            commands::run_network_diagnostics,
            commands::check_desktop_update,
        ])
        .build(tauri::generate_context!())
        .expect("error while building Vela Desktop")
        .run(|app_handle, event| {
            if matches!(
                event,
                tauri::RunEvent::Exit | tauri::RunEvent::ExitRequested { .. }
            ) {
                if let Some(state) = app_handle.try_state::<AppState>() {
                    state.core.force_cleanup_sync();
                }
            }
        });
}
