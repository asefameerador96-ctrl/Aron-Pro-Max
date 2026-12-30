import { describe, expect, it } from "vitest";
import { rowErrors } from "@/components/admin/config/supervisor-targets-editor";

describe("supervisor target refusals", () => {
  it("puts each refusal of the server on the officer and field it is about", () => {
    const sent = [{ user_id: 7 }, { user_id: 9 }];
    expect(rowErrors([{ pointer: "body.rows/1/user_id", code: "not_an_amo" }, { pointer: "body.rows/0/total_call_target", code: "sum_exceeds_total" }], sent, (c) => c)).toEqual({ "9.user_id": "not_an_amo", "7.total_call_target": "sum_exceeds_total" });
  });
  it("ignores what it cannot place", () => {
    expect(rowErrors([{ pointer: "body.rows/5/user_id", code: "x" }, { pointer: "body.month", code: "y" }, {}], [{ user_id: 7 }], (c) => c)).toEqual({});
    expect(rowErrors(undefined, [], (c) => c)).toEqual({});
  });
});
