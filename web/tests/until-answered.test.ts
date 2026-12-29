import { describe, expect, it } from "vitest";
import { untilAnswered } from "@/lib/admin/until-answered";

const busy = { ok: false, problem: { code: "ERR_SERVICE_UNAVAILABLE" } };
const answers = (...list: { ok: boolean; problem?: { code: string } }[]) => {
  let n = 0;
  return { send: async () => list[Math.min(n++, list.length - 1)]!, count: () => n };
};

describe("untilAnswered", () => {
  it("asks again while the server is busy and returns the stored answer", async () => {
    const a = answers(busy, busy, { ok: true });
    expect(await untilAnswered(a.send, 5, 0)).toEqual({ ok: true });
    expect(a.count()).toBe(3);
  });
  it("gives up after the last try", async () => {
    const a = answers(busy);
    expect(await untilAnswered(a.send, 3, 0)).toEqual(busy);
    expect(a.count()).toBe(3);
  });
  it("never repeats a refusal", async () => {
    const a = answers({ ok: false, problem: { code: "ERR_VALIDATION" } });
    await untilAnswered(a.send, 5, 0);
    expect(a.count()).toBe(1);
  });
});
