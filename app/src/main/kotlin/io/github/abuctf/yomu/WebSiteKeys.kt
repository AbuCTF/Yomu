package io.github.abuctf.yomu

import android.annotation.SuppressLint
import android.util.Base64
import android.webkit.JavascriptInterface
import android.content.Context
import android.os.SystemClock
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener
import yomu.sources.open.ComixSiteKeyMaterial
import yomu.sources.open.MangaFireSiteKeys
import yomu.sources.open.SiteKeyProvider
import yomu.sources.open.WebAnswer

/**
 * Reads the rotating Comix and MangaFire keys by running the partners' own small modules in a hidden WebView.
 * Only the key extraction runs there; all API requests, signing and decryption stay in the plain Kotlin sources.
 */
class WebSiteKeys(private val context: Context) : SiteKeyProvider {
    override suspend fun comix(baseUrl: String, secureScript: String): ComixSiteKeyMaterial? {
        val script = secureScript.replace("</script", "<\\/script")
        val html = """
            <!doctype html><html><head>
            <script>
            const keyHolders = new Set();
            Object.defineProperty = new Proxy(Object.defineProperty, {
                apply(define, self, args) {
                    const holder = Reflect.apply(define, self, args);
                    keyHolders.add(holder);
                    return holder;
                },
            });
            </script>
            <script type="module">$script</script>
            </head><body></body></html>
        """.trimIndent()
        val raw = load(baseUrl, html, FIND_COMIX_KEY, 20_000) ?: return null
        val parts = raw.split(',')
        if (parts.size < 2) return null
        val id = parts.first().trim().takeIf { it.isNotEmpty() } ?: return null
        val bytes = parts.drop(1).mapNotNull { it.trim().toIntOrNull()?.toByte() }.toByteArray()
        if (bytes.size != 1088) return null
        return ComixSiteKeyMaterial(id, bytes)
    }

