#!/usr/bin/env python3
"""
City Pulse - 样本抓取脚本（一次性工具，仅用标准库）

用法（在项目根目录）：
    python3 tools/fetch_samples.py            # 全部
    python3 tools/fetch_samples.py live       # 只抓当前文件
    python3 tools/fetch_samples.py archive    # 只抓历史存档样本
    python3 tools/fetch_samples.py flight     # 只探测航班 API
    python3 tools/fetch_samples.py diag       # 诊断各站点的 TLS 证书链

TLS 选项（可与上面任意组合）：
    --ca-file PATH   额外信任的 CA 证书（PEM），例如公司根证书
    --insecure       不校验证书（仅限本脚本抓公开样本时临时使用）
    也可以用环境变量 SSL_CERT_FILE 指定整个 CA bundle

输出：
    samples/<dataset>/live/...       当前版本文件
    samples/<dataset>/archive/...    存档版本列表 + 日包
    samples/11_flight/...            航班 API 各日期的响应
    samples/manifest.json            每个文件的 URL、状态码、HTTP 头、大小、sha256
"""
import datetime as dt
import hashlib
import io
import json
import os
import pathlib
import socket
import ssl
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent / "samples"
UA = {"User-Agent": "Mozilla/5.0 (CityPulse sample fetcher; personal learning project)"}
TODAY = dt.date.today()
YESTERDAY = TODAY - dt.timedelta(days=1)
ARCHIVE_API = "https://app.data.gov.hk/v1/historical-archive"
SLEEP = 1.0  # 每次请求间隔，别给源站压力
SSL_CTX = ssl.create_default_context()  # 在 main() 里按参数调整

# ---------------------------------------------------------------------------
# 数据集定义：(dataset 目录, 文件名, URL)
# ---------------------------------------------------------------------------
IMMD = "https://www.immd.gov.hk/opendata"
HKO = "https://data.weather.gov.hk/weatherAPI/hko_data/regional-weather"
CSD = "https://www.censtatd.gov.hk"

LIVE = [
    # 8 陆路口岸等候时间
    ("08_cp_waiting", "CPQueueTimeR.json", "https://secure1.info.gov.hk/immd/mobileapps/2bb9ae17/data/CPQueueTimeR.json"),
    ("08_cp_waiting", "CPQueueTimeV.json", "https://secure1.info.gov.hk/immd/mobileapps/2bb9ae17/data/CPQueueTimeV.json"),
    # 12 口岸每日出入境人次（en + tc，用来对比双语标签）
    ("12_daily_passenger", "daily_passenger_en.csv", f"{IMMD}/eng/transport/immigration_clearance/statistics_on_daily_passenger_traffic.csv"),
    ("12_daily_passenger", "daily_passenger_tc.csv", f"{IMMD}/hkt/transport/immigration_clearance/statistics_on_daily_passenger_traffic.csv"),
    # 13 各区天气
    ("13_weather", "temperature_en.csv", f"{HKO}/latest_1min_temperature.csv"),
    ("13_weather", "temperature_tc.csv", f"{HKO}/latest_1min_temperature_uc.csv"),
    ("13_weather", "humidity_en.csv", f"{HKO}/latest_1min_humidity.csv"),
    ("13_weather", "wind_en.csv", f"{HKO}/latest_10min_wind.csv"),
    ("13_weather", "pressure_en.csv", f"{HKO}/latest_1min_pressure.csv"),
    ("13_weather", "visibility_en.csv", "https://data.weather.gov.hk/weatherAPI/opendata/opendata.php?dataType=LTMV&lang=en&rformat=csv"),
    # 38 访港旅客 / 港人出境（JSON + CSV 两种格式对比）
    ("38_visitor_stats", "650-80001_en.json", f"{CSD}/api/get.php?id=650-80001&lang=en&full_series=1"),
    ("38_visitor_stats", "650-80001_en.csv", f"{CSD}/en/web_table.html?id=650-80001&full_series=1&download_csv=1"),
    ("38_visitor_stats", "650-80006_en.json", f"{CSD}/api/get.php?id=650-80006&lang=en&full_series=1"),
    ("38_visitor_stats", "650-80006_en.csv", f"{CSD}/en/web_table.html?id=650-80006&full_series=1&download_csv=1"),
]

# 存档样本：最近一天 + 早期日期（用来对比 schema 是否变过）
RECENT = TODAY - dt.timedelta(days=2)
ARCHIVE = [
    ("08_cp_waiting", "CPQueueTimeR", LIVE[0][2], [RECENT, dt.date(2026, 1, 5)]),
    ("12_daily_passenger", "daily_passenger_en", LIVE[2][2], [RECENT, dt.date(2021, 6, 1)]),
    ("13_weather", "temperature_en", LIVE[4][2], [RECENT, dt.date(2023, 7, 15), dt.date(2020, 7, 15)]),
    ("13_weather", "wind_en", LIVE[7][2], [RECENT, dt.date(2020, 7, 15)]),
]

