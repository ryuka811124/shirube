import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { get, post } from "./api";
import { Login } from "./Login";
import { Scene, type LayerKey, type Pick } from "./map/scene";
import { DEPTH, SHAKING } from "./map/style";
import { Areas } from "./panels/Areas";
import { Chronology } from "./panels/Chronology";
import { IncidentPanel, NewIncident } from "./panels/Incidents";
import { Queue } from "./panels/Queue";
import { NewReport, ReportPanel } from "./panels/Reports";
import { Routes, type RouteView } from "./panels/Routes";
import { Share } from "./panels/Share";
import { ClosurePanel, NewClosure } from "./panels/Closures";
import { NewShelter, Shelters } from "./panels/Shelters";
import { attempt, close, open, useStore } from "./store";
import type { Hazard, Mode, Point, Shape, State, Travel } from "./types";
import { Bar, Pills, useNow } from "./ui";
import { count, HAZARD, may, MODE, usable } from "./words";

export type Tab = "detail" | "shelter" | "route" | "area" | "share" | "log";
export type Form = "incident" | "report" | "shelter" | "closure";
/** What the map should do with the next clicks, and what a form wants to show on it. */
export interface MapHelp {
  ask: (use: ((p: Point) => void) | null) => void;
  draft: (points: Point[], closed?: boolean, shape?: Shape | null, road?: Point[] | null) => void;
  fly: (p: Point) => void;
  fit: (points: Point[]) => void;
}
const TABS: [Tab, string][] = [["detail", "対応"], ["shelter", "避難所"], ["route", "経路"], ["area", "避難情報"], ["share", "共有"], ["log", "記録"]];
const LAYERS: [LayerKey, string][] = [["incidents", "事案"], ["reports", "被害報告"], ["units", "出動隊"], ["shelters", "避難所"], ["closures", "通行規制"], ["areas", "避難情報の区域"], ["cutoff", "孤立のおそれ"], ["access", "通れる道路"], ["heat", "被害の集中"], ["buildings", "建物"]];

export function App() {
  const phase = useStore((s) => s.phase);
  const state = useStore((s) => s.state);
  const toasts = useStore((s) => s.toasts);
  return (
    <>
      {phase === "loading" && <p className="loading">読み込んでいます…</p>}
      {phase === "login" && <Login />}
      {phase === "ready" && state && <Desk state={state} />}
      <div className="toasts" role="status">{toasts.map((t) => <p key={t.id} className={t.bad ? "bad" : ""}>{t.text}</p>)}</div>
    </>
  );
}

