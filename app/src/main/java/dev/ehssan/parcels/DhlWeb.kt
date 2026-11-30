package dev.ehssan.parcels

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONTokener
import java.net.URLEncoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Fallback for when there's no official DHL API key: loads the same public tracking page the
 * "Track on DHL" button already opens, in a hidden WebView (so its JavaScript actually runs and
 * fills in the result, like a real browser), then reads the rendered text for a delivered /
 * not-delivered word.
 *
 * This is unofficial and not guaranteed — DHL can change the page's wording or layout, or start
 * blocking automated visits, at any time. A null result just means "couldn't tell this time",
 * never an error to show the user.
 */
object DhlWeb {

    private const val TIMEOUT_MS = 20000L
    private const val SETTLE_MS = 5000L // give the page's own JS time to fetch and render the result

    private val deliveredWords = listOf("zugestellt", "delivered", "livré", "livre", "consegnato", "entregado")
    private val noShipmentWords = listOf("keine sendung", "not found", "no shipment", "ungültig", "invalid")

    /** Blocking — waits for the page to load and settle. Always call this off the main thread. */
    fun isDelivered(ctx: Context, tracking: String): Boolean? {
        val latch = CountDownLatch(1)
        var result: Boolean? = null
        val main = Handler(Looper.getMainLooper())
        main.post {
            var done = false
            var wv: WebView? = null
            fun finish(v: Boolean?) {
                if (done) return
                done = true
                result = v
                try {
                    wv?.stopLoading()
                    wv?.destroy()
                } catch (e: Exception) {
                }
                latch.countDown()
            }
            try {
                val w = WebView(ctx.applicationContext)
                wv = w
                w.settings.javaScriptEnabled = true
                w.settings.domStorageEnabled = true
                w.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        main.postDelayed({
                            view?.evaluateJavascript("document.body.innerText") { raw ->
                                val text = try {
                                    (JSONTokener(raw).nextValue() as? String) ?: ""
                                } catch (e: Exception) {
                                    ""
                                }
                                finish(interpret(text))
                            } ?: finish(null)
                        }, SETTLE_MS)
                    }
                }
                main.postDelayed({ finish(null) }, TIMEOUT_MS)
                val url = "https://www.dhl.com/de-de/home/tracking/tracking-parcel.html?submit=1&tracking-id=" +
                    URLEncoder.encode(tracking.trim(), "UTF-8")
                w.loadUrl(url)
            } catch (e: Exception) {
                finish(null)
            }
        }
        latch.await(TIMEOUT_MS + 5000, TimeUnit.MILLISECONDS)
        return result
    }

    private fun interpret(text: String): Boolean? {
        val t = text.lowercase()
        if (noShipmentWords.any { t.contains(it) }) return null
        return deliveredWords.any { t.contains(it) }
    }
}
