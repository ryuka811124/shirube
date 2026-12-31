import { createExpression } from "@maplibre/maplibre-gl-style-spec";
import { describe, expect, it } from "vitest";
import { access } from "./map/style";
import { apply, catchUp } from "./store";
import type { State } from "./types";
import { ago, depth, may, metres, minutes, usable } from "./words";

describe("words", () => {
  it("writes distances, times and depths the way people say them", () => {
    expect([metres(4), metres(326), metres(2989)]).toEqual(["0 m", "330 m", "3.0 km"]);
    expect([minutes(0.2), minutes(46.2), minutes(60), minutes(75.3)]).toEqual(["1分", "46分", "1時間", "1時間15分"]);
    expect([depth(0), depth(0.3), depth(0.5), depth(2)]).toEqual(["浸水なし", "〜30 cm", "〜50 cm", "〜2 m"]);
    const now = Date.parse("2026-12-31T12:00:00Z");
    expect(["2026-12-31T11:59:40Z", "2026-12-31T11:46:00Z", "2026-12-31T09:55:00Z", "2026-12-28T12:00:00Z"].map((t) => ago(t, now))).toEqual(["たった今", "14分前", "2時間5分前", "3日前"]);
  });
  it("knows which shelters stay dry", () => {
    const s = { depthL1: 0, depthL2: 1, steep: false };
    expect([usable(s, "none"), usable(s, "flood_l1"), usable(s, "flood_l2"), usable(s, "quake")]).toEqual([true, true, false, true]);
    expect(usable({ ...s, steep: true }, "flood_l1")).toBe(false);
  });
  it("offers each role only its own actions", () => {
    expect(may("command", "area")).toBe(true); expect(may("fire", "area")).toBe(false);
    expect(may("road", "closure")).toBe(true); expect(may("field", "incident")).toBe(false);
  });
});

describe("road colours", () => {
  const colour = (road: object, ...a: Parameters<typeof access>) => {
    const e = createExpression(access(...a) as never, "layers[0].paint.line-color");
    if (e.result === "error") throw new Error(JSON.stringify(e.value));
    return e.value.evaluate({ zoom: 14 }, { type: 2, properties: { id: 7, depth_l1: 0, depth_l2: 0, shaking: 5, width_m: 12, bridge: false, ...road } } as never);
  };
  const [open, careful, water, closed] = ["#2f9e74", "#e0a53a", "#8a3340", "#ff4d5e"];
  it("shows water by depth and by how people travel", () => {
    expect(colour({}, "flood_l1", "walk", [], [])).toBe(open);
    expect(colour({ depth_l1: 0.5 }, "flood_l1", "walk", [], [])).toBe(careful);
    expect(colour({ depth_l1: 0.5 }, "flood_l1", "car", [], [])).toBe(water);
    expect(colour({ depth_l1: 1 }, "flood_l1", "walk", [], [])).toBe(water);
    expect(colour({ depth_l2: 3 }, "flood_l1", "walk", [], [])).toBe(open);
  });
  it("puts closures first and lets people pass where only cars are stopped", () => {
    expect(colour({ depth_l1: 1 }, "flood_l1", "walk", [7], [])).toBe(closed);
    expect(colour({}, "none", "walk", [], [7])).toBe(open);
    expect(colour({}, "none", "car", [], [7])).toBe(closed);
  });
  it("warns of narrow streets and bridges after an earthquake", () => {
    expect(colour({ shaking: 5.5, width_m: 4 }, "quake", "walk", [], [])).toBe(careful);
    expect(colour({ shaking: 6, bridge: true }, "quake", "walk", [], [])).toBe(careful);
    expect(colour({ shaking: 6 }, "quake", "walk", [], [])).toBe(open);
  });
});

it("keeps changes that arrive while the whole state is being read", () => {
  const old = { closures: ["old"], units: ["old"] } as unknown as State;
  const now = catchUp(old, [{ topic: "closures", data: ["newer"] }, { topic: "closures", data: ["newest"] }]);
  expect(now.closures).toEqual(["newest"]); expect(now.units).toEqual(["old"]);
});

it("takes over what the server sends, and only that", () => {
  const state = { closures: [], shelters: [1], user: { name: "a" } } as unknown as State;
  const next = apply(state, "closures", [{ id: 1 }]);
  expect(next.closures).toHaveLength(1); expect(next.shelters).toBe(state.shelters);
  expect(apply(state, "unknown", 1)).toBe(state); expect(apply(state, "user", null)).toBe(state);
});
