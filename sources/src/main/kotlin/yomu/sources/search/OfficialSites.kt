package yomu.sources.search

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The only sites the app ever sends anyone to. Lookup services also list sites that are not the publisher's, some
 * labelled and some not, so a link needs both the right kind and a site on this list. Add a site only when its owner
 * publishes the comics or sells them for the publisher. Hosts are written out in full, only "www." and "m." are left off, because
 * the same names also carry forums and blogs where anybody can put up a page.
 */
private val SITES = mapOf(
    "webtoons.com" to "WEBTOON",
    "tapas.io" to "Tapas",
    "tappytoon.com" to "Tappytoon",
    "app.tappytoon.com" to "Tappytoon",
    "lezhinus.com" to "Lezhin",
    "lezhin.com" to "Lezhin",
    "manta.net" to "Manta",
    "comikey.com" to "Comikey",
    "br.comikey.com" to "Comikey",
    "comic.naver.com" to "NAVER WEBTOON",
    "series.naver.com" to "NAVER Series",
    "page.kakao.com" to "KakaoPage",
    "webtoon.kakao.com" to "Kakao Webtoon",
    "piccoma.com" to "Piccoma",
    "mangaplus.shueisha.co.jp" to "MANGA Plus",
    "viz.com" to "VIZ",
    "kmanga.kodansha.com" to "K MANGA",
    "kodansha.us" to "Kodansha",
    "bookwalker.jp" to "BOOK WALKER",
    "global.bookwalker.jp" to "BOOK WALKER",
    "yenpress.com" to "Yen Press",
    "sevenseasentertainment.com" to "Seven Seas",
    "darkhorse.com" to "Dark Horse",
    "digital.darkhorse.com" to "Dark Horse",
    "j-novel.club" to "J-Novel Club",
)

private val READ_OR_BUY = setOf("webplatform", "retailer", "publisher")

/** Null for everything that is not a plain https link of the right kind to a site on the list. */
internal fun officialPlace(url: String, kind: String?, language: String?): OfficialPlace? {
    if (kind !in READ_OR_BUY) return null
    val address = url.toHttpUrlOrNull() ?: return null
    if (!address.isHttps || address.port != 443 || address.username.isNotEmpty() || address.password.isNotEmpty()) return null
    val site = SITES[address.host.removePrefix("www.").removePrefix("m.")] ?: return null
    // Written out again from what was just checked, so a browser cannot read the original another way.
    return OfficialPlace(site, address.toString(), language?.ifBlank { null })
}
