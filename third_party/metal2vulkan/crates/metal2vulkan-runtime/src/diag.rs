//! Opt-in GPU runtime diagnostics (`M2V_GPU_DIAG=1`).
//!
//! This module is a diagnostic sink only: it never changes a device choice, a feature request,
//! a pipeline descriptor, or any rendering path.  Output is limited to the first device
//! initialisation, the first distinct pipeline creation failures, and the first device loss so
//! repeated frames cannot fill the log.  No shader bytes, paths, or user data are logged.

use ash::vk;
use std::collections::hash_map::DefaultHasher;
use std::hash::{Hash, Hasher};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Mutex, OnceLock};

/// Whether diagnostics were requested.  Read once; `M2V_GPU_DIAG` unset or `0` is off.
pub(crate) fn enabled() -> bool {
    static ON: OnceLock<bool> = OnceLock::new();
    *ON.get_or_init(|| {
        std::env::var_os("M2V_GPU_DIAG")
            .is_some_and(|value| value != std::ffi::OsStr::new("0"))
    })
}

/// Logs the device once after creation.  The capability record covers identity, API, queue,
/// enabled extensions/features, memory types and a small set of attachment formats.
#[allow(clippy::too_many_arguments)]
pub(crate) fn device_info(
    properties: &vk::PhysicalDeviceProperties,
    driver_id: u32,
    feature_bits: u32,
    package_version: u32,
    queue_family: u32,
    queues: u32,
    extensions: &[std::ffi::CString],
    memory: &vk::PhysicalDeviceMemoryProperties,
    formats: &[(&str, vk::FormatProperties)],
) {
    if !enabled() {
        return;
    }
    static COUNT: AtomicUsize = AtomicUsize::new(0);
    if COUNT.fetch_add(1, Ordering::Relaxed) >= 8 {
        return;
    }
    let api = properties.api_version;
    let names: Vec<String> = extensions
        .iter()
        .map(|name| name.to_string_lossy().into_owned())
        .collect();
    let mut heaps = String::new();
    for index in 0..memory.memory_heap_count.min(8) {
        let heap = memory.memory_heaps[index as usize];
        heaps.push_str(&format!(
            "{}heap{}:{}MiB:0x{:x}",
            if index == 0 { "" } else { "," },
            index,
            heap.size >> 20,
            heap.flags.as_raw()
        ));
    }
    let mut types = String::new();
    for index in 0..memory.memory_type_count.min(16) {
        let kind = memory.memory_types[index as usize];
        types.push_str(&format!(
            "{}type{}:heap{}:0x{:x}",
            if index == 0 { "" } else { "," },
            index,
            kind.heap_index,
            kind.property_flags.as_raw()
        ));
    }
    let mut format_text = String::new();
    for (name, props) in formats {
        format_text.push_str(&format!(
            "{}{}:linear=0x{:x}:optimal=0x{:x}",
            if format_text.is_empty() { "" } else { "," },
            name,
            props.linear_tiling_features.as_raw(),
            props.optimal_tiling_features.as_raw()
        ));
    }
    let features = format!(
        "shaderInt64={} shaderFloat64={} logicOp={} dualSrcBlend={} timelineSemaphore={} synchronization2={} shaderOutputLayer={} shaderOutputViewportIndex={} fragmentStoresAndAtomics={} shaderStorageImageReadWithoutFormat={}",
        feature_bits & 1 != 0,
        feature_bits & 2 != 0,
        feature_bits & 4 != 0,
        feature_bits & 8 != 0,
        feature_bits & 16 != 0,
        feature_bits & 32 != 0,
        feature_bits & 64 != 0,
        feature_bits & 128 != 0,
        feature_bits & 256 != 0,
        feature_bits & 512 != 0,
    );
    eprintln!(
        "metal2vulkan DIAG gpu_init vendorID=0x{:04x} deviceID=0x{:04x} driverID={} driverVersion=0x{:08x} apiVersion={}.{}.{} deviceType={} queueFamily={} queues={} extensions=[{}] features=[{}] heaps=[{}] memoryTypes=[{}] formats=[{}] runtimePackage=0x{:08x}",
        properties.vendor_id,
        properties.device_id,
        driver_id,
        properties.driver_version,
        vk::api_version_major(api),
        vk::api_version_minor(api),
        vk::api_version_patch(api),
        properties.device_type.as_raw(),
        queue_family,
        queues,
        names.join(","),
        features,
        heaps,
        types,
        format_text,
        package_version,
    );
}

