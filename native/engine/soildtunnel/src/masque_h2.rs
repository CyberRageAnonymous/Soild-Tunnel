use std::net::IpAddr;
use std::net::Ipv4Addr;
use std::net::SocketAddr;
use std::time::{Duration, Instant};

use boring::pkey::PKey;
use boring::ssl::{SslConnector, SslMethod, SslVersion};
use boring::x509::X509;
use bytes::Bytes;
use http::Method;
use tokio::net::TcpStream;
use tokio::sync::{mpsc, oneshot};

use crate::consts;
use crate::error::{SoildTunnelError, Result};
use crate::fragment::{FragmentConfig, FragmentingStream};
use crate::masque::{self, Capsule, CapsuleParser};
use crate::quic::{AssignedAddr, Control, Internals};
use crate::tls;

const H2_ALPN: &[u8] = b"\x02h2";
const CHROME_GROUPS: &str = "P-256:X25519:P-384";

struct AbortOnDrop(tokio::task::JoinHandle<()>);

impl Drop for AbortOnDrop {
    fn drop(&mut self) {
        self.0.abort();
    }
}

pub struct H2TunnelConfig {
    pub peer: SocketAddr,
    pub sni: String,
    pub authority: String,
    pub path: String,
    pub cert_pem: Vec<u8>,
    pub key_pem: Vec<u8>,
    pub local_ipv4: Ipv4Addr,
    pub quiet: bool,
    pub pin_endpoint: bool,
    pub expected_pins: Vec<Vec<u8>>,
}

fn log_or_debug(quiet: bool, msg: String) {
    if quiet {
        log::debug!("{msg}");
    } else {
        log::info!("{msg}");
    }
}

fn data_check_enabled() -> bool {
    std::env::var("SOILDTUNNEL_MASQUE_NO_DATA_CHECK").is_err()
}

fn validation_timeout() -> Duration {
    let secs = std::env::var("SOILDTUNNEL_MASQUE_VALIDATE_SECS")
        .ok()
        .and_then(|v| v.parse::<u64>().ok())
        .filter(|&v| v > 0)
        .unwrap_or(10);
    Duration::from_secs(secs)
}

const DATA_PROBE_REQUIRED_SUCCESSES: u32 = 2;

fn h2_keepalive_interval() -> Duration {
    let secs = std::env::var("SOILDTUNNEL_MASQUE_H2_KEEPALIVE_SECS")
        .ok()
        .and_then(|v| v.parse::<u64>().ok())
        .filter(|&v| v > 0)
        .unwrap_or(15);
    Duration::from_secs(secs)
}

fn h2_keepalive_timeout() -> Duration {
    let secs = std::env::var("SOILDTUNNEL_MASQUE_H2_KEEPALIVE_TIMEOUT_SECS")
        .ok()
        .and_then(|v| v.parse::<u64>().ok())
        .filter(|&v| v > 0)
        .unwrap_or(20);
    Duration::from_secs(secs)
}

fn jittered_keepalive() -> Duration {
    let base = h2_keepalive_interval().as_secs().max(8);
    let span = base / 2;
    let low = base.saturating_sub(span).max(5);
    let high = base.saturating_add(span);
    Duration::from_secs(low + rand::random::<u64>() % (high - low + 1))
}

pub fn enabled() -> bool {
    match std::env::var("SOILDTUNNEL_MASQUE_HTTP2") {
        Ok(v) => {
            let v = v.trim().to_lowercase();
            v == "1" || v == "true" || v == "h2" || v == "yes" || v == "on"
        }
        Err(_) => false,
    }
}

pub fn h2_peer(quic_peer: SocketAddr) -> SocketAddr {
    if let Ok(v) = std::env::var("SOILDTUNNEL_MASQUE_H2_PEER") {
        if let Ok(addr) = v.trim().parse::<SocketAddr>() {
            return addr;
        }
    }
    quic_peer
}

/// How the peer's certificate is checked on one dial attempt.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Verify {
    /// SPKI pinned to the MASQUE leaf. Works whatever name goes out in SNI,
    /// because edges that serve that leaf ignore the name entirely.
    Pin,
    /// Ordinary chain plus hostname check against the name we asked for.
    /// Needed for edges that answer with a real certificate instead.
    WebPki,
}

