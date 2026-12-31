import { Map as MapGl, Marker, NavigationControl, ScaleControl, setWorkerUrl, type GeoJSONSource } from "maplibre-gl";
import workerUrl from "maplibre-gl/dist/maplibre-gl-worker.mjs?worker&url";
import "maplibre-gl/dist/maplibre-gl.css";
import type { Area, Blocked, Closure, CutOff, Facility, Hazard, Incident, Point, Report, Shape, Shelter, Travel, Unit, Way } from "../types";
import { INCIDENT, UNIT } from "../words";
import { access, BOUNDS, style } from "./style";

setWorkerUrl(workerUrl);

export type LayerKey = "incidents" | "reports" | "units" | "shelters" | "areas" | "closures" | "cutoff" | "access" | "heat" | "buildings";
export type Pick = { kind: "incident" | "report" | "shelter" | "unit" | "closure"; id: number };
export interface View { hazardMap: Hazard; layers: Record<LayerKey, boolean>; hazard: Hazard; travel: Travel }

type Feature = { type: "Feature"; geometry: Shape; properties: Record<string, unknown> };
const feature = (geometry: Shape, properties: Record<string, unknown> = {}): Feature => ({ type: "Feature", geometry, properties });
const line = (points: Point[]): Shape => ({ type: "LineString", coordinates: points.map((p) => [p.lon, p.lat]) });
const dot = (p: Point): Shape => ({ type: "Point", coordinates: [p.lon, p.lat] });

/** The map. React says what to show, the scene keeps markers and sources in step with it. */
export class Scene {
  readonly map: MapGl;
  private markers = new Map<string, { marker: Marker; html: string; element: HTMLElement }>();
  private ready = false;
  private waiting: (() => void)[] = [];
  onPick: (p: Pick) => void = () => {};
  onPlace: ((p: Point) => void) | null = null;

  constructor(container: HTMLElement) {
    this.map = new MapGl({
      container, style: style(), center: [142.0055, 33.4915], zoom: 13.15, pitch: 48, bearing: -14, minZoom: 11.3, maxZoom: 17.5, maxPitch: 65,
      maxBounds: [BOUNDS[0] - 0.05, BOUNDS[1] - 0.045, BOUNDS[2] + 0.05, BOUNDS[3] + 0.04], attributionControl: { compact: false, customAttribution: "架空の都市「汐浜市」のデータ" },
      fadeDuration: 0, canvasContextAttributes: { antialias: false }, pixelRatio: Math.min(devicePixelRatio, 2),
    });
    this.map.setPadding({ top: 0, bottom: 0, left: 0, right: 190 }); // the layer panel covers this side
    this.map.addControl(new NavigationControl({ visualizePitch: true }), "bottom-right");
    this.map.addControl(new ScaleControl({ maxWidth: 110 }), "bottom-right");
    this.map.once("style.load", () => { this.ready = true; for (const w of this.waiting) w(); this.waiting = []; });
    this.map.on("click", (e) => {
      if (this.onPlace) { this.onPlace({ lon: e.lngLat.lng, lat: e.lngLat.lat }); return; }
      const hit = this.map.queryRenderedFeatures([[e.point.x - 6, e.point.y - 6], [e.point.x + 6, e.point.y + 6]], { layers: ["closure"] })[0];
      if (hit && typeof hit.properties["id"] === "number") this.onPick({ kind: "closure", id: hit.properties["id"] });
    });
  }
  private when(work: () => void) { if (this.ready) work(); else this.waiting.push(work); }
  private source(id: string, features: Feature[]) { this.when(() => (this.map.getSource(id) as GeoJSONSource).setData({ type: "FeatureCollection", features } as never)); }

