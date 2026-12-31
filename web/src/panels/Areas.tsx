import { useEffect, useState } from "react";
import type { MapHelp } from "../App";
import { del, post } from "../api";
import { attempt } from "../store";
import type { Hazard, Impact, Point, State } from "../types";
import { Chip, Empty, Field, Pills } from "../ui";
import { count, LEVEL, may, time } from "../words";

const DISTRICTS = ["港町", "西浜", "東浜", "臨海", "若葉台", "駅前", "本町", "松ヶ丘", "柳原", "川端", "東野", "北原", "奥沢", "峰山", "西野"];

export function Areas({ state, help }: { state: State; help: MapHelp }) {
  const [making, setMaking] = useState(false);
  const edit = may(state.user.role, "area");
  return making ? <NewArea help={help} hazard={state.situation.hazard} done={() => setMaking(false)} /> : (
    <div className="stack">
      <h2>避難情報 <small>{state.areas.length}件 発令中</small></h2>
      {edit && <button className="primary" onClick={() => setMaking(true)}>区域を決めて発令する</button>}
      {state.areas.map((a) => (
        <article key={a.id} className={`area l${a.level}`}>
          <div><Chip tone={`l${a.level}`}>警戒レベル{a.level}</Chip><strong>{LEVEL[a.level]}</strong><small>{time(a.issuedAt)}</small></div>
          <h3>{a.name}</h3><p>{a.reason}</p>
          <dl><div><dt>住民</dt><dd>{count(a.residents)}人</dd></div><div><dt>65歳以上</dt><dd>{count(a.over65)}人</dd></div><div><dt>建物</dt><dd>{count(a.buildings)}棟</dd></div></dl>
          {edit && <button className="slim" onClick={() => void attempt(() => del(`/areas/${a.id}`))}>解除する</button>}
        </article>
      ))}
      {!state.areas.length && <Empty>発令中の避難情報はありません</Empty>}
    </div>
  );
}

function NewArea({ help, hazard, done }: { help: MapHelp; hazard: Hazard; done: () => void }) {
  const flood = hazard === "flood_l1" || hazard === "flood_l2";
  const [how, setHow] = useState<"draw" | "district">("draw");
  const [ring, setRing] = useState<Point[]>([]);
  const [districts, setDistricts] = useState<string[]>([]);
  const [wetOnly, setWetOnly] = useState(flood);
  const [impact, setImpact] = useState<Impact | null>(null);
  const [level, setLevel] = useState("4");
  const [name, setName] = useState("");
  const [reason, setReason] = useState("");
  const shape = how === "draw" ? (ring.length > 2 ? { ring } : null) : districts.length ? { districts, hazard: wetOnly && flood ? hazard : null } : null;
  const key = JSON.stringify(shape);
  useEffect(() => {
    if (how !== "draw") { help.ask(null); return; }
    help.ask((p) => setRing((r) => [...r, p]));
    return () => help.ask(null);
  }, [how, help]);
  useEffect(() => () => help.draft([]), [help]); // the outline goes with the form
  useEffect(() => { help.draft(how === "draw" ? ring : [], true, how === "district" ? impact?.shape ?? null : null); }, [ring, how, impact, help]);
  useEffect(() => {
    if (!shape) { setImpact(null); return; }
    let on = true;
    void attempt(async () => { const i = await post<Impact>("/areas/impact", shape); if (on) setImpact(i); });
    return () => { on = false; };
  }, [key]);
  return (
    <form className="stack" onSubmit={(e) => { e.preventDefault(); if (shape) void attempt(async () => { await post("/areas", { name, level: Number(level), reason, shape }); done(); }); }}>
      <h2>避難情報を発令</h2>
      <Pills label="区域の決め方" value={how} onChange={setHow} options={[["draw", "地図で囲む"], ["district", "町から選ぶ"]]} />
      {how === "draw" ? <div className="place set"><strong>{ring.length ? `${ring.length}点を選択中` : "地図を順に押して囲んでください"}</strong><small>3点以上で対象の人数を計算します</small>{ring.length > 0 && <button type="button" className="slim" onClick={() => setRing(ring.slice(0, -1))}>1点戻す</button>}</div>
        : <><div className="wrap">{DISTRICTS.map((d) => <button type="button" key={d} className="chip" aria-pressed={districts.includes(d)} onClick={() => setDistricts(districts.includes(d) ? districts.filter((x) => x !== d) : [...districts, d])}>{d}</button>)}</div>
          {flood && <label className="check"><input type="checkbox" checked={wetOnly} onChange={(e) => setWetOnly(e.target.checked)} />浸水が想定される範囲だけにする</label>}</>}
      {impact && <div className="impact">
        <div><b>{count(impact.residents)}</b>人<small>対象の住民</small></div><div><b>{count(impact.over65)}</b>人<small>うち65歳以上</small></div><div><b>{count(impact.buildings)}</b>棟<small>建物</small></div><div><b>{impact.km2.toFixed(2)}</b>km²<small>道路 {impact.roadKm.toFixed(1)} km</small></div>
        {impact.shelters.length > 0 && <p>区域内の避難所: {impact.shelters.join("、")}</p>}
      </div>}
      <div className="field"><span>警戒レベル</span><Pills label="警戒レベル" value={level} onChange={setLevel} options={[["3", "3 高齢者等避難"], ["4", "4 避難指示"], ["5", "5 緊急安全確保"]]} /></div>
      <Field label="区域の名称"><input value={name} onChange={(e) => setName(e.target.value)} required minLength={2} maxLength={60} /></Field>
      <Field label="理由"><input value={reason} onChange={(e) => setReason(e.target.value)} maxLength={300} /></Field>
      <div className="actions"><button type="button" onClick={done}>やめる</button><span className="grow" /><button className="primary" disabled={!impact}>発令する</button></div>
    </form>
  );
}
