import csv
import io
import json
import os
import re
from datetime import datetime, timezone, timedelta
import requests
from bs4 import BeautifulSoup
import urllib3

urllib3.disable_warnings(urllib3.exceptions.InsecureRequestWarning)

HEADERS = {
    "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/126.0.0.0 Safari/537.36"
}


def safe_get(url, timeout=30):
    try:
        return requests.get(url, headers=HEADERS, timeout=timeout, verify=True)
    except requests.exceptions.SSLError:
        return requests.get(url, headers=HEADERS, timeout=timeout, verify=False)


def parse_bool_fuel(val):
    if val is None:
        return None
    s = str(val).strip()
    if s in ("1", "Y", "y", "是", "有", "True", "true", "提供"):
        return True
    if s in ("0", "N", "n", "否", "無", "False", "false", "未提供", ""):
        return False
    return None


def normalize_brand_and_type(name, raw_brand="", raw_type=""):
    text = f"{raw_brand} {name}"
    op_type = "UNKNOWN"

    if "直營" in raw_type or "自營" in raw_type or "直營" in text:
        op_type = "DIRECT"
    elif "加盟" in raw_type or "民營" in raw_type or "加盟" in text:
        op_type = "FRANCHISE"

    if "中油" in text or "CPC" in text.upper():
        brand = "CPC"
    elif "台亞" in text:
        brand = "TAIYA"
        if op_type == "UNKNOWN":
            op_type = "DIRECT"
    elif "全國" in text:
        brand = "NPC"
    elif "統一精工" in text or "速邁樂" in text or "Smile" in text:
        brand = "SMILE"
    elif "福懋" in text:
        brand = "FML"
    elif "山隆" in text:
        brand = "SANLUNG"
    elif "台糖" in text:
        brand = "TAISUGAR"
    elif "北基" in text:
        brand = "BEIJI"
    elif "西歐" in text:
        brand = "XIOU"
    else:
        brand = "OTHER"

    return brand, op_type


def fetch_cpc_6065():
    """從政府資料開放平臺 API v2 取得資料集 6065（台灣中油加油站服務資訊）"""
    stations = []
    meta_url = "https://data.gov.tw/api/v2/rest/dataset/6065"
    resp = safe_get(meta_url)
    resp.raise_for_status()
    meta = resp.json()

    distributions = meta.get("result", {}).get("distribution", [])
    download_url = None
    fmt = ""
    for d in distributions:
        f = str(d.get("resourceFormat", "")).upper()
        u = d.get("resourceDownloadUrl") or d.get("downloadUrl")
        if u and f in ("JSON", "CSV"):
            download_url = u
            fmt = f
            if f == "CSV":
                break

    if not download_url:
        print("Warning: dataset 6065 download URL not found.")
        return stations

    print(f"Downloading CPC 6065 ({fmt}): {download_url}")
    data_resp = safe_get(download_url, timeout=60)
    data_resp.raise_for_status()

    rows = []
    if fmt == "JSON":
        raw = data_resp.json()
        rows = raw if isinstance(raw, list) else raw.get("data", [])
    else:
        content = None
        for enc in ("utf-8-sig", "utf-8", "cp950", "big5"):
            try:
                content = data_resp.content.decode(enc)
                break
            except UnicodeDecodeError:
                continue
        if content:
            reader = csv.DictReader(io.StringIO(content))
            rows = list(reader)

    for idx, r in enumerate(rows):
        def get_field(keys):
            for k in keys:
                for rk, rv in r.items():
                    if rk and k in rk.strip():
                        return str(rv).strip() if rv is not None else ""
            return ""

        name = get_field(["站名", "加油站名稱"])
        if not name:
            continue

        lat_str = get_field(["緯度", "Lat", "Y座標"])
        lng_str = get_field(["經度", "Lng", "Lon", "X座標"])
        try:
            lat = float(lat_str)
            lng = float(lng_str)
            if not (21.0 <= lat <= 26.5 and 118.0 <= lng <= 123.0):
                continue
        except ValueError:
            continue

        city = get_field(["縣市"])
        dist = get_field(["鄉鎮區", "鄉鎮市區"])
        addr = get_field(["地址"])
        full_addr = addr if addr.startswith(city) else f"{city}{dist}{addr}"
        hours = get_field(["營業時間"]) or "未提供"
        raw_type = get_field(["類別", "型態"])
        station_id = get_field(["站代號", "代碼"]) or f"CPC_{idx}"

        brand, op_type = normalize_brand_and_type(name, "中油", raw_type)

        sales_text = get_field(["主要油品銷售類別", "販售油品", "油品"])
        f92 = parse_bool_fuel(get_field(["無鉛92", "92無鉛"]))
        f95 = parse_bool_fuel(get_field(["無鉛95", "95無鉛"]))
        f98 = parse_bool_fuel(get_field(["無鉛98", "98無鉛"]))
        fdiesel = parse_bool_fuel(get_field(["超級柴油", "柴油"]))

        if sales_text:
            if f92 is None:
                f92 = "92" in sales_text
            if f95 is None:
                f95 = "95" in sales_text
            if f98 is None:
                f98 = "98" in sales_text
            if fdiesel is None:
                fdiesel = "柴油" in sales_text

        stations.append({
            "id": f"CPC_{station_id}",
            "name": name if "中油" in name else f"台灣中油 {name}",
            "brand": brand,
            "type": op_type,
            "lat": round(lat, 6),
            "lng": round(lng, 6),
            "addr": full_addr,
            "hours": hours,
            "fuels": {
                "g92": f92,
                "g95": f95,
                "g98": f98,
                "diesel": fdiesel
            },
            "source": "CPC_6065"
        })

    print(f"Loaded {len(stations)} CPC stations from dataset 6065.")
    return stations


