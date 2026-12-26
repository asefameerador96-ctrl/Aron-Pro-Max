import { describe, expect, it } from "vitest";
import { addMonths, monthDays } from "@/components/reports/date-range";

describe("the calendar of the report date range", () => {
  it("starts each month on its weekday, Sunday first", () => {
    const oct = monthDays("2026-10"); // 1 October 2026 is a Thursday
    expect(oct.slice(0, 5)).toEqual([null, null, null, null, "2026-10-01"]);
    expect(oct.at(-1)).toBe("2026-10-31");
  });
  it("knows leap years", () => {
    expect(monthDays("2028-02").at(-1)).toBe("2028-02-29");
    expect(monthDays("2026-02").at(-1)).toBe("2026-02-28");
  });
  it("moves across a year end both ways", () => {
    expect(addMonths("2026-12", 1)).toBe("2027-01");
    expect(addMonths("2026-01", -1)).toBe("2025-12");
  });
});
