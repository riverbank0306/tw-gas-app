import csv
import io
import json
import math
import os
import re
import time
from collections import Counter
from datetime import datetime, timezone, timedelta
import requests
from bs4 import BeautifulSoup
import urllib3

urllib3.disable_warnings(urllib3.exceptions.InsecureRequestWarning)

HEADERS = {
    "User-Agent": "TwGasAppStationUpdater/3.0 (Personal Taiwan Gas Station Map)"
}

OVERPASS_ENDPOINTS = [
    "https://overpass-api.de/api/interpreter",
    "https://overpass.kumi.systems/api/interpreter",
    "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
]


def safe_get(url, timeout=30):
    try:
        return requests.get(url, headers=HEADERS, timeout=timeout, verify=True)
    except requests.exceptions.SSLError:
        return requests.get(url, headers=HEADERS, timeout=timeout, verify=False)


def haversine_m(lat1, lng1, lat2, lng2):
    r = 6371000.0
    p1 = math.radians(lat1)
    p2 = math.radians(lat2)
    dp = math.radians(lat2 - lat1)
    dl = math.radians(lng2 - lng1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * r * math.atan2(math.sqrt(a), math.sqrt(1 - a))


def norm_tw(text):
    if not text:
        return ""
    t = str(text).replace("臺", "台").replace("　", "").replace(" ", "").strip()
    return t


def station_key_tokens(name):
    n = norm_tw(name)
    for stop in ("台灣中油", "中油", "台亞石油", "台亞", "台塑石化", "台塑", "福懋", "統一精工", "速邁樂", "全國", "山隆", "台糖", "北基", "加油站", "直營", "加盟", "站"):
        n = n.replace(stop, "")
    return n.strip()


def extract_city(addr):
    a = norm_tw(addr)
    m = re.match(r"^([一-鿿]{2}[縣市])", a)
    return m.group(1) if m else ""


def parse_bool_fuel(val):
    if val is None:
        return None
    s = str(val).strip().lower()
    if s in ("1", "y", "yes", "是", "有", "true", "提供"):
        return True
    if s in ("0", "n", "no", "否", "無", "false", "未提供"):
        return False
    return None


def normalize_brand_and_type(name, raw_brand="", raw_operator="", raw_type=""):
    combined = f"{raw_brand} {raw_operator} {name}"
    combined_upper = combined.upper()
    op_type = "UNKNOWN"

    if "直營" in raw_type or "自營" in raw_type or "直營" in combined or "自營" in combined:
        op_type = "DIRECT"
    elif "加盟" in raw_type or "民營" in raw_type or "加盟" in combined:
        op_type = "FRANCHISE"

    if "中油" in combined or "CPC" in combined_upper or "中國石油" in combined:
        brand = "CPC"
        if op_type == "UNKNOWN" and ("台灣中油股份有限公司" in raw_operator or raw_operator.strip() == "台灣中油"):
            op_type = "DIRECT"
    elif "台亞" in combined or "臺亞" in combined or "FORMOSA OIL" in combined_upper:
        brand = "TAIYA"
        if op_type == "UNKNOWN":
            op_type = "DIRECT"
    elif "統一精工" in combined or "速邁樂" in combined or "SMILE" in combined_upper or "統一加油站" in combined:
        brand = "SMILE"
    elif "福懋" in combined or "FTC" in combined_upper:
        brand = "FML"
    elif "全國" in combined or "NPC" in combined_upper:
        brand = "NPC"
    elif "山隆" in combined or "SHAN-LOONG" in combined_upper or "SHANLOONG" in combined_upper:
        brand = "SANLUNG"
    elif "台糖" in combined or "臺糖" in combined or "TAISUGAR" in combined_upper:
        brand = "TAISUGAR"
    elif "北基" in combined or "BEIJI" in combined_upper or "NSPCO" in combined_upper:
        brand = "BEIJI"
    elif "台塑" in combined or "臺塑" in combined or "FPCC" in combined_upper or "FORMOSA PETROCHEMICAL" in combined_upper:
        brand = "FPCC"
        if op_type == "UNKNOWN":
            op_type = "FRANCHISE"
    else:
        brand = "OTHER"

    return brand, op_type


def fetch_cpc_6065():
    """1. 台灣中油官方資料集 6065（含官方經緯度、直營/加盟、92/95/98/超級柴油）"""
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
            rows = list(csv.DictReader(io.StringIO(content)))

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

        try:
            lat = float(get_field(["緯度", "Lat", "Y座標"]))
            lng = float(get_field(["經度", "Lng", "Lon", "X座標"]))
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

        brand, op_type = normalize_brand_and_type(name, "中油", "", raw_type)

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
            "fuels": {"g92": f92, "g95": f95, "g98": f98, "diesel": fdiesel},
            "source": "CPC_OFFICIAL"
        })

    print(f"Loaded {len(stations)} CPC stations from dataset 6065.")
    return stations


