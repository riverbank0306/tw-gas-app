# 台灣油價與加油站查詢 App（Android 個人版）

全程使用 GitHub 網頁版即可雲端自動編譯簽章 APK，支援：
1. **首頁台灣本週油價**（中油即時 OpenData + 經濟部能源署台塑對照價 + 最新調價新聞）
2. **全台加油站叢集地圖**（OpenStreetMap 免綁卡免費圖資 + 一鍵 Google 地圖導航）
3. **品牌與直營／加盟篩選**（中油直營、中油加盟、台亞直營、全國、統一精工、福懋、山隆、台糖等）
4. **油品防白跑篩選**（92 / 95 / 98 無鉛汽油、超級柴油，未標示站點預設隱藏）
5. **每日 18:00 精準推播下週油價**（偵測到新公告才通知，不重複打擾）
6. **App 內直接下載覆蓋更新**（固定金鑰簽章 + 自動遞增版本號，免刪除重裝）

## 初次建置四步驟（GitHub 網頁版）
1. 執行 **Actions → `1. Generate Signing Keystore (Run Once)`**，下載壓縮檔內的 `KEYSTORE_BASE64.txt`，將內容貼入 **Settings → Secrets and variables → Actions → New repository secret**（名稱填 `KEYSTORE_BASE64`），完成後刪除該次 Artifact。
2. 執行 **Actions → `2. Update Gas Stations`**，並在 **Settings → Pages** 將 Branch 設為 `main`、資料夾設為 `/docs` 後按 Save。
3. 執行 **Actions → `3. Build & Release Android APK`**，等待 2～4 分鐘編譯完成。
4. 到倉庫右側 **Releases** 直接下載 `.apk` 安裝到 Android 手機。之後修改任何程式碼重新編譯後，直接打開手機 App 點「**檢查並直接下載更新**」即可覆蓋升級，免刪除重裝。
