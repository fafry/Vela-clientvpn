//! JNI bridge exposing the Rust core to the Android app.
//!
//! Every exported entrypoint wraps its body in `std::panic::catch_unwind`
//! and answers with a JSON envelope (`{"ok":true,"data":...}` /
//! `{"ok":false,"error":"..."}`) so the Kotlin side never crashes the JVM.

use serde::Serialize;
use std::panic::{catch_unwind, AssertUnwindSafe};

#[cfg(feature = "android-jni")]
mod android_exports {
    use jni::objects::{JClass, JString};
    use jni::sys::{jlong, jstring};
    use jni::JNIEnv;

    use super::envelope_guard;
    use crate::config::{
        build_singbox_chain_config, build_singbox_config, build_xray_chain_config,
        build_xray_config, normalize_xray_json,
    };
    use crate::domain::extract_root_domain;
    use crate::flags::{parse_subscription_headers, resolve_country_flag};
    use crate::logs::{parse_singbox_connections, parse_xray_log_line};
    use crate::model::{
        ProxyOutboundSpec, RoutingRuleDto, SingBoxBuildOptionsDto, XrayBuildOptionsDto,
    };
    use crate::parser::{detect_body_format, parse_subscription_body, parse_uri};
    use crate::routing::{encode_routing_profile, parse_routing_profile};

    /// Reads a `JString` argument into an owned `String` before any new JNI call
    /// is made, so there is never a mutable-borrow conflict on `env`.
    fn read_arg(env: &mut JNIEnv, arg: &JString) -> String {
        if arg.is_null() {
            return String::new();
        }
        if env.exception_check().unwrap_or(false) {
            let _ = env.exception_clear();
            return String::new();
        }
        match env.get_string(arg) {
            Ok(s) => s.to_string_lossy().into_owned(),
            Err(_) => {
                if env.exception_check().unwrap_or(false) {
                    let _ = env.exception_clear();
                }
                String::new()
            }
        }
    }

    /// Same as [`read_arg`] but yields `None` for null / blank input.
    fn read_optional_arg(env: &mut JNIEnv, arg: &JString) -> Option<String> {
        let value = read_arg(env, arg);
        if value.trim().is_empty() {
            None
        } else {
            Some(value)
        }
    }

    fn to_jstring(env: &mut JNIEnv, response: String) -> jstring {
        if env.exception_check().unwrap_or(false) {
            let _ = env.exception_clear();
        }
        match env.new_string(response) {
            Ok(value) => value.into_raw(),
            Err(_) => {
                if env.exception_check().unwrap_or(false) {
                    let _ = env.exception_clear();
                }
                std::ptr::null_mut()
            }
        }
    }

    #[no_mangle]
    pub extern "system" fn Java_com_velavpn_client_core_nativebridge_RustCoreBridge_nativeParseSubscriptionBody(
        mut env: JNIEnv,
        _class: JClass,
        body: JString,
    ) -> jstring {
        let body_str = read_arg(&mut env, &body);
        let response = envelope_guard(|| Ok::<_, String>(parse_subscription_body(&body_str)));
        to_jstring(&mut env, response)
    }

    #[no_mangle]
    pub extern "system" fn Java_com_velavpn_client_core_nativebridge_RustCoreBridge_nativeParseSubscriptionHeaders(
        mut env: JNIEnv,
        _class: JClass,
        headers_json: JString,
        fallback_title: JString,
    ) -> jstring {
        let headers_str = read_arg(&mut env, &headers_json);
        let fallback_opt = read_optional_arg(&mut env, &fallback_title);
        let response = envelope_guard(|| {
            Ok::<_, String>(parse_subscription_headers(
                &headers_str,
                fallback_opt.as_deref(),
            ))
        });
        to_jstring(&mut env, response)
    }

    #[no_mangle]
    pub extern "system" fn Java_com_velavpn_client_core_nativebridge_RustCoreBridge_nativeParseUri(
        mut env: JNIEnv,
        _class: JClass,
        uri: JString,
    ) -> jstring {
        let uri_str = read_arg(&mut env, &uri);
        let response = envelope_guard(|| Ok::<_, String>(parse_uri(&uri_str)));
        to_jstring(&mut env, response)
    }

    #[no_mangle]
    pub extern "system" fn Java_com_velavpn_client_core_nativebridge_RustCoreBridge_nativeDetectBodyFormat(
        mut env: JNIEnv,
        _class: JClass,
        body: JString,
    ) -> jstring {
        let body_str = read_arg(&mut env, &body);
        let response = envelope_guard(|| Ok::<_, String>(detect_body_format(&body_str)));
        to_jstring(&mut env, response)
    }

