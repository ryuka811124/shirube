import type { Bulletin, Cause, Hazard, Incident, IncidentKind, Mode, ReportKind, Role, Shelter, Travel, Unit, UnitKind } from "./types";

export const HAZARD: Record<Hazard, string> = { none: "想定なし", flood_l1: "洪水（計画規模）", flood_l2: "洪水（想定最大規模）", quake: "地震（想定震度）" };
export const MODE: Record<Mode, string> = { normal: "平常", quake: "地震", flood: "洪水", typhoon: "台風" };
export const TRAVEL: Record<Travel, string> = { walk: "徒歩", walk_slow: "高齢の方と徒歩", car: "車" };
export const CAUSE: Record<Cause, string> = { flood: "冠水", collapse: "建物の倒壊", landslide: "土砂崩れ", bridge: "橋の損傷", works: "工事", accident: "事故", fire: "火災" };
export const INCIDENT: Record<IncidentKind, { name: string; mark: string }> = {
  rescue: { name: "救助", mark: "救" }, fire: { name: "火災", mark: "火" }, flood: { name: "浸水", mark: "水" }, landslide: { name: "土砂", mark: "土" },
  medical: { name: "救急", mark: "急" }, road: { name: "道路", mark: "道" }, shelter: { name: "避難所", mark: "避" },
};
export const REPORT: Record<ReportKind, string> = { building: "建物", road: "道路", flood: "浸水", landslide: "土砂", fire: "火災", injury: "けが人", lifeline: "ライフライン" };
export const SEVERITY = ["", "軽い", "中くらい", "重い"];
export const UNIT: Record<UnitKind, { name: string; mark: string }> = { fire: { name: "消防隊", mark: "消" }, ambulance: { name: "救急隊", mark: "救" }, police: { name: "警察", mark: "警" }, road: { name: "道路班", mark: "道" } };
export const UNIT_STATUS: Record<Unit["status"], string> = { ready: "待機中", moving: "出動中", onscene: "現場活動中", returning: "帰着中" };
export const SHELTER_STATUS: Record<Shelter["status"], string> = { closed: "閉鎖", preparing: "開設準備中", open: "開設中" };
export const INCIDENT_STATUS: Record<Incident["status"], string> = { new: "未対応", active: "対応中", done: "完了" };
export const BULLETIN: Record<Bulletin["kind"], string> = { info: "情報", request: "要請", decision: "決定" };
export const URGENCY = ["", "最優先", "高", "中", "低"];
export const LEVEL: Record<number, string> = { 3: "高齢者等避難", 4: "避難指示", 5: "緊急安全確保" };

/** What usually comes first for each kind of incident. */
export const ADVICE: Record<IncidentKind, string> = {
  rescue: "消防隊と救急隊を同時に出動させ、救助後の搬送先を確保する",
  fire: "消防隊を複数出動させ、風下の区域へ避難を呼びかける",
  flood: "周辺の道路を通行止めにし、水位の上がる前に避難所へ案内する",
  landslide: "通行を止め、二次崩落のおそれがないか確認してから近づく",
  medical: "救急隊を出動させ、受け入れ先の病院を確認する",
  road: "交通整理と規制を行い、迂回路を共有する",
  shelter: "空きのある避難所へ案内し、受け入れ状況を更新する",
};

const RIGHTS = {
  situation: ["command"], drill: ["command"], area: ["command"], shelter: ["command", "shelter"], closure: ["command", "road", "police"],
  incident: ["command", "fire", "police"], dispatch: ["command", "fire", "police", "road"],
} satisfies Record<string, Role[]>;
export const may = (role: Role, right: keyof typeof RIGHTS) => (RIGHTS[right] as Role[]).includes(role);

const clock = new Intl.DateTimeFormat("ja-JP", { hour: "2-digit", minute: "2-digit", timeZone: "Asia/Tokyo" });
const day = new Intl.DateTimeFormat("ja-JP", { month: "numeric", day: "numeric", timeZone: "Asia/Tokyo" });
export const time = (iso: string) => clock.format(new Date(iso));
export const date = (iso: string) => day.format(new Date(iso));
export function ago(iso: string, now = Date.now()): string {
  const m = Math.floor((now - Date.parse(iso)) / 60000);
  return m < 1 ? "たった今" : m < 60 ? `${m}分前` : m < 1440 ? `${Math.floor(m / 60)}時間${m % 60 ? `${m % 60}分` : ""}前` : `${Math.floor(m / 1440)}日前`;
}
export const count = (n: number) => n.toLocaleString("ja-JP");
export const metres = (m: number) => (m < 1000 ? `${Math.round(m / 10) * 10} m` : `${(m / 1000).toFixed(1)} km`);
export function minutes(m: number): string {
  const n = Math.max(1, Math.round(m));
  return n < 60 ? `${n}分` : `${Math.floor(n / 60)}時間${n % 60 ? `${n % 60}分` : ""}`;
}
export const depth = (d: number) => (d <= 0 ? "浸水なし" : d < 0.31 ? "〜30 cm" : d < 0.51 ? "〜50 cm" : `〜${d.toFixed(0)} m`);
export const code = (id: number) => `J-${String(id).padStart(4, "0")}`;
/** Can the shelter take people while this hazard is assumed? The server uses the same rule. */
export const usable = (s: Pick<Shelter, "depthL1" | "depthL2" | "steep">, h: Hazard) =>
  h === "flood_l1" ? s.depthL1 === 0 && !s.steep : h === "flood_l2" ? s.depthL2 === 0 && !s.steep : true;
