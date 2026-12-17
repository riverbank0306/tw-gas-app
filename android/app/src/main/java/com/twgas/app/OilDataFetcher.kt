package com.twgas.app

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.HttpURLConnection
import java.net.URL

object OilDataFetcher {

    private const val UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private fun httpGet(urlStr: String): String {
        var current = urlStr
        for (i in 0 until 5) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = 15000
                readTimeout = 15000
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "application/json, text/plain, */*")
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location") ?: break
                conn.disconnect()
                current = URL(URL(current), loc).toString()
            } else {
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                conn.disconnect()
                return text
            }
        }
        throw RuntimeException("HTTP 連線失敗")
    }

    private fun extractJsonArray(rawText: String): JSONArray {
        val trimmed = rawText.trimStart('\uFEFF').trim()
        return when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            trimmed.startsWith("{") -> {
                val root = JSONObject(trimmed)
                val keys = root.keys()
                while (keys.hasNext()) {
                    val v = root.opt(keys.next())
                    if (v is JSONArray) return v
                }
                JSONArray()
            }
            else -> JSONArray()
        }
    }

    private fun formatPriceNum(raw: String): String {
        val cleaned = raw.trim()
        val m = Regex("""\d{2}(?:\.\d{1,2})?""").find(cleaned) ?: return ""
        return m.value
    }

    /**
     * 解析中油官方 OpenData：sixtypeoillistprice（資料集 166537）
     * 實際欄位：型別名稱("汽柴油零售")、產品名稱、參考牌價_金額、牌價生效日期
     */
    private fun parseCpcSixTypeOpenData(rawText: String, cpc: JSONObject) {
        val arr = extractJsonArray(rawText)
        var effectiveDate = ""

        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val typeName = obj.optString("型別名稱", "").trim()
            // 僅取「汽柴油零售」，避免混入批發/漁船/航空燃油
            if (typeName.isNotEmpty() && !typeName.contains("汽柴油零售") && !typeName.contains("零售")) {
                continue
            }

            val prodName = obj.optString("產品名稱", obj.optString("ProdName", "")).trim()
            val rawPrice = obj.optString("參考牌價_金額", obj.optString("參考牌價", obj.optString("Price", ""))).trim()
            val price = formatPriceNum(rawPrice)
            val dt = obj.optString("牌價生效日期", obj.optString("牌價生效時間", obj.optString("PriceUpdate", ""))).trim()

            if (dt.isNotBlank() && effectiveDate.isBlank()) effectiveDate = dt
            if (prodName.isBlank() || price.isBlank()) continue

            when {
                prodName.contains("92無鉛") -> cpc.put("g92", price)
                prodName.contains("95無鉛") -> cpc.put("g95", price)
                prodName.contains("98無鉛") -> cpc.put("g98", price)
                prodName.contains("超級柴油") -> cpc.put("diesel", price)
            }
        }
        if (effectiveDate.isNotBlank()) cpc.put("effectiveDate", effectiveDate)
    }

    /**
     * 備援解析：中油 mainprodlistprice OpenData
     */
    private fun parseCpcMainProdOpenData(rawText: String, cpc: JSONObject) {
        val arr = extractJsonArray(rawText)
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val prodName = obj.optString("產品名稱", obj.optString("ProdName", "")).trim()
            val rawPrice = obj.optString("參考牌價_金額", obj.optString("參考牌價", obj.optString("Price", ""))).trim()
            val price = formatPriceNum(rawPrice)
            val dt = obj.optString("牌價生效時間", obj.optString("牌價生效日期", obj.optString("PriceUpdate", ""))).trim()
            if (dt.isNotBlank() && !cpc.has("effectiveDate")) cpc.put("effectiveDate", dt)
            if (prodName.isBlank() || price.isBlank()) continue

            when {
                prodName.contains("92") && !cpc.has("g92") -> cpc.put("g92", price)
                prodName.contains("95") && !cpc.has("g95") -> cpc.put("g95", price)
                prodName.contains("98") && !cpc.has("g98") -> cpc.put("g98", price)
                prodName.contains("超級柴油") && !cpc.has("diesel") -> cpc.put("diesel", price)
            }
        }
    }

    /**
     * 解析經濟部能源署「汽柴油參考零售價」正式表格頁：
     * https://www2.moeaea.gov.tw/oil111/Gasoline/RetailPrice
     * 每一列包含：施行日期、中油施行時間、中油(92,95,98,超柴)、台塑施行時間、台塑(92,95,98,超柴)
     */
    private fun fetchMoeaeaRetailPriceTable(cpc: JSONObject, fpcc: JSONObject) {
        val doc = Jsoup.connect("https://www2.moeaea.gov.tw/oil111/Gasoline/RetailPrice")
            .userAgent(UA)
            .timeout(15000)
            .get()

        val priceRegex = Regex("""^\d{2}\.\d{1,2}$""")
        val dateRegex = Regex("""\d{3,4}[/.-]\d{1,2}[/.-]\d{1,2}""")

        for (tr in doc.select("table tbody tr, table tr")) {
            val cells = tr.select("td").map { it.text().trim() }
            if (cells.size < 9) continue
            val dateCell = dateRegex.find(cells[0])?.value ?: continue
            val prices = cells.filter { priceRegex.matches(it) }
            if (prices.size >= 8) {
                if (!cpc.has("g92")) cpc.put("g92", prices[0])
                if (!cpc.has("g95")) cpc.put("g95", prices[1])
                if (!cpc.has("g98")) cpc.put("g98", prices[2])
                if (!cpc.has("diesel")) cpc.put("diesel", prices[3])
                if (!cpc.has("effectiveDate")) cpc.put("effectiveDate", dateCell)
                if (!cpc.has("source")) cpc.put("source", "經濟部能源署")

                if (!fpcc.has("g92")) fpcc.put("g92", prices[4])
                if (!fpcc.has("g95")) fpcc.put("g95", prices[5])
                if (!fpcc.has("g98")) fpcc.put("g98", prices[6])
                if (!fpcc.has("diesel")) fpcc.put("diesel", prices[7])
                fpcc.put("effectiveDate", dateCell)
                return
            }
        }
    }

    /**
     * 備援解析：經濟部能源署首頁「最新油品參考零售價格」區塊
     * 嚴格從「最新油品參考零售價格」切入，避免誤抓前方的「中油指標原油價格」
     */
    private fun fetchMoeaeaHomeFallback(cpc: JSONObject, fpcc: JSONObject) {
        val doc = Jsoup.connect("https://www2.moeaea.gov.tw/oil111/")
            .userAgent(UA)
            .timeout(15000)
            .get()
        val fullText = doc.text()
        val anchorIdx = fullText.indexOf("最新油品參考零售價格")
        if (anchorIdx < 0) return

        val sub = fullText.substring(anchorIdx, minOf(fullText.length, anchorIdx + 900))
        // 抓出「92 無鉛汽油 XX.X 元/公升」等全部配對，第一組 4 個是台灣中油，第二組 4 個是台塑石化
        val all92 = Regex("""92\s*無鉛汽油\s*(\d{2}\.\d{1,2})""").findAll(sub).map { it.groupValues[1] }.toList()
        val all95 = Regex("""95\+?\s*無鉛汽油\s*(\d{2}\.\d{1,2})""").findAll(sub).map { it.groupValues[1] }.toList()
        val all98 = Regex("""98\s*無鉛汽油\s*(\d{2}\.\d{1,2})""").findAll(sub).map { it.groupValues[1] }.toList()
        val allD = Regex("""超級柴油\s*(\d{2}\.\d{1,2})""").findAll(sub).map { it.groupValues[1] }.toList()

        if (all92.isNotEmpty() && !cpc.has("g92")) cpc.put("g92", all92[0])
        if (all95.isNotEmpty() && !cpc.has("g95")) cpc.put("g95", all95[0])
        if (all98.isNotEmpty() && !cpc.has("g98")) cpc.put("g98", all98[0])
        if (allD.isNotEmpty() && !cpc.has("diesel")) cpc.put("diesel", allD[0])
        if (cpc.has("g92") && !cpc.has("source")) cpc.put("source", "經濟部能源署")

        if (all92.size >= 2 && !fpcc.has("g92")) fpcc.put("g92", all92[1])
        if (all95.size >= 2 && !fpcc.has("g95")) fpcc.put("g95", all95[1])
        if (all98.size >= 2 && !fpcc.has("g98")) fpcc.put("g98", all98[1])
        if (allD.size >= 2 && !fpcc.has("diesel")) fpcc.put("diesel", allD[1])
    }

    fun fetchAllAsJson(): JSONObject {
        val result = JSONObject()
        val cpc = JSONObject()
        val fpcc = JSONObject()
        val news = JSONObject()

        // 1. 台灣中油官方 OpenData（主來源：sixtypeoillistprice）
        try {
            val raw = httpGet("https://vipmbr.cpc.com.tw/opendata/sixtypeoillistprice")
            parseCpcSixTypeOpenData(raw, cpc)
            if (cpc.has("g92")) cpc.put("source", "台灣中油 OpenData")
        } catch (e: Exception) {
            cpc.put("openDataError", e.message ?: "中油 OpenData 連線異常")
        }

        // 2. 台灣中油官方 OpenData（第二備援：mainprodlistprice）
        if (!cpc.has("g92")) {
            try {
                val raw2 = httpGet("https://vipmbr.cpc.com.tw/opendata/mainprodlistprice")
                parseCpcMainProdOpenData(raw2, cpc)
                if (cpc.has("g92")) cpc.put("source", "中油主產品牌價")
            } catch (_: Exception) {
            }
        }

        // 3. 經濟部能源署「汽柴油參考零售價」正式表格（同步補齊台塑與中油）
        try {
            fetchMoeaeaRetailPriceTable(cpc, fpcc)
        } catch (e: Exception) {
            fpcc.put("tableError", e.message ?: "能源署表格讀取異常")
        }

        // 4. 經濟部能源署首頁區塊備援
        if (!cpc.has("g92") || !fpcc.has("g92")) {
            try {
                fetchMoeaeaHomeFallback(cpc, fpcc)
            } catch (e: Exception) {
                fpcc.put("error", e.message ?: "能源署首頁讀取異常")
            }
        }

        // 5. 台灣中油最新調價新聞稿（供首頁預告與 18:00 推播）
        try {
            val newsDoc = Jsoup.connect("https://www.cpc.com.tw/News2.aspx?n=28&sms=8920")
                .userAgent(UA)
                .timeout(15000)
                .get()
            val links = newsDoc.select("a")
            for (link in links) {
                val title = link.text().trim()
                val isOilNews = (title.contains("汽油") || title.contains("柴油")) &&
                    (title.contains("調漲") || title.contains("調降") || title.contains("不調整") || title.contains("油價"))
                if (isOilNews && title.length >= 10) {
                    val href = link.absUrl("href")
                    news.put("title", title)
                    news.put("url", href)

                    try {
                        val detailDoc = Jsoup.connect(href).userAgent(UA).timeout(15000).get()
                        val body = detailDoc.text()
                        Regex("""92無鉛汽油(?:每公升)?(?:新台幣)?(\d{2}\.\d)元""").find(body)?.let {
                            news.put("next92", it.groupValues[1])
                        }
                        Regex("""95無鉛汽油(?:每公升)?(?:新台幣)?(\d{2}\.\d)元""").find(body)?.let {
                            news.put("next95", it.groupValues[1])
                        }
                        Regex("""98無鉛汽油(?:每公升)?(?:新台幣)?(\d{2}\.\d)元""").find(body)?.let {
                            news.put("next98", it.groupValues[1])
                        }
                        Regex("""超級柴油(?:每公升)?(?:新台幣)?(\d{2}\.\d)元""").find(body)?.let {
                            news.put("nextDiesel", it.groupValues[1])
                        }
                        Regex("""(\d{3,4}[/-]\d{1,2}[/-]\d{1,2})""").find(body)?.let {
                            news.put("date", it.groupValues[1])
                        }
                    } catch (_: Exception) {
                    }
                    break
                }
            }
        } catch (e: Exception) {
            news.put("error", e.message ?: "新聞稿讀取失敗")
        }

        if (!cpc.has("g92") && news.has("next92")) {
            cpc.put("g92", news.optString("next92"))
            cpc.put("g95", news.optString("next95"))
            cpc.put("g98", news.optString("next98"))
            cpc.put("diesel", news.optString("nextDiesel"))
            cpc.put("source", "中油新聞稿")
        }

        result.put("cpc", cpc)
        result.put("fpcc", fpcc)
        result.put("news", news)
        result.put("fetchedAt", System.currentTimeMillis())
        return result
    }
}