function Desk({ state }: { state: State }) {
  const live = useStore((s) => s.live);
  const role = state.user.role;
  const [mode, setMode] = useState<Mode | "all">("all");
  const [tab, setTab] = useState<Tab>("detail");
  const [pick, setPick] = useState<Pick | null>(null);
  const [form, setForm] = useState<Form | null>(null);
  const [layers, setLayers] = useState<Record<LayerKey, boolean>>({ incidents: true, reports: true, units: true, shelters: true, closures: true, areas: true, cutoff: true, access: false, heat: false, buildings: true });
  const [hazardMap, setHazardMap] = useState<Hazard>(state.situation.hazard);
  const [travel, setTravel] = useState<Travel>("walk");
  const [route, setRoute] = useState<RouteView | null>(null);
  const host = useRef<HTMLDivElement>(null);
  const [scene, setScene] = useState<Scene | null>(null);

  useEffect(() => { const s = new Scene(host.current!); setScene(s); return () => { s.destroy(); setScene(null); }; }, []);
  // The map follows the situation; afterwards everybody may look at another hazard.
  useEffect(() => setHazardMap(state.situation.hazard), [state.situation.hazard]);

  const help = useMemo<MapHelp>(() => ({
    ask: (use) => { if (scene) { scene.onPlace = use; scene.cursor(use !== null); } },
    draft: (points, closed = false, shape = null, road = null) => scene?.draft(points, closed, shape, road),
    fly: (p) => scene?.fly(p),
    fit: (points) => scene?.fit(points),
  }), [scene]);

  const choose = useCallback((p: Pick | null) => { setForm(null); setPick(p); if (p) setTab(p.kind === "shelter" ? "shelter" : "detail"); }, []);
  const start = (f: Form) => { setPick(null); setForm(f); setTab(f === "shelter" ? "shelter" : "detail"); };
  const go = (t: Tab) => { setTab(t); if (t !== "detail" && t !== "shelter") setForm(null); };

  const incidents = useMemo(() => state.incidents.filter((i) => mode === "all" || i.hazard === mode), [state.incidents, mode]);
  const reports = useMemo(() => state.reports.filter((r) => r.status === "new"), [state.reports]);
  const hazard = state.situation.hazard;

  useEffect(() => { if (scene) scene.onPick = (p) => { if (p.kind === "unit") { const u = state.units.find((x) => x.id === p.id); if (u?.incidentId) choose({ kind: "incident", id: u.incidentId }); } else choose(p); }; }, [scene, state.units, choose]);
  useEffect(() => scene?.show({ hazardMap, layers, hazard: route?.hazard ?? hazard, travel }, state.closures), [scene, hazardMap, layers, hazard, travel, state.closures, route?.hazard]);
  useEffect(() => scene?.incidents(layers.incidents ? incidents.filter((i) => i.status !== "done") : [], pick?.kind === "incident" ? pick.id : null), [scene, incidents, layers.incidents, pick]);
  useEffect(() => scene?.reports(layers.reports ? reports : [], pick?.kind === "report" ? pick.id : null), [scene, reports, layers.reports, pick]);
  useEffect(() => scene?.shelters(layers.shelters ? state.shelters : [], pick?.kind === "shelter" ? pick.id : null, hazard, (s) => !usable(s, hazard)), [scene, state.shelters, layers.shelters, pick, hazard]);
  useEffect(() => scene?.units(layers.units ? state.units : [], pick?.kind === "incident" ? pick.id : null), [scene, state.units, layers.units, pick]);
  useEffect(() => { scene?.facilities(state.facilities); scene?.districts(state.districts); }, [scene, state.facilities, state.districts]);
  useEffect(() => scene?.areas(state.areas), [scene, state.areas]);
  useEffect(() => scene?.closures(state.closures, route?.trial ?? []), [scene, state.closures, route?.trial]);
  useEffect(() => scene?.cutOff(route?.cutOff ?? state.cutOff, !!route?.cutOff && route.isTrial), [scene, state.cutOff, route]);
  useEffect(() => scene?.heat([...reports.map((r) => ({ at: r.at, weight: r.severity / 3 })), ...incidents.filter((i) => i.status !== "done").map((i) => ({ at: i.at, weight: (5 - i.urgency) / 4 }))]), [scene, reports, incidents]);
  useEffect(() => {
    if (tab === "route" && route) scene?.ways(route.answer?.usual ?? null, route.answer?.ways ?? [], route.chosen, route.answer?.blocked ?? [], { from: route.from, to: route.to });
    else scene?.ways(null, [], 0, [], { from: null, to: null });
  }, [scene, route, tab]);
  // Leaving a tab ends what it asked of the map.
  useEffect(() => () => { help.ask(null); help.draft([]); }, [tab, form, help]);

  const chosen = pick?.kind === "incident" ? state.incidents.find((i) => i.id === pick.id) : undefined;
  const report = pick?.kind === "report" ? state.reports.find((r) => r.id === pick.id) : undefined;
  const closure = pick?.kind === "closure" ? state.closures.find((c) => c.id === pick.id) : undefined;
  return (
    <div className="desk">
      <Header state={state} live={live} mode={mode} setMode={setMode} />
      <div className="tools">
        {may(role, "drill") && <Drills state={state} />}
        <span className="grow" />
        {may(role, "incident") && <button onClick={() => start("incident")} aria-pressed={form === "incident"}>＋ 事案</button>}
        <button onClick={() => start("report")} aria-pressed={form === "report"}>＋ 被害報告</button>
        {may(role, "shelter") && <button onClick={() => start("shelter")} aria-pressed={form === "shelter"}>＋ 避難所</button>}
        {may(role, "closure") && <button onClick={() => start("closure")} aria-pressed={form === "closure"}>＋ 通行規制</button>}
      </div>
      <Queue incidents={incidents} reports={reports} pick={pick} choose={(p, at) => { choose(p); scene?.fly(at); }} />
      <section className="map" aria-label="地図">
        <div ref={host} className="canvas" />
        <aside className="layers">
          <h2>表示</h2>
          {LAYERS.map(([k, name]) => (
            <button key={k} role="switch" aria-checked={layers[k]} onClick={() => setLayers({ ...layers, [k]: !layers[k] })}><i className={`sw-${k}`} />{name}<em>{layers[k] ? "ON" : "OFF"}</em></button>
          ))}
          <h2>ハザードマップ</h2>
          {(["none", "flood_l1", "flood_l2", "quake"] as Hazard[]).map((h) => <button key={h} role="radio" aria-checked={hazardMap === h} onClick={() => setHazardMap(h)}>{h === "none" ? "表示しない" : HAZARD[h]}</button>)}
        </aside>
        <Legend hazard={hazardMap} access={layers.access} quake={hazard === "quake"} />
        <button className="home" onClick={() => scene?.home()}>市全体を表示</button>
      </section>
      <section className="side">
        <nav role="tablist">{TABS.map(([t, name]) => <button key={t} role="tab" aria-selected={tab === t} onClick={() => go(t)}>{name}{t === "share" && <Unread state={state} />}</button>)}</nav>
        <div className="body">
          {tab === "detail" && (form === "incident" ? <NewIncident help={help} done={(id) => choose(id ? { kind: "incident", id } : null)} />
            : form === "report" ? <NewReport help={help} done={() => setForm(null)} />
            : form === "closure" ? <NewClosure help={help} done={() => setForm(null)} />
            : chosen ? <IncidentPanel key={chosen.id} incident={chosen} state={state} />
            : report ? <ReportPanel key={report.id} report={report} state={state} choose={choose} help={help} />
            : closure ? <ClosurePanel key={closure.id} closure={closure} state={state} done={() => choose(null)} />
            : <Overview state={state} choose={choose} />)}
          {tab === "shelter" && (form === "shelter" ? <NewShelter help={help} hazard={hazard} done={(id) => choose(id ? { kind: "shelter", id } : null)} />
            : <Shelters state={state} selected={pick?.kind === "shelter" ? pick.id : null} choose={(s) => { choose(s ? { kind: "shelter", id: s.id } : null); if (s) scene?.fly(s.at); }} />)}
          {tab === "route" && <Routes state={state} help={help} view={route} setView={setRoute} travel={travel} setTravel={setTravel} />}
          {tab === "area" && <Areas state={state} help={help} />}
          {tab === "share" && <Share state={state} />}
          {tab === "log" && <Chronology />}
        </div>
      </section>
    </div>
  );
}

