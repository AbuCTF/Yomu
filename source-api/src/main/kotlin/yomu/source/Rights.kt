package yomu.source

/** Why a series may be downloaded. */
enum class Permission { PUBLIC_DOMAIN, OPEN_LICENSE, CREATOR_SAYS_YES, BOUGHT, OWN_FILES, OWN_SERVER, UNKNOWN }

/**
 * The permission on record for a series. Without one nothing is downloaded.
 *
 * @property license short name, "CC-BY-4.0"
 * @property credit line to show with the comic and to write into an exported file
 * @property statedAt page where the permission is written down
 */
data class Rights(
    val permission: Permission,
    val license: String? = null,
    val licenseUrl: String? = null,
    val credit: String? = null,
    val statedAt: String? = null,
) {
    val mayDownload: Boolean get() = permission != Permission.UNKNOWN
}
