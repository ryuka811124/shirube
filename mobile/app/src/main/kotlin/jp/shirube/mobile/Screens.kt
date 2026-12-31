package jp.shirube.mobile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.roundToInt

private val Night = Color(0xFF0B0F15); private val Panel = Color(0xFF151C26); private val Line = Color(0xFF2A374A)
private val Ink = Color(0xFFE7EDF5); private val Soft = Color(0xFF9AA8BA)
private val Amber = Color(0xFFFFB02E); private val Green = Color(0xFF3DDC97); private val Red = Color(0xFFFF4D5E); private val Orange = Color(0xFFFF8A33)

private val Colours = darkColorScheme(primary = Amber, onPrimary = Color(0xFF1C1303), background = Night, onBackground = Ink, surface = Night, onSurface = Ink, surfaceVariant = Panel, onSurfaceVariant = Soft, outline = Line, error = Red)

@Composable fun ShirubeTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = Colours, content = content)

@Composable
fun App(desk: Desk, locate: () -> Unit = {}) {
    ShirubeTheme {
        Surface(Modifier.fillMaxSize(), color = Night) {
            if (desk.token == null) LoginScreen(desk) else Scaffold(
                containerColor = Night,
                topBar = { Top(desk) },
                bottomBar = { Tabs(desk) },
            ) { pad ->
                Column(Modifier.padding(pad).fillMaxSize()) {
                    if (desk.offline) Banner("圏外または接続できません。報告は端末に保存され、つながると自動で送信します", Orange)
                    desk.problem?.let { Banner(it, Red) { desk.problem = null } }
                    desk.message?.let { Banner(it, Green) { desk.message = null } }
                    when (desk.page) {
                        Page.HOME -> Home(desk)
                        Page.SHELTERS -> desk.route?.let { (s, r) -> RouteScreen(desk, s, r) } ?: Shelters(desk)
                        Page.REPORT -> ReportScreen(desk, locate)
                    }
                }
            }
        }
    }
}

@Composable
private fun Top(desk: Desk) = Row(Modifier.fillMaxWidth().background(Panel).statusBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
        val s = desk.state?.situation
        Text((if (s?.exercise == true) "【訓練】" else "") + (s?.title ?: "Shirube 現場"), fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Text(if (desk.busy) "更新しています…" else if (desk.offline) "最後に受け取った内容を表示中" else "汐浜市 災害対策本部と共有中", color = Soft, fontSize = 12.sp)
    }
    TextButton(onClick = desk::refresh, enabled = !desk.busy) { Text("更新") }
    TextButton(onClick = desk::logout) { Text("終了", color = Soft) }
}

@Composable
private fun Tabs(desk: Desk) = Row(Modifier.fillMaxWidth().background(Panel).navigationBarsPadding()) {
    for (p in Page.entries) {
        val on = desk.page == p
        Column(Modifier.weight(1f).clickable { desk.page = p }.padding(vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(p.title, color = if (on) Amber else Soft, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal)
        }
    }
}

@Composable
private fun Banner(text: String, colour: Color, close: (() -> Unit)? = null) = Row(
    Modifier.fillMaxWidth().background(colour.copy(alpha = .18f)).clickable(enabled = close != null) { close?.invoke() }.padding(16.dp, 10.dp),
) { Text(text, fontSize = 13.sp, modifier = Modifier.weight(1f)); if (close != null) Text("閉じる", color = Soft, fontSize = 13.sp) }

@Composable
private fun Card(modifier: Modifier = Modifier, edge: Color = Line, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Panel).border(1.dp, edge, RoundedCornerShape(12.dp)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp), content = content)

@Composable
private fun LoginScreen(desk: Desk) {
    var name by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(28.dp), verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)) {
        Text("Shirube 現場", fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Text("避難所と経路の確認、被害の報告", color = Soft)
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("ユーザー名") }, singleLine = true)
        OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text("パスワード") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
        (if (desk.offline) "サーバーに接続できません" else desk.problem)?.let { Text(it, color = Red) }
        Button({ desk.login(name, password) }, Modifier.fillMaxWidth().height(50.dp), enabled = !desk.busy && name.isNotBlank() && password.isNotBlank()) { Text("ログイン", fontWeight = FontWeight.Bold) }
    }
}