def fetch_ftc_official():
    """2. 福懋加油站官網（含官方站名、地址與精確 92/95+/98/超柴 油品）"""
    official = []
    seen = set()
    try:
        for page in range(1, 20):
            url = f"https://www.ftc.com.tw/oil/station_list.php?topage={page}"
            resp = safe_get(url, timeout=20)
            if resp.status_code != 200:
                break
            soup = BeautifulSoup(resp.text, "html.parser")
            rows = soup.select("table tr")
            added_this_page = 0
            for tr in rows:
                cols = [c.get_text(" ", strip=True) for c in tr.select("td")]
                if len(cols) >= 4 and ("站" in cols[0] or "路" in cols[1] or "街" in cols[1]):
                    name = cols[0]
                    addr = cols[1]
                    fuel_text = cols[3]
                    if not name or not addr or name == "站名":
                        continue
                    key = norm_tw(name + addr)
                    if key in seen:
                        continue
                    seen.add(key)
                    official.append({
                        "name": name if "福懋" in name else f"福懋 {name}",
                        "brand": "FML",
                        "type": "DIRECT",
                        "addr": addr,
                        "hours": "未提供",
                        "fuels": {
                            "g92": "92" in fuel_text,
                            "g95": "95" in fuel_text,
                            "g98": "98" in fuel_text,
                            "diesel": ("柴" in fuel_text),
                        },
                        "source": "FTC_OFFICIAL"
                    })
                    added_this_page += 1
            if added_this_page == 0:
                break
    except Exception as e:
        print(f"FTC official fetch note: {e}")
    print(f"Fetched {len(official)} official FTC (福懋) records.")
    return official


def fetch_taiya_official():
    """3. 台亞石油官網（官方直營站名、地址、營業時間）"""
    official = []
    seen = set()
    try:
        url = "https://www.formosaoil.com.tw/j2tk/cus/sta/Cc1s02.do?dc_btn_0=Func_Search"
        resp = safe_get(url, timeout=25)
        if resp.status_code == 200:
            soup = BeautifulSoup(resp.text, "html.parser")
            for tr in soup.select("table tr"):
                cols = [c.get_text(" ", strip=True) for c in tr.select("td")]
                if len(cols) >= 3 and ("站" in cols[0]) and any(x in cols[1] for x in ("市", "縣", "路", "街", "道")):
                    name = cols[0]
                    addr = cols[1]
                    hours = cols[3] if len(cols) >= 4 else "未提供"
                    key = norm_tw(name + addr)
                    if key in seen:
                        continue
                    seen.add(key)
                    official.append({
                        "name": name if "台亞" in name else f"台亞 {name}",
                        "brand": "TAIYA",
                        "type": "DIRECT",
                        "addr": addr,
                        "hours": hours or "未提供",
                        "fuels": {"g92": None, "g95": None, "g98": None, "diesel": None},
                        "source": "TAIYA_OFFICIAL"
                    })
    except Exception as e:
        print(f"Taiya official fetch note: {e}")
    print(f"Fetched {len(official)} official TAIYA (台亞) records.")
    return official