  districts(items: { name: string; at: Point }[]) { this.group("d", items, (d) => d.name, (d, key) => this.mark(key, d.at, "name", d.name)); }
  private mark(key: string, at: Point, kind: string, html: string, click?: () => void, title?: string) {
    const old = this.markers.get(key);
    if (old) {
      old.marker.setLngLat([at.lon, at.lat]);
      if (old.html !== html) { old.element.innerHTML = html; old.html = html; }
      if (title) { old.element.title = title; old.element.setAttribute("aria-label", title); }
      return;
    }
    const element = document.createElement(click ? "button" : "div");
    element.className = `m m-${kind}`;
    element.innerHTML = html;
    if (title) { element.title = title; element.setAttribute("aria-label", title); }
    if (click) element.addEventListener("click", (e) => { e.stopPropagation(); if (this.onPlace) this.onPlace(at); else click(); });
    this.markers.set(key, { marker: new Marker({ element, anchor: kind === "incident" ? "bottom" : "center", offset: kind === "name" ? [0, 34] : [0, 0] }).setLngLat([at.lon, at.lat]).addTo(this.map), html, element });
  }
  private group<T>(prefix: string, items: T[], key: (t: T) => number | string, put: (t: T, key: string) => void) {
    const keep = new Set(items.map((t) => `${prefix}-${key(t)}`));
    for (const [k, m] of this.markers) if (k.startsWith(`${prefix}-`) && !keep.has(k)) { m.marker.remove(); this.markers.delete(k); }
    for (const t of items) put(t, `${prefix}-${key(t)}`);
  }

