import { useState } from "react";
import type { MapHelp } from "../App";
import { patch, post } from "../api";
import { attempt } from "../store";
import type { Hazard, Shelter, Site, State } from "../types";
import { Bar, Chip, Empty, Field, load, Pills } from "../ui";
import { ago, count, depth, HAZARD, may, SHELTER_STATUS, usable } from "../words";
import { PlaceBox, usePlace } from "./Incidents";

const FEATURES: ["barrierFree" | "pets" | "generator" | "water", string][] = [["barrierFree", "バリアフリー"], ["pets", "ペット可"], ["generator", "発電機"], ["water", "給水"]];

export function Shelters({ state, selected, choose }: { state: State; selected: number | null; choose: (s: Shelter | null) => void }) {
  const [only, setOnly] = useState<"open" | "room" | "all">(state.shelters.some((s) => s.status === "open") ? "open" : "all");
  const hazard = state.situation.hazard;
  const one = state.shelters.find((s) => s.id === selected);
  if (one) return <ShelterPanel key={one.id} shelter={one} state={state} back={() => choose(null)} />;
  const list = state.shelters.filter((s) => only === "all" || (s.status === "open" && (only === "open" || s.occupancy < s.capacity * 0.9))).sort((a, b) => b.occupancy / b.capacity - a.occupancy / a.capacity);
  return (
    <div className="stack">
      <h2>避難所 <small>{state.shelters.filter((s) => s.status === "open").length}か所 開設中 / {state.shelters.length}</small></h2>
      <Pills small label="避難所の絞り込み" value={only} onChange={setOnly} options={[["open", "開設中"], ["room", "空きあり"], ["all", "すべて"]]} />
      {list.map((s) => (
        <button key={s.id} className="shelter" onClick={() => choose(s)}>
          <span><strong>{s.name}</strong><small>{s.district}　{s.status === "open" ? `${ago(s.updatedAt)}に更新` : SHELTER_STATUS[s.status]}</small></span>
          <span className="num">{s.status === "open" ? <><b>{count(s.occupancy)}</b> / {count(s.capacity)}人</> : <>定員 {count(s.capacity)}人</>}</span>
          <Bar value={s.occupancy / s.capacity} tone={load(s.occupancy, s.capacity)} />
          {!usable(s, hazard) && <em>この想定では使えません（{depth(hazard === "flood_l2" ? s.depthL2 : s.depthL1)}）</em>}
        </button>
      ))}
      {!list.length && <Empty>該当する避難所はありません</Empty>}
    </div>
  );
}

function ShelterPanel({ shelter: s, state, back }: { shelter: Shelter; state: State; back: () => void }) {
  const [people, setPeople] = useState(String(s.occupancy));
  const edit = may(state.user.role, "shelter");
  const change = (body: object) => void attempt(() => patch(`/shelters/${s.id}`, body));
  return (
    <div className="stack">
      <button className="back" onClick={back}>← 避難所の一覧</button>
      <h2>{s.name}</h2>
      <div className="chips"><Chip tone={s.status === "open" ? "done" : ""}>{SHELTER_STATUS[s.status]}</Chip>{FEATURES.filter(([k]) => s[k]).map(([k, t]) => <Chip key={k}>{t}</Chip>)}</div>
      <div className="big"><b>{count(s.occupancy)}</b> / {count(s.capacity)}人<small>あと{count(Math.max(s.capacity - s.occupancy, 0))}人</small></div>
      <Bar value={s.occupancy / s.capacity} tone={load(s.occupancy, s.capacity)} />
      {!usable(s, state.situation.hazard) && <p className="alert">「{HAZARD[state.situation.hazard]}」では浸水のおそれがあります。避難先に案内しないでください。</p>}
      <dl className="facts"><dt>場所</dt><dd>{s.district}</dd><dt>計画規模の洪水</dt><dd>{depth(s.depthL1)}</dd><dt>想定最大の洪水</dt><dd>{depth(s.depthL2)}</dd><dt>想定震度</dt><dd>{s.shaking}</dd><dt>土砂災害</dt><dd>{s.steep ? "おそれあり" : "区域の外"}</dd>{s.note && <><dt>補足</dt><dd>{s.note}</dd></>}</dl>
      {edit && (
        <>
          {s.status === "open" && <form className="inline" onSubmit={(e) => { e.preventDefault(); change({ occupancy: Number(people) }); }}><Field label="現在の人数"><input type="number" min={0} max={40000} value={people} onChange={(e) => setPeople(e.target.value)} required /></Field><button className="primary">人数を更新</button></form>}
          <div className="actions">
            {s.status !== "open" && <button className="primary" onClick={() => change({ status: "open" })}>開設する</button>}
            {s.status === "closed" && <button onClick={() => change({ status: "preparing" })}>開設準備</button>}
            {s.status !== "closed" && <button onClick={() => change({ status: "closed" })}>閉鎖する</button>}
          </div>
        </>
      )}
    </div>
  );
}

export function NewShelter({ help, hazard, done }: { help: MapHelp; hazard: Hazard; done: (id: number | null) => void }) {
  const [site, setSite] = useState<(Site & { lon: number; lat: number }) | null>(null);
  const [name, setName] = useState("");
  const [capacity, setCapacity] = useState("");
  const [has, setHas] = useState({ barrierFree: false, pets: false, generator: false, water: false });
  usePlace(help, setSite);
  const fine = site && !site.warnings.length;
  return (
    <form className="stack" onSubmit={(e) => { e.preventDefault(); if (site) void attempt(async () => done((await post<{ id: number }>("/shelters", { name, capacity: Number(capacity), ...has, lon: site.lon, lat: site.lat })).id)); }}>
      <h2>避難所を登録</h2>
      <PlaceBox site={site} />
      {site && <div className={`check-site ${fine ? "good" : usable(site, hazard) ? "warn" : "bad"}`}><strong>立地の確認</strong>{fine ? <span>浸水・急傾斜・強い揺れの想定に入っていません</span> : site.warnings.map((w) => <span key={w}>{w}</span>)}</div>}
      <Field label="名称"><input value={name} onChange={(e) => setName(e.target.value)} required minLength={2} maxLength={60} /></Field>
      <Field label="収容人数"><input type="number" min={1} max={20000} value={capacity} onChange={(e) => setCapacity(e.target.value)} required /></Field>
      <div className="field"><span>設備</span><div className="checks">{FEATURES.map(([k, t]) => <label key={k} className="check"><input type="checkbox" checked={has[k]} onChange={(e) => setHas({ ...has, [k]: e.target.checked })} />{t}</label>)}</div></div>
      <div className="actions"><button type="button" onClick={() => done(null)}>やめる</button><span className="grow" /><button className="primary" disabled={!site}>登録する</button></div>
    </form>
  );
}
