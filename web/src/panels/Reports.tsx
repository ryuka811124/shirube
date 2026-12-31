import { useState } from "react";
import type { MapHelp } from "../App";
import { post } from "../api";
import type { Pick } from "../map/scene";
import { attempt, toast } from "../store";
import type { Report, ReportKind, Site, State } from "../types";
import { Chip, Field, Pills } from "../ui";
import { code, may, REPORT, SEVERITY, time } from "../words";
import { PlaceBox, usePlace } from "./Incidents";

export function ReportPanel({ report: r, state, choose, help }: { report: Report; state: State; choose: (p: Pick | null) => void; help: MapHelp }) {
  const [closeRoad, setCloseRoad] = useState(false);
  const similar = r.similar.map((id) => state.reports.find((x) => x.id === id)).filter((x) => x !== undefined);
  const near = state.incidents.filter((i) => i.status !== "done" && Math.hypot((i.at.lon - r.at.lon) * 92800, (i.at.lat - r.at.lat) * 111000) < 500);
  const act = (body: object, text: string) => void attempt(async () => { await post(`/reports/${r.id}/triage`, { closeRoad, ...body }); toast(text); choose(null); });
  const edit = r.status === "new" && may(state.user.role, "incident");
  return (
    <div className="stack">
      <h2>被害報告 {r.id}</h2>
      <div className="chips"><Chip>{REPORT[r.kind]}</Chip><Chip tone={`s${r.severity}`}>{SEVERITY[r.severity]}</Chip><Chip>{r.source === "mobile" ? "携帯アプリから" : "画面から"}</Chip></div>
      <p className="quote">{r.body}</p>
      <dl className="facts"><dt>場所</dt><dd>{r.district}・{r.road}</dd><dt>報告者</dt><dd>{r.by}</dd><dt>確認</dt><dd>{time(r.observedAt)}<small>　受信 {time(r.receivedAt)}</small></dd></dl>
      {similar.length > 0 && (
        <><h3>似た報告 <small>同じ種類で250 m以内</small></h3>
          {similar.map((s) => <div key={s.id} className="row still"><span>{s.body}<small>{s.by}　{time(s.observedAt)}</small></span><button className="slim" onClick={() => { choose({ kind: "report", id: s.id }); help.fly(s.at); }}>見る</button>
            {edit && <button className="slim" onClick={() => act({ action: "duplicate", reportId: s.id }, "同じ内容の報告として整理しました")}>同じ内容</button>}</div>)}</>
      )}
      {edit && near.length > 0 && (
        <><h3>近くの事案 <small>500 m以内</small></h3>
          {near.map((i) => <div key={i.id} className="row still"><span>{i.title}<small>{code(i.id)}</small></span><button className="slim" onClick={() => act({ action: "link", incidentId: i.id }, `${code(i.id)} に報告を追加しました`)}>追加</button></div>)}</>
      )}
      {edit && (
        <><label className="check"><input type="checkbox" checked={closeRoad} onChange={(e) => setCloseRoad(e.target.checked)} />最寄りの道路を通行止めにする（{r.road}）</label>
          <div className="actions"><button onClick={() => act({ action: "dismiss" }, "対応不要にしました")}>対応不要</button><span className="grow" /><button className="primary" onClick={() => act({ action: "incident" }, "事案として登録しました")}>事案にする</button></div></>
      )}
    </div>
  );
}

export function NewReport({ help, done }: { help: MapHelp; done: () => void }) {
  const [site, setSite] = useState<(Site & { lon: number; lat: number }) | null>(null);
  const [kind, setKind] = useState<ReportKind>("flood");
  const [severity, setSeverity] = useState("2");
  const [body, setBody] = useState("");
  usePlace(help, setSite);
  return (
    <form className="stack" onSubmit={(e) => { e.preventDefault(); if (site) void attempt(async () => { await post("/reports", { kind, severity: Number(severity), body, lon: site.lon, lat: site.lat }); done(); }); }}>
      <h2>被害を報告</h2>
      <PlaceBox site={site} />
      <Field label="種類"><select value={kind} onChange={(e) => setKind(e.target.value as ReportKind)}>{Object.entries(REPORT).map(([k, v]) => <option key={k} value={k}>{v}</option>)}</select></Field>
      <div className="field"><span>被害の程度</span><Pills label="被害の程度" value={severity} onChange={setSeverity} options={[["1", "軽い"], ["2", "中くらい"], ["3", "重い"]]} /></div>
      <Field label="見た状況"><textarea rows={4} value={body} onChange={(e) => setBody(e.target.value)} required minLength={2} maxLength={500} /></Field>
      <div className="actions"><button type="button" onClick={done}>やめる</button><span className="grow" /><button className="primary" disabled={!site}>報告する</button></div>
    </form>
  );
}
