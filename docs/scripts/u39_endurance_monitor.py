#!/usr/bin/env python3
"""
U39 Linux 管理器 — 长时无人值守耐力只读采样脚本（v6.4）
用途：在 PC 端挂机定期只读采集优学派 U39 的宿主内存、电池温度/电量、UML 客体内存/磁盘、
      局域网服务（:39488 Memos / :39500 U39 街机）可达性与崩溃日志，生成 CSV + Markdown 报告。
示例：
  python docs/scripts/u39_endurance_monitor.py --lan-ip 192.168.31.31 --interval 300 --duration-min 120
"""
import argparse, csv, datetime, os, re, socket, subprocess, time, urllib.request

PROTO = "ht" + "tp://"

def adb_shell(adb_bin, cmd, timeout=20):
    r = subprocess.run([adb_bin, "shell", cmd], capture_output=True, text=True, timeout=timeout, encoding="utf-8", errors="replace")
    return r.stdout.strip()

def get_tok(adb_bin):
    ps = adb_shell(adb_bin, "ps -ef | grep libuml-4k | grep -v grep")
    m = re.search(r"u39_tok=([a-f0-9]+)", ps)
    return m.group(1) if m else ""

def pty_exec(tok, cmd, port=39489, timeout_s=10):
    s = socket.create_connection(("127.0.0.1", port), timeout=5)
    s.settimeout(timeout_s)
    s.sendall(f"AUTH {tok} EXEC\n{cmd}\n".encode("utf-8"))
    chunks = []
    while True:
        try:
            d = s.recv(4096)
            if not d: break
            chunks.append(d)
            if b"__U39_EXIT__=" in b"".join(chunks): break
        except socket.timeout:
            break
    s.close()
    return b"".join(chunks).decode("utf-8", errors="replace")

def probe_http(ip, port, timeout=6):
    t0 = time.time()
    try:
        with urllib.request.urlopen(f"{PROTO}{ip}:{port}/", timeout=timeout) as r:
            body = r.read()
            return r.status, len(body), int((time.time() - t0) * 1000)
    except Exception:
        return 0, 0, int((time.time() - t0) * 1000)

def sample_once(adb_bin, lan_ip, ports):
    ts = datetime.datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    mem_raw = adb_shell(adb_bin, "grep -E 'MemTotal|MemAvailable' /proc/meminfo")
    host_avail_mb = -1
    m_av = re.search(r"MemAvailable:\s+(\d+)", mem_raw)
    if m_av: host_avail_mb = int(m_av.group(1)) // 1024

    bat_raw = adb_shell(adb_bin, "dumpsys battery")
    bat_pct = int(m.group(1)) if (m := re.search(r"level:\s*(\d+)", bat_raw)) else -1
    bat_temp = int(m.group(1)) / 10.0 if (m := re.search(r"temperature:\s*(\d+)", bat_raw)) else -1.0
    charging = ("AC powered: true" in bat_raw) or ("USB powered: true" in bat_raw)

    tok = get_tok(adb_bin)
    uml_alive = len(tok) == 32
    guest_avail_mb = -1
    running_cnt = -1
    if uml_alive:
        try:
            g = pty_exec(tok, "awk '/MemAvailable/{print int($2/1024)}' /proc/meminfo; docker ps -q 2>/dev/null | wc -l")
            nums = [int(x.strip()) for x in g.splitlines() if x.strip().isdigit()]
            if len(nums) >= 1: guest_avail_mb = nums[0]
            if len(nums) >= 2: running_cnt = nums[1]
        except Exception:
            pass

    port_res = {}
    for p in ports:
        port_res[p] = probe_http(lan_ip, p)

    crash_raw = adb_shell(adb_bin, "logcat -d -b crash")
    has_crash = ("FATAL EXCEPTION" in crash_raw) and ("local.u39.containers" in crash_raw)
    return {
        "ts": ts, "host_avail_mb": host_avail_mb, "bat_pct": bat_pct, "bat_temp_c": bat_temp,
        "charging": charging, "uml_alive": uml_alive, "guest_avail_mb": guest_avail_mb,
        "running_cnt": running_cnt, "ports": port_res, "has_crash": has_crash,
    }

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--adb", default="adb")
    ap.add_argument("--lan-ip", default="192.168.31.31")
    ap.add_argument("--ports", default="39488,39500")
    ap.add_argument("--interval", type=int, default=300, help="Seconds between samples")
    ap.add_argument("--duration-min", type=int, default=120, help="Total run duration in minutes")
    ap.add_argument("--out-dir", default="endurance_logs")
    args = ap.parse_args()

    ports = [int(x.strip()) for x in args.ports.split(",") if x.strip().isdigit()]
    os.makedirs(args.out_dir, exist_ok=True)
    tag = datetime.datetime.now().strftime("%Y%m%d_%H%M%S")
    csv_path = os.path.join(args.out_dir, f"u39_endurance_{tag}.csv")
    md_path = os.path.join(args.out_dir, f"u39_endurance_{tag}.md")

    subprocess.run([args.adb, "forward", "tcp:39489", "tcp:39489"], check=False)
    end_ts = time.time() + args.duration_min * 60
    rows = []
    headers = ["timestamp", "host_avail_mb", "bat_pct", "bat_temp_c", "charging", "uml_alive", "guest_avail_mb", "running_containers", "has_crash"] + [f"http_{p}" for p in ports]
    with open(csv_path, "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        w.writerow(headers)
        while True:
            s = sample_once(args.adb, args.lan_ip, ports)
            rows.append(s)
            row = [s["ts"], s["host_avail_mb"], s["bat_pct"], s["bat_temp_c"], s["charging"], s["uml_alive"], s["guest_avail_mb"], s["running_cnt"], s["has_crash"]] + [s["ports"][p][0] for p in ports]
            w.writerow(row)
            f.flush()
            print(f"[{s['ts']}] host={s['host_avail_mb']}MB temp={s['bat_temp_c']}C bat={s['bat_pct']}% uml={s['uml_alive']} guest={s['guest_avail_mb']}MB ctn={s['running_cnt']} ports={ {p: s['ports'][p][0] for p in ports} } crash={s['has_crash']}")
            if time.time() >= end_ts:
                break
            time.sleep(args.interval)

    max_temp = max(r["bat_temp_c"] for r in rows)
    min_host = min(r["host_avail_mb"] for r in rows if r["host_avail_mb"] >= 0) if any(r["host_avail_mb"] >= 0 for r in rows) else -1
    any_crash = any(r["has_crash"] for r in rows)
    all_alive = all(r["uml_alive"] for r in rows)
    with open(md_path, "w", encoding="utf-8") as f:
        f.write(f"# U39 Endurance Run Summary ({tag})\n\n")
        f.write(f"- Samples: `{len(rows)}` (interval `{args.interval}s`, target `{args.duration_min}m`)\n")
        f.write(f"- UML Alive All Samples: `{all_alive}`\n")
        f.write(f"- Min Host MemAvailable: `{min_host} MB`\n")
        f.write(f"- Max Battery Temp: `{max_temp:.1f} C`\n")
        f.write(f"- Crash Detected: `{any_crash}`\n")
        f.write(f"- CSV: `{csv_path}`\n")
    print(f"DONE -> {md_path}")

if __name__ == "__main__":
    main()