/// Edges do not agree on what to return for a spoofed name: some keep
/// serving the pinned MASQUE leaf, others answer with a certificate for the
/// name itself. A spoofed dial therefore gets both chances, in that order —
/// the default MASQUE name only ever needs the pin.
fn verify_order(cfg: &H2TunnelConfig) -> &'static [Verify] {
    if cfg.sni == consts::CONNECT_SNI {
        &[Verify::Pin]
    } else {
        &[Verify::Pin, Verify::WebPki]
    }
}

fn build_tls(cfg: &H2TunnelConfig, verify: Verify) -> Result<boring::ssl::ConnectConfiguration> {
    let mut builder =
        SslConnector::builder(SslMethod::tls()).map_err(|e| SoildTunnelError::Tls(e.to_string()))?;

    builder
        .set_min_proto_version(Some(SslVersion::TLS1_2))
        .map_err(|e| SoildTunnelError::Tls(e.to_string()))?;
    builder
        .set_max_proto_version(Some(SslVersion::TLS1_3))
        .map_err(|e| SoildTunnelError::Tls(e.to_string()))?;

    builder.set_grease_enabled(true);

    let groups = std::env::var("SOILDTUNNEL_TLS_GROUPS").ok();
    let groups = groups
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or(CHROME_GROUPS);
    builder
        .set_curves_list(groups)
        .map_err(|e| SoildTunnelError::Tls(e.to_string()))?;

    builder
        .set_alpn_protos(H2_ALPN)
        .map_err(|e| SoildTunnelError::Tls(e.to_string()))?;

    crate::tls::apply_fingerprint(&mut builder);

    let cert = X509::from_pem(&cfg.cert_pem).map_err(|e| SoildTunnelError::Tls(e.to_string()))?;
    let key =
        PKey::private_key_from_pem(&cfg.key_pem).map_err(|e| SoildTunnelError::Tls(e.to_string()))?;
    builder
        .set_certificate(&cert)
        .map_err(|e| SoildTunnelError::Tls(e.to_string()))?;
    builder
        .set_private_key(&key)
        .map_err(|e| SoildTunnelError::Tls(e.to_string()))?;

    let pin_refs: Vec<&[u8]> = cfg.expected_pins.iter().map(|p| p.as_slice()).collect();
    match verify {
        Verify::Pin => tls::install_verification(&mut *builder, cfg.pin_endpoint, &pin_refs)?,
        Verify::WebPki => tls::install_webpki_verification(&mut *builder, &cfg.sni)?,
    }

    let connector = builder.build();
    let mut config = connector
        .configure()
        .map_err(|e| SoildTunnelError::Tls(e.to_string()))?;

    // A pin says nothing about the name in the certificate — the SNI is
    // spoofed on purpose — so hostname matching only applies to the chain.
    config.set_verify_hostname(verify == Verify::WebPki);
    config.set_use_server_name_indication(true);

    Ok(config)
}

/// One dial: TCP, then the ClientHello, split up first when the profile asks
/// for it. Returns the open TLS stream ready for the HTTP/2 handshake.
async fn connect_tls(
    cfg: &H2TunnelConfig,
    quiet: bool,
) -> Result<impl tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + Send> {
    let frag_cfg = FragmentConfig::from_env();
    if frag_cfg.enabled {
        log_or_debug(
            quiet,
            format!(
                "[h2] fragmenting client hello: size={}..{} delay={}..{}ms",
                frag_cfg.size_min, frag_cfg.size_max, frag_cfg.delay_min_ms, frag_cfg.delay_max_ms
            ),
        );
    }

    let mut last: Option<String> = None;
    for &verify in verify_order(cfg) {
        let tls_config = build_tls(cfg, verify)?;
        log_or_debug(quiet, format!("[h2] connecting tcp to {} ({verify:?})", cfg.peer));
        let tcp = dial(cfg.peer).await?;
        let _ = tcp.set_nodelay(true);
        let fragment = FragmentingStream::new(tcp, frag_cfg);
        match tokio_boring::connect(tls_config, &cfg.sni, fragment).await {
            Ok(tls) => {
                log_or_debug(
                    quiet,
                    format!(
                        "[h2] tls established ({verify:?}); alpn={}",
                        String::from_utf8_lossy(tls.ssl().selected_alpn_protocol().unwrap_or(b""))
                    ),
                );
                return Ok(tls);
            }
            Err(e) => {
                log::debug!("[h2] tls handshake as {verify:?} failed: {e}");
                last = Some(e.to_string());
            }
        }
    }

    Err(SoildTunnelError::Tls(format!(
        "h2 tls handshake: {}",
        last.unwrap_or_else(|| "no verification path tried".into())
    )))
}

