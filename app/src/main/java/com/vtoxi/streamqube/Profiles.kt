package com.vtoxi.streamqube

/** How a whole profile is downloaded: its name, what to keep, how many of the newest posts, and whether to skip ones already saved. */
data class ProfileOptions(val name: String, val kind: Int = BOTH, val limit: Int = 0, val skipSaved: Boolean = true) {
    fun encode() = listOf(kind, limit, if (skipSaved) 1 else 0, name.replace('|', '_')).joinToString("|")

    companion object {
        const val BOTH = 0
        const val VIDEOS = 1
        const val IMAGES = 2

        fun decode(text: String?): ProfileOptions? {
            val parts = text?.split('|', limit = 4) ?: return null
            if (parts.size != 4) return null
            return ProfileOptions(parts[3], parts[0].toIntOrNull() ?: BOTH, parts[1].toIntOrNull() ?: 0, parts[2] == "1")
        }
    }
}

private fun parts(url: String): Pair<String, List<String>> {
    val address = url.substringAfter("://").substringBefore('#')
    val host = address.substringBefore('/').substringBefore('?').lowercase().removePrefix("www.").removePrefix("m.").removePrefix("mobile.")
    val path = address.substringAfter('/', "").substringBefore('?').split('/').filter { it.isNotEmpty() }
    return host to path
}

private val NOT_A_NAME = setOf(
    "p", "reel", "reels", "tv", "stories", "explore", "accounts", "direct", "watch", "share", "story.php", "photo.php", "groups",
    "home", "i", "search", "notifications", "messages", "settings", "hashtag", "login", "video", "videos", "pin", "channel", "c", "user",
)

/** True for a link to a whole account, channel, page, board or list, rather than one post. */
fun isProfileUrl(url: String): Boolean {
    val (host, path) = parts(url)
    val first = path.firstOrNull()?.lowercase() ?: return false
    return when {
        host == "youtube.com" -> first.startsWith("@") || first in setOf("channel", "c", "user") || first == "playlist" && "list=" in url
        host == "instagram.com" -> first !in NOT_A_NAME && path.size <= 2 && (path.size == 1 || path[1] in setOf("reels", "tagged"))
        host == "tiktok.com" -> first.startsWith("@") && path.size == 1
        host == "x.com" || host == "twitter.com" -> first !in NOT_A_NAME && (path.size == 1 || path.size == 2 && path[1] == "media")
        host == "facebook.com" -> first !in NOT_A_NAME && (path.size == 1 || path.size == 2 && path[1] in setOf("videos", "reels"))
        host == "reddit.com" -> (first in setOf("user", "u", "r")) && path.size in 2..3 && "comments" !in path
        host.startsWith("pinterest.") -> first !in NOT_A_NAME && path.size in 1..2
        host == "twitch.tv" -> first !in NOT_A_NAME && (path.size == 1 || path.size == 2 && path[1] in setOf("videos", "clips"))
        host == "vk.com" || host == "vk.ru" || host == "vkvideo.ru" -> first == "video" && path.getOrNull(1)?.startsWith("@") == true || Regex("""videos-?\d+""").matches(first)
        host == "soundcloud.com" -> first !in NOT_A_NAME && (path.size == 1 || path.size == 2 && path[1] in setOf("tracks", "sets", "albums"))
        host == "vimeo.com" -> first !in setOf("watch", "channels", "categories") && first.toLongOrNull() == null && path.size == 1
        host == "linkedin.com" -> first in setOf("in", "company") && path.size >= 2
        else -> false
    }
}

/** The site's name as people write it. */
fun platformOf(url: String): String {
    val (host, _) = parts(url)
    return when {
        host == "youtube.com" || host == "youtu.be" -> "YouTube"
        host == "instagram.com" -> "Instagram"
        host == "tiktok.com" -> "TikTok"
        host == "x.com" || host == "twitter.com" -> "X"
        host == "facebook.com" || host == "fb.watch" -> "Facebook"
        host == "reddit.com" -> "Reddit"
        host.startsWith("pinterest.") -> "Pinterest"
        host == "twitch.tv" -> "Twitch"
        host.startsWith("vk") -> "VK"
        host == "soundcloud.com" -> "SoundCloud"
        host == "vimeo.com" -> "Vimeo"
        host == "linkedin.com" -> "LinkedIn"
        else -> host.substringBeforeLast('.').substringAfterLast('.').replaceFirstChar { it.uppercase() }
    }
}

/** A name for the profile from its address alone, such as @name or r/name, for before the site has answered. */
fun profileSlug(url: String): String {
    val (_, path) = parts(url)
    val first = path.firstOrNull().orEmpty()
    val name = when {
        first in setOf("channel", "c", "user", "u", "r", "in", "company") -> "${if (first == "r") "r/" else ""}${path.getOrElse(1) { first }}"
        first == "video" -> path.getOrElse(1) { first }
        first == "playlist" -> url.substringAfter("list=").substringBefore('&')
        else -> first
    }
    return safeName(name).ifEmpty { "profile" }
}

/** Safe as a folder name on every phone. */
fun safeName(text: String): String = text.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").trim().trimStart('.').take(80)

/** Download/StreamQube/<Platform>/<profile>/Videos or Images. */
fun profileFolder(platform: String, name: String, fileName: String): String {
    val image = fileName.substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg", "png", "webp", "gif", "heic")
    return "${safeName(platform)}/${safeName(name).ifEmpty { "profile" }}/${if (image) "Images" else "Videos"}"
}

/** Plain words for what stopped a profile download. Null when the error says nothing more specific. */
fun profileProblem(error: String): String? = when {
    "HTTP Error 429" in error || "rate-limit" in error.lowercase() || "rate limit" in error.lowercase() ->
        "The site is limiting requests. Everything saved so far is kept; try again later."
    "Unsupported URL" in error -> "This site's profile download is not supported right now."
    "private" in error.lowercase() && "account" in error.lowercase() -> "This account is private."
    needsSignIn(error) -> "This profile needs you to be signed in. Sign in under Settings > Accounts, then retry."
    else -> null
}
