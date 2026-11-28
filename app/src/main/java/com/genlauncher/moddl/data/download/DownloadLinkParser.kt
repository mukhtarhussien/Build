package com.genlauncher.moddl.data.download

/**
 * Direct port of GenLauncherNet/Utility/DownloadLinkParser.cs (`DownloadsLinkParser.ParseDownloadLink`).
 * Many mod authors paste a share-page link, not a direct-download link; the real client silently
 * rewrites the two hosts it knows about before requesting.
 */
object DownloadLinkParser {

    fun parseDownloadLink(link: String): String {
        var result = link
        if (result.contains("www.dropbox.com")) {
            result = result.replace("?dl=0", "?dl=1")
        }
        if (result.contains("https://onedrive.live.com")) {
            result = handleOneDriveLink(result)
        }
        return result
    }

    private fun handleOneDriveLink(link: String): String {
        if (link.contains("embed")) {
            return link.replace("embed", "download")
        }

        val parts = link.replace("https://onedrive.live.com/?", "").split("&")
        val cid = parts.firstOrNull { it.contains("cid=") }?.removePrefix("cid=")
        val authKey = parts.firstOrNull { it.contains("authkey=") }?.removePrefix("authkey=")
        val resid = parts.firstOrNull { it.contains("id=") && !it.contains("cid=") }?.removePrefix("id=")

        return "https://onedrive.live.com/download?cid=$cid&resid=$resid&authkey=$authKey"
    }
}
