import { useEffect, useRef, useState } from "react";
import type { MapHelp } from "../App";
import { get, post } from "../api";
import { attempt } from "../store";
import type { CutOff, Hazard, Point, RouteAnswer, SimulationAnswer, Site, State, Travel } from "../types";
import { Chip, Pills } from "../ui";
import { count, HAZARD, metres, minutes, TRAVEL } from "../words";

export interface RouteView {
  from: Point | null; to: Point | null; goal: string; answer: RouteAnswer | null; chosen: number; hazard: Hazard;
  trial: { id: number; road: string; line: Point[] }[]; cutOff: CutOff[] | null; isTrial: boolean;
}
const start = (hazard: Hazard): RouteView => ({ from: null, to: null, goal: "nearest", answer: null, chosen: 0, hazard, trial: [], cutOff: null, isTrial: false });
const RANK = ["案1", "案2", "案3"];

export function Routes({ state, help, view, setView, travel, setTravel }: { state: State; help: MapHelp; view: RouteView | null; setView: (v: RouteView | null) => void; travel: Travel; setTravel: (t: Travel) => void }) {
  const v = view ?? start(state.situation.hazard);
  const latest = useRef(v);
  latest.current = v;
  const [asking, setAsking] = useState<"from" | "to" | "close" | null>(v.from ? null : "from");
  const [plan, setPlan] = useState<SimulationAnswer | null>(null);
  const change = (part: Partial<RouteView>) => { latest.current = { ...latest.current, ...part }; setView(latest.current); };

  useEffect(() => {
    if (!asking) { help.ask(null); return; }
    help.ask((p) => {
      if (asking === "close") void attempt(async () => {
        const s = await get<Site>(`/site?lon=${p.lon}&lat=${p.lat}`);
        const { trial } = latest.current;
        change({ trial: trial.some((t) => t.id === s.roadId) ? trial.filter((t) => t.id !== s.roadId) : [...trial, { id: s.roadId, road: s.road, line: s.roadLine }] });
      });
      else { change(asking === "from" ? { from: p } : { to: p, goal: "point" }); setAsking(null); }
    });
    return () => help.ask(null);
  }, [asking, help]);

  // Asked again whenever the question or the roads change, so a new closure shows its effect at once.
  const trialIds = v.trial.map((t) => t.id).join();
  const roads = state.closures.map((c) => c.id).join();
  const places = state.shelters.map((s) => `${s.status}${s.occupancy}`).join();
  const [fitted, setFitted] = useState("");
  useEffect(() => {
    if (!v.from || (v.goal === "point" && !v.to)) return;
    let on = true;
    void attempt(async () => {
      const answer = await post<RouteAnswer>("/routes", { from: v.from, to: v.goal === "point" ? v.to : null, shelterId: /^\d+$/.test(v.goal) ? Number(v.goal) : null, travel, alsoClosed: v.trial.map((t) => t.id), hazard: v.hazard });
      if (!on) return;
      change({ answer, chosen: 0 });
      const key = `${v.from!.lon}/${v.goal}/${v.to?.lon}`;
      const all = [...answer.ways.flatMap((w) => w.line), ...(answer.usual?.line ?? [])];
      if (key !== fitted && all.length) { help.fit(all); setFitted(key); }
    });
    return () => { on = false; };
  }, [v.from, v.to, v.goal, v.hazard, travel, trialIds, roads, places]);

  useEffect(() => {
    let on = true;
    void attempt(async () => {
      const answer = await post<SimulationAnswer>("/simulations", { closed: v.trial.map((t) => t.id), hazard: v.hazard });
      if (on) { setPlan(answer); change({ cutOff: v.trial.length ? answer.cutOff : null, isTrial: v.trial.length > 0 }); }
    });
    return () => { on = false; };
  }, [trialIds, v.hazard, roads, places]);

  const a = v.answer;
  const usual = a?.usual;
  return (
    <div className="stack">
      <h2>避難経路を探す</h2>
      <div className="ends">
        <button className={asking === "from" ? "ask" : v.from ? "set" : ""} onClick={() => setAsking("from")}><b>出発</b>{asking === "from" ? "地図で場所を押してください" : v.from ? "地図で選んだ場所（変更）" : "地図で選ぶ"}</button>
        <select aria-label="目的地" value={v.goal} onChange={(e) => { const goal = e.target.value; if (goal === "point") { change({ goal, answer: null }); setAsking("to"); } else change({ goal, to: null }); }}>
          <option value="nearest">到着: 近くの避難所（自動）</option><option value="point">到着: 地図で選ぶ</option>
          {state.shelters.map((s) => <option key={s.id} value={s.id}>到着: {s.name}</option>)}
        </select>
      </div>
      {asking === "to" && <p className="hint">到着地を地図で押してください</p>}
      <Pills small label="移動の方法" value={travel} onChange={setTravel} options={[["walk", TRAVEL.walk], ["walk_slow", TRAVEL.walk_slow], ["car", TRAVEL.car]]} />
      <select aria-label="想定する災害" value={v.hazard} onChange={(e) => change({ hazard: e.target.value as Hazard })}>{Object.entries(HAZARD).map(([k, t]) => <option key={k} value={k}>想定: {t}</option>)}</select>

      {a?.message && <p className="alert">{a.message}</p>}
      {a?.ways.map((w, i) => (
        <button key={i} className={`way r${i}`} aria-pressed={v.chosen === i} onClick={() => change({ chosen: i })}>
          <b>{RANK[i]}</b><span><strong>{w.goal}</strong><small>{w.via.length ? `${w.via.join("、")} 経由` : "市道を通る経路"}</small></span>
          <span className="num"><b>{minutes(w.minutes)}</b>{metres(w.metres)}</span>
          <span className="chips">
            {w.wetMetres > 0 && <Chip tone="water">冠水 {metres(w.wetMetres)}</Chip>}{w.narrowMetres > 0 && <Chip tone="s2">狭い道 {metres(w.narrowMetres)}</Chip>}{w.steepMetres > 0 && <Chip tone="s3">急傾斜 {metres(w.steepMetres)}</Chip>}
            {!w.wetMetres && !w.narrowMetres && !w.steepMetres && <Chip tone="done">危険箇所なし</Chip>}{i > 0 && w.shared > 0 && <Chip>他の案と重なり {w.shared}%</Chip>}
          </span>
        </button>
      ))}
      {usual && a && a.blocked.length > 0 && (
        <div className="usual"><h3>ふだんの最短経路は使えません <small>{minutes(usual.minutes)}・{metres(usual.metres)}（地図の白い点線）</small></h3>
          <ul>{[...new Map(a.blocked.map((b) => [`${b.road}${b.why}`, b])).values()].slice(0, 5).map((b) => <li key={b.roadId}><i className={b.why} />{b.road}<small>{b.why === "closed" ? (b.simulated ? "仮の通行止め" : "通行止め") : `浸水 〜${b.depth} m`}</small></li>)}</ul></div>
      )}
      {a && a.ways.length > 0 && <p className="fine">{count(state.closures.length + v.trial.length)}件の規制と浸水・揺れの想定をもとに{a.millis < 1 ? "1ミリ秒未満" : `${a.millis.toFixed(0)}ミリ秒`}で計算</p>}

      <div className="trial">
        <h3>通行止めを試す <small>記録には残りません</small></h3>
        <button className={asking === "close" ? "ask" : ""} onClick={() => setAsking(asking === "close" ? null : "close")}>{asking === "close" ? "地図の道路を押す（押すたびに切り替え）" : "地図で道路を選ぶ"}</button>
        {v.trial.length > 0 && <div className="wrap">{v.trial.map((t) => <button key={t.id} className="chip pink" title="取り消す" onClick={() => change({ trial: v.trial.filter((x) => x.id !== t.id) })}>{t.road} ✕</button>)}<button className="quiet" onClick={() => change({ trial: [] })}>すべて取り消す</button></div>}
      </div>
      {plan && (
        <>
          {v.trial.length > 0 && <div className="effect">
            <p className={plan.newlyCutOff > 0 ? "alert pink" : "alert good"}>{plan.newlyCutOff > 0 ? `新たに約${count(plan.newlyCutOff)}人へ車で行けなくなります（${[...new Set(plan.cutOff.flatMap((c) => c.districts))].join("・")}）` : "新たに孤立する地域はありません"}</p>
            {plan.longerDistricts.length > 0 && <ul>{plan.longerDistricts.map((l) => <li key={l.district}>{l.district}<small>避難所まで {minutes(l.minutesBefore)} → {l.minutesNow === null ? "行けません" : minutes(l.minutesNow)}</small></li>)}</ul>}
          </div>}
          {plan.allocation.length > 0 && <Allocation plan={plan} />}
        </>
      )}
    </div>
  );
}

function Allocation({ plan }: { plan: SimulationAnswer }) {
  const districts = [...new Set(plan.allocation.map((m) => m.district))];
  return (
    <div className="allocation">
      <h3>避難先の割り当て <small>空きと移動時間から計算</small></h3>
      <table><tbody>{districts.map((d) => <tr key={d}><th>{d}</th><td>{plan.allocation.filter((m) => m.district === d).map((m) => <span key={m.shelterId}>{m.shelter} <b>{count(m.people)}人</b><small>{minutes(m.minutes)}</small></span>)}</td></tr>)}</tbody></table>
      <p className={plan.withoutPlace ? "alert" : "alert good"}>{plan.withoutPlace ? `${count(plan.withoutPlace)}人分の場所が足りません。避難所の追加開設が必要です` : "全員分の場所があります"}</p>
    </div>
  );
}
