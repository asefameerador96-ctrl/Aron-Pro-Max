import { describe, expect, it } from "vitest";
import { routeTitle } from "@/lib/route-title";

describe("routeTitle (D-ROUTE-LABEL-01)", () => {
  it("never shows the visit days without the route's name", () => {
    expect(routeTitle({ name: "Route A", display_label: "Daily" })).toBe("Route A Daily");
    expect(routeTitle({ name: "Route B", display_label: "(Sat, Mon, Wed)" })).toBe("Route B (Sat, Mon, Wed)");
  });
  it("keeps a missing label and a label that is a name of its own", () => {
    expect(routeTitle({ name: "Route A", display_label: null })).toBe("Route A");
    expect(routeTitle({ name: "Route A", display_label: "Banani 2" })).toBe("Banani 2");
  });
});