/// Logs a bounded, deduplicated initialization failure before a device exists.  Used for
/// loader/instance/physical-device/floor failures so an initialization refusal names the stage
/// and the missing capability instead of only returning an error to the caller.
pub(crate) fn init_failure(stage: &'static str, detail: impl FnOnce() -> String) {
    if !enabled() {
        return;
    }
    let detail = detail();
    static LOG: OnceLock<Mutex<FailureLog>> = OnceLock::new();
    let lock = LOG.get_or_init(|| {
        Mutex::new(FailureLog {
            keys: Vec::new(),
            printed: 0,
        })
    });
    let mut state = lock.lock().unwrap_or_else(|e| e.into_inner());
    let key = hash_key("init", stage, vk::Result::SUCCESS, &detail);
    if state.keys.contains(&key) || state.printed >= 16 {
        return;
    }
    state.keys.push(key);
    state.printed += 1;
    eprintln!("metal2vulkan DIAG init_fail stage={stage} detail=[{detail}]");
}

/// Logs a floor refusal with the physical device's identity and every missing item, before
/// `Device::new` returns [`Error::BelowFloor`](crate::Error::BelowFloor).
pub(crate) fn floor_failure(
    properties: &vk::PhysicalDeviceProperties,
    below: &crate::floor::BelowFloor,
) {
    if !enabled() {
        return;
    }
    let api = properties.api_version;
    let required = crate::floor::VERSION;
    let mut kinds = Vec::new();
    let mut missing = Vec::new();
    for item in &below.missing {
        let kind = match item {
            crate::floor::Missing::Version(_) => "api_version",
            crate::floor::Missing::Extension(_) => "extension",
            crate::floor::Missing::Feature { .. } => "feature",
            crate::floor::Missing::Limit { .. } => "limit",
            crate::floor::Missing::QueueFamily => "queue_family",
            crate::floor::Missing::MemoryType { .. } => "memory_type",
            crate::floor::Missing::SetLayout { .. } => "set_layout",
        };
        if !kinds.contains(&kind) {
            kinds.push(kind);
        }
        missing.push(item.to_string());
    }
    eprintln!(
        "metal2vulkan DIAG init_fail stage=floor vendorID=0x{:04x} deviceID=0x{:04x} driverVersion=0x{:08x} apiVersion={}.{}.{} requiredApiVersion={}.{}.{} missingKinds=[{}] missing=[{}]",
        properties.vendor_id,
        properties.device_id,
        properties.driver_version,
        vk::api_version_major(api),
        vk::api_version_minor(api),
        vk::api_version_patch(api),
        vk::api_version_major(required),
        vk::api_version_minor(required),
        vk::api_version_patch(required),
        kinds.join(","),
        missing.join("; "),
    );
}

struct FailureLog {
    keys: Vec<u64>,
    printed: usize,
}

fn hash_key(kind: &str, call: &str, result: vk::Result, detail: &str) -> u64 {
    let mut hasher = DefaultHasher::new();
    kind.hash(&mut hasher);
    call.hash(&mut hasher);
    result.hash(&mut hasher);
    detail.hash(&mut hasher);
    hasher.finish()
}

/// Logs the first distinct pipeline creation failure of a kind together with its VkResult and
/// caller-provided configuration.  Later identical failures, or anything past the global cap,
/// are suppressed so a failing frame loop writes nothing.
pub(crate) fn pipeline_failure(
    kind: &str,
    call: &'static str,
    result: vk::Result,
    detail: impl FnOnce() -> String,
) {
    if !enabled() {
        return;
    }
    let detail = detail();
    static LOG: OnceLock<Mutex<FailureLog>> = OnceLock::new();
    let lock = LOG.get_or_init(|| {
        Mutex::new(FailureLog {
            keys: Vec::new(),
            printed: 0,
        })
    });
    let mut state = lock.lock().unwrap_or_else(|e| e.into_inner());
    let key = hash_key(kind, call, result, &detail);
    if state.keys.contains(&key) || state.printed >= 24 {
        return;
    }
    state.keys.push(key);
    state.printed += 1;
    eprintln!(
        "metal2vulkan DIAG pipeline_fail kind={kind} call={call} vkResult={result:?} detail=[{detail}]"
    );
}

/// Logs the first device loss.  Losses after the first are kept in the runtime's own
/// `DeviceLoss`, not repeated in the diagnostic stream.
pub(crate) fn device_lost(call: &'static str, result: vk::Result) {
    if !enabled() {
        return;
    }
    static ONCE: AtomicBool = AtomicBool::new(false);
    if ONCE.swap(true, Ordering::Relaxed) {
        return;
    }
    eprintln!("metal2vulkan DIAG device_lost call={call} vkResult={result:?}");
}
/// The VkResult behind a runtime error, for the pipeline-failure diagnostic.
pub(crate) fn result_of(error: &crate::Error) -> vk::Result {
    match error {
        crate::Error::Vulkan { result, .. } => *result,
        _ => vk::Result::ERROR_UNKNOWN,
    }
}
