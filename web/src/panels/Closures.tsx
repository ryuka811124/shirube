import { useState } from "react";
import type { MapHelp } from "../App";
import { del, post } from "../api";
import { attempt } from "../store";
import type { Cause, Closure, Site, State } from "../types";
import { Chip, Field, Pills } from "../ui";
import { CAUSE, count, may, time } from "../words";
import { usePlace } from "./Incidents";

export function ClosurePanel({ closure: c, state, done }: { closure: Closure; state: State; done: () => void }) {
  return (
    <div className="stack">
      <h2>{c.road}</h2>
      <div className="chips"><Chip tone="s3">{c.kind === "closed" ? "通行止め" : "車両通行止め"}</Chip><Chip>{CAUSE[c.cause]}</Chip></div>
      <p>{c.note}</p>
      <dl className="facts"><dt>開始</dt><dd>{time(c.since)}</dd><dt>登録</dt><dd>{state.orgs.find((o) => o.id === c.org)?.name}</dd><dt>沿道の住民</dt><dd>約{count(c.people)}人</dd></dl>
      {may(state.user.role, "closure") && <div className="actions"><span className="grow" /><button className="primary" onClick={() => void attempt(async () => { await del(`/closures/${c.id}`); done(); })}>規制を解除</button></div>}
    </div>
  );
}

export function NewClosure({ help, done }: { help: MapHelp; done: () => void }) {
  const [site, setSite] = useState<Site | null>(null);
  const [kind, setKind] = useState<"closed" | "walk_only">("closed");
  const [cause, setCause] = useState<Cause>("flood");
  const [note, setNote] = useState("");
  usePlace(help, setSite, true);
  return (
    <form className="stack" onSubmit={(e) => { e.preventDefault(); if (site) void attempt(async () => { await post("/closures", { roadId: site.roadId, kind, cause, note }); done(); }); }}>
      <h2>通行規制を登録</h2>
      <div className={`place ${site ? "set" : ""}`}>{site ? <><strong>{site.road}</strong><small>{site.district}。地図の黄色い線の区間です</small></> : <><strong>地図で道路を選んでください</strong><small>押した場所に最も近い区間が選ばれます</small></>}</div>
      <div className="field"><span>規制の内容</span><Pills label="規制の内容" value={kind} onChange={setKind} options={[["closed", "通行止め"], ["walk_only", "車両のみ通行止め"]]} /></div>
      <Field label="理由"><select value={cause} onChange={(e) => setCause(e.target.value as Cause)}>{Object.entries(CAUSE).map(([k, v]) => <option key={k} value={k}>{v}</option>)}</select></Field>
      <Field label="補足"><input value={note} onChange={(e) => setNote(e.target.value)} maxLength={200} /></Field>
      <div className="actions"><button type="button" onClick={done}>やめる</button><span className="grow" /><button className="primary" disabled={!site}>規制を登録</button></div>
    </form>
  );
}