@Composable
private fun Home(desk: Desk) = LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    val s = desk.state
    if (desk.waiting.isNotEmpty()) item {
        Card(edge = Orange) {
            Text("送信待ちの報告 ${desk.waiting.size}件", fontWeight = FontWeight.Bold)
            for (w in desk.waiting) Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(w.report.body, fontSize = 14.sp); Text(w.problem ?: "つながると自動で送信します", color = if (w.problem == null) Soft else Red, fontSize = 12.sp) }
                if (w.problem != null) TextButton({ desk.discard(w.report.key) }) { Text("消す") }
            }
        }
    }
    item { Text("避難情報", fontWeight = FontWeight.Bold) }
    if (s?.areas.isNullOrEmpty()) item { Text("発令中の避難情報はありません", color = Soft) }
    items(s?.areas ?: emptyList()) { a ->
        val c = if (a.level >= 4) Orange else Amber
        Card(edge = c) { Text("警戒レベル${a.level}　${levelName(a.level)}", color = c, fontWeight = FontWeight.Bold); Text(a.name, fontSize = 17.sp, fontWeight = FontWeight.Bold); Text(a.reason, color = Soft, fontSize = 13.sp) }
    }
    s?.sheltersFrom(desk.here)?.firstOrNull()?.let { near ->
        item { Text("いちばん近い避難所", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp)) }
        item { ShelterCard(near, desk) }
    }
}

@Composable
private fun ShelterCard(s: Shelter, desk: Desk) = Card {
    val share = s.occupancy.toFloat() / s.capacity
    val c = if (share >= 1) Red else if (share >= .9f) Orange else Green
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(s.name, Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Text(distance(s.at.metresTo(desk.here)), color = Soft)
    }
    LinearProgressIndicator({ share.coerceAtMost(1f) }, Modifier.fillMaxWidth().height(6.dp), color = c, trackColor = Night, drawStopIndicator = {})
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(if (s.room == 0) "満員" else "あと${"%,d".format(s.room)}人", color = c, fontWeight = FontWeight.Bold)
            Text(listOfNotNull("バリアフリー".takeIf { _ -> s.barrierFree }, "ペット可".takeIf { _ -> s.pets }, "発電機".takeIf { _ -> s.generator }, "給水".takeIf { _ -> s.water }).joinToString("・"), color = Soft, fontSize = 12.sp)
        }
        Button({ desk.page = Page.SHELTERS; desk.findRoute(s) }, enabled = !desk.busy) { Text("経路", fontWeight = FontWeight.Bold) }
    }
}

@Composable
private fun Shelters(desk: Desk) = LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    val list = desk.state?.sheltersFrom(desk.here) ?: emptyList()
    item { Text("使える避難所　${list.size}か所", fontWeight = FontWeight.Bold) }
    if (!desk.located) item { Text("現在地が分からないため、市の中心からの距離です", color = Soft, fontSize = 12.sp) }
    if (list.isEmpty()) item { Text("開設中の避難所はありません", color = Soft) }
    items(list, key = { it.id }) { ShelterCard(it, desk) }
}

@Composable
private fun RouteScreen(desk: Desk, s: Shelter, r: RouteAnswer) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    var chosen by remember(r) { mutableIntStateOf(0) }
    Row(verticalAlignment = Alignment.CenterVertically) { Text("${s.name}まで", Modifier.weight(1f), fontSize = 19.sp, fontWeight = FontWeight.Bold); TextButton({ desk.route = null }) { Text("一覧へ") } }
    if (r.ways.isEmpty()) Card(edge = Red) { Text(r.message ?: "通れる経路がありません") } else {
        RouteMap(r.ways, chosen, desk.state?.shelters ?: emptyList(), s)
        r.ways.forEachIndexed { i, w ->
            Card(Modifier.clickable { chosen = i }, edge = if (i == chosen) COLOURS[i] else Line) {
                Row(verticalAlignment = Alignment.CenterVertically) { Text("案${i + 1}", color = COLOURS[i], fontWeight = FontWeight.Bold, modifier = Modifier.width(44.dp)); Text("徒歩 ${w.minutes.roundToInt()}分", Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.Bold); Text(distance(w.metres.toDouble()), color = Soft) }
                Text(if (w.via.isEmpty()) "市道を通る経路" else w.via.joinToString("、") + " 経由", color = Soft, fontSize = 13.sp)
                if (w.wetMetres > 0) Text("浅い冠水 ${distance(w.wetMetres.toDouble())}。足元に注意", color = Color(0xFF8CC8FF), fontSize = 13.sp)
            }
        }
    }
}