fn build_connect_request(cfg: &H2TunnelConfig) -> Result<http::Request<()>> {
    let authority = format!("{}:443", cfg.authority);
    let uri = format!("https://{}", authority);
    http::Request::builder()
        .method(Method::CONNECT)
        .uri(uri)
        .header("cf-connect-proto", consts::CF_CONNECT_PROTOCOL)
        .header("pq-enabled", "false")
        .header("user-agent", "")
        .body(())
        .map_err(|e| SoildTunnelError::Masque(format!("build request: {e}")))
}

pub async fn dial(peer: std::net::SocketAddr) -> Result<TcpStream> {
    match crate::upstream::configured() {
        Some(proxy) => proxy.connect(peer).await,
        None => TcpStream::connect(peer).await.map_err(SoildTunnelError::Io),
    }
}

pub async fn verify_h2(cfg: &H2TunnelConfig, timeout: Duration) -> Result<Duration> {
    let start = Instant::now();
    let data_check = data_check_enabled();

    let attempt = async {
        let tls = connect_tls(cfg, true).await?;
        let (h2, connection) = h2::client::handshake(tls)
            .await
            .map_err(|e| SoildTunnelError::Masque(format!("h2 handshake: {e}")))?;
        let driver = tokio::spawn(async move {
            let _ = connection.await;
        });
        let mut h2 = h2
            .ready()
            .await
            .map_err(|e| SoildTunnelError::Masque(format!("h2 ready: {e}")))?;
        let req = build_connect_request(cfg)?;
        let (resp_fut, mut send_stream) = h2
            .send_request(req, false)
            .map_err(|e| SoildTunnelError::Masque(format!("send_request: {e}")))?;
        let response = resp_fut
            .await
            .map_err(|e| SoildTunnelError::Masque(format!("await response: {e}")))?;
        let status = response.status();
        if !status.is_success() {
            driver.abort();
            return Err(SoildTunnelError::Masque(format!(
                "h2 connect-ip status {}",
                status.as_u16()
            )));
        }

        if !data_check {
            driver.abort();
            return Ok(());
        }

        let mut recv_body = response.into_body();
        let mut capsules = CapsuleParser::new();
        let probe = masque::build_dns_probe_packet(cfg.local_ipv4);
        let framed = masque::encode_datagram_capsule(&probe);
        if let Err(e) = send_capsule(&mut send_stream, Bytes::from(framed)).await {
            driver.abort();
            return Err(e);
        }

        let mut probe_successes: u32 = 0;

        loop {
            match futures::future::poll_fn(|cx| recv_body.poll_data(cx)).await {
                Some(Ok(chunk)) => {
                    let _ = recv_body.flow_control().release_capacity(chunk.len());
                    capsules.push(&chunk);
                    loop {
                        match capsules.next() {
                            Ok(Some(Capsule::Datagram(_))) => {
                                probe_successes += 1;
                                if probe_successes >= DATA_PROBE_REQUIRED_SUCCESSES {
                                    driver.abort();
                                    return Ok(());
                                }
                                let framed = masque::encode_datagram_capsule(&probe);
                                if let Err(e) =
                                    send_capsule(&mut send_stream, Bytes::from(framed)).await
                                {
                                    driver.abort();
                                    return Err(e);
                                }
                            }
                            Ok(Some(_)) => continue,
                            Ok(None) => break,
                            Err(_) => break,
                        }
                    }
                }
                Some(Err(e)) => {
                    driver.abort();
                    return Err(SoildTunnelError::Masque(format!("h2 body: {e}")));
                }
                None => {
                    driver.abort();
                    return Err(SoildTunnelError::Masque("h2 stream closed before data".into()));
                }
            }
        }
    };

    match tokio::time::timeout(timeout, attempt).await {
        Ok(Ok(())) => Ok(start.elapsed()),
        Ok(Err(e)) => Err(e),
        Err(_) => Err(SoildTunnelError::Other("h2 verify timeout".into())),
    }
}

