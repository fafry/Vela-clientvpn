//! Unified configuration builders & normalizer re-exported for Rust & JNI callers.

pub use crate::chain_config::{build_singbox_chain_config, build_xray_chain_config};
pub use crate::singbox_config::{build_singbox_config, is_singbox_mux_supported};
pub use crate::xray_config::{
    build_xray_config, extract_proxy_host, inject_pre_resolved_hosts,
    is_mux_supported_raw_outbound, is_xray_mux_supported, normalize_xray_json,
};
