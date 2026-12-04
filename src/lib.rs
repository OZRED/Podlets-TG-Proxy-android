pub mod cfproxy;
pub mod config;
pub mod crypto;
pub mod faketls;
pub mod proxy;
pub mod ws;
pub mod balancer;

use config::*;
use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jint, jstring};
use jni::JNIEnv;
use once_cell::sync::OnceCell;
use parking_lot::Mutex;
use proxy::{parse_cidr_pool, run_proxy, ProxyPools};
use std::collections::HashMap;
use std::sync::atomic::Ordering;
use std::sync::Arc;
use tokio::runtime::Runtime;
use tokio_util::sync::CancellationToken;

// Глобальный рантайм — никогда не дропается
static RUNTIME: OnceCell<Runtime> = OnceCell::new();

struct ProxyState {
    pools: Arc<ProxyPools>,
    handle: tokio::task::JoinHandle<()>,
    cancel_tasks: CancellationToken,
}

static STATE: OnceCell<Mutex<Option<ProxyState>>> = OnceCell::new();

fn state_cell() -> &'static Mutex<Option<ProxyState>> {
    STATE.get_or_init(|| Mutex::new(None))
}

fn runtime() -> &'static Runtime {
    RUNTIME.get_or_init(|| {
        // Многопоточный рантайм, кол-во воркеров адекватно мобиле
        tokio::runtime::Builder::new_multi_thread()
            .worker_threads(4)
            .thread_name("tgwsproxy-rt")
            .enable_all()
            .build()
            .expect("failed to build global tokio runtime")
    })
}

fn jstring_to_string(env: &mut JNIEnv, s: JString) -> String {
    if s.is_null() {
        return String::new();
    }
    env.get_string(&s).map(String::from).unwrap_or_default()
}

