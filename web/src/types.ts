export type Hazard = "none" | "flood_l1" | "flood_l2" | "quake";
export type Mode = "normal" | "quake" | "flood" | "typhoon";
export type Travel = "walk" | "walk_slow" | "car";
export type Role = "command" | "fire" | "police" | "shelter" | "road" | "field";
export interface Point { lon: number; lat: number }
export interface User { login: string; name: string; org: string; orgName: string; role: Role }
export interface Org { id: string; name: string; short: string }
export interface Situation { mode: Mode; hazard: Hazard; title: string; since: string; exercise: boolean }
export interface Shelter {
  id: number; name: string; capacity: number; occupancy: number; status: "closed" | "preparing" | "open";
  barrierFree: boolean; pets: boolean; generator: boolean; water: boolean; note: string; at: Point; district: string;
  depthL1: number; depthL2: number; shaking: string; steep: boolean; updatedAt: string;
}
export type Cause = "flood" | "collapse" | "landslide" | "bridge" | "works" | "accident" | "fire";
export interface Closure { id: number; roadId: number; road: string; kind: "closed" | "walk_only"; cause: Cause; note: string; org: string; since: string; exercise: boolean; line: Point[]; people: number }
export interface Note { at: string; by: string; org: string | null; body: string }
export type IncidentKind = "rescue" | "fire" | "flood" | "landslide" | "medical" | "road" | "shelter";
export interface Incident {
  id: number; kind: IncidentKind; hazard: Mode; urgency: number; title: string; detail: string; people: number | null; caller: string;
  status: "new" | "active" | "done"; openedAt: string; closedAt: string | null; at: Point; district: string; road: string; exercise: boolean; reports: number; notes: Note[];
}
export type ReportKind = "building" | "road" | "flood" | "landslide" | "fire" | "injury" | "lifeline";
export interface Report {
  id: number; kind: ReportKind; severity: number; body: string; source: "web" | "mobile"; by: string; org: string; observedAt: string; receivedAt: string;
  status: "new" | "linked" | "duplicate" | "dismissed"; incidentId: number | null; duplicateOf: number | null; at: Point; district: string; road: string; exercise: boolean; similar: number[];
}
export type UnitKind = "fire" | "ambulance" | "police" | "road";
export interface Unit { id: number; callSign: string; kind: UnitKind; org: string; status: "ready" | "moving" | "onscene" | "returning"; incidentId: number | null; at: Point; line: Point[]; eta: number | null }
export interface Shape { type: string; coordinates: unknown }
export interface Area { id: number; name: string; level: number; reason: string; org: string; issuedAt: string; exercise: boolean; residents: number; over65: number; buildings: number; shape: Shape }
export interface Bulletin { id: number; kind: "info" | "request" | "decision"; title: string; body: string; org: string; by: string; at: string; to: string[]; acks: { org: string; by: string; at: string }[]; exercise: boolean }
export interface Facility { name: string; kind: "hq" | "fire" | "police" | "hospital" | "road"; at: Point }
export interface CutOff { residents: number; over65: number; districts: string[]; shape: Shape | null }

export interface State {
  now: string; user: User; orgs: Org[]; facilities: Facility[]; districts: { name: string; at: Point }[]; situation: Situation; shelters: Shelter[]; closures: Closure[]; incidents: Incident[];
  reports: Report[]; units: Unit[]; areas: Area[]; bulletins: Bulletin[]; cutOff: CutOff[];
}
export interface Way { line: Point[]; minutes: number; metres: number; shelterId: number | null; goal: string; shared: number; wetMetres: number; narrowMetres: number; steepMetres: number; via: string[] }
export interface Blocked { roadId: number; road: string; why: "closed" | "water"; depth: number; at: Point; simulated: boolean }
export interface RouteAnswer { usual: Way | null; ways: Way[]; blocked: Blocked[]; hazard: Hazard; travel: Travel; millis: number; message: string | null }
export interface SimulationAnswer {
  cutOff: CutOff[]; newlyCutOff: number; longer: number; longerDistricts: { district: string; minutesBefore: number; minutesNow: number | null }[];
  allocation: { district: string; shelter: string; shelterId: number; people: number; minutes: number }[]; withoutPlace: number; millis: number;
}
export interface Candidate { unitId: number; callSign: string; kind: UnitKind; org: string; minutes: number; metres: number; fits: boolean; line: Point[]; rest: number }
export interface Site { district: string; road: string; roadId: number; roadMetres: number; roadLine: Point[]; depthL1: number; depthL2: number; shaking: string; steep: boolean; residents500: number; warnings: string[] }
export interface Impact { residents: number; over65: number; buildings: number; km2: number; roadKm: number; shelters: string[]; closures: number; shape: Shape }
export interface Entry { at: string; by: string; action: string; target: string; detail: string }
