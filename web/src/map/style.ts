import type { ExpressionSpecification, StyleSpecification } from "maplibre-gl";
import type { Hazard, Travel } from "../types";

export const BOUNDS: [number, number, number, number] = [141.955, 33.461, 142.058, 33.53];
const origin = typeof location === "undefined" ? "" : location.origin;
const tiles = (layer: string, minzoom = 10, maxzoom = 15) =>
  ({ type: "vector" as const, tiles: [`${origin}/tiles/${layer}/{z}/{x}/{y}`], minzoom, maxzoom, bounds: BOUNDS });
const none = { type: "FeatureCollection" as const, features: [] };
const byClass = (main: ExpressionSpecification | number, second: ExpressionSpecification | number, local: ExpressionSpecification | number): ExpressionSpecification =>
  ["match", ["get", "class"], "main", main, "second", second, local];
const width = (scale = 1, extra = 0): ExpressionSpecification =>
  ["interpolate", ["exponential", 1.6], ["zoom"], 12, byClass(1.4 * scale + extra, 0.8 * scale + extra, 0.35 * scale + extra), 16, byClass(13 * scale + extra, 8 * scale + extra, 4.5 * scale + extra), 18, byClass(34 * scale + extra, 22 * scale + extra, 13 * scale + extra)];

/** Depth classes: one hue, deeper water brighter. */
export const DEPTH: [number, string, string][] = [[0, "〜30 cm", "#123c6b"], [0.3, "30〜50 cm", "#14528f"], [0.5, "50 cm〜1 m", "#1a6cb8"], [1, "1〜2 m", "#2f8ddb"], [2, "2〜3 m", "#62b1f2"], [3, "3 m〜", "#a5d6ff"]];
export const SHAKING: [string, string][] = [["5弱", "#4d4420"], ["5強", "#7a5a1c"], ["6弱", "#a85a1b"], ["6強", "#c23b2a"], ["7", "#e0304f"]];

/** Whether a road can be used, as the map sees it. The limits are those of the server (Conditions.kt). */
export function access(hazard: Hazard, travel: Travel, closed: number[], walkOnly: number[]): ExpressionSpecification {
  const water: ExpressionSpecification = hazard === "flood_l1" ? ["get", "depth_l1"] : hazard === "flood_l2" ? ["get", "depth_l2"] : ["literal", 0];
  const car = travel === "car";
  const careful: ExpressionSpecification = hazard === "quake"
    ? ["any", ["all", [">=", ["get", "shaking"], 5.5], ["<", ["get", "width_m"], 6]], ["all", [">=", ["get", "shaking"], 6], ["get", "bridge"]]]
    : [">", water, 0];
  return ["case",
    ["in", ["get", "id"], ["literal", car ? [...closed, ...walkOnly] : closed]], "#ff4d5e",
    [">", water, car ? 0.31 : 0.51], "#8a3340",
    careful, "#e0a53a",
    "#2f9e74"] as ExpressionSpecification;
}

