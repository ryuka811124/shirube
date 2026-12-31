import { useEffect, useState } from "react";
import { get } from "../api";
import { attempt, useStore } from "../store";
import type { Entry } from "../types";
import { Empty } from "../ui";
import { time } from "../words";

/** Who did what and when: the list a headquarters keeps on its whiteboard. */
export function Chronology() {
  const state = useStore((s) => s.state);
  const [list, setList] = useState<Entry[] | null>(null);
  useEffect(() => { const t = setTimeout(() => void attempt(async () => setList(await get<Entry[]>("/chronology"))), 150); return () => clearTimeout(t); },
    [state?.incidents, state?.closures, state?.shelters, state?.areas, state?.bulletins, state?.reports, state?.situation]);
  return (
    <div className="stack">
      <h2>活動の記録</h2>
      <p className="hint">行われた操作が、時刻と担当者つきで自動的に残ります。</p>
      <ol className="log">{list?.map((e, i) => <li key={i}><time>{time(e.at)}</time><span><b>{e.action}</b> {e.target}<small>{e.by}{e.detail ? `　${e.detail}` : ""}</small></span></li>)}</ol>
      {list?.length === 0 && <Empty>まだ記録はありません</Empty>}
    </div>
  );
}
