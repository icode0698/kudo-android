package com.kudo.android

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import com.kudo.android.data.Category
import com.kudo.android.data.CommunityDirectory
import com.kudo.android.data.CommunityRepository
import com.kudo.android.data.DiscourseClient
import com.kudo.android.data.DisplaySettings
import com.kudo.android.data.DirectoryTag
import com.kudo.android.data.GlassMode
import com.kudo.android.data.Member
import com.kudo.android.data.Post
import com.kudo.android.data.Topic
import com.kudo.android.data.TopicDetail
import com.kudo.android.data.TopicListStyle
import com.kudo.android.data.TopicTag
import com.kudo.android.ui.account.CommunityDirectoryScreen
import com.kudo.android.ui.account.CommunityDirectoryState
import com.kudo.android.ui.account.ProfileScreen
import com.kudo.android.ui.components.LocalTabNavigationStore
import com.kudo.android.ui.components.TabNavigationStore
import com.kudo.android.ui.feed.FeedPage
import com.kudo.android.ui.feed.FeedState
import com.kudo.android.ui.theme.KudoTheme
import com.kudo.android.ui.topic.ThreadPreviewPost
import com.kudo.android.ui.topic.TopicBottomBar
import com.kudo.android.ui.topic.TopicTopBar
import com.kudo.android.ui.topic.TopicPost
import com.kudo.android.ui.topic.TopicState
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * PR #12 / #13 作者 review 意见的 UI 回归。
 * 每条测试对应一笔修复，断言的是可见行为而非实现细节，避免把视觉契约拆到两处记录。
 */
class PrReviewRegressionUiTest {
    @get:Rule val compose = createComposeRule()

    private fun page(): FeedState = FeedState(filter = "latest", loading = false, accountId = 7,
        topics = (1..30).map {
            Topic(it, "latest 话题 $it", "位置缓存回归内容", null, 1, emptyList(), 0, 0, 0, "", "")
        })

    private fun directoryState() = CommunityDirectoryState(accountId = 7,
        directory = CommunityDirectory(7, "fixture",
            (0 until 40).map { Category(100 + it, "类别$it", "category-$it", "32c3c3", "", 1, "code") }.take(2),
            (0 until 40).map { Category(100 + it, "类别$it", "category-$it", "32c3c3", "", 1, "code") },
            listOf("公告", "原创").map { DirectoryTag(TopicTag(it)) }, true))

    // 12-1: 首页 / 分类 / 标签的「最新」共用 FeedPage，缓存键必须带页面范围，互不串位。
    @Test fun feedPositionCacheIsScopedPerPage() {
        val store = TabNavigationStore()
        var scope by mutableStateOf("home")
        compose.setContent { KudoTheme(DisplaySettings()) {
            CompositionLocalProvider(LocalTabNavigationStore provides store) {
                key(scope) {
                    FeedPage(page(), true, {}, {}, {}, {}, {}, {}, TopicListStyle.FEED, scrollScope = scope)
                }
            }
        } }
        compose.onNodeWithTag("feed-list-latest").performScrollToIndex(10)
        compose.waitForIdle()
        compose.runOnIdle { scope = "category:4" }
        compose.waitUntil(5000) { store.position("home:7:latest").first > 0 }
        compose.onNodeWithText("latest 话题 1").assertIsDisplayed()
        compose.onNodeWithTag("feed-list-latest").performScrollToIndex(4)
        compose.waitForIdle()
        compose.runOnIdle { scope = "home" }
        compose.waitUntil(5000) { store.position("category:4:7:latest").first > 0 }
        assertEquals(10, store.position("home:7:latest").first)
        assertEquals(4, store.position("category:4:7:latest").first)
        compose.onNodeWithText("latest 话题 11").assertIsDisplayed()
    }

    // 12-2: 回顶后离开必须写入 (0,0)，不能留下旧位置。
    @Test fun feedSavesTopPositionWhenLeavingAfterScrollingBack() {
        val store = TabNavigationStore()
        store.savePosition("home:7:latest", 10, 0)
        var scope by mutableStateOf("home")
        compose.setContent { KudoTheme(DisplaySettings()) {
            CompositionLocalProvider(LocalTabNavigationStore provides store) {
                key(scope) {
                    FeedPage(page(), true, {}, {}, {}, {}, {}, {}, TopicListStyle.FEED, scrollScope = scope)
                }
            }
        } }
        compose.onNodeWithText("latest 话题 11").assertIsDisplayed()
        compose.onNodeWithTag("feed-list-latest").performScrollToIndex(0)
        compose.waitForIdle()
        compose.runOnIdle { scope = "away" }
        compose.waitUntil(5000) { store.position("home:7:latest") == (0 to 0) }
        assertEquals(0 to 0, store.position("home:7:latest"))
    }

