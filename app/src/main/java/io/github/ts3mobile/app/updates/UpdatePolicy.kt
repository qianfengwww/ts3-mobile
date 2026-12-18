package io.github.ts3mobile.app.updates

import io.github.ts3mobile.app.BuildConfig
import java.net.URI

internal val UPDATE_REPOSITORY: String = BuildConfig.UPDATE_REPOSITORY
internal val RELEASES_PAGE_URL: String = "https://github.com/$UPDATE_REPOSITORY/releases"
internal val STABLE_RELEASE_API: String = "https://api.github.com/repos/$UPDATE_REPOSITORY/releases/latest"
internal val ALL_RELEASES_API: String = "https://api.github.com/repos/$UPDATE_REPOSITORY/releases?per_page=100"
internal const val OFFICIAL_APPLICATION_ID = "io.github.ts3mobile.app"

internal enum class UpdateCompatibility { MATCHING_INSTALL, DIFFERENT_INSTALL, ANDROID_TOO_OLD }

/** One user-initiated check shares this budget across every request it makes. */
internal const val UPDATE_CHECK_BUDGET_NANOS = 20_000_000_000L

/** No single request may consume the whole budget, so a later request can still run. */
internal const val UPDATE_REQUEST_CAP_NANOS = 10_000_000_000L

internal fun UpdateRelease.isNewerThan(installed: InstalledAppVersion): Boolean = versionCode > installed.code

internal fun UpdateRelease.compatibilityWith(installed: InstalledAppVersion): UpdateCompatibility =
    when {
        installed.sdk < minSdk -> UpdateCompatibility.ANDROID_TOO_OLD
        installed.applicationId != OFFICIAL_APPLICATION_ID ||
            certificates != installed.certificates.map(String::lowercase).toSet() -> UpdateCompatibility.DIFFERENT_INSTALL
        else -> UpdateCompatibility.MATCHING_INSTALL
    }

/** Only fixed repository destinations become clickable; release descriptions never supply navigation. */
internal fun isOfficialReleasePage(
    url: String,
    repository: String = UPDATE_REPOSITORY,
): Boolean {
    if (!isValidRepositorySlug(repository)) return false
    val uri = secureUri(url) ?: return false
    return uri.host == "github.com" && uri.rawQuery == null &&
        (uri.path == "/$repository/releases" || uri.path.startsWith("/$repository/releases/tag/"))
}

internal fun isOfficialReleaseAsset(
    url: String,
    tag: String,
    filename: String,
    repository: String = UPDATE_REPOSITORY,
): Boolean {
    if (!isValidRepositorySlug(repository)) return false
    if (!tag.matches(Regex("v?[0-9]+\\.[0-9]+\\.[0-9]+(?:[-+][A-Za-z0-9.-]+)?"))) return false
    if (!filename.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}"))) return false
    val uri = secureUri(url) ?: return false
    return uri.host == "github.com" && uri.rawQuery == null &&
        uri.path == "/$repository/releases/download/$tag/$filename"
}

internal fun isTrustedUpdateRedirect(
    url: String,
    repository: String = UPDATE_REPOSITORY,
): Boolean {
    if (!isValidRepositorySlug(repository)) return false
    val uri = secureUri(url) ?: return false
    return when (uri.host) {
        "release-assets.githubusercontent.com", "objects.githubusercontent.com" -> true
        "github.com" -> uri.path.startsWith("/$repository/releases/download/")
        "api.github.com" ->
            uri.path == "/repos/$repository/releases" ||
                uri.path.startsWith("/repos/$repository/releases/")
        else -> false
    }
}

private fun isValidRepositorySlug(repository: String): Boolean =
    repository.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) &&
        !repository.split('/').any { it == "." || it == ".." }

private fun secureUri(url: String): URI? =
    try {
        URI(url).takeIf {
            it.scheme == "https" && it.path != null && it.rawUserInfo == null && it.rawFragment == null && it.port in listOf(-1, 443) &&
                !it.path.orEmpty().split('/').any { segment -> segment == "." || segment == ".." }
        }
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: java.net.URISyntaxException) {
        null
    }