pub async fn verify_h2_shallow(cfg: &H2TunnelConfig, timeout: Duration) -> Result<Duration> {
    let start = Instant::now();

    let attempt = async {
        let _tls = connect_tls(cfg, true).await?;
        Ok::<(), SoildTunnelError>(())
    };

    match tokio::time::timeout(timeout, attempt).await {
        Ok(Ok(())) => Ok(start.elapsed()),
        Ok(Err(e)) => Err(e),
        Err(_) => Err(SoildTunnelError::Other("h2 shallow verify timed out".into())),
    }
}

pub async fn run(
    cfg: H2TunnelConfig,
    internals: Internals,
    addr_tx: Option<mpsc::Sender<AssignedAddr>>,
    ready_tx: Option<oneshot::Sender<()>>,
) -> Result<()> {
    let (mut outbound_rx, inbound_tx, mut ctrl_rx) = internals.into_parts();
    let quiet = cfg.quiet;
    let data_check = data_check_enabled();
    let probe_packet = masque::build_dns_probe_packet(cfg.local_ipv4);
    let mut ready_tx = ready_tx;
    let mut ready_fired = false;
    let mut validate_successes: u32 = 0;

    let tls = connect_tls(&cfg, quiet).await?;

    let (h2, mut connection) = h2::client::handshake(tls)
        .await
        .map_err(|e| SoildTunnelError::Masque(format!("h2 handshake: {e}")))?;

    let mut ping_pong = connection.ping_pong().ok_or_else(|| {
        SoildTunnelError::Masque("h2 connection does not support ping".into())
    })?;

    let driver_handle = tokio::spawn(async move {
        if let Err(e) = connection.await {
            log::debug!("[h2] connection driver ended: {e}");
        }
    });
    let _driver_guard = AbortOnDrop(driver_handle);

    let mut h2 = h2
        .ready()
        .await
        .map_err(|e| SoildTunnelError::Masque(format!("h2 ready: {e}")))?;

    let req = build_connect_request(&cfg)?;

    let (resp_fut, mut send_stream) = h2
        .send_request(req, false)
        .map_err(|e| SoildTunnelError::Masque(format!("send_request: {e}")))?;
    log_or_debug(quiet, format!("[h2] connect-ip request sent to {}", cfg.authority));

    let response = resp_fut
        .await
        .map_err(|e| SoildTunnelError::Masque(format!("await response: {e}")))?;
    let status = response.status();
    log_or_debug(quiet, format!("[h2] connect-ip status: {}", status.as_u16()));
    if !status.is_success() {
        return Err(SoildTunnelError::Masque(format!(
            "h2 connect-ip status {}",
            status.as_u16()
        )));
    }

    let mut recv_body = response.into_body();
    let mut capsules = CapsuleParser::new();

    let mut validate_deadline: Option<Instant> = None;
    if data_check {
        let framed = masque::encode_datagram_capsule(&probe_packet);
        if let Err(e) = send_capsule(&mut send_stream, Bytes::from(framed)).await {
            log::debug!("[h2] initial data-plane probe: {e}");
        }
        validate_deadline = Some(Instant::now() + validation_timeout());
        log_or_debug(quiet, "[h2] validating data-plane (end-to-end probe) before exposing socks5".to_string());
    } else if !ready_fired {
        ready_fired = true;
        if let Some(tx) = ready_tx.take() {
            let _ = tx.send(());
        }
    }

    let mut probe_interval = tokio::time::interval(Duration::from_millis(700));
    probe_interval.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);

    let keepalive_period = h2_keepalive_interval();
    let mut keepalive_interval = tokio::time::interval(keepalive_period);
    keepalive_interval.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
    let mut awaiting_pong = false;
    let mut pong_deadline: Option<Instant> = None;
    let keepalive_timeout = h2_keepalive_timeout();

    loop {
        if data_check && !ready_fired {
            if let Some(dl) = validate_deadline {
                if Instant::now() >= dl {
                    log::warn!(
                        "[h2] data-plane validation timed out; edge accepts control but drops traffic"
                    );
                    let _ = send_stream.send_data(Bytes::new(), true);
                    return Err(SoildTunnelError::Masque(
                        "h2 data-plane validation timeout (handshake ok, no traffic)".into(),
                    ));
                }
            }
        }

        if let Some(dl) = pong_deadline {
            if Instant::now() >= dl {
                log::warn!(
                    "[h2] no PING response from edge within {:?}; connection is stalled",
                    keepalive_timeout
                );
                let _ = send_stream.send_data(Bytes::new(), true);
                return Err(SoildTunnelError::Masque("h2 keepalive timeout".into()));
            }
        }

        tokio::select! {
            biased;

            _ = keepalive_interval.tick(), if ready_fired && !awaiting_pong => {
                match ping_pong.send_ping(h2::Ping::opaque()) {
                    Ok(()) => {
                        awaiting_pong = true;
                        pong_deadline = Some(Instant::now() + keepalive_timeout);
                        keepalive_interval = tokio::time::interval(jittered_keepalive());
                        keepalive_interval.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
                        log::debug!("[h2] keepalive ping sent");
                    }
                    Err(e) => log::debug!("[h2] keepalive ping send failed: {e}"),
                }
            }

            pong = std::future::poll_fn(|cx| ping_pong.poll_pong(cx)), if awaiting_pong => {
                match pong {
                    Ok(_) => {
                        awaiting_pong = false;
                        pong_deadline = None;
                        log::debug!("[h2] keepalive pong received");
                    }
                    Err(e) => {
                        log::warn!("[h2] keepalive ping failed: {e}");
                        let _ = send_stream.send_data(Bytes::new(), true);
                        return Err(SoildTunnelError::Masque(format!("h2 keepalive: {e}")));
                    }
                }
            }

            _ = probe_interval.tick(), if data_check && !ready_fired => {
                let framed = masque::encode_datagram_capsule(&probe_packet);
                if let Err(e) = send_capsule(&mut send_stream, Bytes::from(framed)).await {
                    log::trace!("[h2] data-plane probe resend: {e}");
                }
            }

            ctrl = ctrl_rx.recv() => {
                match ctrl {
                    Some(Control::Close) | None => {
                        let _ = send_stream.send_data(Bytes::new(), true);
                        log_or_debug(quiet, "[h2] closing tunnel".to_string());
                        return Ok(());
                    }
                    Some(Control::Migrate) => {}
                }
            }

            pkt = outbound_rx.recv() => {
                match pkt {
                    Some(ip_packet) => {
                        let framed = masque::encode_datagram_capsule(&ip_packet);
                        if let Err(e) = send_capsule(&mut send_stream, Bytes::from(framed)).await {
                            log::debug!("[h2] send: {e}");
                            return Err(e);
                        }
                    }
                    None => {
                        let _ = send_stream.send_data(Bytes::new(), true);
                        return Ok(());
                    }
                }
            }

            data = futures::future::poll_fn(|cx| recv_body.poll_data(cx)) => {
                match data {
                    Some(Ok(chunk)) => {
                        let _ = recv_body.flow_control().release_capacity(chunk.len());
                        capsules.push(&chunk);
                        let got_data = drain_capsules(&mut capsules, &inbound_tx, &addr_tx);
                        if got_data && !ready_fired {
                            validate_successes += 1;
                            log::debug!(
                                "[h2] data-plane round-trip {}/{} confirmed",
                                validate_successes, DATA_PROBE_REQUIRED_SUCCESSES
                            );
                            if validate_successes >= DATA_PROBE_REQUIRED_SUCCESSES {
                                ready_fired = true;
                                validate_deadline = None;
                                if let Some(tx) = ready_tx.take() {
                                    let _ = tx.send(());
                                }
                                log_or_debug(quiet, "[h2] tunnel validated (end-to-end data confirmed); exposing socks5".to_string());
                            } else {
                                let framed = masque::encode_datagram_capsule(&probe_packet);
                                if let Err(e) =
                                    send_capsule(&mut send_stream, Bytes::from(framed)).await
                                {
                                    log::trace!("[h2] follow-up data-plane probe: {e}");
                                }
                            }
                        }
                    }
                    Some(Err(e)) => {
                        log::warn!("[h2] recv body error: {e}");
                        return Err(SoildTunnelError::Masque(format!("h2 body: {e}")));
                    }
                    None => {
                        log_or_debug(quiet, "[h2] server closed stream".to_string());
                        return Ok(());
                    }
                }
            }
        }
    }
}