    override suspend fun mangaFire(baseUrl: String, polyfillUrl: String): MangaFireSiteKeys? {
        val origin = baseUrl.trimEnd('/')
        val script = polyfillUrl.replace("'", "\\'")
        val page = """
            (async () => {
                try {
                    const keys = {};
                    const importKey = SubtleCrypto.prototype.importKey;
                    SubtleCrypto.prototype.importKey = function (format, key, algorithm) {
                        keys[algorithm.name ?? algorithm] = Array.from(new Uint8Array(key), (byte) => byte.toString(16).padStart(2, '0')).join('');
                        return importKey.apply(this, arguments);
                    };
                    const site = await import('$script');
                    const sign = Object.values(site).find((value) => typeof value === 'function' && value.length === 2);
                    const result = await sign({ url: '$origin/api/v2/me' }, (config) => config.url);
                    const prefix = new URL(result.url).searchParams.get('vrf').split('.')[0];
                    window.__keys = JSON.stringify({ prefix, sign: keys['HMAC'], data: keys['AES-GCM'] });
                } catch (e) {
                    window.__keysError = String(e);
                }
            })();
        """.trimIndent()
        val raw = loadAt(origin + "/robots.txt", page, "window.__keys || null", 20_000) ?: return null
        return runCatching {
            val json = JSONObject(raw)
            val prefix = json.getString("prefix")
            val sign = hex(json.getString("sign"))
            val data = hex(json.getString("data"))
            if (prefix.isBlank() || sign.size != 32 || data.size != 32) null else MangaFireSiteKeys(prefix, sign, data)
        }.getOrNull()
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    override suspend fun comixFetch(baseUrl: String, url: String, headers: Map<String, String>): WebAnswer? = withContext(Dispatchers.Main.immediate) {
        val web = WebView(context)
        try {
            web.settings.javaScriptEnabled = true
            web.settings.domStorageEnabled = true
            web.settings.allowFileAccess = false
            web.settings.allowContentAccess = false
            web.settings.userAgentString = MOBILE_AGENT
            val result = CompletableDeferred<String>()
            val bridge = object {
                @JavascriptInterface
                fun put(json: String) {
                    if (!result.isCompleted) result.complete(json)
                }
            }
            web.addJavascriptInterface(bridge, "YomuWeb")
            val headerJson = JSONObject().apply { headers.forEach { (name, value) -> put(name, value) } }.toString()
            val script = """
                (async () => {
                    try {
                        const r = await fetch(${JSONObject.quote(url)}, { headers: $headerJson, credentials: 'include' });
                        const b = new Uint8Array(await r.arrayBuffer());
                        let s = '';
                        for (let i = 0; i < b.length; i += 8192) s += String.fromCharCode.apply(null, b.subarray(i, i + 8192));
                        YomuWeb.put(JSON.stringify({
                            code: r.status,
                            headers: { 'x-enc': r.headers.get('x-enc') || '', 'x-build-id': r.headers.get('x-build-id') || '' },
                            body: btoa(s),
                        }));
                    } catch (e) {
                        YomuWeb.put(JSON.stringify({ error: String(e) }));
                    }
                })();
            """.trimIndent()
            web.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, pageUrl: String?) {
                    web.evaluateJavascript(script, null)
                }
            }
            web.loadUrl(baseUrl.trimEnd('/') + "/robots.txt")
            val raw = withTimeoutOrNull(30_000) { result.await() } ?: return@withContext null
            val json = runCatching { JSONObject(raw) }.getOrNull() ?: return@withContext null
            if (json.has("error")) return@withContext null
            val answerHeaders = json.optJSONObject("headers")
            val bytes = Base64.decode(json.optString("body"), Base64.DEFAULT)
            WebAnswer(
                json.optInt("code"),
                mapOf(
                    "x-enc" to (answerHeaders?.optString("x-enc") ?: ""),
                    "x-build-id" to (answerHeaders?.optString("x-build-id") ?: ""),
                ),
                bytes,
            )
        } catch (_: Exception) {
            null
        } finally {
            runCatching {
                web.stopLoading()
                web.destroy()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun loadAt(pageUrl: String, script: String, read: String, timeoutMs: Long): String? = withContext(Dispatchers.Main.immediate) {
        val web = WebView(context)
        try {
            web.settings.javaScriptEnabled = true
            web.settings.domStorageEnabled = true
            web.settings.allowFileAccess = false
            web.settings.allowContentAccess = false
            web.settings.userAgentString = MOBILE_AGENT
            val loaded = CompletableDeferred<Unit>()
            web.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (!loaded.isCompleted) loaded.complete(Unit)
                }
            }
            web.loadUrl(pageUrl)
            if (withTimeoutOrNull(10_000) { loaded.await() } == null) return@withContext null
            web.evaluateJavascript(script, null)
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            while (SystemClock.elapsedRealtime() < deadline) {
                val value = withTimeoutOrNull(1_500) {
                    suspendCancellableCoroutine<String?> { waiting ->
                        web.evaluateJavascript(read) { raw -> if (waiting.isActive) waiting.resume(parseString(raw)) }
                    }
                }
                if (!value.isNullOrBlank() && value != "null") return@withContext value
                delay(150)
            }
            null
        } catch (_: Exception) {
            null
        } finally {
            runCatching {
                web.stopLoading()
                web.destroy()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun load(baseUrl: String, html: String, read: String, timeoutMs: Long): String? = withContext(Dispatchers.Main.immediate) {
        val web = WebView(context)
        try {
            web.settings.javaScriptEnabled = true
            web.settings.domStorageEnabled = true
            web.settings.allowFileAccess = false
            web.settings.allowContentAccess = false
            web.settings.userAgentString = MOBILE_AGENT
            web.webViewClient = WebViewClient()
            web.loadDataWithBaseURL(baseUrl, html, "text/html", "utf-8", null)
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            while (SystemClock.elapsedRealtime() < deadline) {
                val value = withTimeoutOrNull(1_500) {
                    suspendCancellableCoroutine<String?> { waiting ->
                        web.evaluateJavascript(read) { raw -> if (waiting.isActive) waiting.resume(parseString(raw)) }
                    }
                }
                if (!value.isNullOrBlank() && value != "null") return@withContext value
                delay(150)
            }
            null
        } catch (_: Exception) {
            null
        } finally {
            runCatching {
                web.stopLoading()
                web.destroy()
            }
        }
    }

    private fun parseString(raw: String?): String? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return runCatching {
            when (val value = JSONTokener(raw).nextValue()) {
                is String -> value
                else -> null
            }
        }.getOrNull()
    }

    private fun hex(text: String): ByteArray {
        if (text.length % 2 != 0) return ByteArray(0)
        return ByteArray(text.length / 2) { i -> text.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    private companion object {
        const val MOBILE_AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36"
        const val FIND_COMIX_KEY = """
            (() => {
                for (const holder of keyHolders) {
                    for (const name of Object.getOwnPropertyNames(holder)) {
                        try {
                            const value = holder[name];
                            if (!value || typeof value !== 'object' || typeof value.kid !== 'string' || typeof value.material !== 'function') continue;
                            const material = value.material();
                            if (material && material.length === 1088) return [value.kid, ...material].join(',');
                        } catch (e) {
                            continue;
                        }
                    }
                }
                return null;
            })()
        """
    }
}
