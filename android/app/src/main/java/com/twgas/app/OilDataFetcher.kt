package com.twgas.app

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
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
        throw RuntimeException("連線失敗")
    }

    private fun extractCompanyPricesFromMoeaea(doc: Document, companyKeyword: String, excludeKeyword: String, target: JSONObject) {
        val priceRegex = Regex("""\b\d{2}\.\d{1,2}\b""")
        val tables = doc.select("table")

        // 策略 A：橫列為公司（一列含 92/95/98/柴油 4 個價格）
        for (table in tables) {
            val tText = table.text()
            if (tText.contains(companyKeyword) && tText.contains("92")) {
                val rows = table.select("tr")
                for (row in rows) {
                    if (row.select("tr").size > 1) continue
                    val rText = row.text()
                    if (rText.contains(companyKeyword) && !rText.contains(excludeKeyword)) {
                        val nums = priceRegex.findAll(rText).map { it.value }.toList()
                        if (nums.size >= 4) {
                            target.put("g92", nums[0])
                            target.put("g95", nums[1])
                            target.put("g98", nums[2])
                            target.put("diesel", nums[3])
                            return
                        }
                    }
                }
            }
        }

        // 策略 B：縱欄為公司、橫列為油品（92 / 95 / 98 / 柴油）
        for (table in tables) {
            val rows = table.select("tr")
            var colIdx = -1
            for (row in rows) {
                val cells = row.select("th, td")
                cells.forEachIndexed { idx, cell ->
                    if (cell.text().contains(companyKeyword)) colIdx = idx
                }
                if (colIdx >= 0) break
            }
            if (colIdx >= 0) {
                for (row in rows) {
                    val cells = row.select("th, td")
                    if (cells.size > colIdx) {
                        val label = row.text()
                        val valNum = priceRegex.find(cells[colIdx].text())?.value ?: continue
                        when {
                            label.contains("92") && !target.has("g92") -> target.put("g92", valNum)
                            label.contains("95") && !target.has("g95") -> target.put("g95", valNum)
                            label.contains("98") && !target.has("g98") -> target.put("g98", valNum)
                            label.contains("柴油") && !target.has("diesel") -> target.put("diesel", valNum)
                        }
                    }
                }
                if (target.has("g92")) return
            }
        }

        // 策略 C：純文字關鍵字區塊比對
        val fullText = doc.text()
        val section = Regex("""${Regex.escape(companyKeyword)}[\s\S]{0,180}""").find(fullText)?.value ?: ""
        val nums = priceRegex.findAll(section).map { it.value }.toList()
        if (nums.size >= 4) {
            target.put("g92", nums[0])
            target.put("g95", nums[1])
            target.put("g98", nums[2])
            target.put("diesel", nums[3])
        }
    }

    private fun parseCpcOpenData(rawText: String, cpc: JSONObject) {
        val trimmed = rawText.trimStart('\uFEFF').trim()
        val arr: JSONArray = when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            trimmed.startsWith("{") -> {
                val root = JSONObject(trimmed)
                var found: JSONArray? = null
                val keys = root.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = root.opt(k)
                    if (v is JSONArray) {
                        found = v
                        break
                    }
                }
                found ?: JSONArray()
            }
            else -> JSONArray()
        }

        var effectiveDate = ""
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            var name = ""
            var price = ""
            var dt = ""

            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val kl = k.lowercase()
                val v = obj.optString(k, "").trim()
                if (v.isBlank()) continue

                if (name.isBlank() && (k.contains("名稱") || k.contains("品名") || kl.contains("prodname") || kl == "name")) {
                    name = v
                } else if (price.isBlank() && (k.contains("牌價") || k.contains("價格") || kl.contains("price")) && Regex("""^\d{2}(\.\d+)?$""").matches(v)) {
                    price = v
                } else if (dt.isBlank() && (k.contains("生效") || k.contains("時間") || k.contains("日期") || kl.contains("update") || kl.contains("date"))) {
                    dt = v
                }
            }

            if (dt.isNotBlank() && effectiveDate.isBlank()) effectiveDate = dt
            if (name.isBlank() || price.isBlank()) continue

            when {
                name.contains("92") -> cpc.put("g92", price)
                name.contains("95") -> cpc.put("g95", price)
                name.contains("98") -> cpc.put("g98", price)
                name.contains("柴油") -> cpc.put("diesel", price)
            }
        }
        if (effectiveDate.isNotBlank()) cpc.put("effectiveDate", effectiveDate)
    }

    fun fetchAllAsJson(): JSONObject {
        val result = JSONObject()
        val cpc = JSONObject()
        val fpcc = JSONObject()
        val news = JSONObject()

        // 1. 優先讀取台灣中油 OpenData JSON
        try {
            val raw = httpGet("https://vipmbr.cpc.com.tw/opendata/sixtypeoillistprice")
            parseCpcOpenData(raw, cpc)
            if (cpc.has("g92")) {
                cpc.put("source", "台灣中油 OpenData")
            }
        } catch (e: Exception) {
            cpc.put("openDataError", e.message ?: "中油 OpenData 連線異常")
        }

        // 2. 讀取經濟部能源署首頁（取得台塑石化牌價，並同步作為中油備援確保必有資料）
        try {
            val doc = Jsoup.connect("https://www2.moeaea.gov.tw/oil111/")
                .userAgent(UA)
                .timeout(15000)
                .get()

            extractCompanyPricesFromMoeaea(doc, "台塑", "中油", fpcc)
            if (!fpcc.has("g92")) {
                extractCompanyPricesFromMoeaea(doc, "台塑石化", "中油", fpcc)
            }

            if (!cpc.has("g92") || !cpc.has("g95")) {
                val cpcFallback = JSONObject()
                extractCompanyPricesFromMoeaea(doc, "中油", "台塑", cpcFallback)
                if (!cpcFallback.has("g92")) {
                    extractCompanyPricesFromMoeaea(doc, "台灣中油", "台塑", cpcFallback)
                }
                for (k in listOf("g92", "g95", "g98", "diesel")) {
                    if (!cpc.has(k) && cpcFallback.has(k)) {
                        cpc.put(k, cpcFallback.getString(k))
                    }
                }
                if (cpc.has("g92") && !cpc.has("source")) {
                    cpc.put("source", "經濟部能源署")
                }
            }

            // 嘗試擷取能源署公告日期
            if (!cpc.has("effectiveDate")) {
                Regex("""(\d{3,4}[/.-]\d{1,2}[/.-]\d{1,2})""").find(doc.text())?.let {
                    cpc.put("effectiveDate", it.groupValues[1])
                }
            }
        } catch (e: Exception) {
            fpcc.put("error", e.message ?: "能源署資料讀取失敗")
        }

        // 3. 台灣中油最新調價新聞稿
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
                        Regex("""92無鉛汽油(?:每公升)?(\d{2}\.\d)元""").find(body)?.let {
                            news.put("next92", it.groupValues[1])
                        }
                        Regex("""95無鉛汽油(?:每公升)?(\d{2}\.\d)元""").find(body)?.let {
                            news.put("next95", it.groupValues[1])
                        }
                        Regex("""98無鉛汽油(?:每公升)?(\d{2}\.\d)元""").find(body)?.let {
                            news.put("next98", it.groupValues[1])
                        }
                        Regex("""超級柴油(?:每公升)?(\d{2}\.\d)元""").find(body)?.let {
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

        // 若前兩者皆未抓到中油價格但新聞稿已有公告牌價，做最終備援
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