# 航班：探测 API 能回溯多远
FLIGHT_URL = "https://www.hongkongairport.com/flightinfo-rest/rest/flights/past"
FLIGHT_PROBE_DAYS = [1, 2, 7, 30, 90, 180, 365, 730]

# ---------------------------------------------------------------------------
manifest = []


def http_get(url):
    req = urllib.request.Request(url, headers=UA)
    try:
        with urllib.request.urlopen(req, timeout=60, context=SSL_CTX) as r:  # 自动跟随 302
            return r.status, dict(r.headers), r.read(), r.geturl(), None
    except urllib.error.HTTPError as e:
        return e.code, dict(e.headers or {}), e.read() if e.fp else b"", url, f"HTTP {e.code}"
    except Exception as e:  # 网络 / DNS / 超时
        return None, {}, b"", url, repr(e)
    finally:
        time.sleep(SLEEP)


def save(dataset, rel, url, note=""):
    status, headers, body, final_url, err = http_get(url)
    path = ROOT / dataset / rel
    path.parent.mkdir(parents=True, exist_ok=True)
    if body:
        path.write_bytes(body)
    rec = {
        "dataset": dataset,
        "file": str(path.relative_to(ROOT)) if body else None,
        "url": url,
        "final_url": final_url,
        "status": status,
        "error": err,
        "size": len(body),
        "sha256": hashlib.sha256(body).hexdigest() if body else None,
        "content_type": headers.get("Content-Type"),
        "etag": headers.get("ETag"),
        "last_modified": headers.get("Last-Modified"),
        "content_encoding": headers.get("Content-Encoding"),
        "fetched_at": dt.datetime.now().astimezone().isoformat(timespec="seconds"),
        "note": note,
    }
    if body[:2] == b"PK":  # zip：记录包内文件清单
        try:
            with zipfile.ZipFile(io.BytesIO(body)) as z:
                rec["zip_entries"] = [(i.filename, i.file_size) for i in z.infolist()]
        except zipfile.BadZipFile:
            pass
    manifest.append(rec)
    flag = "OK " if status == 200 and body else "ERR"
    print(f"[{flag}] {dataset}/{rel}  status={status} size={len(body)} {err or ''}")
    return status, body


def run_live():
    print("== live ==")
    for dataset, name, url in LIVE:
        save(dataset, f"live/{name}", url)


def run_archive():
    print("== archive ==")
    for dataset, name, url, dates in ARCHIVE:
        for d in dates:
            ds = d.strftime("%Y%m%d")
            q = urllib.parse.urlencode({"url": url, "start": ds, "end": ds})
            status, body = save(dataset, f"archive/{name}_{ds}_versions.json",
                                f"{ARCHIVE_API}/list-file-versions?{q}", note="version list")
            try:
                info = json.loads(body)
            except Exception:
                continue
            if info.get("timestamps-zip"):  # 优先日包
                q = urllib.parse.urlencode({"url": url, "time": info["timestamps-zip"][0]})
                st, _ = save(dataset, f"archive/{name}_{ds}_daily.zip",
                             f"{ARCHIVE_API}/get-file?{q}", note="daily zip")
                if st == 200:
                    continue
            ts = info.get("timestamps") or []
            if ts:  # 日包取不到：退回下载第一个和最后一个版本
                for t in sorted({ts[0], ts[-1]}):
                    q = urllib.parse.urlencode({"url": url, "time": t})
                    save(dataset, f"archive/{name}_{t}", f"{ARCHIVE_API}/get-file?{q}", note="single version")


def count_flights(body):
    try:
        data = json.loads(body)
    except Exception:
        return None
    items = data if isinstance(data, list) else [data]
    n = 0
    for it in items:
        if isinstance(it, dict) and isinstance(it.get("list"), list):
            n += len(it["list"])
    return n