async fn send_capsule(send: &mut h2::SendStream<Bytes>, data: Bytes) -> Result<()> {
    let len = data.len();
    if len == 0 {
        return Ok(());
    }

    send.reserve_capacity(len);
    while send.capacity() < len {
        match futures::future::poll_fn(|cx| send.poll_capacity(cx)).await {
            Some(Ok(_)) => {}
            Some(Err(e)) => return Err(SoildTunnelError::Masque(format!("h2 capacity: {e}"))),
            None => return Err(SoildTunnelError::Masque("h2 stream closed".into())),
        }
    }

    send.send_data(data, false)
        .map_err(|e| SoildTunnelError::Masque(format!("h2 send_data: {e}")))?;
    Ok(())
}

fn drain_capsules(
    capsules: &mut CapsuleParser,
    inbound_tx: &mpsc::Sender<Vec<u8>>,
    addr_tx: &Option<mpsc::Sender<AssignedAddr>>,
) -> bool {
    let mut delivered = false;
    loop {
        match capsules.next() {
            Ok(Some(Capsule::Datagram(payload))) => {
                let pkt = match masque::strip_datagram_context(&payload) {
                    Some(inner) => inner,
                    None => {
                        log::trace!("[h2] discarding a datagram that is not an ip packet");
                        continue;
                    }
                };
                delivered = true;
                match inbound_tx.try_send(pkt) {
                    Ok(()) => {}
                    Err(mpsc::error::TrySendError::Full(_)) => {
                        log::trace!("[h2] inbound queue full, dropping datagram");
                    }
                    Err(mpsc::error::TrySendError::Closed(_)) => return delivered,
                }
            }
            Ok(Some(Capsule::AddressAssign(addrs))) => {
                for a in addrs {
                    if let Some(ip) = bytes_to_ip(a.ip_version, &a.address) {
                        log::info!("[h2] edge assigned {}/{}", ip, a.prefix_len);
                        if let Some(tx) = addr_tx {
                            let _ = tx.try_send(AssignedAddr {
                                ip,
                                prefix: a.prefix_len,
                            });
                        }
                    }
                }
            }
            Ok(Some(Capsule::RouteAdvertisement(routes))) => {
                log::info!("[h2] received {} route advertisements", routes.len());
            }
            Ok(Some(_)) => {}
            Ok(None) => break,
            Err(e) => {
                log::trace!("[h2] capsule parse: {e}");
                break;
            }
        }
    }
    delivered
}

