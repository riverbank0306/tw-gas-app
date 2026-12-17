import argparse
import os
import shutil
from urllib.parse import urljoin
import requests
from bs4 import BeautifulSoup
import urllib3

urllib3.disable_warnings(urllib3.exceptions.InsecureRequestWarning)

HEADERS = {
    "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/126.0.0.0 Safari/537.36"
}

# 各品牌官方網域與優先高畫質官方圖示候選（皆來自各公司官方網站或維基共享官方標誌）
BRAND_LOGO_SOURCES = {
    "cpc": {
        "domain": "www.cpc.com.tw",
        "urls": [
            "https://upload.wikimedia.org/wikipedia/commons/thumb/3/3c/CPC_Corporation%2C_Taiwan_logo.svg/240px-CPC_Corporation%2C_Taiwan_logo.svg.png",
            "https://www.cpc.com.tw/favicon.ico",
        ],
    },
    "taiya": {
        "domain": "www.formosaoil.com.tw",
        "urls": [
            "https://www.formosaoil.com.tw/favicon.ico",
        ],
    },
    "fpcc": {
        "domain": "www.fpcc.com.tw",
        "urls": [
            "https://www.fpcc.com.tw/favicon.ico",
        ],
    },
    "smile": {
        "domain": "www.mech-smile.com.tw",
        "urls": [
            "https://www.mech-smile.com.tw/favicon.ico",
        ],
    },
    "fml": {
        "domain": "www.ftc.com.tw",
        "urls": [
            "https://www.ftc.com.tw/favicon.ico",
        ],
    },
    "npc": {
        "domain": "www.npcgas.com.tw",
        "urls": [
            "https://www.npcgas.com.tw/favicon.ico",
        ],
    },
    "sanlung": {
        "domain": "w3.slc.com.tw",
        "urls": [
            "https://w3.slc.com.tw/favicon.ico",
        ],
    },
    "taisugar": {
        "domain": "www.taisugar.com.tw",
        "urls": [
            "https://upload.wikimedia.org/wikipedia/commons/thumb/4/45/Taisugar_logo.svg/240px-Taisugar_logo.svg.png",
            "https://www.taisugar.com.tw/favicon.ico",
        ],
    },
    "beiji": {
        "domain": "www.nspco.com.tw",
        "urls": [
            "https://www.nspco.com.tw/favicon.ico",
        ],
    },
}


def safe_get(url, timeout=15):
    try:
        return requests.get(url, headers=HEADERS, timeout=timeout, verify=True, allow_redirects=True)
    except requests.exceptions.SSLError:
        return requests.get(url, headers=HEADERS, timeout=timeout, verify=False, allow_redirects=True)


def is_valid_image(resp):
    if resp.status_code != 200 or len(resp.content) < 200:
        return False
    ctype = (resp.headers.get("Content-Type") or "").lower()
    if "html" in ctype or "text/" in ctype:
        return False
    magic = resp.content[:12]
    # PNG, JPEG, GIF, WEBP, ICO, SVG
    if magic.startswith(b"\x89PNG") or magic.startswith(b"\xff\xd8\xff") or magic.startswith(b"GIF8"):
        return True
    if magic.startswith(b"RIFF") and b"WEBP" in magic:
        return True
    if magic.startswith(b"\x00\x00\x01\x00"):
        return True
    if "image/" in ctype:
        return True
    return False


def discover_site_icon(domain):
    candidates = []
    try:
        resp = safe_get(f"https://{domain}/", timeout=12)
        if resp.status_code == 200 and "text/html" in (resp.headers.get("Content-Type") or "").lower():
            soup = BeautifulSoup(resp.text, "html.parser")
            for rel_key in ("apple-touch-icon", "icon", "shortcut icon"):
                for link in soup.find_all("link", rel=lambda r: r and rel_key in " ".join(r).lower()):
                    href = link.get("href")
                    if href:
                        candidates.append(urljoin(resp.url, href))
    except Exception:
        pass
    return candidates


def fetch_brand_logo(brand, info, out_path):
    # 1. Google 高畫質官方網域圖示服務（回傳統一 128x128 PNG，最穩定不破圖）
    domain = info["domain"]
    try_urls = []
    # 優先使用官方頁面宣告的高畫質 icon 或指定官方 PNG
    for u in info.get("urls", []):
        if u.endswith(".png"):
            try_urls.append(u)
    try_urls.extend(discover_site_icon(domain))
    try_urls.append(f"https://www.google.com/s2/favicons?domain={domain}&sz=128")
    try_urls.append(f"https://icons.duckduckgo.com/ip3/{domain}.ico")
    for u in info.get("urls", []):
        if u not in try_urls:
            try_urls.append(u)

    for url in try_urls:
        try:
            resp = safe_get(url, timeout=15)
            if is_valid_image(resp):
                # 跳過過小的 16x16 預設地球圖示，優先取較清晰的圖檔
                if "google.com/s2/favicons" in url and len(resp.content) < 400:
                    continue
                with open(out_path, "wb") as f:
                    f.write(resp.content)
                print(f"[OK] {brand} <- {url} ({len(resp.content)} bytes)")
                return True
        except Exception:
            continue

    # 最終備援：Google favicon 不限大小
    try:
        url = f"https://www.google.com/s2/favicons?domain={domain}&sz=128"
        resp = safe_get(url, timeout=15)
        if is_valid_image(resp):
            with open(out_path, "wb") as f:
                f.write(resp.content)
            print(f"[FALLBACK] {brand} <- {url} ({len(resp.content)} bytes)")
            return True
    except Exception:
        pass

    print(f"[WARN] Could not fetch logo for {brand}")
    return False


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--target", required=True, help="Output directory for brand logos")
    parser.add_argument("--prefer-dir", default="", help="Optional directory containing user-uploaded/cached logos")
    args = parser.parse_args()

    os.makedirs(args.target, exist_ok=True)

    for brand, info in BRAND_LOGO_SOURCES.items():
        out_path = os.path.join(args.target, f"{brand}.png")
        # 若使用者已自行放了官方 PNG 在 prefer-dir（例如 docs/logos/cpc.png），直接沿用不覆蓋
        if args.prefer_dir:
            pref = os.path.join(args.prefer_dir, f"{brand}.png")
            if os.path.exists(pref) and os.path.getsize(pref) > 250:
                if os.path.abspath(pref) != os.path.abspath(out_path):
                    shutil.copy2(pref, out_path)
                print(f"[CACHED] {brand} <- {pref}")
                continue

        if os.path.exists(out_path) and os.path.getsize(out_path) > 500:
            print(f"[EXISTS] {brand} -> {out_path}")
            continue

        fetch_brand_logo(brand, info, out_path)


if __name__ == "__main__":
    main()