private val COLOURS = listOf(Green, Color(0xFF4CC9F0), Color(0xFFB69CFF))

/** A plain drawing of the routes: it needs no map tiles and therefore works without a network. */
@Composable
private fun RouteMap(ways: List<Way>, chosen: Int, shelters: List<Shelter>, goal: Shelter) = Canvas(Modifier.fillMaxWidth().height(260.dp).clip(RoundedCornerShape(12.dp)).background(Panel).semantics { contentDescription = "経路の図" }) {
    val all = ways.flatMap { it.line } + goal.at
    val west = all.minOf { it.lon }; val east = all.maxOf { it.lon }; val south = all.minOf { it.lat }; val north = all.maxOf { it.lat }
    val k = cos(Math.toRadians(south))
    val edge = 30.dp.toPx()
    val scale = minOf((size.width - 2 * edge) / ((east - west) * k).coerceAtLeast(1e-6), (size.height - 2 * edge) / (north - south).coerceAtLeast(1e-6))
    fun place(p: Point) = Offset((size.width / 2 + ((p.lon - (west + east) / 2) * k * scale)).toFloat(), (size.height / 2 - (p.lat - (south + north) / 2) * scale).toFloat())
    for (n in 1..5) { drawLine(Line.copy(alpha = .5f), Offset(size.width * n / 6, 0f), Offset(size.width * n / 6, size.height)); drawLine(Line.copy(alpha = .5f), Offset(0f, size.height * n / 6), Offset(size.width, size.height * n / 6)) }
    for (i in ways.indices.sortedBy { it == chosen }) {
        val path = Path().apply { ways[i].line.forEachIndexed { n, p -> val o = place(p); if (n == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) } }
        drawPath(path, COLOURS[i].copy(alpha = if (i == chosen) 1f else .45f), style = Stroke((if (i == chosen) 6 else 3).dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
    for (s in shelters) if (s.status == "open") place(s.at).let { if (it.x in 0f..size.width && it.y in 0f..size.height) drawCircle(Green.copy(alpha = .5f), 4.dp.toPx(), it) }
    drawCircle(Ink, 8.dp.toPx(), place(ways[chosen].line.first())); drawCircle(Night, 4.dp.toPx(), place(ways[chosen].line.first()))
    drawCircle(Green, 11.dp.toPx(), place(goal.at)); drawCircle(Night, 6.dp.toPx(), place(goal.at)); drawCircle(Green, 3.dp.toPx(), place(goal.at))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReportScreen(desk: Desk, locate: () -> Unit) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
    var kind by remember { mutableStateOf("flood") }
    var severity by remember { mutableIntStateOf(2) }
    var body by remember { mutableStateOf("") }
    Text("被害を報告", fontSize = 19.sp, fontWeight = FontWeight.Bold)
    Card { Row(verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text("報告する場所", color = Soft, fontSize = 12.sp); Text(if (desk.located) "%.5f, %.5f".format(desk.here.lat, desk.here.lon) else "「現在地」を押してください", color = if (desk.located) Ink else Amber) }; OutlinedButton(locate) { Text("現在地") } } }
    Text("種類", color = Soft, fontSize = 13.sp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { for ((id, name) in KINDS) Choice(name, kind == id) { kind = id } }
    Text("被害の程度", color = Soft, fontSize = 13.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("軽い", "中くらい", "重い").forEachIndexed { i, t -> Choice(t, severity == i + 1) { severity = i + 1 } } }
    OutlinedTextField(body, { if (it.length <= 500) body = it }, Modifier.fillMaxWidth(), label = { Text("見た状況") }, minLines = 3)
    Button({ desk.report(kind, severity, body) }, Modifier.fillMaxWidth().height(52.dp), enabled = desk.located && body.trim().length >= 2) { Text("報告する", fontWeight = FontWeight.Bold, fontSize = 16.sp) }
}

@Composable
private fun Choice(text: String, on: Boolean, pick: () -> Unit) = Text(
    text, Modifier.clip(RoundedCornerShape(8.dp)).background(if (on) Color(0xFF4A3A14) else Panel).border(1.dp, if (on) Amber else Line, RoundedCornerShape(8.dp)).clickable(onClick = pick).padding(16.dp, 11.dp), color = if (on) Color(0xFFFFD98F) else Ink,
)

fun distance(m: Double) = if (m < 1000) "${(m / 10).roundToInt() * 10} m" else "%.1f km".format(m / 1000)