    #[no_mangle]
    pub extern "system" fn Java_com_velavpn_client_core_nativebridge_RustCoreBridge_nativeResolveCountryFlag(
        mut env: JNIEnv,
        _class: JClass,
        name: JString,
    ) -> jstring {
        let name_str = read_arg(&mut env, &name);
        let response = envelope_guard(|| Ok::<_, String>(resolve_country_flag(&name_str)));
        to_jstring(&mut env, response)
    }

    #[no_mangle]
    pub extern "system" fn Java_com_velavpn_client_core_nativebridge_RustCoreBridge_nativeNormalizeXrayJson(
        mut env: JNIEnv,
        _class: JClass,
        raw_json: JString,
        options_json: JString,
    ) -> jstring {
        let raw = read_arg(&mut env, &raw_json);
        let options_raw = read_arg(&mut env, &options_json);
        let response = envelope_guard(|| {
            let opts: XrayBuildOptionsDto = if options_raw.trim().is_empty() {
                Default::default()
            } else {
                serde_json::from_str(&options_raw)
                    .map_err(|e| format!("invalid xray options json: {}", e))?
            };
            normalize_xray_json(&raw, &opts)
        });
        to_jstring(&mut env, response)
    }

    #[no_mangle]
    pub extern "system" fn Java_com_velavpn_client_core_nativebridge_RustCoreBridge_nativeBuildXrayConfig(
        mut env: JNIEnv,
        _class: JClass,
        node_json: JString,
        options_json: JString,
    ) -> jstring {
        let node_raw = read_arg(&mut env, &node_json);
        let options_raw = read_arg(&mut env, &options_json);
        let response = envelope_guard(|| {
            let spec: ProxyOutboundSpec =
                serde_json::from_str(&node_raw).map_err(|e| format!("invalid node json: {}", e))?;
            let opts: XrayBuildOptionsDto = if options_raw.trim().is_empty() {
                Default::default()
            } else {
                serde_json::from_str(&options_raw)
                    .map_err(|e| format!("invalid xray options json: {}", e))?
            };
            build_xray_config(&spec, &opts)
        });
        to_jstring(&mut env, response)
    }

    #[no_mangle]
    pub extern "system" fn Java_com_velavpn_client_core_nativebridge_RustCoreBridge_nativeBuildSingBoxConfig(
        mut env: JNIEnv,
        _class: JClass,
        node_json: JString,
        options_json: JString,
    ) -> jstring {
        let node_raw = read_arg(&mut env, &node_json);
        let options_raw = read_arg(&mut env, &options_json);
        let response = envelope_guard(|| {
            let spec: ProxyOutboundSpec =
                serde_json::from_str(&node_raw).map_err(|e| format!("invalid node json: {}", e))?;
            let opts: SingBoxBuildOptionsDto = if options_raw.trim().is_empty() {
                Default::default()
            } else {
                serde_json::from_str(&options_raw)
                    .map_err(|e| format!("invalid sing-box options json: {}", e))?
            };
            build_singbox_config(&spec, &opts)
        });
        to_jstring(&mut env, response)
    }

    #[no_mangle]
    pub extern "system" fn Java_com_velavpn_client_core_nativebridge_RustCoreBridge_nativeParseXrayLogLine(
        mut env: JNIEnv,
        _class: JClass,
        line: JString,
        timestamp_ms: jlong,
    ) -> jstring {
        let line_str = read_arg(&mut env, &line);
        let response =
            envelope_guard(|| Ok::<_, String>(parse_xray_log_line(&line_str, timestamp_ms)));
        to_jstring(&mut env, response)
    }

    #[no_mangle]
    pub extern "system" fn Java_com_velavpn_client_core_nativebridge_RustCoreBridge_nativeParseSingBoxConnections(
        mut env: JNIEnv,
        _class: JClass,
        json: JString,
        timestamp_ms: jlong,
    ) -> jstring {
        let json_str = read_arg(&mut env, &json);
        let response =
            envelope_guard(|| Ok::<_, String>(parse_singbox_connections(&json_str, timestamp_ms)));
        to_jstring(&mut env, response)
    }

    #[no_mangle]
    pub extern "system" fn Java_com_velavpn_client_core_nativebridge_RustCoreBridge_nativeExtractRootDomain(
        mut env: JNIEnv,
        _class: JClass,
        host: JString,
    ) -> jstring {
        let host_str = read_arg(&mut env, &host);
        let response = envelope_guard(|| Ok::<_, String>(extract_root_domain(&host_str)));
        to_jstring(&mut env, response)
    }

