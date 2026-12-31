package jp.shirube

import jp.shirube.route.RoadGraph

/**
 * Exercises: they fill the city with an invented event so that the response can be practised.
 * Everything they add is marked as an exercise and disappears with "reset".
 */
class Drill(private val graph: RoadGraph) {

    private fun Tx.begin(mode: String, hazard: String, title: String) {
        reset()
        run("UPDATE situation SET mode = ?, hazard = ?, title = ?, since = now(), exercise = true", mode, hazard, title)
    }

    fun Tx.reset(): String {
        run("UPDATE unit SET status = 'ready', incident_id = NULL, node_id = base_node, route = NULL, departed_at = NULL, seconds = NULL")
        for (t in listOf("report", "incident", "closure", "area", "bulletin", "shelter")) run("DELETE FROM $t WHERE exercise")
        run("UPDATE shelter SET status = 'closed', occupancy = 0, updated_at = now()")
        run("UPDATE situation SET mode = 'normal', hazard = 'none', title = '平常体制', since = now(), exercise = false")
        return "訓練を終了し、平常体制に戻しました"
    }

    private fun Tx.open(vararg counts: Pair<String, Int>) {
        for ((name, people) in counts) if (run("UPDATE shelter SET status = 'open', occupancy = ?, updated_at = now() WHERE name = ?", people, name) != 1) error(name)
    }

    /** Closes the stretch of a named road closest to a place in the city (metres from its south-west corner). */
    private fun Tx.close(name: String, cause: String, note: String, org: String, x: Int = 4500, y: Int = 3500, kind: String = "closed") {
        val n = run(
            """INSERT INTO closure (edge_id, kind, cause, note, org_id, exercise, since) SELECT id, ?, ?, ?, ?, true, now() - interval '20 minutes'
               FROM road_edge WHERE name = ? ORDER BY geom <-> $PLACE LIMIT 1 ON CONFLICT DO NOTHING""", kind, cause, note, org, name, x, y)
        check(n == 1) { "no road $name" }
    }

    private fun Tx.incident(kind: String, urgency: Int, title: String, detail: String, x: Int, y: Int, minutes: Int, people: Int? = null, caller: String = "119番通報", status: String = "new") {
        val id = insert(
            """INSERT INTO incident (kind, hazard, urgency, title, detail, people, caller, status, opened_at, node_id, exercise, geom)
               SELECT ?, mode, ?, ?, ?, ?, ?, ?, now() - ? * interval '1 minute', n.id, true, ST_Translate(n.geom, 18, 14) FROM situation, (SELECT * FROM road_node ORDER BY geom <-> $PLACE LIMIT 1) n""",
            kind, urgency, title, detail, people, caller, status, minutes, x, y)
        run("INSERT INTO incident_note (incident_id, at, by_user, org_id, body) SELECT id, opened_at, '自動記録', NULL, ? FROM incident WHERE id = ?", "$caller により受付", id)
    }

    private fun Tx.report(kind: String, severity: Int, body: String, by: String, org: String, x: Int, y: Int, minutes: Int, source: String = "mobile") = run(
        "INSERT INTO report (kind, severity, body, source, by_user, org_id, observed_at, received_at, exercise, geom) VALUES (?, ?, ?, ?, ?, ?, now() - ? * interval '1 minute', now() - ? * interval '1 minute', true, $PLACE)",
        kind, severity, body, source, by, org, minutes, maxOf(minutes - 1, 0), x, y)

    private fun Tx.bulletin(kind: String, title: String, body: String, org: String, by: String, minutes: Int, to: List<String>, vararg acks: String) {
        val id = insert("INSERT INTO bulletin (kind, title, body, org_id, by_user, at, to_orgs, exercise) VALUES (?, ?, ?, ?, ?, now() - ? * interval '1 minute', ?, true)", kind, title, body, org, by, minutes, to)
        for (a in acks) run("INSERT INTO bulletin_ack (bulletin_id, org_id, by_user, at) SELECT ?, ?, name, now() - ? * interval '1 minute' FROM app_user WHERE org_id = ? ORDER BY id LIMIT 1", id, a, maxOf(minutes - 3, 0), a)
    }

