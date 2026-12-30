import { describe, expect, it } from "vitest";
import { assignmentsToEnd, type OpenAssignment } from "@/components/admin/transfer-form";

const a = (id: number, kind = "primary"): OpenAssignment => ({ id, routeId: id * 10, routeLabel: `R${id}`, kind, validFrom: "2026-12-05" });

describe("SR transfer: which assignments end", () => {
  it("ends the only primary without asking and never a cover", () => {
    expect(assignmentsToEnd([a(1), a(2, "cover")], []).map((x) => x.id)).toEqual([1]);
  });
  it("ends only the ticked route of an SR with two routes", () => {
    expect(assignmentsToEnd([a(1), a(2)], [2]).map((x) => x.id)).toEqual([2]);
    expect(assignmentsToEnd([a(1), a(2)], [])).toEqual([]);
  });
  it("has nothing to end for an SR without a route", () => {
    expect(assignmentsToEnd([], [])).toEqual([]);
  });
});