export function style(): StyleSpecification {
  return {
    version: 8,
    light: { anchor: "viewport", color: "#dbe6ff", intensity: 0.35, position: [1.2, 200, 35] },
    sources: {
      hillshade: { type: "raster", tiles: [`${origin}/tiles/hillshade/{z}/{x}/{y}`], tileSize: 256, minzoom: 10, maxzoom: 15, bounds: BOUNDS },
      ground: tiles("ground"), contour: tiles("contour", 13), road: tiles("road", 11), rail: tiles("rail"), building: tiles("building", 13), district: tiles("district"),
      flood_l1: tiles("flood_l1"), flood_l2: tiles("flood_l2"), quake: tiles("quake"),
      area: { type: "geojson", data: none }, cutoff: { type: "geojson", data: none }, closure: { type: "geojson", data: none }, way: { type: "geojson", data: none },
      drive: { type: "geojson", data: none }, draft: { type: "geojson", data: none }, heat: { type: "geojson", data: none },
    },
    layers: [
      { id: "background", type: "background", paint: { "background-color": "#0e141c" } },
      { id: "hillshade", type: "raster", source: "hillshade", paint: { "raster-opacity": 0.22, "raster-contrast": 0.35, "raster-brightness-max": 0.62, "raster-saturation": -1, "raster-fade-duration": 0 } },
      { id: "forest", type: "fill", source: "ground", "source-layer": "ground", filter: ["==", ["get", "kind"], "forest"], paint: { "fill-color": "#12261f", "fill-opacity": 0.55 } },
      { id: "steep", type: "fill", source: "ground", "source-layer": "ground", filter: ["==", ["get", "kind"], "steep"], paint: { "fill-color": "#6b4a24", "fill-opacity": 0.35 } },
      { id: "contour", type: "line", source: "contour", "source-layer": "contour", paint: { "line-color": "#33423f", "line-width": 0.6, "line-opacity": 0.7 } },
      { id: "area", type: "fill", source: "area", paint: { "fill-color": ["match", ["get", "level"], 5, "#a855f7", 4, "#ff7a1a", "#ffc53d"], "fill-opacity": 0.2 } },
      ...(["flood_l1", "flood_l2"] as const).map((s) => ({
        id: s, type: "fill" as const, source: s, "source-layer": s, layout: { visibility: "none" as const },
        paint: { "fill-color": ["step", ["get", "depth_min"], DEPTH[0]![2], ...DEPTH.slice(1).flatMap(([d, , c]) => [d - 0.02, c])] as unknown as ExpressionSpecification, "fill-opacity": 0.62, "fill-antialias": false },
      })),
      { id: "quake", type: "fill", source: "quake", "source-layer": "quake", layout: { visibility: "none" }, paint: { "fill-color": ["match", ["get", "label"], ...SHAKING.flat(), "#000"] as unknown as ExpressionSpecification, "fill-opacity": 0.42, "fill-antialias": false } },
      { id: "water", type: "fill", source: "ground", "source-layer": "ground", filter: ["in", ["get", "kind"], ["literal", ["sea", "river"]]], paint: { "fill-color": ["match", ["get", "kind"], "sea", "#081422", "#0d2740"], "fill-outline-color": "#1f4568" } },
      { id: "district", type: "line", source: "district", "source-layer": "district", paint: { "line-color": "#5b6b80", "line-width": 1, "line-dasharray": [3, 3], "line-opacity": 0.55 } },
      { id: "area-line", type: "line", source: "area", paint: { "line-color": ["match", ["get", "level"], 5, "#c084fc", 4, "#ff8a33", "#ffd15c"], "line-width": 2, "line-dasharray": [3, 1.6] } },
      { id: "cutoff", type: "fill", source: "cutoff", paint: { "fill-color": ["case", ["get", "new"], "#ff3b81", "#d946ef"], "fill-opacity": 0.2 } },
      { id: "cutoff-line", type: "line", source: "cutoff", paint: { "line-color": ["case", ["get", "new"], "#ff6b9f", "#e879f9"], "line-width": 2 } },
      { id: "road", type: "line", source: "road", "source-layer": "road", layout: { "line-cap": "round", "line-join": "round" }, paint: { "line-color": byClass("#4a5a70" as never, "#37455a" as never, "#273242" as never), "line-width": width() } },
      { id: "access", type: "line", source: "road", "source-layer": "road", layout: { visibility: "none", "line-cap": "round" }, paint: { "line-color": "#2f9e74", "line-width": width(0.8, 0.6), "line-opacity": 0.95 } },
      { id: "rail", type: "line", source: "rail", "source-layer": "rail", paint: { "line-color": "#6b7a90", "line-width": 2, "line-dasharray": [4, 2] } },
      { id: "closure-glow", type: "line", source: "closure", layout: { "line-cap": "round" }, paint: { "line-color": ["case", ["get", "trial"], "#ff5fa2", "#ff4d5e"], "line-width": ["interpolate", ["linear"], ["zoom"], 12, 8, 17, 26], "line-opacity": 0.28, "line-blur": 4 } },
      { id: "closure", type: "line", source: "closure", layout: { "line-cap": "round" }, paint: { "line-color": ["case", ["get", "trial"], "#ff8fbf", ["==", ["get", "kind"], "walk_only"], "#ffb02e", "#ff4d5e"], "line-width": ["interpolate", ["linear"], ["zoom"], 12, 3, 17, 9] } },
      { id: "building", type: "fill-extrusion", source: "building", "source-layer": "building", minzoom: 13, paint: { "fill-extrusion-color": ["interpolate", ["linear"], ["get", "height"], 6, "#222d3b", 25, "#2f3d50", 60, "#42546c"], "fill-extrusion-height": ["get", "height"], "fill-extrusion-opacity": 0.82 } },
      { id: "heat", type: "heatmap", source: "heat", layout: { visibility: "none" }, paint: { "heatmap-weight": ["get", "weight"], "heatmap-radius": ["interpolate", ["linear"], ["zoom"], 12, 48, 16, 150], "heatmap-intensity": 1.7, "heatmap-opacity": 0.8, "heatmap-color": ["interpolate", ["linear"], ["heatmap-density"], 0, "rgba(255,140,40,0)", 0.25, "rgba(255,140,40,.45)", 0.6, "rgba(255,80,60,.7)", 1, "rgba(255,225,190,.9)"] } },
      { id: "drive", type: "line", source: "drive", layout: { "line-cap": "round", "line-join": "round" }, paint: { "line-color": "#ffd15c", "line-width": 3, "line-dasharray": [1, 1.8] } },
      { id: "usual", type: "line", source: "way", filter: ["==", ["get", "rank"], -1], layout: { "line-join": "round" }, paint: { "line-color": "#c3cedd", "line-width": 4, "line-dasharray": [1.5, 1.2], "line-opacity": 0.75 } },
      { id: "way-edge", type: "line", source: "way", filter: [">=", ["get", "rank"], 0], layout: { "line-cap": "round", "line-join": "round", "line-sort-key": ["case", ["get", "chosen"], 9, 0] }, paint: { "line-color": "#07110d", "line-width": ["case", ["get", "chosen"], 12, 7], "line-opacity": 0.8 } },
      { id: "way", type: "line", source: "way", filter: [">=", ["get", "rank"], 0], layout: { "line-cap": "round", "line-join": "round", "line-sort-key": ["case", ["get", "chosen"], 9, 0] }, paint: { "line-color": ["match", ["get", "rank"], 0, "#3ddc97", 1, "#4cc9f0", "#b69cff"], "line-width": ["case", ["get", "chosen"], 7, 3.5], "line-opacity": ["case", ["get", "chosen"], 1, 0.75] } },
      { id: "draft-fill", type: "fill", source: "draft", filter: ["==", ["geometry-type"], "Polygon"], paint: { "fill-color": "#ffd15c", "fill-opacity": 0.18 } },
      { id: "draft-line", type: "line", source: "draft", paint: { "line-color": "#ffe08a", "line-width": 2.5 } },
      { id: "draft-point", type: "circle", source: "draft", filter: ["==", ["geometry-type"], "Point"], paint: { "circle-radius": 5, "circle-color": "#ffe08a", "circle-stroke-color": "#1b1405", "circle-stroke-width": 2 } },
    ],
  };
}