def run_flight():
    print("== flight ==")
    probe = []
    # 昨天：四种组合都抓，用来看字段结构
    for arrival in ("true", "false"):
        for cargo in ("false", "true"):
            q = urllib.parse.urlencode({"date": YESTERDAY.isoformat(), "lang": "en",
                                        "arrival": arrival, "cargo": cargo})
            save("11_flight", f"{YESTERDAY.isoformat()}_arr-{arrival}_cargo-{cargo}.json", f"{FLIGHT_URL}?{q}")
    # 更早的日期：只抓客运到港，探测可回溯范围
    for days in FLIGHT_PROBE_DAYS[1:]:
        d = TODAY - dt.timedelta(days=days)
        q = urllib.parse.urlencode({"date": d.isoformat(), "lang": "en", "arrival": "true", "cargo": "false"})
        status, body = save("11_flight", f"probe/{d.isoformat()}_arr-true_cargo-false.json", f"{FLIGHT_URL}?{q}")
        probe.append({"days_ago": days, "date": d.isoformat(), "status": status,
                      "size": len(body), "flights": count_flights(body) if body else None})
    out = ROOT / "11_flight" / "probe_summary.json"
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(probe, ensure_ascii=False, indent=2), encoding="utf-8")
    print("flight probe:")
    for p in probe:
        print(f"   -{p['days_ago']:>4}d {p['date']} status={p['status']} flights={p['flights']}")


def _decode_der(der):
    """把 DER 证书解成 dict（仅标准库，借用 ssl 内部测试函数）。"""
    pem = ssl.DER_cert_to_PEM_cert(der)
    with tempfile.NamedTemporaryFile("w", suffix=".pem", delete=False) as f:
        f.write(pem)
        name = f.name
    try:
        return ssl._ssl._test_decode_cert(name)
    except Exception:
        return {}
    finally:
        os.unlink(name)


def _fmt_name(rdns):
    d = {k: v for rdn in rdns or () for (k, v) in rdn}
    return f"CN={d.get('commonName', '?')} / O={d.get('organizationName', '?')}"


def run_diag():
    print("== diag ==")
    print(f"python {sys.version.split()[0]}  {ssl.OPENSSL_VERSION}")
    print(f"default verify paths: {ssl.get_default_verify_paths()}")
    print(f"SSL_CERT_FILE={os.environ.get('SSL_CERT_FILE')}  HTTPS_PROXY={os.environ.get('HTTPS_PROXY') or os.environ.get('https_proxy')}")
    urls = [u for _, _, u in LIVE] + [ARCHIVE_API + "/list-files", FLIGHT_URL]
    hosts = sorted({urllib.parse.urlparse(u).hostname for u in urls})
    for host in hosts:
        verified, err = True, ""
        try:
            with socket.create_connection((host, 443), timeout=15) as s:
                with SSL_CTX.wrap_socket(s, server_hostname=host):
                    pass
        except ssl.SSLError as e:
            verified, err = False, getattr(e, "verify_message", "") or str(e)
        except Exception as e:
            print(f"[NET] {host}: {e!r}")
            continue
        # 不校验地再连一次，拿到对方实际给出的证书
        ctx = ssl.create_default_context()
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE
        try:
            with socket.create_connection((host, 443), timeout=15) as s:
                with ctx.wrap_socket(s, server_hostname=host) as ss:
                    info = _decode_der(ss.getpeercert(binary_form=True))
        except Exception as e:
            info = {"error": repr(e)}
        flag = "OK " if verified else "BAD"
        print(f"[{flag}] {host}")
        print(f"       subject: {_fmt_name(info.get('subject'))}")
        print(f"       issuer : {_fmt_name(info.get('issuer'))}")
        if not verified:
            print(f"       error  : {err}")


def _parse_args(argv):
    modes, ca_file, insecure, i = set(), None, False, 0
    while i < len(argv):
        a = argv[i]
        if a == "--ca-file":
            ca_file, i = argv[i + 1], i + 1
        elif a == "--insecure":
            insecure = True
        else:
            modes.add(a)
        i += 1
    return modes, ca_file, insecure


def main():
    which, ca_file, insecure = _parse_args(sys.argv[1:])
    which = which or {"live", "archive", "flight"}
    if ca_file:
        SSL_CTX.load_verify_locations(cafile=ca_file)
        print(f"extra CA loaded: {ca_file}")
    if insecure:
        SSL_CTX.check_hostname = False
        SSL_CTX.verify_mode = ssl.CERT_NONE
        print("WARNING: TLS verification disabled (--insecure). Only for fetching public samples.")
    if "diag" in which:
        run_diag()
        return
    ROOT.mkdir(exist_ok=True)
    if "live" in which:
        run_live()
    if "archive" in which:
        run_archive()
    if "flight" in which:
        run_flight()
    mpath = ROOT / "manifest.json"
    old = json.loads(mpath.read_text(encoding="utf-8")) if mpath.exists() else []
    mpath.write_text(json.dumps(old + manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    ok = sum(1 for m in manifest if m["status"] == 200 and m["size"])
    print(f"\ndone: {ok}/{len(manifest)} ok -> {mpath}")


if __name__ == "__main__":
    main()
