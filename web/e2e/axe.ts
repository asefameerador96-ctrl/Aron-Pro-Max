// The axe scan of every accessibility test. Owner ruling 2026-12-27 (D-PORTAL-PARITY-18): the portal's exact colours are kept where they are
// under 4.5:1. Only those pairs of text and background are let through, and only for the contrast rule; any other pair and any other rule fails.
import AxeBuilder from "@axe-core/playwright";
import type { Page } from "@playwright/test";

/** text on background, as measured on the current portal. */
export const PORTAL_PAIRS: ReadonlySet<string> = new Set([
  // white on its buttons, badges and grades
  ...["#5cb85c", "#34c38f", "#017efa", "#3b82f6", "#556ee6", "#50af47", "#1890ff", "#ff4d4f", "#60aaf5", "#ee7b20", "#ffbb00"].map((bg) => `#ffffff on ${bg}`),
  // the words of the dashboard and of Daily Tracking on their white cards
  ...["#2bc5e7", "#50af47", "#ee7b20", "#f08c1f", "#dc6967", "#6794dc", "#c767dc", "#5cb85c", "#60aaf5", "#aaaaaa", "#adb5bd", "#bfbfbf"].map((fg) => `${fg} on #ffffff`),
  // the leaderboard's greys, green and red on its pale strips and pills
  "#16a34a on #f8fafc",
  "#dc2626 on #f8fafc",
  "#dc2626 on #fee2e2",
  "#64748b on #eef2f7",
  "#64748b on #f5f5f5",
  "#64748b on #e4e8ef",
  "#c2410c on #fed7aa",
  "#b45309 on #fef3c7",
  "#a16207 on #fef9c3",
  "#15803d on #dcfce7",
  "#ff0000 on #fafafa",
  "#727271 on #f7efe6", // the level names of the product tree
]);

export async function axeViolations(page: Page, tags: string[]) {
  const r = await new AxeBuilder({ page }).withTags(tags).analyze();
  const portal = (n: (typeof r.violations)[number]["nodes"][number]) => {
    const d = n.any.find((c) => c.id === "color-contrast")?.data as { fgColor?: string; bgColor?: string } | undefined;
    return PORTAL_PAIRS.has(`${d?.fgColor} on ${d?.bgColor}`);
  };
  return r.violations
    .map((v) => (v.id === "color-contrast" ? { ...v, nodes: v.nodes.filter((n) => !portal(n)) } : v))
    .filter((v) => v.nodes.length > 0);
}
