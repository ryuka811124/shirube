import { useEffect, useState, type ReactNode } from "react";
import { INCIDENT, URGENCY } from "./words";
import type { Incident } from "./types";

export const Chip = ({ tone = "", children }: { tone?: string; children: ReactNode }) => <span className={`chip ${tone}`}>{children}</span>;
export const Urgency = ({ level }: { level: number }) => <Chip tone={`u${level}`}>{URGENCY[level]}</Chip>;
export const KindMark = ({ kind, urgency }: { kind: Incident["kind"]; urgency: number }) => <span className={`kind u${urgency}`} aria-hidden>{INCIDENT[kind].mark}</span>;
export const Bar = ({ value, tone = "" }: { value: number; tone?: string }) => <span className={`bar ${tone}`}><i style={{ width: `${Math.min(value, 1) * 100}%` }} /></span>;
export const load = (o: number, c: number) => (o / c >= 1 ? "bad" : o / c >= 0.9 ? "warn" : "good");

export function Pills<T extends string>({ value, options, onChange, label, small }: { value: T; options: [T, string][]; onChange: (v: T) => void; label: string; small?: boolean }) {
  return (
    <div className={`pills ${small ? "small" : ""}`} role="radiogroup" aria-label={label}>
      {options.map(([v, text]) => <button type="button" key={v} role="radio" aria-checked={v === value} onClick={() => onChange(v)}>{text}</button>)}
    </div>
  );
}
export function Field({ label, hint, children }: { label: string; hint?: string; children: ReactNode }) {
  return <label className="field"><span>{label}{hint && <small>{hint}</small>}</span>{children}</label>;
}
export const Empty = ({ children }: { children: ReactNode }) => <p className="empty">{children}</p>;

/** Redraws a component from time to time, for clocks and "3 minutes ago". */
export function useNow(every = 20_000) {
  const [now, set] = useState(Date.now());
  useEffect(() => { const t = setInterval(() => set(Date.now()), every); return () => clearInterval(t); }, [every]);
  return now;
}
