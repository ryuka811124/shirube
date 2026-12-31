import { useEffect, useState } from "react";
import type { MapHelp } from "../App";
import { get, patch, post } from "../api";
import { attempt, toast } from "../store";
import type { Candidate, Incident, IncidentKind, Site, State } from "../types";
import { Chip, Empty, Field, KindMark, Pills, Urgency } from "../ui";
import { ADVICE, code, INCIDENT, INCIDENT_STATUS, may, metres, minutes, time, UNIT, UNIT_STATUS, URGENCY } from "../words";

export function IncidentPanel({ incident: i, state }: { incident: Incident; state: State }) {
  const [candidates, setCandidates] = useState<Candidate[] | null>(null);
  const [note, setNote] = useState("");
  const [busy, setBusy] = useState(false);
  const here = state.units.filter((u) => u.incidentId === i.id);
  const edit = may(state.user.role, "incident");
  // Free units and open roads decide who is near.
  const key = `${state.units.map((u) => u.status).join()}/${state.closures.length}`;
  useEffect(() => {
    if (i.status === "done") return;
    let on = true;
    get<Candidate[]>(`/incidents/${i.id}/candidates`).then((c) => { if (on) setCandidates(c); }, () => { if (on) setCandidates([]); });
    return () => { on = false; };
  }, [i.id, i.status, key]);
  const act = (work: () => Promise<unknown>) => { setBusy(true); void attempt(work).finally(() => setBusy(false)); };
  return (
    <div className="stack">
      <div className="title"><KindMark kind={i.kind} urgency={i.urgency} /><h2>{i.title}</h2></div>
      <div className="chips"><Chip>{code(i.id)}</Chip><Urgency level={i.urgency} /><Chip>{INCIDENT[i.kind].name}</Chip><Chip tone={i.status}>{INCIDENT_STATUS[i.status]}</Chip></div>
      <p>{i.detail}</p>
      <dl className="facts">
        <dt>場所</dt><dd>{i.district}・{i.road}</dd><dt>受付</dt><dd>{time(i.openedAt)}　{i.caller || "—"}</dd>
        <dt>対象者</dt><dd>{i.people === null ? <span className="missing">人数を確認してください</span> : `${i.people}人`}</dd>
        {i.reports > 0 && <><dt>関連する報告</dt><dd>{i.reports}件</dd></>}
      </dl>
      {i.status !== "done" && <div className="advice"><small>まず行うこと</small>{ADVICE[i.kind]}</div>}
      {here.length > 0 && <><h3>出動している隊</h3>{here.map((u) => <p key={u.id} className="row still"><span className={`unit ${u.kind}`}>{u.callSign}</span>{UNIT_STATUS[u.status]}<small>{u.eta !== null && u.status === "moving" ? `あと約${minutes(u.eta / 60)}` : ""}</small></p>)}</>}
      {i.status !== "done" && may(state.user.role, "dispatch") && (
        <>
          <h3>出動できる隊 <small>通れる道路での到着時間</small></h3>
          {candidates?.slice(0, 5).map((c) => (
            <div key={c.unitId} className={`row still ${c.fits ? "" : "dim"}`}><span className={`unit ${c.kind}`}>{c.callSign}</span><span>{UNIT[c.kind].name}<small>{metres(c.metres)}{c.rest > 0 && <em className="boat">　手前{metres(c.rest)}からボート等</em>}</small></span><b>{minutes(c.minutes)}</b>
              <button className={c.fits ? "primary slim" : "slim"} disabled={busy} onClick={() => act(() => post(`/incidents/${i.id}/dispatch`, { unitId: c.unitId }))}>出動</button></div>
          ))}
          {candidates?.length === 0 && <Empty>現場まで車で行ける待機中の隊がありません</Empty>}
        </>
      )}
      {edit && i.status !== "done" && (
        <form onSubmit={(e) => { e.preventDefault(); if (note.trim()) act(async () => { await patch(`/incidents/${i.id}`, { note }); setNote(""); }); }}>
          <Field label="対応の記録"><textarea rows={2} value={note} maxLength={500} onChange={(e) => setNote(e.target.value)} placeholder="例: 2人を救助し、市立病院へ搬送中" /></Field>
          <div className="actions">
            <select aria-label="緊急度" value={i.urgency} onChange={(e) => act(() => patch(`/incidents/${i.id}`, { urgency: Number(e.target.value) }))}>{[1, 2, 3, 4].map((n) => <option key={n} value={n}>緊急度 {URGENCY[n]}</option>)}</select>
            <span className="grow" />
            <button disabled={busy || !note.trim()}>記録する</button>
            <button type="button" className="done" disabled={busy} onClick={() => act(async () => { await patch(`/incidents/${i.id}`, { status: "done" }); toast(`${code(i.id)} を完了にしました`); })}>対応完了</button>
          </div>
        </form>
      )}
      <h3>経過</h3>
      <ol className="notes">{i.notes.map((n, k) => <li key={k}><time>{time(n.at)}</time><span>{n.body}<small>{n.by}{n.org ? `（${state.orgs.find((o) => o.id === n.org)?.short}）` : ""}</small></span></li>)}</ol>
    </div>
  );
}