fn str_to_jstring(env: &mut JNIEnv, s: &str) -> jstring {
    match env.new_string(s) {
        Ok(js) => js.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

fn start_proxy_impl(host: String, port: u16, dc_ips_str: String, secret_str: String, is_verbose: bool) -> i32 {
    let cell = state_cell();
    let mut guard = cell.lock();

    if guard.is_some() {
        return -1;
    }

    init_logging(is_verbose);
    cfproxy::clear_cfproxy_429_cooldowns();

    if secret_str.len() == 32 && hex::decode(&secret_str).is_ok() {
        *PROXY_SECRET.write() = secret_str;
    }

    cfproxy::init_cfproxy_domains();

    let dc_opt_map: HashMap<i32, String> = parse_cidr_pool(&dc_ips_str);

    let rt = runtime();
    let cancel_tasks = CancellationToken::new();
    let pools = Arc::new(ProxyPools::new(cancel_tasks.clone()));

    let (tx, rx) = std::sync::mpsc::channel::<Result<(), String>>();

    let pools_task = pools.clone();
    let host_task = host;
    let map_task = dc_opt_map;
    let cancel_root = cancel_tasks.clone();

    let handle = rt.spawn(async move {
        let addr = format!("{}:{}", host_task, port);
        match tokio::net::TcpListener::bind(&addr).await {
            Ok(listener) => {
                let _ = tx.send(Ok(()));
                if let Err(e) =
                    run_proxy(pools_task, host_task, port, map_task, cancel_root, listener).await
                {
                    lerror!("listen on {}: {}", addr, e);
                }
            }
            Err(e) => {
                let _ = tx.send(Err(format!("listen on {}: {}", addr, e)));
            }
        }
    });

    match rx.recv() {
        Ok(Ok(())) => {}
        Ok(Err(_)) | Err(_) => {
            handle.abort();
            return -3;
        }
    }

    *guard = Some(ProxyState {
        pools,
        handle,
        cancel_tasks,
    });

    0
}

fn stop_proxy_impl() -> i32 {
    let cell = state_cell();
    let mut guard = cell.lock();

    let state = match guard.take() {
        Some(s) => s,
        None => return -1,
    };

    linfo!("StopProxy: cancelling all tasks");
    state.cancel_tasks.cancel();

    let rt = runtime();
    let pools = state.pools.clone();
    let handle = state.handle;
    rt.block_on(async move {
        linfo!("StopProxy: waiting for proxy tasks to finish (max 2s)");
        let _ = tokio::time::timeout(std::time::Duration::from_secs(2), handle).await;
        linfo!("StopProxy: closing pool connections");
        pools.close_all().await;
        pools.reset().await;
        linfo!("StopProxy: done");
    });

    STATS.reset();
    WS_BLACKLIST.write().clear();
    DC_FAIL_UNTIL.write().clear();
    IP_FAIL_UNTIL.write().clear();
    cfproxy::clear_cfproxy_429_cooldowns();
    proxy::set_ws_pool_fronting_first(true);

    linfo!("StopProxy: exit");
    0
}

fn notify_network_changed_impl() {
    let pools_opt = {
        let guard = state_cell().lock();
        guard.as_ref().map(|s| s.pools.clone())
    };
    WS_BLACKLIST.write().clear();
    DC_FAIL_UNTIL.write().clear();
    IP_FAIL_UNTIL.write().clear();
    cfproxy::clear_cfproxy_429_cooldowns();
    proxy::set_ws_pool_fronting_first(true);

    if let Some(pools) = pools_opt {
        linfo!("NetworkChanged: resetting connection pools");
        runtime().spawn(async move {
            pools.close_all().await;
            pools.reset().await;
        });
    }
}

fn set_pool_size_impl(size: i32) {
    let n = size.clamp(0, 16);
    POOL_SIZE.store(n, Ordering::Relaxed);
}

fn set_buffer_size_kb_impl(kb: i32) {
    let n = kb.clamp(4, 4096);
    BUFFER_SIZE.store(n * 1024, Ordering::Relaxed);
    RECV_BUF.store(n * 1024, Ordering::Relaxed);
    SEND_BUF.store(n * 1024, Ordering::Relaxed);
}

fn set_cf_proxy_cache_dir_impl(dir: String) {
    CFPROXY.write().cache_dir = dir.trim().to_string();
}

fn set_cf_proxy_config_impl(enabled: bool, user_domain: String) {
    CFPROXY_ENABLED.store(enabled, Ordering::Relaxed);
    let list = coerce_domain_list_str(&user_domain);
    let mut cfg = CFPROXY.write();
    cfg.user_domain = user_domain.trim().to_string();
    if !list.is_empty() {
        cfg.domains = list.clone();
        cfg.active = list[0].clone();
        crate::balancer::BALANCER
            .write()
            .update_domains_list(&cfg.domains);
    }
}

fn set_cf_worker_domains_impl(raw: String) {
    *CF_WORKER_DOMAINS.write() = coerce_domain_list_str(&raw);
}

fn set_fake_tls_domain_impl(d: String) {
    *FAKE_TLS_DOMAIN.write() = d.trim().to_string();
}

fn secret_with_prefix_string() -> String {
    let sec = PROXY_SECRET.read().clone();
    let ftls = FAKE_TLS_DOMAIN.read().clone();
    if ftls.is_empty() {
        format!("dd{}", sec)
    } else {
        format!(
            "ee{}{}",
            sec,
            ftls.as_bytes()
                .iter()
                .map(|b| format!("{:02x}", b))
                .collect::<String>()
        )
    }
}

// ---------------------------------------------------------------------------
// JNI Exports (com.podlets.tgproxy.NativeProxy)
// ---------------------------------------------------------------------------

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_podlets_tgproxy_NativeProxy_startProxy(
    mut env: JNIEnv,
    _class: JClass,
    host: JString,
    port: jint,
    dc_ips: JString,
    secret: JString,
    verbose: jint,
) -> jint {
    let host_s = jstring_to_string(&mut env, host);
    let dc_s = jstring_to_string(&mut env, dc_ips);
    let secret_s = jstring_to_string(&mut env, secret);
    start_proxy_impl(host_s, port as u16, dc_s, secret_s, verbose != 0)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_podlets_tgproxy_NativeProxy_stopProxy(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    stop_proxy_impl()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_podlets_tgproxy_NativeProxy_notifyNetworkChanged(
    _env: JNIEnv,
    _class: JClass,
) {
    notify_network_changed_impl();
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_podlets_tgproxy_NativeProxy_setPoolSize(
    _env: JNIEnv,
    _class: JClass,
    size: jint,
) {
    set_pool_size_impl(size);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_podlets_tgproxy_NativeProxy_setBufferSizeKb(
    _env: JNIEnv,
    _class: JClass,
    kb: jint,
) {
    set_buffer_size_kb_impl(kb);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_podlets_tgproxy_NativeProxy_setCfProxyCacheDir(
    mut env: JNIEnv,
    _class: JClass,
    cache_dir: JString,
) {
    let dir = jstring_to_string(&mut env, cache_dir);
    set_cf_proxy_cache_dir_impl(dir);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_podlets_tgproxy_NativeProxy_setCfProxyConfig(
    mut env: JNIEnv,
    _class: JClass,
    enabled: jboolean,
    _priority: jboolean,
    user_domain: JString,
) {
    let domain = jstring_to_string(&mut env, user_domain);
    set_cf_proxy_config_impl(enabled != 0, domain);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_podlets_tgproxy_NativeProxy_setCfWorkerDomains(
    mut env: JNIEnv,
    _class: JClass,
    domains: JString,
) {
    let raw = jstring_to_string(&mut env, domains);
    set_cf_worker_domains_impl(raw);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_podlets_tgproxy_NativeProxy_setFakeTlsDomain(
    mut env: JNIEnv,
    _class: JClass,
    domain: JString,
) {
    let d = jstring_to_string(&mut env, domain);
    set_fake_tls_domain_impl(d);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_podlets_tgproxy_NativeProxy_setDisableSecure(
    _env: JNIEnv,
    _class: JClass,
    v: jboolean,
) {
    DISABLE_SECURE.store(v != 0, Ordering::Relaxed);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_podlets_tgproxy_NativeProxy_setForceTestDc(
    _env: JNIEnv,
    _class: JClass,
    v: jboolean,
) {
    FORCE_TEST_DC.store(v != 0, Ordering::Relaxed);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_podlets_tgproxy_NativeProxy_setProxyProtocol(
    _env: JNIEnv,
    _class: JClass,
    v: jboolean,
) {
    PROXY_PROTOCOL.store(v != 0, Ordering::Relaxed);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_podlets_tgproxy_NativeProxy_getSecretWithPrefix(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let full = secret_with_prefix_string();
    str_to_jstring(&mut env, &full)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_podlets_tgproxy_NativeProxy_getStats(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let s = STATS.summary();
    str_to_jstring(&mut env, &s)
}
