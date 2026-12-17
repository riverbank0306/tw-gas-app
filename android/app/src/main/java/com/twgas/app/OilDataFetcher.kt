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
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("User-Agent", UA)
        }
        return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    fun fetchAllAsJson(): JSONObject {
        val result = JSONObject()
        val cpc = JSONObject()
        val fpcc = JSONObject()
        val news = JSONObject()

        // 1. 台灣中油官方六大油品牌價 OpenData JSON
        try {
            val raw = httpGet("https://vipmbr.cpc.com.tw/opendata/sixtypeoillistprice")
            val arr = JSONArray(raw)
            var effectiveDate = ""
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val name = obj.optString("產品名稱", obj.optString("ProdName", ""))
                val price = obj.optString("參考牌價", obj.optString("Price", ""))
                val dt = obj.optString("牌價生效時間", obj.optString("PriceUpdate", ""))
                if (dt.isNotBlank() && effectiveDate.isBlank()) effectiveDate = dt

                when {
                    name.contains("92無鉛") -> cpc.put("g92", price)
                    name.contains("95無鉛") -> cpc.put("g95", price)
                    name.contains("98無鉛") -> cpc.put("g98", price)
                    name.contains("超級柴油") -> cpc.put("diesel", price)
                }
            }
            cpc.put("effectiveDate", effectiveDate)
        } catch (e: Exception) {
            cpc.put("error", e.message ?: "中油資料讀取失敗")
        }

        // 2. 經濟部能源署首頁（台塑石化對照油價）
        try {
            val doc = Jsoup.connect("https://www2.moeaea.gov.tw/oil111/")
                .userAgent(UA)
                .timeout(15000)
                .get()
            val fullText = doc.text()
            val tables = doc.select("table")
            for (table in tables) {
                val tText = table.text()
                if (tText.contains("台塑") && tText.contains("92")) {
                    val rows = table.select("tr")
                    for (row in rows) {
                        val rText = row.text()
                        if (rText.contains("台塑")) {
                            val nums = Regex("""\d{2}\.\d""").findAll(rText).map { it.value }.toList()
                            if (nums.size >= 4) {
                                fpcc.put("g92", nums[0])
                                fpcc.put("g95", nums[1])
                                fpcc.put("g98", nums[2])
                                fpcc.put("diesel", nums[3])
                            }
                        }
                    }
                }
            }
            if (!fpcc.has("g92")) {
                val fpccSection = Regex("""台塑石化[\s\S]{0,160}""").find(fullText)?.value ?: ""
                val nums = Regex("""\d{2}\.\d""").findAll(fpccSection).map { it.value }.toList()
                if (nums.size >= 4) {
                    fpcc.put("g92", nums[0])
                    fpcc.put("g95", nums[1])
                    fpcc.put("g98", nums[2])
                    fpcc.put("diesel", nums[3])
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

        result.put("cpc", cpc)
        result.put("fpcc", fpcc)
        result.put("news", news)
        result.put("fetchedAt", System.currentTimeMillis())
        return result
    }
}
