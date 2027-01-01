//! Bridgebox v0.1: a local chat between your laptop and phone. Std only.
#![cfg_attr(windows, windows_subsystem = "windows")]
use std::collections::hash_map::RandomState;
use std::collections::HashSet;
use std::fs::{self, File, OpenOptions};
use std::hash::{BuildHasher, Hasher};
use std::io::{self, BufRead, BufReader, Read, Seek, SeekFrom, Write};
use std::net::{TcpListener, TcpStream, UdpSocket};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

const PAGE: &str = include_str!("page.html");
const MAX_TEXT: u64 = 64 * 1024;

#[derive(Clone)]
struct Msg {
    file: bool,
    from: String,
    body: String, // text, or stored file name
    time: u64,
}

struct App {
    token: String,
    dir: PathBuf,
    msgs: Mutex<Vec<Msg>>,
    seq: AtomicU64,
    /// Pairing requests: id -> (device name, accepted).
    pairs: Mutex<std::collections::HashMap<String, (String, bool)>>,
}

/// Last request from the laptop window; 0 until one has opened.
static SEEN: AtomicU64 = AtomicU64::new(0);

fn now() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_secs())
}

impl App {
    fn add(&self, file: bool, from: &str, body: &str) -> io::Result<()> {
        let m = Msg { file, from: from.into(), body: body.into(), time: now() };
        let mut list = self.msgs.lock().unwrap();
        let mut log = OpenOptions::new().create(true).append(true).open(self.dir.join(".history"))?;
        writeln!(log, "{}\t{}\t{}\t{}", u8::from(m.file), m.time, m.from, escape(&m.body))?;
        list.push(m);
        Ok(())
    }

    /// A name that is safe to create and not already taken.
    fn free_name(&self, wanted: &str) -> String {
        let base = wanted.rsplit(['/', '\\']).next().unwrap_or("");
        let clean: String = base
            .chars()
            .map(|c| if c.is_alphanumeric() || " ._-()".contains(c) { c } else { '_' })
            .take(100)
            .collect();
        let clean = clean.trim_start_matches('.').trim();
        let clean = if clean.is_empty() { "file" } else { clean };
        let n = self.seq.fetch_add(1, Ordering::SeqCst);
        format!("{}-{n}-{clean}", now())
    }

    fn json(&self) -> String {
        let list = self.msgs.lock().unwrap();
        let items: Vec<String> = list
            .iter()
            .map(|m| {
                let size = if m.file { fs::metadata(self.dir.join(&m.body)).map_or(0, |d| d.len()) } else { 0 };
                format!(
                    r#"{{"file":{},"from":{},"body":{},"time":{},"size":{size}}}"#,
                    m.file, quote(&m.from), quote(&m.body), m.time
                )
            })
            .collect();
        format!("[{}]", items.join(","))
    }
}

fn escape(s: &str) -> String {
    s.replace('\\', "\\\\").replace('\n', "\\n").replace('\r', "\\r").replace('\t', "\\t")
}

fn unescape(s: &str) -> String {
    let mut out = String::new();
    let mut chars = s.chars();
    while let Some(c) = chars.next() {
        if c != '\\' {
            out.push(c);
            continue;
        }
        match chars.next() {
            Some('n') => out.push('\n'),
            Some('r') => out.push('\r'),
            Some('t') => out.push('\t'),
            Some(other) => out.push(other),
            None => {}
        }
    }
    out
}