    private fun Tx.area(name: String, level: Int, reason: String, minutes: Int, districts: List<String>, hazard: String?) {
        val i = impact(AreaShape(districts = districts, hazard = hazard))
        run("""INSERT INTO area (name, level, reason, org_id, issued_at, residents, over65, buildings, exercise, geom)
               VALUES (?, ?, ?, 'hq', now() - ? * interval '1 minute', ?, ?, ?, true, ST_Multi(ST_Transform(ST_SetSRID(ST_GeomFromGeoJSON(?), 4326), 32654)))""",
            name, level, reason, minutes, i.residents, i.over65, i.buildings, i.shape.toString())
    }

    private val everybody = listOf("fire", "police", "welfare", "road", "volunteer")

    fun Tx.flood(): String {
        begin("flood", "flood_l1", "汐川 氾濫危険水位")
        open("若葉台中学校" to 412, "松ヶ丘高等学校" to 655, "西野小学校" to 188, "西浜公民館" to 226, "臨海スポーツセンター" to 143, "峰山分校" to 21)
        run("UPDATE shelter SET status = 'preparing' WHERE name IN ('奥沢集会所', '駅前市民ホール')")
        run("INSERT INTO shelter_count (shelter_id, occupancy, by_user) SELECT id, occupancy, '避難所 担当' FROM shelter WHERE occupancy > 0")
        close("中央橋", "bridge", "橋脚の水位が基準を超過", "road")
        close("川端橋", "bridge", "流木がたまり点検中", "road")
        close("奥沢谷線", "landslide", "斜面から土砂が流出、約40 m", "road", 7050, 5650)
        close("川端通り", "flood", "アンダーパス冠水", "police", 4100, 2500)
        close("市役所通り", "flood", "アンダーパス冠水", "police", 5000, 2500)
        close("柳原街道", "flood", "路面冠水 約50 cm", "police", 4000, 3850)
        incident("rescue", 1, "住宅2階に取り残され", "1階が浸水し、高齢の夫婦が2階で救助を待っている。1人は歩行が困難。", 4450, 3300, 6, 2)
        incident("rescue", 1, "冠水した道路で車が水没", "乗用車1台。運転者は屋根の上に避難している。", 4080, 2380, 11, 1)
        incident("landslide", 2, "奥沢谷線で土砂崩れ", "道路が土砂でふさがれ、奥沢地区への車の通行ができない。けが人は確認されていない。", 7060, 5700, 24, null, "道路パトロール")
        incident("flood", 2, "川端公民館の周辺が浸水", "床上まで約30 cm。水位は上昇中。", 5250, 3850, 17, 14, "消防団")
        incident("medical", 2, "避難中に転倒、足を負傷", "70代。自力で歩けない。", 3400, 3950, 9, 1)
        incident("shelter", 3, "西浜公民館が満員に近い", "定員240人に対し226人。ほかの避難所への案内が必要。", 1150, 1750, 14, null, "避難所担当")
        incident("road", 3, "信号機が停止", "交差点の信号が消えている。交通整理が必要。", 5700, 2900, 31, null, "110番通報", "active")
        report("flood", 2, "住宅街の道路が膝の高さまで冠水しています", "消防団 木村 拓", "volunteer", 5400, 3650, 12)
        report("flood", 2, "川端公民館の前、水が深くて通れません", "消防団 木村 拓", "volunteer", 5290, 3790, 8)
        report("road", 2, "マンホールのふたが外れています。危険です", "警察 大野 聡", "police", 4700, 3050, 15)
        report("building", 1, "工場の屋根の一部がめくれています", "道路 森下 健", "road", 8300, 1450, 22)
        area("川端・北原（浸水想定区域）", 4, "汐川が氾濫危険水位に到達したため", 28, listOf("川端", "北原"), "flood_l1")
        area("本町・駅前（浸水想定区域）", 3, "今後2時間で氾濫のおそれ", 28, listOf("本町", "駅前"), "flood_l1")
        bulletin("decision", "川端・北原に避難指示を発令", "汐川が氾濫危険水位に達しました。浸水想定区域の方は、東側の松ヶ丘高等学校か西側の若葉台中学校へ案内してください。", "hq", "佐伯 恵", 27, everybody, "fire", "police", "welfare")
        bulletin("request", "中央橋の交通規制に応援を求めます", "両側のたもとで車両の誘導が必要です。各2名をお願いします。", "road", "森下 健", 16, listOf("police", "hq"), "hq")
        bulletin("info", "若葉台中学校は空きがあります", "体育館に約560人受け入れできます。発電機と給水は使えます。", "welfare", "長谷川 光", 10, listOf("hq", "fire", "police", "volunteer"))
        return "汐川が氾濫危険水位に達した想定を開始しました"
    }

