//! Core business logic for happ-like-vpn.
//!
//! No `panic = "abort"` is used; every JNI entry point guards against panics
//! using `std::panic::catch_unwind`.

pub mod chain_config;
pub mod config;
pub mod domain;
pub mod flags;
pub mod jni_bridge;
pub mod logs;
pub mod model;
pub mod parser;
pub mod routing;
mod singbox_config;
mod xray_config;