    // 12-3: 统计只在两项请求都成功时写缓存；失败下次进入仍会重试。
    @Test fun profileStatsAreCachedOnlyWhenBothRequestsSucceed() {
        val store = TabNavigationStore()
        val summaryOk = java.util.concurrent.atomic.AtomicBoolean(false)
        val summaryHits = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.encodedPath) {
                "/u/fixture.json" -> """{"user":{"id":42,"username":"fixture","name":"夹具","avatar_template":"","trust_level":1}}"""
                "/u/fixture/summary.json" -> {
                    summaryHits.incrementAndGet()
                    if (summaryOk.get()) """{"user_summary":{"days_visited":1,"posts_read_count":2,"likes_received":3,"post_count":4}}""" else ""
                }
                else -> error("Unexpected fixture request: ${request.url.encodedPath}")
            }
            val code = if (request.url.encodedPath.endsWith("summary.json") && !summaryOk.get()) 500 else 200
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
                .message(if (code == 200) "OK" else "failure")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val repository = CommunityRepository(DiscourseClient(object : com.kudo.android.data.SessionCookies {
            override fun get(url: String) = ""
            override fun set(url: String, cookie: String) = Unit
        }, baseUrl = "https://profile-review.test/".toHttpUrl(), http = http))
        var visible by mutableStateOf(true)
        compose.setContent { KudoTheme(DisplaySettings()) {
            CompositionLocalProvider(LocalTabNavigationStore provides store) {
                if (visible) ProfileScreen(Member(42, "fixture", "夹具", ""), {}, {}, {}, {}, repository = repository)
            }
        } }
        compose.waitUntil(5000) {
            compose.onAllNodesWithText("统计暂不可用 · 点击重试").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("统计暂不可用 · 点击重试").assertIsDisplayed()
        compose.runOnIdle { assertEquals(null, store.stats("profile:42:fixture:stats")) }
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
        summaryOk.set(true)
        compose.runOnIdle { visible = true }
        compose.waitUntil(5000) { store.stats("profile:42:fixture:stats") != null }
        assertEquals(42, store.stats("profile:42:fixture:stats")!!.member.id)
        assertEquals(2, summaryHits.get())
        http.dispatcher.executorService.shutdown()
    }

