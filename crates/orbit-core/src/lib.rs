//! Orbit core: consent-based, end-to-end encrypted location sharing for
//! families and friends, routed over Tor. Shared by the Android and iOS apps
//! through UniFFI-generated Kotlin/Swift bindings.

pub mod client;
pub mod crypto;
pub mod error;
pub mod geo;
pub mod model;
pub mod protocol;
pub mod scheduler;
pub mod transport;
pub mod wire;

pub use client::OrbitClient;
pub use error::OrbitError;
pub use model::*;
pub use scheduler::{policy_for, Accuracy, DeviceContext, LocationPolicy};

#[cfg(feature = "ffi")]
uniffi::setup_scaffolding!("orbit");

/// Distance helper exported to the apps (e.g. "2.3 km away").
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn distance_m(lat1: f64, lon1: f64, lat2: f64, lon2: f64) -> f64 {
    geo::haversine_m(lat1, lon1, lat2, lon2)
}