def fetch_osm_taiwan_stations():
    """4. OpenStreetMap Overpass API（台灣全區所有加油站座標）"""
    query = """
    [out:json][timeout:90];
    area["ISO3166-1"="TW"][admin_level=2]->.tw;
    (
      node["amenity"="fuel"](area.tw);
      way["amenity"="fuel"](area.tw);
      relation["amenity"="fuel"](area.tw);
    );
    out center tags;
    """
    data = None
    for endpoint in OVERPASS_ENDPOINTS:
        try:
            print(f"Querying Overpass API: {endpoint}")
            resp = requests.post(endpoint, data={"data": query}, headers=HEADERS, timeout=110)
            if resp.status_code == 200:
                data = resp.json()
                break
            else:
                print(f"Overpass HTTP {resp.status_code} from {endpoint}")
        except Exception as e:
            print(f"Overpass error from {endpoint}: {e}")

    if not data:
        print("Warning: all Overpass endpoints failed.")
        return []

    stations = []
    for el in data.get("elements", []):
        lat = el.get("lat") or (el.get("center") or {}).get("lat")
        lng = el.get("lon") or (el.get("center") or {}).get("lon")
        if lat is None or lng is None:
            continue
        lat = float(lat)
        lng = float(lng)
        if not (21.5 <= lat <= 26.5 and 118.0 <= lng <= 122.5):
            continue

        tags = el.get("tags") or {}
        name = (
            tags.get("name:zh")
            or tags.get("name:zh-Hant")
            or tags.get("name")
            or tags.get("brand:zh")
            or tags.get("brand")
            or tags.get("operator:zh")
            or tags.get("operator")
            or ""
        ).strip()
        raw_brand = " ".join(filter(None, [tags.get("brand:zh"), tags.get("brand"), tags.get("short_name")]))
        raw_operator = " ".join(filter(None, [tags.get("operator:zh"), tags.get("operator")]))

        if not name and not raw_brand and not raw_operator:
            continue
        # 跳過已全面停業換牌之舊西歐站名若無新品牌標記
        if "西歐" in name and not raw_brand:
            continue

        brand, op_type = normalize_brand_and_type(name, raw_brand, raw_operator, "")

        addr_full = (tags.get("addr:full") or "").strip()
        if not addr_full:
            parts = [
                tags.get("addr:city", ""),
                tags.get("addr:district", ""),
                tags.get("addr:street", ""),
                tags.get("addr:housenumber", ""),
            ]
            addr_full = "".join(p.strip() for p in parts if p and p.strip())

        hours = (tags.get("opening_hours") or "未提供").strip()
        if hours == "24/7":
            hours = "24小時營業"

        fuels = {
            "g92": parse_bool_fuel(tags.get("fuel:octane_92")),
            "g95": parse_bool_fuel(tags.get("fuel:octane_95")),
            "g98": parse_bool_fuel(tags.get("fuel:octane_98")),
            "diesel": parse_bool_fuel(tags.get("fuel:diesel")),
        }

        display_name = name or raw_brand or raw_operator or "加油站"
        stations.append({
            "id": f"OSM_{el.get('type', 'n')[0]}_{el.get('id')}",
            "name": display_name,
            "brand": brand,
            "type": op_type,
            "lat": round(lat, 6),
            "lng": round(lng, 6),
            "addr": addr_full,
            "hours": hours,
            "fuels": fuels,
            "source": "OSM"
        })

    print(f"Loaded {len(stations)} stations from OpenStreetMap.")
    return stations


def load_existing_geocache(path):
    cache = {}
    if os.path.exists(path):
        try:
            with open(path, "r", encoding="utf-8") as f:
                old = json.load(f)
            for s in old.get("stations", []):
                if s.get("addr") and s.get("lat") and s.get("lng"):
                    cache[norm_tw(s["addr"])] = (s["lat"], s["lng"])
        except Exception:
            pass
    return cache


