import { describe, expect, it } from "vitest";
import { packIds, unpackIds } from "@/lib/id-list";
import { parseTracking, trackingSearch } from "@/lib/tracking/query";

describe("id lists in a web address", () => {
  it("every zone but one is two short ranges and comes back whole", () => {
    const all = Array.from({ length: 1049 }, (_, i) => 5001 + i).filter((n) => n !== 5757);
    expect(packIds(all)).toBe("5001-5756,5758-6049");
    expect(unpackIds(packIds(all), 1100)).toEqual(all);
    const sp = Object.fromEntries(trackingSearch("2026-12-07", "2026-12-07", { zone: all }));
    expect(parseTracking(sp, "2026-12-07", "2026-12-08").geo.zone).toEqual(all);
  });
  it("keeps plain lists, drops what is not an id, and stops at the limit", () => {
    expect(packIds([9, 2, 1, 2])).toBe("1,2,9");
    expect(unpackIds("3, x,5-4,7-9,1;2,99999999999", 100)).toEqual([3, 7, 8, 9]);
    expect(unpackIds("1-2147483647", 5)).toEqual([1, 2, 3, 4, 5]);
  });
});