function Unread({ state }: { state: State }) {
  const n = state.bulletins.filter((b) => b.to.includes(state.user.org) && !b.acks.some((a) => a.org === state.user.org)).length;
  return n ? <em aria-label={`未確認 ${n}件`}>{n}</em> : null;
}

function Header({ state, live, mode, setMode }: { state: State; live: boolean; mode: Mode | "all"; setMode: (m: Mode | "all") => void }) {
  const now = useNow(1000);
  const waiting = state.incidents.filter((i) => i.status === "new");
  const opened = state.shelters.filter((s) => s.status === "open");
  const people = opened.reduce((n, s) => n + s.occupancy, 0);
  const room = opened.reduce((n, s) => n + s.capacity, 0);
  const cut = state.cutOff.reduce((n, c) => n + c.residents, 0);
  const s = state.situation;
  return (
    <header>
      <div className="brand"><img src="/icon.svg" width={34} height={34} alt="" /><div><strong>Shirube</strong><small>災害対応・避難調整</small></div></div>
      <div className={`situation ${s.mode}`}>{s.exercise && <b>訓練</b>}<div><strong>{s.title}</strong><small>{s.mode === "normal" ? "想定なし" : HAZARD[s.hazard]}</small></div></div>
      <Pills label="災害の種類で絞り込む" value={mode} onChange={setMode} options={[["all", "すべて"], ["quake", MODE.quake], ["flood", MODE.flood], ["normal", MODE.normal]]} />
      <dl>
        <div><dt>未対応の事案</dt><dd className={waiting.length ? "hot" : ""}>{waiting.length}</dd></div>
        <div><dt>うち最優先</dt><dd className={waiting.some((i) => i.urgency === 1) ? "red" : ""}>{waiting.filter((i) => i.urgency === 1).length}</dd></div>
        <div className="wide"><dt>避難者 / 開設中の定員</dt><dd>{count(people)}<small> / {count(room)}人</small></dd><Bar value={room ? people / room : 0} tone={room && people / room > 0.9 ? "warn" : "good"} /></div>
        <div><dt>通行規制</dt><dd>{state.closures.length}</dd></div>
        <div><dt>孤立のおそれ</dt><dd className={cut ? "pink" : ""}>{count(cut)}<small>人</small></dd></div>
      </dl>
      <div className="who">
        <span className={`live ${live ? "on" : ""}`}>{live ? "接続中" : "再接続中"}</span>
        <time>{new Date(now).toLocaleTimeString("ja-JP", { hour: "2-digit", minute: "2-digit", second: "2-digit", timeZone: "Asia/Tokyo" })}</time>
        <div><strong>{state.user.name}</strong><small>{state.user.orgName}</small></div>
        <button onClick={() => void attempt(async () => { await post("/logout"); close(); })}>ログアウト</button>
      </div>
    </header>
  );
}