export function NewIncident({ help, done }: { help: MapHelp; done: (id: number | null) => void }) {
  const [site, setSite] = useState<(Site & { lon: number; lat: number }) | null>(null);
  const [kind, setKind] = useState<IncidentKind>("rescue");
  const [urgency, setUrgency] = useState("2");
  const [title, setTitle] = useState("");
  const [detail, setDetail] = useState("");
  const [people, setPeople] = useState("");
  usePlace(help, setSite);
  return (
    <form className="stack" onSubmit={(e) => { e.preventDefault(); if (site) void attempt(async () => done((await post<{ id: number }>("/incidents", { kind, urgency: Number(urgency), title, detail, people: people ? Number(people) : null, caller: "本部で入力", lon: site.lon, lat: site.lat })).id)); }}>
      <h2>事案を登録</h2>
      <PlaceBox site={site} />
      <Field label="種類"><select value={kind} onChange={(e) => setKind(e.target.value as IncidentKind)}>{Object.entries(INCIDENT).map(([k, v]) => <option key={k} value={k}>{v.name}</option>)}</select></Field>
      <div className="field"><span>緊急度</span><Pills label="緊急度" value={urgency} onChange={setUrgency} options={[["1", "最優先"], ["2", "高"], ["3", "中"], ["4", "低"]]} /></div>
      <Field label="件名"><input value={title} onChange={(e) => setTitle(e.target.value)} required minLength={2} maxLength={80} /></Field>
      <Field label="内容"><textarea rows={3} value={detail} onChange={(e) => setDetail(e.target.value)} maxLength={1000} /></Field>
      <Field label="対象者の人数" hint="分かる場合"><input type="number" min={0} max={99999} value={people} onChange={(e) => setPeople(e.target.value)} /></Field>
      <div className="actions"><button type="button" onClick={() => done(null)}>やめる</button><span className="grow" /><button className="primary" disabled={!site}>登録する</button></div>
    </form>
  );
}

/** Asks for a place on the map and reads what is known about it. */
export function usePlace(help: MapHelp, use: (s: Site & { lon: number; lat: number }) => void, road = false) {
  useEffect(() => {
    help.ask((p) => { void attempt(async () => { const s = await get<Site>(`/site?lon=${p.lon}&lat=${p.lat}`); use({ ...s, ...p }); help.draft(road ? [] : [p], false, null, road ? s.roadLine : null); }); });
    return () => { help.ask(null); help.draft([]); };
  }, [help]);
}
export function PlaceBox({ site }: { site: Site | null }) {
  return <div className={`place ${site ? "set" : ""}`}>{site ? <><strong>{site.district}・{site.road}</strong><small>半径500 mに約{site.residents500.toLocaleString()}人。別の場所を押すと変更できます</small></> : <><strong>地図で場所を選んでください</strong><small>地図の上を押すと、町と道路が入ります</small></>}</div>;
}