def enrich_with_official(osm_list, official_records, geocache):
    """將福懋、台亞官網正確站名、地址、油品回填至對應 OSM 座標；未匹配者視上限溫和轉座標"""
    matched_count = 0
    geocoded_added = []
    geocode_budget = 30  # 每次執行最多向 Nominatim 查詢 30 筆新站（遵守 1 req/s 規範）

    for off in official_records:
        off_token = station_key_tokens(off["name"])
        off_city = extract_city(off["addr"])
        best = None

        for st in osm_list:
            if st["brand"] != off["brand"]:
                continue
            st_token = station_key_tokens(st["name"])
            if off_token and st_token and (off_token == st_token or (len(off_token) >= 2 and off_token in st_token)):
                st_city = extract_city(st["addr"])
                if not off_city or not st_city or off_city == st_city:
                    best = st
                    break

        if best:
            best["name"] = off["name"]
            if off["addr"]:
                best["addr"] = off["addr"]
            if off["hours"] and off["hours"] != "未提供":
                best["hours"] = off["hours"]
            if off["type"] != "UNKNOWN":
                best["type"] = off["type"]
            for fk in ("g92", "g95", "g98", "diesel"):
                if off["fuels"].get(fk) is not None:
                    best["fuels"][fk] = off["fuels"][fk]
            best["source"] = f"{off['source']}+OSM"
            matched_count += 1
        else:
            # 先查上次已存座標快取
            naddr = norm_tw(off["addr"])
            coords = geocache.get(naddr)
            if not coords and geocode_budget > 0 and naddr:
                try:
                    time.sleep(1.1)
                    geocode_budget -= 1
                    r = requests.get(
                        "https://nominatim.openstreetmap.org/search",
                        params={"q": off["addr"], "format": "json", "countrycodes": "tw", "limit": 1},
                        headers=HEADERS,
                        timeout=12,
                    )
                    if r.status_code == 200 and r.json():
                        item = r.json()[0]
                        lat, lng = float(item["lat"]), float(item["lon"])
                        if 21.5 <= lat <= 26.5 and 118.0 <= lng <= 122.5:
                            coords = (round(lat, 6), round(lng, 6))
                except Exception:
                    pass
            if coords:
                geocoded_added.append({
                    "id": f"OFF_{off['brand']}_{len(geocoded_added)}",
                    "name": off["name"],
                    "brand": off["brand"],
                    "type": off["type"],
                    "lat": coords[0],
                    "lng": coords[1],
                    "addr": off["addr"],
                    "hours": off["hours"],
                    "fuels": off["fuels"],
                    "source": off["source"],
                })

    print(f"Official cross-match: enriched {matched_count} OSM stations, added {len(geocoded_added)} official geocoded stations.")
    return osm_list + geocoded_added


def merge_stations(cpc_list, other_list):
    final_list = []
    grid = {}

    def add_to_grid(st):
        gx = int(st["lat"] * 1000)
        gy = int(st["lng"] * 1000)
        grid.setdefault((gx, gy), []).append(st)
        final_list.append(st)

    for st in cpc_list:
        add_to_grid(st)

    for st in other_list:
        gx = int(st["lat"] * 1000)
        gy = int(st["lng"] * 1000)
        is_dup = False
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1):
                for existing in grid.get((gx + dx, gy + dy), []):
                    dist = haversine_m(st["lat"], st["lng"], existing["lat"], existing["lng"])
                    if existing["brand"] == st["brand"] and dist < 95:
                        is_dup = True
                        break
                    if dist < 25:
                        is_dup = True
                        break
                if is_dup:
                    break
            if is_dup:
                break
        if not is_dup:
            add_to_grid(st)

    return final_list


def main():
    os.makedirs("docs", exist_ok=True)
    output_path = os.path.join("docs", "stations.json")
    geocache = load_existing_geocache(output_path)

    cpc_list = []
    try:
        cpc_list = fetch_cpc_6065()
    except Exception as e:
        print(f"Error fetching CPC 6065: {e}")

    official_others = fetch_ftc_official() + fetch_taiya_official()
    osm_list = fetch_osm_taiwan_stations()
    enriched_others = enrich_with_official(osm_list, official_others, geocache)
    final_list = merge_stations(cpc_list, enriched_others)

    brand_counts = Counter(f"{s['brand']}:{s['type']}" for s in final_list)
    print("Brand summary:", dict(sorted(brand_counts.items())))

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
