import { useState } from "react";
import { post } from "../api";
import { attempt } from "../store";
import type { Bulletin, State } from "../types";
import { Chip, Field, Pills } from "../ui";
import { ago, BULLETIN, time } from "../words";

export function Share({ state }: { state: State }) {
  const [writing, setWriting] = useState(false);
  const me = state.user.org;
  const short = (id: string) => state.orgs.find((o) => o.id === id)?.short ?? id;
  if (writing) return <Write state={state} done={() => setWriting(false)} />;
  return (
    <div className="stack">
      <h2>機関どうしの共有</h2>
      <button className="primary" onClick={() => setWriting(true)}>情報を送る</button>
      {state.bulletins.map((b) => {
        const mine = b.to.includes(me) && !b.acks.some((a) => a.org === me);
        return (
          <article key={b.id} className={`bulletin ${b.kind} ${mine ? "unread" : ""}`}>
            <div><Chip tone={b.kind}>{BULLETIN[b.kind]}</Chip><strong>{short(b.org)}</strong><small>{b.by}　{ago(b.at)}</small></div>
            <h3>{b.title}</h3><p>{b.body}</p>
            <div className="acks">{b.to.map((o) => { const a = b.acks.find((x) => x.org === o); return <span key={o} className={a ? "yes" : ""} title={a ? `${a.by} ${time(a.at)}` : "未確認"}>{a ? "✓ " : ""}{short(o)}</span>; })}
              {mine && <button className="primary slim" onClick={() => void attempt(() => post(`/bulletins/${b.id}/ack`))}>確認しました</button>}</div>
          </article>
        );
      })}
      <h3>他機関のシステム向けデータ <small>GeoJSON</small></h3>
      <div className="wrap"><a href="/api/export/closures.geojson" download="closures.geojson">通行規制</a><a href="/api/export/shelters.geojson" download="shelters.geojson">避難所</a><a href="/api/export/areas.geojson" download="areas.geojson">避難情報の区域</a></div>
    </div>
  );
}

function Write({ state, done }: { state: State; done: () => void }) {
  const others = state.orgs.filter((o) => o.id !== state.user.org);
  const [kind, setKind] = useState<Bulletin["kind"]>("info");
  const [title, setTitle] = useState("");
  const [body, setBody] = useState("");
  const [to, setTo] = useState(others.map((o) => o.id));
  return (
    <form className="stack" onSubmit={(e) => { e.preventDefault(); void attempt(async () => { await post("/bulletins", { kind, title, body, to }); done(); }); }}>
      <h2>情報を送る</h2>
      <Pills label="種類" value={kind} onChange={setKind} options={[["info", "情報"], ["request", "要請"], ["decision", "決定"]]} />
      <div className="field"><span>宛先</span><div className="wrap">{others.map((o) => <button type="button" key={o.id} className="chip" aria-pressed={to.includes(o.id)} onClick={() => setTo(to.includes(o.id) ? to.filter((x) => x !== o.id) : [...to, o.id])}>{o.short}</button>)}</div></div>
      <Field label="件名"><input value={title} onChange={(e) => setTitle(e.target.value)} required minLength={2} maxLength={80} /></Field>
      <Field label="本文"><textarea rows={5} value={body} onChange={(e) => setBody(e.target.value)} maxLength={2000} /></Field>
      <div className="actions"><button type="button" onClick={done}>やめる</button><span className="grow" /><button className="primary" disabled={!to.length}>送る</button></div>
    </form>
  );
}