  show(view: View, closures: Closure[]) {
    this.when(() => {
      const set = (id: string, on: boolean) => this.map.setLayoutProperty(id, "visibility", on ? "visible" : "none");
      for (const h of ["flood_l1", "flood_l2", "quake"] as const) set(h, view.hazardMap === h);
      set("access", view.layers.access);
      if (view.layers.access) this.map.setPaintProperty("access", "line-color", access(view.hazard, view.travel, closures.filter((c) => c.kind === "closed").map((c) => c.roadId), closures.filter((c) => c.kind === "walk_only").map((c) => c.roadId)));
      set("building", view.layers.buildings); set("heat", view.layers.heat);
      set("area", view.layers.areas); set("area-line", view.layers.areas);
      set("cutoff", view.layers.cutoff); set("cutoff-line", view.layers.cutoff);
      set("closure", view.layers.closures); set("closure-glow", view.layers.closures);
    });
  }
  incidents(items: Incident[], selected: number | null) {
    this.group("i", items, (i) => i.id, (i, key) => this.mark(key, i.at, "incident",
      `<span class="pin u${i.urgency} ${i.status} ${i.id === selected ? "sel" : ""}">${i.status === "new" && i.urgency <= 2 ? "<i></i>" : ""}<b>${INCIDENT[i.kind].mark}</b></span>`, () => this.onPick({ kind: "incident", id: i.id }), `${INCIDENT[i.kind].name}: ${i.title}`));
  }
  reports(items: Report[], selected: number | null) {
    this.group("r", items, (r) => r.id, (r, key) => this.mark(key, r.at, "report", `<span class="s${r.severity} ${r.id === selected ? "sel" : ""}">!</span>`, () => this.onPick({ kind: "report", id: r.id }), `被害報告: ${r.body}`));
  }
  shelters(items: Shelter[], selected: number | null, hazard: Hazard, bad: (s: Shelter) => boolean) {
    this.group("s", items, (s) => s.id, (s, key) => {
      const share = Math.min(s.occupancy / s.capacity, 1);
      const state = s.status !== "open" ? "off" : bad(s) ? "bad" : share >= 0.9 ? "full" : share >= 0.7 ? "busy" : "ok";
      this.mark(key, s.at, "shelter", `<span class="${state} ${s.id === selected ? "sel" : ""}"><em style="--p:${Math.round(share * 100)}"></em><b>避</b>${s.status === "open" ? `<u>${Math.round(share * 100)}%</u>` : ""}</span>`,
        () => this.onPick({ kind: "shelter", id: s.id }), `避難所: ${s.name}${hazard !== "none" && bad(s) ? "（この想定では使えません）" : ""}`);
    });
  }
  units(items: Unit[], selected: number | null) {
    this.group("u", items, (u) => u.id, (u, key) => this.mark(key, u.at, "unit", `<span class="${u.kind} ${u.status} ${u.incidentId !== null && u.incidentId === selected ? "sel" : ""}">${UNIT[u.kind].mark}</span>`, () => this.onPick({ kind: "unit", id: u.id }), `${u.callSign}（${UNIT[u.kind].name}）`));
    this.source("drive", items.filter((u) => u.line.length > 1 && u.status === "moving").map((u) => feature(line(u.line))));
  }
  facilities(items: Facility[]) {
    const mark = { hq: "本", hospital: "病", fire: "", police: "", road: "" };
    this.group("f", items.filter((f) => mark[f.kind]), (f) => f.name, (f, key) => this.mark(key, f.at, "facility", mark[f.kind], undefined, f.name));
  }
  heat(items: { at: Point; weight: number }[]) { this.source("heat", items.map((h) => feature(dot(h.at), { weight: h.weight }))); }
  areas(items: Area[]) { this.source("area", items.map((a) => feature(a.shape, { level: a.level }))); }
  closures(items: Closure[], trial: { id: number; line: Point[] }[]) {
    this.source("closure", [...items.map((c) => feature(line(c.line), { id: c.id, kind: c.kind, trial: false })), ...trial.map((t) => feature(line(t.line), { kind: "closed", trial: true }))]);
  }
  cutOff(items: CutOff[], isNew: boolean) { this.source("cutoff", items.filter((c) => c.shape).map((c) => feature(c.shape!, { new: isNew }))); }
  ways(usual: Way | null, ways: Way[], chosen: number, blocked: Blocked[], ends: { from: Point | null; to: Point | null }) {
    this.source("way", [...(usual ? [feature(line(usual.line), { rank: -1, chosen: false })] : []), ...ways.map((w, i) => feature(line(w.line), { rank: i, chosen: i === chosen }))]);
    // Water covers long stretches: one sign per stretch of the same road is enough.
    const signs = blocked.filter((b, i) => i === 0 || blocked[i - 1]!.road !== b.road || blocked[i - 1]!.why !== b.why);
    this.group("x", signs, (b) => b.roadId, (b, key) => this.mark(key, b.at, "stop", `<span class="${b.why} ${b.simulated ? "trial" : ""}">${b.why === "closed" ? "✕" : "≈"}</span>`, undefined, `${b.road}: ${b.why === "closed" ? "通行止め" : "浸水"}`));
    this.group("e", [...(ends.from ? [{ k: "from", at: ends.from, t: "出発" }] : []), ...(ends.to ? [{ k: "to", at: ends.to, t: "到着" }] : [])], (e) => e.k, (e, key) => this.mark(key, e.at, `end m-${e.k}`, e.t));
  }
  draft(points: Point[], closed: boolean, shape: Shape | null = null, road: Point[] | null = null) {
    const f: Feature[] = [];
    if (shape) f.push(feature(shape));
    if (road) f.push(feature(line(road)));
    if (points.length > 1) f.push(closed && points.length > 2 ? feature({ type: "Polygon", coordinates: [[...points, points[0]!].map((p) => [p.lon, p.lat])] }) : feature(line(points)));
    this.source("draft", [...f, ...points.map((p) => feature(dot(p)))]);
  }
  cursor(on: boolean) { this.map.getCanvas().style.cursor = on ? "crosshair" : ""; this.map.getContainer().classList.toggle("placing", on); }
  fly(p: Point, zoom = 15.2) { this.map.easeTo({ center: [p.lon, p.lat], zoom: Math.max(this.map.getZoom(), zoom), duration: 1100 }); }
  fit(points: Point[], maxZoom = 15) {
    if (points.length < 2) return;
    const lon = points.map((p) => p.lon), lat = points.map((p) => p.lat);
    this.map.fitBounds([Math.min(...lon), Math.min(...lat), Math.max(...lon), Math.max(...lat)], { padding: { top: 90, bottom: 110, left: 60, right: 60 }, maxZoom, duration: 1200, pitch: 40, bearing: this.map.getBearing() });
  }
  home() { this.map.easeTo({ center: [142.0055, 33.4915], zoom: 13.15, pitch: 48, bearing: -14, duration: 1200 }); }
  destroy() { this.map.remove(); }
}
