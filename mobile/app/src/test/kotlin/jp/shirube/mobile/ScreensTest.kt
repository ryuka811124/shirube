package jp.shirube.mobile

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.test.assertEquals

/**
 * Uses the real screens on the Android framework of Robolectric, without a phone or an emulator.
 * The pictures it draws are kept in mobile/screens.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi", application = android.app.Application::class)
class ScreensTest {
    @get:Rule val screen = createComposeRule()
    @get:Rule val folder = TemporaryFolder()
    private val server = FakeServer().apply {
        fun s(id: Int, name: String, lon: Double, lat: Double, capacity: Int, people: Int) = Shelter(id, name, capacity, people, "open", Point(lon, lat), "", true, true, true, true)
        val goal = Point(141.9750, 33.4895)
        state = FieldState(
            Situation("flood", "flood_l1", "汐川 氾濫危険水位", true),
            listOf(s(5, "若葉台中学校", goal.lon, goal.lat, 1400, 412), s(16, "西野小学校", 141.9748, 33.5012, 800, 188), s(9, "松ヶ丘高等学校", 142.0412, 33.4815, 1700, 655), s(2, "西浜公民館", 141.9705, 33.4775, 240, 226)),
            listOf(Area("川端・北原（浸水想定区域）", 4, "汐川が氾濫危険水位に到達したため"), Area("本町・駅前（浸水想定区域）", 3, "今後2時間で氾濫のおそれ")),
        )
        val from = Desk.START
        fun line(vararg p: Pair<Double, Double>) = listOf(from) + p.map { Point(it.first, it.second) } + goal
        route = RouteAnswer(listOf(
            Way(line(141.9985 to 33.4925, 141.9900 to 33.4918, 141.9900 to 33.4890, 141.9800 to 33.4884), 38.0, 2740, "若葉台中学校", 0, listOf("汐浜中央通り", "若葉通り")),
            Way(line(142.0000 to 33.4960, 141.9880 to 33.4952, 141.9760 to 33.4945), 46.0, 3260, "若葉台中学校", 180, listOf("柳原街道")),
        ))
    }
    private var pending = 0
    private fun desk(token: String? = "token") = Desk(server, Outbox(File(folder.root, "r.json")), { it() }, { pending++ }, token) {}
    private fun show(desk: Desk) = screen.setContent { App(desk) }
    private fun keep(name: String) {
        screen.waitForIdle()
        val file = File("../screens/$name.png").apply { parentFile!!.mkdirs() }
        val view = (screen.onRoot().fetchSemanticsNode().root as ViewRootForTest).view
        val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        screen.runOnUiThread { view.draw(Canvas(picture)) }
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun `sign in, wrong password first`() {
        val desk = desk(null); show(desk)
        screen.onNodeWithText("ユーザー名").performTextInput("dantai")
        screen.onNodeWithText("パスワード").performTextInput("no")
        screen.onNodeWithText("ログイン").performClick()
        screen.onNodeWithText("ユーザー名またはパスワードが違います").assertIsDisplayed()
        screen.onNodeWithText("パスワード").performTextReplacement("ok")
        screen.onNodeWithText("ログイン").performClick()
        screen.onNodeWithText("【訓練】汐川 氾濫危険水位").assertIsDisplayed()
        screen.onNodeWithText("ユーザー名またはパスワードが違います").assertDoesNotExist()
        keep("1-home")
    }

    @Test fun `from the list of shelters to the route`() {
        val desk = desk(); desk.locate(Desk.START); desk.refresh(); show(desk)
        screen.onNodeWithText("避難所").performClick()
        screen.onNodeWithText("使える避難所　4か所").assertIsDisplayed()
        keep("2-shelters")
        screen.onAllNodesWithText("経路")[0].performClick()
        screen.onNodeWithText("徒歩 38分").assertIsDisplayed()
        screen.onNodeWithContentDescription("経路の図").assertIsDisplayed()
        keep("3-route")
        screen.onNodeWithText("徒歩 46分").performClick()
        screen.onNodeWithText("浅い冠水 180 m。足元に注意").assertIsDisplayed()
    }

    @Test fun `a report without network waits and is sent later`() {
        val desk = desk(); desk.refresh(); show(desk)
        screen.onNodeWithText("被害報告").performClick()
        screen.onNodeWithText("報告する").assertIsNotEnabled()
        screen.onNodeWithText("道路").performClick(); screen.onNodeWithText("重い").performClick()
        screen.onNodeWithText("見た状況").performTextInput("道路が陥没し、車が通れません")
        screen.onNodeWithText("報告する").assertIsNotEnabled() // it is not known yet where
        screen.runOnIdle { desk.locate(Point(141.99412, 33.48837)) }
        keep("4-report")
        server.net = FakeServer.Net.DOWN
        screen.onNodeWithText("報告する").performScrollTo().performClick()
        screen.onNodeWithText("送信待ちの報告 1件").assertIsDisplayed()
        assertEquals(1, pending, "Android is asked to send when the network is back")
        keep("5-waiting")
        server.net = FakeServer.Net.UP
        screen.onNodeWithText("更新").performClick()
        screen.onNodeWithText("送信待ちの報告 1件").assertDoesNotExist()
        val sent = server.stored.values.single()
        assertEquals(listOf("road", 3, "道路が陥没し、車が通れません", "mobile"), listOf(sent.kind, sent.severity, sent.body, sent.source))
    }
}
