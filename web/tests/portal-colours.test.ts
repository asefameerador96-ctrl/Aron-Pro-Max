// D-PORTAL-PARITY-18 (owner ruling 2026-12-27): the light theme carries the current portal's exact colours, also under 4.5:1. The other
// themes stay readable: there every label on a portal button keeps 4.5:1.
import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { pillTone } from "@/lib/leaderboard/format";
import { block, css, parse, ratio, vars } from "./helpers/tokens";

const glass = readFileSync(new URL("../src/styles/glass.css", import.meta.url), "utf8").replace(/\r\n/g, "\n");
const portal = vars(css.replace(/\r\n/g, "\n"));
const others = vars(block(glass, /\n:root:not\(\[data-theme="light"\]\) \{/));

describe("the portal's colours", () => {
  it.each([
    ["--vp-get-data", "#5cb85c"],
    ["--vp-get-data-2", "#34c38f"],
    ["--vp-get-excel", "#017efa"],
    ["--vp-get-excel-2", "#3b82f6"],
    ["--vp-export", "#556ee6"],
    ["--vp-count", "#50af47"],
    ["--vp-action", "#1890ff"],
    ["--vp-collapse", "#ff4d4f"],
    ["--ch-dcc-ink", "#50af47"],
    ["--ch-astha-ink", "#f08c1f"],
    ["--ch-astha-call", "#ee7b20"],
    ["--ch-rcc-ink", "#dc6967"],
    ["--ch-mt-ink", "#6794dc"],
    ["--ch-horeca-ink", "#c767dc"],
  ])("%s is %s in the light theme", (k, v) => {
    expect(portal[k]).toBe(v);
    expect(others[k], `${k} has a readable value in the other themes`).toBeDefined();
  });
  it("white keeps 4.5:1 on every button of the dark and the High contrast theme", () => {
    for (const k of ["get-data", "get-data-2", "get-excel", "get-excel-2", "export", "count", "action", "collapse"]) expect(ratio(parse("#ffffff"), parse(others[`--vp-${k}`]!)), k).toBeGreaterThanOrEqual(4.5);
  });
  it("a percentage of the By-Product table is red, amber, blue or green at 60, 80 and 100", () => {
    expect([null, 0, 5999, 6000, 7999, 8000, 9999, 10000].map(pillTone)).toEqual(["red", "red", "red", "amber", "amber", "blue", "blue", "green"]);
  });
});