    fun Tx.quake(): String {
        begin("quake", "quake", "震度6強の地震")
        open("港町小学校" to 344, "東浜小学校" to 512, "若葉台中学校" to 268, "市立中央体育館" to 902, "本町小学校" to 471, "松ヶ丘高等学校" to 733, "柳原小学校" to 205, "東野中学校" to 390, "臨海スポーツセンター" to 164)
        run("INSERT INTO shelter_count (shelter_id, occupancy, by_user) SELECT id, occupancy, '避難所 担当' FROM shelter WHERE occupancy > 0")
        close("汐浜大橋", "bridge", "継ぎ目に約12 cmの段差", "road")
        close("東川4号橋", "bridge", "橋台の沈下を確認", "road")
        close("峰山線", "landslide", "落石、路肩が崩落", "road", 2150, 5800)
        close("旧峰山林道", "landslide", "倒木で通行不能", "road")
        // Narrow streets under the strongest shaking: houses lie on the road.
        run("""INSERT INTO closure (edge_id, kind, cause, note, org_id, exercise, since) SELECT id, 'closed', 'collapse', '倒壊した家屋が道路をふさぐ', 'fire', true, now() - interval '25 minutes'
               FROM road_edge WHERE class = 'local' AND shaking >= 6 AND width_m < 5 AND id % 37 = 5 ORDER BY id LIMIT 12 ON CONFLICT DO NOTHING""")
        close("港通り", "fire", "延焼中のため", "fire", 6350, 1450)
        incident("fire", 1, "木造住宅が密集する地区で火災", "2棟が燃え、隣へ延焼している。消火栓の水圧が低い。", 6350, 1500, 5)
        incident("rescue", 1, "倒壊した家屋に閉じ込め", "声が聞こえる。3人の可能性。", 7350, 2700, 8, 3)
        incident("rescue", 1, "エレベーターに閉じ込め", "駅前のビル。1人が体調不良を訴えている。", 3550, 2750, 13, 4)
        incident("medical", 2, "避難所でけが人が多数", "切り傷と打撲。救護班が必要。", 5850, 2450, 16, 11, "避難所担当")
        incident("landslide", 2, "峰山線で落石と路肩崩落", "峰山地区へ通じる道が2本とも通れない。", 2150, 5820, 27, null, "道路パトロール")
        incident("road", 3, "水道管が破裂、道路が陥没", "直径約3 mの穴。周囲に水があふれている。", 5400, 2100, 21, null, "110番通報")
        report("building", 3, "家屋が傾き、倒れそうです", "消防団 木村 拓", "volunteer", 7300, 2650, 7)
        report("lifeline", 2, "この一帯が停電しています", "警察 大野 聡", "police", 6700, 1900, 18)
        area("東浜（延焼のおそれ）", 4, "市街地火災が延焼しているため", 15, listOf("東浜"), null)
        bulletin("decision", "全職員を参集、9か所の避難所を開設", "余震に注意し、橋と斜面の近くを避けて案内してください。", "hq", "佐伯 恵", 24, everybody, "fire", "welfare")
        bulletin("request", "東浜の火災に給水車を求めます", "消火栓の水圧が足りません。", "fire", "黒田 直", 4, listOf("hq", "road"))
        return "震度6強の地震が起きた想定を開始しました"
    }

    /** Many reports at once, several about the same thing. */
    fun Tx.reports(): String {
        if (!situation().exercise) refuse("先に洪水か地震の訓練を開始してください")
        report("flood", 3, "橋のたもとから水があふれ、住宅へ流れ込んでいます", "消防団 木村 拓", "volunteer", 4900, 3420, 2)
        report("flood", 2, "住宅へ水が流れ込み、玄関まで来ています", "避難所 長谷川 光", "welfare", 4960, 3500, 1)
        report("flood", 2, "川沿いの道が見えないほど浸水", "警察 大野 聡", "police", 4990, 3360, 1)
        report("road", 3, "道路が陥没し、車が1台落ちています", "消防団 木村 拓", "volunteer", 6050, 2250, 1)
        report("injury", 2, "避難途中の方が転倒、頭を打っています", "消防団 木村 拓", "volunteer", 3550, 4300, 0)
        report("lifeline", 1, "電柱が傾いています", "道路 森下 健", "road", 6900, 3300, 0)
        return "被害報告が6件届きました"
    }

    companion object {
        private const val PLACE = "ST_SetSRID(ST_MakePoint(589000 + ?, 3703000 + ?), 32654)"
    }
}