fn bytes_to_ip(version: u8, bytes: &[u8]) -> Option<IpAddr> {
    match version {
        4 if bytes.len() == 4 => Some(IpAddr::V4([bytes[0], bytes[1], bytes[2], bytes[3]].into())),
        6 if bytes.len() == 16 => {
            let mut b = [0u8; 16];
            b.copy_from_slice(bytes);
            Some(IpAddr::V6(b.into()))
        }
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn config_with(sni: &str) -> H2TunnelConfig {
        H2TunnelConfig {
            peer: "162.159.198.2:443".parse().unwrap(),
            sni: sni.to_string(),
            authority: format!("{}:443", consts::CONNECT_SNI),
            path: "/".to_string(),
            cert_pem: Vec::new(),
            key_pem: Vec::new(),
            local_ipv4: Ipv4Addr::new(172, 16, 0, 2),
            quiet: true,
            pin_endpoint: true,
            expected_pins: Vec::new(),
        }
    }

    #[test]
    fn the_real_masque_name_only_ever_needs_the_pin() {
        let cfg = config_with(consts::CONNECT_SNI);
        assert_eq!(verify_order(&cfg), &[Verify::Pin] as &[Verify]);
    }

    #[test]
    fn a_spoofed_name_also_gets_the_real_certificate_path() {
        let cfg = config_with("www.cloudflare.com");
        assert_eq!(
            verify_order(&cfg),
            &[Verify::Pin, Verify::WebPki] as &[Verify]
        );
    }
}