fn quote(s: &str) -> String {
    let mut out = String::from("\"");
    for c in s.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            c if (c as u32) < 32 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

fn url_decode(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = Vec::new();
    let mut i = 0;
    while i < b.len() {
        if b[i] == b'%' && i + 2 < b.len() {
            let hex = std::str::from_utf8(&b[i + 1..i + 3]).ok();
            if let Some(v) = hex.and_then(|h| u8::from_str_radix(h, 16).ok()) {
                out.push(v);
                i += 3;
                continue;
            }
        }
        out.push(b[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn param(query: &str, key: &str) -> Option<String> {
    query.split('&').filter_map(|p| p.split_once('=')).find(|(k, _)| *k == key).map(|(_, v)| url_decode(v))
}

fn reply(s: &mut TcpStream, status: &str, kind: &str, body: &[u8]) -> io::Result<()> {
    write!(
        s,
        "HTTP/1.1 {status}\r\nContent-Type: {kind}\r\nContent-Length: {}\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n",
        body.len()
    )?;
    s.write_all(body)
}

/// Sends a file. Supports "Range: bytes=N-" so a broken download can continue.
fn send_file(s: &mut TcpStream, path: &Path, name: &str, start: u64) -> io::Result<()> {
    let mut f = File::open(path)?;
    let len = f.metadata()?.len();
    if start > 0 && start >= len {
        return reply(s, "416 Range Not Satisfiable", "text/plain", b"bad range");
    }
    f.seek(SeekFrom::Start(start))?;
    let kind = if name.to_lowercase().ends_with(".apk") {
        "application/vnd.android.package-archive"
    } else {
        "application/octet-stream"
    };
    // Drop the "time-number-" prefix that keeps stored names unique.
    let shown = name.splitn(3, '-').nth(2).unwrap_or(name);
    let status = if start > 0 { "206 Partial Content" } else { "200 OK" };
    write!(
        s,
        "HTTP/1.1 {status}\r\nContent-Type: {kind}\r\nContent-Length: {}\r\nAccept-Ranges: bytes\r\nETag: \"{len}-{}\"\r\nContent-Disposition: attachment; filename=\"{shown}\"\r\nConnection: close\r\n",
        len - start,
        name.len()
    )?;
    if start > 0 {
        write!(s, "Content-Range: bytes {start}-{}/{len}\r\n", len - 1)?;
    }
    s.write_all(b"\r\n")?;
    io::copy(&mut f, s)?;
    Ok(())
}

fn handle(app: &App, mut s: TcpStream) -> io::Result<()> {
    s.set_read_timeout(Some(Duration::from_secs(30)))?;
    s.set_write_timeout(Some(Duration::from_secs(30)))?;
    let mut r = BufReader::new(s.try_clone()?);

    // Request line and headers, capped at 16 KB.
    let mut head = (&mut r).take(16 * 1024);
    let mut first = String::new();
    head.read_line(&mut first)?;
    let (mut len, mut start) = (None::<u64>, 0u64);
    loop {
        let mut line = String::new();
        if head.read_line(&mut line)? == 0 {
            return Ok(());
        }
        if line == "\r\n" {
            break;
        }
        if let Some((k, v)) = line.split_once(':') {
            let v = v.trim();
            if k.eq_ignore_ascii_case("content-length") {
                len = v.parse().ok();
            } else if k.eq_ignore_ascii_case("range") {
                start = v.strip_prefix("bytes=").and_then(|x| x.strip_suffix('-')).and_then(|x| x.parse().ok()).unwrap_or(0);
            }
        }
    }

    let mut parts = first.split_whitespace();
    let method = parts.next().unwrap_or("");
    let (path, query) = parts.next().unwrap_or("").split_once('?').unwrap_or(("", ""));
    // A new phone asks to pair. It gets the key only after Accept on the laptop.
    if (method, path) == ("GET", "/pair") {
        let id = param(query, "id").unwrap_or_default();
        let name: String = param(query, "name").unwrap_or_default().chars().take(40).collect();
        if id.len() < 32 {
            return reply(&mut s, "400 Bad Request", "text/plain", b"bad id");
        }
        let mut pairs = app.pairs.lock().unwrap();
        return match pairs.get(&id) {
            Some((_, true)) => {
                pairs.remove(&id);
                reply(&mut s, "200 OK", "text/plain", app.token.as_bytes())
            }
            found => {
                if found.is_none() && pairs.len() < 10 {
                    pairs.insert(id, (name, false));
                }
                reply(&mut s, "202 Accepted", "text/plain", b"waiting")
            }
        };
    }
    let local = s.peer_addr()?.ip().is_loopback();
    if local && param(query, "from").as_deref() == Some("laptop") {
        SEEN.store(now(), Ordering::Relaxed);
    }
    if param(query, "k").as_deref() != Some(app.token.as_str()) {
        return reply(&mut s, "403 Forbidden", "text/plain", b"Open the link shown on the laptop.");
    }
    let from = if param(query, "from").as_deref() == Some("laptop") { "laptop" } else { "phone" };

    match (method, path) {
        ("GET", "/pending") if local => {
            let pairs = app.pairs.lock().unwrap();
            let list: Vec<String> = pairs.iter().filter(|(_, p)| !p.1).map(|(id, p)| format!("[{},{}]", quote(id), quote(&p.0))).collect();
            reply(&mut s, "200 OK", "application/json", format!("[{}]", list.join(",")).as_bytes())
        }
        ("POST", "/accept") if local => {
            if let Some(p) = app.pairs.lock().unwrap().get_mut(&param(query, "id").unwrap_or_default()) {
                p.1 = true;
            }
            reply(&mut s, "200 OK", "text/plain", b"ok")
        }
        ("GET", "/link") if local => {
            let ip = lan_ip().unwrap_or_else(|| "LAPTOP-IP".into());
            let link = format!("http://{ip}:{}/?k={}", s.local_addr()?.port(), app.token);
            reply(&mut s, "200 OK", "text/plain", link.as_bytes())
        }
        ("POST", "/quit") if local => std::process::exit(0),
        ("GET", "/") => reply(&mut s, "200 OK", "text/html; charset=utf-8", PAGE.as_bytes()),
        ("GET", "/messages") => reply(&mut s, "200 OK", "application/json", app.json().as_bytes()),
        ("GET", "/file") => {
            let name = param(query, "name").unwrap_or_default();
            // Only files that are in the chat can be downloaded.
            let known = app.msgs.lock().unwrap().iter().any(|m| m.file && m.body == name);
            if known {
                send_file(&mut s, &app.dir.join(&name), &name, start)
            } else {
                reply(&mut s, "404 Not Found", "text/plain", b"not found")
            }
        }
        ("POST", "/delete") => {
            let name = param(query, "name").unwrap_or_default();
            let time: u64 = param(query, "time").and_then(|t| t.parse().ok()).unwrap_or(0);
            let mut list = app.msgs.lock().unwrap();
            list.retain(|m| !(m.time == time && m.body == name));
            let text: String = list.iter().map(|m| format!("{}\t{}\t{}\t{}\n", u8::from(m.file), m.time, m.from, escape(&m.body))).collect();
            fs::write(app.dir.join(".history"), text)?;
            reply(&mut s, "200 OK", "text/plain", b"ok")
        }
        ("POST", "/text") => match len {
            Some(n) if n > 0 && n <= MAX_TEXT => {
                let mut body = vec![0; n as usize];
                r.read_exact(&mut body)?;
                app.add(false, from, &String::from_utf8_lossy(&body))?;
                reply(&mut s, "200 OK", "text/plain", b"ok")
            }
            _ => reply(&mut s, "413 Payload Too Large", "text/plain", b"text too long"),
        },
        ("POST", "/upload") => {
            let Some(n) = len else {
                return reply(&mut s, "411 Length Required", "text/plain", b"length needed");
            };
            let name = app.free_name(&param(query, "name").unwrap_or_default());
            let part = app.dir.join(format!(".{name}.part"));
            let copied = File::create(&part).and_then(|mut f| io::copy(&mut (&mut r).take(n), &mut f));
            if !matches!(copied, Ok(c) if c == n) {
                let _ = fs::remove_file(&part);
                return reply(&mut s, "400 Bad Request", "text/plain", b"upload incomplete");
            }
            fs::rename(&part, app.dir.join(&name))?;
            app.add(true, from, &name)?;
            reply(&mut s, "200 OK", "text/plain", b"ok")
        }
        _ => reply(&mut s, "404 Not Found", "text/plain", b"not found"),
    }
}

/// Every 2 s, adds any new, fully written APK in `folder` to the chat.
fn watch(app: Arc<App>, folder: PathBuf) {
    let mut sent = HashSet::new();
    let mut last = HashSet::new();
    let mut first_scan = true;
    loop {
        let mut seen = HashSet::new();
        for e in fs::read_dir(&folder).into_iter().flatten().flatten() {
            let p = e.path();
            if p.extension().map_or(true, |x| !x.eq_ignore_ascii_case("apk")) {
                continue;
            }
            let Ok(meta) = e.metadata() else { continue };
            let key = (p, meta.len(), meta.modified().ok());
            // Builds that were already there at startup are not sent.
            if first_scan {
                sent.insert(key.clone());
            }
            // Unchanged since the last scan means the build has finished writing.
            if meta.len() > 0 && last.contains(&key) && !sent.contains(&key) {
                let name = app.free_name(&key.0.file_name().unwrap_or_default().to_string_lossy());
                let ok = fs::copy(&key.0, app.dir.join(&name)).and_then(|_| app.add(true, "laptop", &name));
                match ok {
                    Ok(()) => {
                        println!("New build added: {}", key.0.display());
                        sent.insert(key.clone());
                    }
                    Err(err) => eprintln!("Could not add build: {err}"),
                }
            }
            seen.insert(key);
        }
        last = seen;
        first_scan = false;
        thread::sleep(Duration::from_secs(2));
    }
}

fn load_history(dir: &Path) -> Vec<Msg> {
    let text = fs::read_to_string(dir.join(".history")).unwrap_or_default();
    text.lines()
        .filter_map(|line| {
            let mut p = line.splitn(4, '\t');
            let (file, time, from, body) = (p.next()?, p.next()?, p.next()?, p.next()?);
            Some(Msg { file: file == "1", time: time.parse().ok()?, from: from.into(), body: unescape(body) })
        })
        .collect()
}

/// Random key, seeded by the operating system, saved so the phone link keeps working.
fn load_token(dir: &Path) -> io::Result<String> {
    let path = dir.join(".token");
    if let Ok(t) = fs::read_to_string(&path) {
        if t.len() == 32 && t.chars().all(|c| c.is_ascii_hexdigit()) {
            return Ok(t);
        }
    }
    let part = || {
        let mut h = RandomState::new().build_hasher();
        h.write_u64(now());
        h.finish()
    };
    let token = format!("{:016x}{:016x}", part(), part());
    fs::write(path, &token)?;
    Ok(token)
}

fn lan_ip() -> Option<String> {
    // Connecting a UDP socket sends nothing; it only picks the network address.
    let s = UdpSocket::bind("0.0.0.0:0").ok()?;
    s.connect("192.168.1.1:80").ok()?;
    Some(s.local_addr().ok()?.ip().to_string())
}

/// Tells phones on this network that the laptop is here. Carries no key.
fn announce(port: u16) {
    let name = std::env::var("COMPUTERNAME").or_else(|_| std::env::var("HOSTNAME")).unwrap_or_else(|_| "Laptop".into());
    let msg = format!("BRIDGEBOX1|{port}|{name}");
    loop {
        let ip = lan_ip().unwrap_or_else(|| "0.0.0.0".into());
        if let Ok(u) = UdpSocket::bind((ip.as_str(), 0)) {
            let _ = u.set_broadcast(true);
            let _ = u.send_to(msg.as_bytes(), "255.255.255.255:53318");
        }
        thread::sleep(Duration::from_secs(2));
    }
}

/// Opens the chat as its own window (Edge app mode on Windows).
fn open_window(url: &str) {
    use std::process::Command;
    if cfg!(windows) {
        for var in ["ProgramFiles(x86)", "ProgramFiles"] {
            let Some(root) = std::env::var_os(var) else { continue };
            let edge = PathBuf::from(root).join(r"Microsoft\Edge\Application\msedge.exe");
            if Command::new(edge).arg(format!("--app={url}")).spawn().is_ok() {
                return;
            }
        }
        // No Edge: use the default browser.
        let _ = Command::new("rundll32").args(["url.dll,FileProtocolHandler", url]).spawn();
    } else {
        let _ = Command::new("xdg-open").arg(url).spawn();
    }
}

fn main() -> io::Result<()> {
    let mut args = std::env::args().skip(1);
    let (mut folder, mut port) = (None, 53318u16);
    while let Some(a) = args.next() {
        match a.as_str() {
            "--watch" => folder = args.next().map(PathBuf::from),
            "--port" => port = args.next().and_then(|p| p.parse().ok()).unwrap_or(port),
            _ => {
                println!("usage: bridgebox [--watch APK_FOLDER] [--port 53318]");
                return Ok(());
            }
        }
    }

    // One fixed data folder, so every copy of the program uses the same key.
    let dir = std::env::var_os("LOCALAPPDATA").map_or_else(|| PathBuf::from("bridgebox-files"), |p| PathBuf::from(p).join("Bridgebox-data"));
    fs::create_dir_all(&dir)?;
    let app = Arc::new(App {
        token: load_token(&dir)?,
        msgs: Mutex::new(load_history(&dir)),
        seq: AtomicU64::new(0),
        pairs: Default::default(),
        dir,
    });
    let url = |t: &str| format!("http://127.0.0.1:{port}/?k={t}&from=laptop");
    let Ok(listener) = TcpListener::bind(("0.0.0.0", port)) else {
        open_window(&url(&app.token)); // already running
        return Ok(());
    };
    open_window(&url(&app.token));
    thread::spawn(move || announce(port));
    // Closing the window ends the program. Browsers slow hidden timers to one a minute, hence 150 s.
    thread::spawn(|| loop {
        thread::sleep(Duration::from_secs(10));
        let seen = SEEN.load(Ordering::Relaxed);
        if seen > 0 && now().saturating_sub(seen) > 150 {
            std::process::exit(0);
        }
    });

    if let Some(f) = folder {
        println!("Watching {} for new APKs", f.display());
        let a = app.clone();
        thread::spawn(move || watch(a, f));
    }

    for stream in listener.incoming().flatten() {
        let app = app.clone();
        thread::spawn(move || {
            let _ = handle(&app, stream);
        });
    }
    Ok(())
}
