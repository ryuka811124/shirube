package jp.shirube

/** Invented people and units, and an ordinary day as the starting point. */
suspend fun seed(db: Db, password: String) = db.tx {
    run("TRUNCATE app_user, session, incident, report, closure, area, bulletin, audit, unit, shelter_count RESTART IDENTITY CASCADE")
    val hash = Secrets.hash(password)
    for ((login, name, org, role) in listOf(
        listOf("honbu", "佐伯 恵", "hq", "command"), listOf("shobo", "黒田 直", "fire", "fire"), listOf("keisatsu", "大野 聡", "police", "police"),
        listOf("hinan", "長谷川 光", "welfare", "shelter"), listOf("doro", "森下 健", "road", "road"), listOf("dantai", "木村 拓", "volunteer", "field"),
    )) run("INSERT INTO app_user (login, name, org_id, role, password) VALUES (?, ?, ?, ?, ?)", login, name, org, role, hash)

    for ((sign, kind, org, base) in listOf(
        listOf("中央消防1", "fire", "fire", "中央消防署"), listOf("中央救急1", "ambulance", "fire", "中央消防署"), listOf("西消防1", "fire", "fire", "西消防署"),
        listOf("西救急1", "ambulance", "fire", "西消防署"), listOf("東消防1", "fire", "fire", "東消防分署"), listOf("病院救急1", "ambulance", "fire", "市立病院"),
        listOf("汐浜101", "police", "police", "汐浜警察署"), listOf("汐浜102", "police", "police", "汐浜警察署"), listOf("東201", "police", "police", "東警察分署"),
        listOf("道路1", "road", "road", "道路管理事務所"), listOf("道路2", "road", "road", "道路管理事務所"),
    )) check(run("INSERT INTO unit (call_sign, kind, org_id, base_node, node_id) SELECT ?, ?, ?, node_id, node_id FROM facility WHERE name = ?", sign, kind, org, base) == 1)

    run("UPDATE situation SET mode = 'normal', hazard = 'none', title = '平常体制', since = now() - interval '3 days', exercise = false")
    run("DELETE FROM shelter WHERE exercise")
    run("UPDATE shelter SET status = 'closed', occupancy = 0, note = ''")
    run("""INSERT INTO closure (edge_id, kind, cause, note, org_id, since)
           (SELECT id, 'walk_only', 'works', '水道管の取替工事（夕方まで）', 'road', now() - interval '6 hours' FROM road_edge WHERE name = '若葉通り' ORDER BY id LIMIT 1)""")
    run("""INSERT INTO incident (kind, hazard, urgency, title, detail, people, caller, status, opened_at, closed_at, node_id, geom)
           SELECT 'medical', 'normal', 3, '駅の階段で転倒', '意識はあり、足首の痛み。救急隊が搬送した。', 1, '119番通報', 'done', now() - interval '4 hours', now() - interval '3 hours', id, geom
           FROM road_node ORDER BY geom <-> ST_SetSRID(ST_MakePoint(592500, 3705700), 32654) LIMIT 1""")
    run("INSERT INTO incident_note (incident_id, by_user, org_id, body, at) SELECT id, '黒田 直', 'fire', '市立病院へ搬送しました', now() - interval '3 hours' FROM incident")
    run("INSERT INTO bulletin (kind, title, body, org_id, by_user, at, to_orgs) VALUES ('info', '今週の点検予定', '水曜日に避難所の発電機を点検します。', 'welfare', '長谷川 光', now() - interval '1 day', '{hq,fire}')")
}
