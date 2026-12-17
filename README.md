# 台灣油價與加油站查詢 App（Android 個人版 v3）

1. **首頁本週油價**：修正台灣中油 OpenData（`sixtypeoillistprice` 過濾 `型別名稱=汽柴油零售` + `mainprodlistprice`）與經濟部能源署 `RetailPrice` 官方對照表雙重備援，完整顯示中油與台塑 92/95/98/超級柴油牌價。
2. **各品牌真實官方 Logo**：建置時自動從各品牌官方網域抓取真實官方 Logo 並打包進 APK，離線免網路即可顯示；並可於地圖即時調整 Logo 顯示大小（24px～56px）。
3. **官方官網 + OSM 全台跨品牌圖資**：整合中油資料集 6065、福懋官網、台亞官網、台糖官網與 OpenStreetMap 全台站點。
4. **Google 地圖檢視與導航雙按鈕**：修正 Android WebView 背景執行緒無法喚起 Google 地圖的問題，點擊「Google 地圖檢視」會帶入官方站名與地址直接開啟 Google Maps 官方地標卡。
5. **純手機 GitHub 更新機制**：只要用手機將新版 `.zip` 上傳到 `updates/` 資料夾，GitHub Actions 自動解壓、更新站點、編譯固定簽章新版 APK 並上架 Releases，手機 App 直接一鍵覆蓋更新免刪除重裝。
