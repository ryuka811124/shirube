import { useState } from "react";
import type { Pick } from "../map/scene";
import type { Incident, Point, Report } from "../types";
import { Chip, Empty, KindMark, Pills, Urgency, useNow } from "../ui";
import { ago, code, INCIDENT, INCIDENT_STATUS, REPORT, SEVERITY } from "../words";

export function Queue({ incidents, reports, pick, choose }: { incidents: Incident[]; reports: Report[]; pick: Pick | null; choose: (p: Pick, at: Point) => void }) {
  const [list, setList] = useState<"incidents" | "reports">("incidents");
  const [only, setOnly] = useState<"open" | "top" | "done">("open");
  const now = useNow();
  const shown = incidents.filter((i) => (only === "done" ? i.status === "done" : i.status !== "done" && (only === "open" || i.urgency === 1)));
  return (
    <section className="queue" aria-label="受付一覧">
      <Pills label="一覧の種類" value={list} onChange={setList} options={[["incidents", `事案 ${incidents.filter((i) => i.status !== "done").length}`], ["reports", `未処理の報告 ${reports.length}`]]} />
      {list === "incidents" ? (
        <>
          <Pills small label="事案の絞り込み" value={only} onChange={setOnly} options={[["open", "未完了"], ["top", "最優先"], ["done", "完了"]]} />
          <ul>
            {shown.map((i) => (
              <li key={i.id}><button aria-current={pick?.kind === "incident" && pick.id === i.id} onClick={() => choose({ kind: "incident", id: i.id }, i.at)}>
                <KindMark kind={i.kind} urgency={i.urgency} />
                <span><strong>{i.title}</strong><small>{i.district}・{i.road}</small>
                  <span className="chips"><Urgency level={i.urgency} /><Chip>{INCIDENT[i.kind].name}</Chip><Chip tone={i.status}>{INCIDENT_STATUS[i.status]}</Chip></span></span>
                <em>{code(i.id)}<br />{ago(i.openedAt, now)}</em>
              </button></li>
            ))}
            {!shown.length && <Empty>該当する事案はありません</Empty>}
          </ul>
        </>
      ) : (
        <ul>
          {reports.map((r) => (
            <li key={r.id}><button aria-current={pick?.kind === "report" && pick.id === r.id} onClick={() => choose({ kind: "report", id: r.id }, r.at)}>
              <span className={`kind rep s${r.severity}`} aria-hidden>!</span>
              <span><strong>{r.body}</strong><small>{r.district}・{r.by}</small>
                <span className="chips"><Chip>{REPORT[r.kind]}</Chip><Chip tone={`s${r.severity}`}>{SEVERITY[r.severity]}</Chip>{r.similar.length > 0 && <Chip tone="pink">似た報告 {r.similar.length}</Chip>}</span></span>
              <em>{r.source === "mobile" ? "携帯" : "画面"}<br />{ago(r.receivedAt, now)}</em>
            </button></li>
          ))}
          {!reports.length && <Empty>未処理の報告はありません</Empty>}
        </ul>
      )}
    </section>
  );
}