    // 12-4a: 停在首页内嵌目录时再次点击底栏「首页」，目录应回顶并刷新。
    @Test fun embeddedDirectoryReturnsToTopOnHomeTabReselect() {
        val store = TabNavigationStore()
        var active by mutableStateOf(false)
        var refreshes = 0
        compose.setContent { KudoTheme(DisplaySettings()) {
            CompositionLocalProvider(LocalTabNavigationStore provides store) {
                CommunityDirectoryScreen(directoryState(), { refreshes++ }, {}, {}, {}, {}, {},
                    inHome = true, parentActive = active, initialExpanded = "categories")
            }
        } }
        compose.onNodeWithTag("category-directory-list").performScrollToIndex(18)
        compose.waitForIdle()
        // 父页面不可见时 reselect 不应清掉目录位置、也不刷新。
        compose.runOnIdle { store.reselect(0) }
        compose.onNodeWithText("类别18").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, refreshes)
            active = true
        }
        compose.waitForIdle()
        compose.onNodeWithText("类别18").assertIsDisplayed()
        // 可见时再次点击底栏首页才回顶并刷新。
        compose.runOnIdle { store.reselect(0) }
        compose.waitUntil(5000) { refreshes > 0 && store.revision(0) > 0 }
        compose.onNodeWithText("类别0").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, refreshes) }
    }

    // 13-1: Boost 图标按自身权限变淡，不被弹窗冻结态叠加压暗。
    @Test fun boostIconFollowsItsOwnBusinessState() {
        val author = Member(8, "author", "作者", "", avatarDetailsLoaded = true)
        val post = Post(42, 2, author, "<p>楼层内容</p>", "2026-10-18T01:00:00Z", 0, false, null, null, true)
        val detail = TopicDetail(1, "测试话题", 1, listOf(post), listOf(post.id), false)
        var canBoost by mutableStateOf(false)
        compose.setContent { KudoTheme(DisplaySettings()) {
            TopicPost(post.copy(canBoost = canBoost), detail, TopicState(detail, false, viewerId = 99), true,
                {}, {}, {}, {}, {}, {}, {}, visuallyEnabled = true)
        } }
        val icon = compose.onNodeWithContentDescription("Boost 此帖子", useUnmergedTree = true)
        val withoutPermission = icon.inkScore()
        compose.runOnIdle { canBoost = true }
        val withPermission = icon.inkScore()
        assertTrue("无权 Boost 应更淡：$withoutPermission < $withPermission", withoutPermission < withPermission)
    }

    // 13-4: 主帖请求进行中，底栏 Boost 图标应随 busy 变淡。
    @Test fun bottomBoostIconDimsWhileOriginalPostRequestIsRunning() {
        val author = Member(8, "author", "作者", "", avatarDetailsLoaded = true)
        val post = Post(42, 1, author, "<p>主帖</p>", "2026-10-18T01:00:00Z", 0, false, null, null, true,
            canBoost = true)
        val detail = TopicDetail(1, "测试话题", 1, listOf(post), listOf(post.id), false)
        var busy by mutableStateOf(false)
        compose.setContent { KudoTheme(DisplaySettings()) {
            val state = TopicState(detail, false, viewerId = 99, busy = if (busy) setOf(post.id) else emptySet())
            TopicBottomBar(state, rememberLayerBackdrop(), GlassMode.TRANSLUCENT, true, {}, {}, {}, {}, {},
                visuallyEnabled = true)
        } }
        val icon = compose.onNodeWithContentDescription("Boost 主帖", useUnmergedTree = true)
        val whenIdle = icon.inkScore()
        compose.runOnIdle { busy = true }
        val whileBusy = icon.inkScore()
        assertTrue("主帖请求进行中应变淡：$whileBusy < $whenIdle", whileBusy < whenIdle)
    }

    // 13-2: 加载中返回键仍能点，亮度不应随全页 loading 调暗。
    @Test fun backIconKeepsBrightnessWhileLoading() {
        val detail = TopicDetail(1, "测试话题", 1, emptyList(), emptyList(), false)
        var loading by mutableStateOf(true)
        compose.setContent { KudoTheme(DisplaySettings()) {
            TopicTopBar(TopicState(detail, loading), true, {}, {}, {}, {})
        } }
        val icon = compose.onNodeWithContentDescription("返回", useUnmergedTree = true)
        val whileLoading = icon.inkScore()
        compose.runOnIdle { loading = false }
        val whenIdle = icon.inkScore()
        assertTrue("加载中返回键亮度应一致：$whileLoading vs $whenIdle", abs(whileLoading - whenIdle) < maxOf(1.0, whenIdle * 0.05))
    }

    // 13-3: 楼中楼点赞 / 回复图标只随业务态变淡，弹窗冻结只拦交互。
    @Test fun threadIconsFollowBusinessStateNotOverlayFreeze() {
        val author = Member(2, "root", "原评论作者", "", avatarDetailsLoaded = true)
        val root = Post(20, 2, author, "<p>原评论</p>", "2026-10-04T00:00:00Z", 2, false, null, 1, true)
        val nested = root.copy(id = 40, number = 4, replyTo = 3)
        val detail = TopicDetail(5, "楼中楼操作", 1, listOf(nested), listOf(nested.id), false)
        val state = TopicState(detail, false, viewerId = null)
        var frozen by mutableStateOf(true)
        compose.setContent { KudoTheme(DisplaySettings()) {
            ThreadPreviewPost(nested, !frozen, {}, {}, {}, "丙 回复 乙", state, {}, {}, {},
                visuallyEnabled = true)
        } }
        val like = compose.onNodeWithTag("thread-like-4")
        val reply = compose.onNodeWithTag("thread-reply-4")
        val frozenLike = like.inkScore()
        val frozenReply = reply.inkScore()
        compose.runOnIdle { frozen = false }
        assertTrue("冻结时点赞亮度应一致：$frozenLike vs ${like.inkScore()}",
            abs(frozenLike - like.inkScore()) < maxOf(1.0, frozenLike * 0.05))
        assertTrue("冻结时回复亮度应一致：$frozenReply vs ${reply.inkScore()}",
            abs(frozenReply - reply.inkScore()) < maxOf(1.0, frozenReply * 0.05))
    }

    /** 统计图标 ink 得分：把 alpha 计入，避免透明背景与浅色主题下的误判。 */
    private fun SemanticsNodeInteraction.inkScore(): Double {
        val bitmap = captureToImage().asAndroidBitmap()
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        bitmap.recycle()
        var score = 0.0
        for (color in pixels) {
            val alpha = android.graphics.Color.alpha(color) / 255.0
            score += (255 - android.graphics.Color.red(color)) * alpha
        }
        return score
    }
}

/** 12-4b: 独立目录页工具栏需要状态栏避让，首页内嵌目录不需要。 */
class PrReviewDirectoryInsetUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun standaloneDirectoryToolbarRespectsStatusBarInset() {
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        var routeMode by mutableStateOf(true)
        var statusInset = 0
        compose.setContent { KudoTheme(DisplaySettings()) {
            statusInset = WindowInsets.statusBars.getTop(LocalDensity.current)
            Box(Modifier.fillMaxSize()) {
                CommunityDirectoryScreen(
                    CommunityDirectoryState(accountId = 7, directory = CommunityDirectory(7, "fixture",
                        emptyList(), emptyList(), emptyList(), true)),
                    {}, {}, {}, {}, {}, {}, inHome = true, routeMode = routeMode)
            }
        } }
        compose.waitUntil(5000) { statusInset > 0 }
        val toolbar = compose.onNodeWithTag("directory-toolbar-material")
        val standaloneTop = toolbar.fetchSemanticsNode().boundsInRoot.top
        assertTrue("独立页工具栏应避开状态栏 inset=$statusInset，实际 top=$standaloneTop", standaloneTop >= statusInset - 1f)
        compose.runOnIdle { routeMode = false }
        compose.waitForIdle()
        val embeddedTop = toolbar.fetchSemanticsNode().boundsInRoot.top
        assertTrue("首页内嵌目录不应重复避让状态栏，实际 top=$embeddedTop", embeddedTop < statusInset - 1f)
    }
}