def fetch_moeaea_stations():
    """嘗試從經濟部能源署加油站位置頁面擷取全台民營與跨品牌站點"""
    stations = []
    url = "https://www2.moeaea.gov.tw/oil111/Dealer/GasStations"
    try:
        resp = safe_get(url, timeout=30)
        resp.raise_for_status()
        soup = BeautifulSoup(resp.text, "html.parser")

        scripts = soup.find_all("script")
        for sc in scripts:
            txt = sc.string or ""
            if "Longitude" in txt or "經度" in txt or "GasStations" in txt:
                matches = re.findall(r'\[(?:\s*\{[^{}]*"(?:Lat|lat|緯度)"[^{}]*\}\s*,?)+\]', txt)
                for m in matches:
                    try:
                        arr = json.loads(m)
                        for idx, item in enumerate(arr):
                            name = str(item.get("Name") or item.get("站名") or "").strip()
                            lat = float(item.get("Lat") or item.get("lat") or item.get("緯度") or 0)
                            lng = float(item.get("Lng") or item.get("lng") or item.get("Longitude") or item.get("經度") or 0)
                            if not name or not (21.0 <= lat <= 26.5 and 118.0 <= lng <= 123.0):
                                continue
                            raw_brand = str(item.get("Brand") or item.get("品牌") or item.get("供油廠商") or "")
                            brand, op_type = normalize_brand_and_type(name, raw_brand, "")
                            stations.append({
                                "id": f"MOEA_{idx}",
                                "name": name,
                                "brand": brand,
                                "type": op_type,
                                "lat": round(lat, 6),
                                "lng": round(lng, 6),
                                "addr": str(item.get("Address") or item.get("地址") or ""),
                                "hours": str(item.get("BusinessHours") or item.get("營業時間") or "未提供"),
                                "fuels": {"g92": None, "g95": None, "g98": None, "diesel": None},
                                "source": "MOEAEA"
                            })
                    except Exception:
                        continue

        print(f"Loaded {len(stations)} stations from MOEAEA page.")
    except Exception as e:
        print(f"MOEAEA fetch note: {e}")

    return stations


def main():
    cpc_list = []
    try:
        cpc_list = fetch_cpc_6065()
    except Exception as e:
        print(f"Error fetching CPC 6065: {e}")

    moea_list = fetch_moeaea_stations()

    merged = {}
    for st in cpc_list:
        key = f"{round(st['lat'], 4)}_{round(st['lng'], 4)}"
        merged[key] = st

    for st in moea_list:
        key = f"{round(st['lat'], 4)}_{round(st['lng'], 4)}"
        if key not in merged:
            merged[key] = st

    final_list = list(merged.values())
    os.makedirs("docs", exist_ok=True)
    output_path = os.path.join("docs", "stations.json")

    if len(final_list) == 0 and os.path.exists(output_path):
        print("Fetched 0 stations; keeping existing docs/stations.json.")
        return

    tz_tw = timezone(timedelta(hours=8))
    payload = {
        "updated_at": datetime.now(tz_tw).strftime("%Y-%m-%d %H:%M:%S"),
        "count": len(final_list),
        "stations": final_list
    }

    with open(output_path, "w", encoding="utf-8") as f:
        json.dump(payload, f, ensure_ascii=False, separators=(",", ":"))

    print(f"Successfully wrote {len(final_list)} stations to {output_path}")


if __name__ == "__main__":
    main()
