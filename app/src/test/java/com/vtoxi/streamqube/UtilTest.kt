package com.vtoxi.streamqube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class UtilTest {
    @Test fun findsLinkInShareText() {
        assertEquals("https://youtu.be/abc?si=1", firstUrl("Watch this https://youtu.be/abc?si=1."))
        assertNull(firstUrl("no link"))
        assertNull(firstUrl(null))
    }

    @Test fun spotsSignInErrors() {
        assertTrue(needsSignIn("ERROR: [Instagram] x: This content isn't available to everyone"))
        assertFalse(needsSignIn("ERROR: [youtube] x: Use --cookies for the authentication"))
        assertFalse(needsSignIn("ERROR: network unreachable"))
    }

    @Test fun findsSignedInSites() {
        val cookies = netscapeCookies("instagram.com", "sessionid=abc") + netscapeCookies("x.com", "guest_id=1")
        assertEquals(listOf("Instagram"), signedIn(cookies))
        assertEquals(emptyList<String>(), signedIn(""))
        assertEquals(emptyList<String>(), signedIn(netscapeCookies("pinterest.com", "_auth=0")))
        assertEquals(listOf("VK"), signedIn(netscapeCookies("vk.com", "remixsid=abc")))
    }

    @Test fun renamesSafely() {
        assertEquals("trip.mp4", renamed("a.mp4", " trip "))
        assertEquals("trip.mp4", renamed("a.mp4", "trip.MP4"))
        assertEquals("_x_y.mp4", renamed("a.mp4", "../x/y"))
        assertNull(renamed("a.mp4", "  "))
    }

    @Test fun classifiesLinks() {
        assertEquals("Stories", category("https://www.instagram.com/stories/someone/123/", false))
        assertEquals("Reels", category("https://www.instagram.com/reel/abc/?x=1", false))
        assertEquals("Posts", category("https://www.instagram.com/p/abc/", false))
        assertEquals("Videos", category("https://vimeo.com/1", false))
        assertEquals("Audio", category("https://www.instagram.com/p/abc/", true))
    }

    @Test fun dropsOnlyCoverImages() {
        assertEquals(setOf("a.jpg"), coverImages(listOf("a.mp4", "a.jpg", "b.jpg")))
    }

    @Test fun namesByContentType() {
        assertEquals("01 Post by a [x].jpg", typedName("01 Video by a [x].jpg", "Posts"))
        assertEquals("Story by a [x].mp4", typedName("Video by a [x].mp4", "Stories"))
        assertEquals("Video by a [x].mp4", typedName("Video by a [x].mp4", "Videos"))
    }

    @Test fun toleratesOnlyPhotoErrors() {
        val photo = "ERROR: [Instagram] a: No video formats found!"
        assertTrue(onlyPhotoErrors("WARNING: x\n$photo\n$photo"))
        assertFalse(onlyPhotoErrors("$photo\nERROR: network unreachable"))
        assertFalse(onlyPhotoErrors("timed out"))
    }

    @Test fun spotsCopyLink() {
        assertTrue(isCopyLink(listOf("Copy link")))
        assertTrue(isCopyLink(listOf("Link copied to clipboard.")))
        assertFalse(isCopyLink(listOf("Share", "Send")))
        assertFalse(isCopyLink(listOf("a very long caption telling you to copy link " + "x".repeat(60))))
    }

    @Test fun comparesEngineVersions() {
        assertTrue(compareVersions("2026.11.23", "2026.9.30") > 0)
        assertTrue(compareVersions("2026.11.23.1", "2026.11.23") > 0)
        assertEquals(0, compareVersions("2026.11.23", "2026.11.23"))
        assertEquals("abc", checksumFor("def  yt-dlp.exe\nabc  yt-dlp\n", "yt-dlp"))
    }

    @Test fun dragSeekStaysInsideTheFile() {
        assertEquals(0L, dragSeek(10_000, -1f, 60_000))
        assertEquals(60_000L, dragSeek(10_000, 1f, 60_000))
        assertEquals(70_000L, dragSeek(10_000, 0.5f, 600_000))
        assertEquals(0L, dragSeek(0, 0.5f, -1))
    }

    @Test fun readsM3uPlaylists() {
        val text = "#EXTM3U\n#EXTINF:-1 tvg-name=\"a,b\" group-title=\"News\",World One\nhttp://x/1\n\nrtsp://x/two\nnot a url"
        assertEquals(listOf(Station("World One", "http://x/1", "News"), Station("two", "rtsp://x/two", "")), parseM3u(text))
        assertTrue(isStreamUrl("rtmp://host/live"))
        assertFalse(isStreamUrl("file:///etc/passwd"))
    }

    @Test fun readsChannelCountry() {
        val text = "#EXTINF:-1 tvg-id=\"AryNews.pk@SD\" group-title=\"News\",ARY\nhttps://x/a.m3u8"
        assertEquals("pk", parseM3u(text).single().country)
    }

    @Test fun spotsPlayableLinks() {
        assertTrue(looksPlayable("rtsp://host/live"))
        assertTrue(looksPlayable("https://x/a.m3u8?token=1"))
        assertFalse(looksPlayable("https://www.instagram.com/p/abc/"))
        assertEquals("http://l/i.png", parseM3u("#EXTINF:-1 tvg-logo=\"http://l/i.png\",A\nhttp://x/a").single().logo)
    }

    @Test fun recognisesAppFolders() {
        assertTrue(isAppFolder("Download/StreamQube/Reels"))
        assertTrue(isAppFolder("Download/Prism"))
        assertFalse(isAppFolder("Download/PrismOther"))
        assertFalse(isAppFolder("DCIM/Camera"))
    }

    @Test fun writesNetscapeCookies() {
        assertEquals(
            ".x.com\tTRUE\t/\tTRUE\t2147483647\ta\t1\n.x.com\tTRUE\t/\tTRUE\t2147483647\tb\tc=d\n",
            netscapeCookies("x.com", "a=1; b=c=d; junk")
        )
    }

    @Test fun picksFormatsByQuality() {
        assertEquals("res:720,vcodec:h264,acodec:aac", sortFor(720))
        assertEquals("res:1440,fps,acodec:aac", sortFor(1440))
        assertTrue(sortFor(0).startsWith("res,"))
    }

    @Test fun recognisesYouTube() {
        assertTrue(isYouTube("https://m.youtube.com/watch?v=x"))
        assertTrue(isYouTube("https://youtu.be/x"))
        assertFalse(isYouTube("https://notyoutube.org/x"))
    }

    @Test fun keepsFilesAfterPostprocessingErrors() {
        assertTrue(keepAfterError("https://youtu.be/x", "ERROR: Postprocessing: Conversion failed!"))
        assertFalse(keepAfterError("https://youtu.be/x", "ERROR: [youtube] x: Video unavailable"))
        assertTrue(keepAfterError("https://www.instagram.com/p/x/", "ERROR: [Instagram] x: No video formats found!"))
    }

    @Test fun spotsVideoPages() {
        assertTrue(isVideoPage("https://m.youtube.com/watch?v=abc"))
        assertTrue(isVideoPage("https://www.youtube.com/shorts/abc"))
        assertTrue(isVideoPage("https://www.instagram.com/reel/abc/"))
        assertTrue(isVideoPage("https://www.tiktok.com/@a/video/123"))
        assertFalse(isVideoPage("https://m.youtube.com/"))
        assertFalse(isVideoPage("https://www.instagram.com/"))
    }

    @Test fun turnsAddressBoxIntoTarget() {
        assertEquals("https://youtube.com", browserTarget("youtube.com"))
        assertEquals("https://x.com/a", browserTarget("https://x.com/a"))
        assertEquals("https://www.google.com/search?q=cat+videos", browserTarget("cat videos"))
    }

    @Test fun namesTheAppThatSavedAVideo() {
        assertEquals("WhatsApp", appForPath("/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Video/a.mp4"))
        assertEquals("Snaptube", appForPath("/snaptube/download/SnapTube Video/a.mp4"))
        assertEquals("Downloads", appForPath("/Download/a.mp4"))
        assertEquals("MyClips", appForPath("/MyClips/a.mp4"))
    }

    @Test fun classifiesFilesByExtension() {
        assertEquals(Kind.VIDEO, kindOf("a.MKV"))
        assertEquals(Kind.AUDIO, kindOf("a.opus"))
        assertEquals(Kind.ARCHIVE, kindOf("a.apk"))
        assertEquals(Kind.OTHER, kindOf("noextension"))
    }

    @Test fun spotsCopyLinkInOtherLanguages() {
        assertTrue(isCopyLink(listOf("Copiar enlace")))
        assertTrue(isCopyLink(listOf("Lien copié")))
        assertTrue(isCopyLink(listOf("لنک کاپی")))
    }

    @Test fun readsGuideDetails() {
        assertEquals("geonews.pk", guideKey("GeoNews.pk@SD"))
        assertEquals(0L, parseXmltvTime("19700101000000 +0000"))
        assertEquals("https://e.xml.gz", guideAddress("#EXTM3U x-tvg-url=\"https://e.xml.gz\"\n#EXTINF:-1,A\nhttp://a"))
        assertNull(guideAddress("#EXTM3U\n"))
    }

    @Test fun guessesCastTypes() {
        assertEquals("application/x-mpegURL", castMimeType("http://a/b.m3u8?x=1"))
        assertEquals("audio/mpeg", castMimeType("http://a/b.mp3"))
    }

    @Test fun readsRanges() {
        assertEquals(0L..99L, parseRange("bytes=0-99", 1000))
        assertEquals(500L..999L, parseRange("bytes=500-", 1000))
        assertEquals(900L..999L, parseRange("bytes=-100", 1000))
        assertNull(parseRange("bytes=2000-", 1000))
        assertNull(parseRange(null, 1000))
    }

    @Test fun readsTimes() {
        assertEquals(83_450L, ffmpegTime("frame= 10 time=00:01:23.45 bitrate=1"))
        assertEquals(90_000L, parseClock("1:30"))
        assertEquals(45_000L, parseClock("45"))
        assertEquals(3_723_000L, parseClock("1:02:03"))
        assertNull(parseClock("abc"))
        assertEquals("1:02:03", clock(3_723_000))
    }

    @Test fun blocksAdHosts() {
        assertTrue(isAdHost("securepubads.g.doubleclick.net"))
        assertTrue(isAdHost("doubleclick.net"))
        assertFalse(isAdHost("www.youtube.com"))
        assertFalse(isAdHost("net"))
    }

    @Test fun listsChannelUploads() {
        assertEquals("https://www.youtube.com/@name/videos", Follow.listAddress("https://www.youtube.com/@name"))
        assertEquals("https://www.tiktok.com/@name", Follow.listAddress("https://www.tiktok.com/@name"))
    }

    @Test fun readsLinkedInPosts() {
        val img = "https://media.licdn.com/dms/image/v2/D4D22AQGabcdefghijk/feedshare-shrink_"
        val page = """<meta property="og:title" content="Ann B. on LinkedIn: Big news &amp; more | LinkedIn">
            <img data-delayed-url="${img}800/0/1700?e=1&amp;t=x"><img src="${img}2048_1536/0/1700?e=1&amp;t=y">
            <img src="https://media.licdn.com/dms/image/v2/C4E03AQxyzxyzxyzxyz/profile-displayphoto-shrink_100/0/1">"""
        val post = linkedInPost(page)
        assertEquals("Ann B. on LinkedIn: Big news & more", post.title)
        assertEquals(listOf("${img}2048_1536/0/1700?e=1&t=y"), post.images)
        assertNull(post.video)
        val video = linkedInPost(
            """<video data-sources="[{&quot;src&quot;:&quot;https://dms.licdn.com/playlist/vid/a/low&quot;,&quot;data-bitrate&quot;:200000},""" +
                """{&quot;src&quot;:&quot;https://dms.licdn.com/playlist/vid/a/high&quot;,&quot;data-bitrate&quot;:900000}]">"""
        )
        assertEquals("https://dms.licdn.com/playlist/vid/a/high", video.video)
        assertTrue(isLinkedIn("https://lnkd.in/abc") && isLinkedIn("https://www.linkedin.com/posts/x-1-abcd"))
        assertTrue(isLinkedInMedia("${img}800/0/1"))
        assertFalse(isLinkedIn("https://notlinkedin.com/x"))
    }

    @Test fun findsProfiles() {
        listOf(
            "https://www.youtube.com/@name", "https://youtube.com/channel/UC123", "https://www.youtube.com/playlist?list=PL1",
            "https://www.instagram.com/someone/", "https://www.tiktok.com/@someone", "https://x.com/someone", "https://twitter.com/someone/media",
            "https://www.facebook.com/somepage/videos", "https://www.reddit.com/r/videos/", "https://www.reddit.com/user/someone",
            "https://www.pinterest.com/someone/board/", "https://www.twitch.tv/someone/videos", "https://soundcloud.com/artist",
            "https://vimeo.com/someone", "https://www.linkedin.com/company/acme/", "https://vk.com/video/@club",
        ).forEach { assertTrue(it, isProfileUrl(it)) }
        listOf(
            "https://www.youtube.com/watch?v=abc", "https://youtu.be/abc", "https://www.instagram.com/p/abc/", "https://www.instagram.com/reel/abc/",
            "https://www.tiktok.com/@someone/video/123", "https://x.com/someone/status/1", "https://www.facebook.com/watch?v=1",
            "https://www.reddit.com/r/videos/comments/abc/title/", "https://www.pinterest.com/pin/123/", "https://www.twitch.tv/videos/123",
            "https://vimeo.com/76979871", "https://soundcloud.com/artist/song/extra/more", "https://example.com/someone",
        ).forEach { assertFalse(it, isProfileUrl(it)) }
    }

    @Test fun namesProfileFolders() {
        assertEquals("Instagram", platformOf("https://www.instagram.com/someone/"))
        assertEquals("X", platformOf("https://twitter.com/someone"))
        assertEquals("YouTube", platformOf("https://m.youtube.com/@name"))
        assertEquals("@name", profileSlug("https://www.youtube.com/@name/videos"))
        assertEquals("r_videos", profileSlug("https://www.reddit.com/r/videos/"))
        assertEquals("acme", profileSlug("https://www.linkedin.com/company/acme/"))
        assertEquals("Instagram/some_one/Images", profileFolder("Instagram", "some/one", "post 1.jpg"))
        assertEquals("TikTok/@a/Videos", profileFolder("TikTok", "@a", "clip.mp4"))
        assertEquals("profile", safeName("..").ifEmpty { "profile" })
        val options = ProfileOptions("Name | x", ProfileOptions.IMAGES, 25, false)
        assertEquals(ProfileOptions("Name _ x", ProfileOptions.IMAGES, 25, false), ProfileOptions.decode(options.encode()))
    }

    @Test fun keepsWatchOnlySitesWatchOnly() {
        assertTrue(isWatchOnly("https://tubitv.com/movies/123"))
        assertTrue(isWatchOnly("https://www.pbs.org/video/abc/"))
        assertFalse(isWatchOnly("https://archive.org/details/night_of_the_living_dead"))
        assertFalse(isWatchOnly("https://www.youtube.com/watch?v=abc"))
        assertTrue(isVideoPage("https://archive.org/details/night_of_the_living_dead"))
        assertFalse(isVideoPage("https://archive.org/details/movies"))
    }

    @Test fun explainsProfileProblems() {
        assertTrue(profileProblem("ERROR: HTTP Error 429: Too Many Requests")!!.contains("limiting"))
        assertTrue(profileProblem("ERROR: Unsupported URL: https://x")!!.contains("not supported"))
        assertNull(profileProblem("ERROR: something else"))
    }
}