function Drills({ state }: { state: State }) {
  const [busy, setBusy] = useState(false);
  const run = (name: string) => { setBusy(true); void attempt(() => post(`/drill/${name}`)).finally(() => setBusy(false)); };
  return (
    <div className="drills"><span>訓練</span>
      <button disabled={busy} onClick={() => run("flood")}>洪水を想定</button>
      <button disabled={busy} onClick={() => run("quake")}>地震を想定</button>
      <button disabled={busy || !state.situation.exercise} onClick={() => run("reports")}>報告が集中</button>
      <button disabled={busy || !state.situation.exercise} onClick={() => run("reset")}>訓練を終了</button>
    </div>
  );
}

function Legend({ hazard, access, quake }: { hazard: Hazard; access: boolean; quake: boolean }) {
  if (hazard === "none" && !access) return null;
  return (
    <div className="legend">
      {access && <div><h3>道路</h3>{([["#2f9e74", "通れる"], ["#e0a53a", quake ? "注意（狭い道・橋）" : "注意（浅い冠水）"], ["#8a3340", "浸水で不可"], ["#ff4d5e", "通行止め"]] as const).map(([c, t]) => quake && t === "浸水で不可" ? null : <span key={t}><i style={{ background: c }} />{t}</span>)}</div>}
      {(hazard === "flood_l1" || hazard === "flood_l2") && <div><h3>浸水の深さ</h3>{DEPTH.map(([, t, c]) => <span key={t}><i style={{ background: c }} />{t}</span>)}</div>}
      {hazard === "quake" && <div><h3>想定震度</h3>{SHAKING.map(([t, c]) => <span key={t}><i style={{ background: c }} />{t}</span>)}</div>}
    </div>
  );
}

function Overview({ state, choose }: { state: State; choose: (p: Pick) => void }) {
  const next = state.incidents.filter((i) => i.status === "new").slice(0, 3);
  const free = state.units.filter((u) => u.status === "ready");
  return (
    <div className="stack">
      <h2>いまの状況</h2>
      <p className="hint">左の一覧か地図の印を選ぶと、ここに内容と対応の候補が表示されます。</p>
      {next.length > 0 && <><h3>先に対応する事案</h3>{next.map((i) => <button key={i.id} className="row" onClick={() => choose({ kind: "incident", id: i.id })}><b className={`dot u${i.urgency}`} />{i.title}<small>{i.district}</small></button>)}</>}
      <h3>待機中の隊 <small>{free.length} / {state.units.length}</small></h3>
      <div className="wrap">{state.units.map((u) => <span key={u.id} className={`unit ${u.kind} ${u.status}`}>{u.callSign}</span>)}</div>
      {state.cutOff.map((c, i) => <p key={i} className="alert pink">{c.districts.join("・")}で約{count(c.residents)}人（65歳以上 {count(c.over65)}人）へ車で行けません</p>)}
      <button className="quiet" onClick={() => void attempt(async () => { await get("/state"); await open(); })}>最新の状態を読み直す</button>
    </div>
  );
}