    #[no_mangle]
    pub extern "system" fn Java_com_velavpn_client_core_nativebridge_RustCoreBridge_nativeBuildXrayChainConfig(
        mut env: JNIEnv,
        _class: JClass,
        entry_json: JString,
        exit_json: JString,
        options_json: JString,
    ) -> jstring {
        let entry_raw = read_arg(&mut env, &entry_json);
        let exit_raw = read_arg(&mut env, &exit_json);
        let options_raw = read_arg(&mut env, &options_json);
        let response = envelope_guard(|| {
            let entry: ProxyOutboundSpec = serde_json::from_str(&entry_raw)
                .map_err(|e| format!("invalid entry node json: {}", e))?;
            let exit: ProxyOutboundSpec = serde_json::from_str(&exit_raw)
                .map_err(|e| format!("invalid exit node json: {}", e))?;
            let opts: XrayBuildOptionsDto = if options_raw.trim().is_empty() {
                Default::default()
            } else {
                serde_json::from_str(&options_raw)
                    .map_err(|e| format!("invalid xray options json: {}", e))?
            };
            build_xray_chain_config(&entry, &exit, &opts)
        });
        to_jstring(&mut env, response)
    }

    #[no_mangle]
    pub extern "system" fn Java_com_velavpn_client_core_nativebridge_RustCoreBridge_nativeBuildSingBoxChainConfig(
        mut env: JNIEnv,
        _class: JClass,
        entry_json: JString,
        exit_json: JString,
        options_json: JString,
    ) -> jstring {
        let entry_raw = read_arg(&mut env, &entry_json);
        let exit_raw = read_arg(&mut env, &exit_json);
        let options_raw = read_arg(&mut env, &options_json);
        let response = envelope_guard(|| {
            let entry: ProxyOutboundSpec = serde_json::from_str(&entry_raw)
                .map_err(|e| format!("invalid entry node json: {}", e))?;
            let exit: ProxyOutboundSpec = serde_json::from_str(&exit_raw)
                .map_err(|e| format!("invalid exit node json: {}", e))?;
            let opts: SingBoxBuildOptionsDto = if options_raw.trim().is_empty() {
                Default::default()
            } else {
                serde_json::from_str(&options_raw)
                    .map_err(|e| format!("invalid sing-box options json: {}", e))?
            };
            build_singbox_chain_config(&entry, &exit, &opts)
        });
        to_jstring(&mut env, response)
    }

    #[no_mangle]
    pub extern "system" fn Java_com_velavpn_client_core_nativebridge_RustCoreBridge_nativeParseRoutingProfile(
        mut env: JNIEnv,
        _class: JClass,
        input: JString,
    ) -> jstring {
        let raw = read_arg(&mut env, &input);
        let response = envelope_guard(|| parse_routing_profile(&raw));
        to_jstring(&mut env, response)
    }

    #[no_mangle]
    pub extern "system" fn Java_com_velavpn_client_core_nativebridge_RustCoreBridge_nativeEncodeRoutingProfile(
        mut env: JNIEnv,
        _class: JClass,
        name: JString,
        rules_json: JString,
        scheme: JString,
    ) -> jstring {
        let name_str = read_arg(&mut env, &name);
        let rules_raw = read_arg(&mut env, &rules_json);
        let scheme_str = read_arg(&mut env, &scheme);
        let response = envelope_guard(|| {
            let rules: Vec<RoutingRuleDto> = if rules_raw.trim().is_empty() {
                Vec::new()
            } else {
                serde_json::from_str(&rules_raw)
                    .map_err(|e| format!("invalid routing rules json: {}", e))?
            };
            encode_routing_profile(&name_str, &rules, &scheme_str)
        });
        to_jstring(&mut env, response)
    }
}

/// Runs `f`, catching panics, and serializes the result into the JSON envelope.
///
/// Public so unit tests can exercise the panic-safe behaviour without a JVM.
pub fn envelope_guard<F, T, E>(f: F) -> String
where
    F: FnOnce() -> Result<T, E>,
    T: Serialize,
    E: std::fmt::Display,
{
    let result = catch_unwind(AssertUnwindSafe(f));
    match result {
        Ok(Ok(value)) => match serde_json::to_string(&serde_json::json!({
            "ok": true,
            "data": value,
        })) {
            Ok(json) => json,
            Err(err) => error_json(&format!("failed to serialize response: {}", err)),
        },
        Ok(Err(err)) => error_json(&err.to_string()),
        Err(_) => error_json("internal panic in rust core"),
    }
}

fn error_json(message: &str) -> String {
    serde_json::json!({ "ok": false, "error": message }).to_string()
}
