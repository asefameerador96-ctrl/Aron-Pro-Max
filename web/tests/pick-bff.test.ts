// A record is looked up by its code or name, never by a typed database id (kit/id-picker.tsx, /api/bff/admin/pick).
import { describe, expect, it } from "vitest";
import { GET } from "@/app/api/bff/admin/pick/route";
import { pickKindOf } from "@/lib/admin/pick";
import { req, setupMock } from "./helpers/bff";

const { signIn } = setupMock();
type Items = { items: { id: string; code: string; label: string }[] };
const ask = (query: string, c: Record<string, string>) => GET(req(`/api/bff/admin/pick?${query}`, "GET", undefined, c));

describe("record picker", () => {
  it("finds a zone by its code or name and gives the label of a known id", async () => {
    const c = await signIn("madmin1");
    const found = (await (await ask("kind=zone&q=Mirpur", c)).json()) as Items;
    expect(found.items.length).toBeGreaterThan(0);
    expect(found.items[0]!.label).toContain("Mirpur");
    const one = (await (await ask(`kind=zone&id=${found.items[0]!.id}`, c)).json()) as Items;
    expect(one.items).toEqual([found.items[0]]);
  });
  it("shows a user by full name and username", async () => {
    const r = (await (await ask("kind=user&q=sr", await signIn("madmin1"))).json()) as Items;
    expect(r.items[0]!.label).toMatch(/\(.+\)$/);
  });
  it("refuses an unknown kind, a one-letter search and an id that is no id", async () => {
    const c = await signIn("madmin1");
    for (const q of ["kind=device&q=abc", "q=abc", "kind=zone&q=a", "kind=zone&id=0", "kind=zone&id=1%2F2", "kind=zone&id="]) expect((await ask(q, c)).status, q).toBe(400);
  });
  it("needs a session and passes the refusal of the API on", async () => {
    expect((await ask("kind=zone&q=Mirpur", {})).status).toBe(401);
    expect((await ask("kind=user&q=sr", await signIn("dmo1"))).status).toBe(403);
  });
  it("only levels with a list have a picker", () => {
    expect(["global", "role", "geo_class", "device", undefined].map(pickKindOf)).toEqual([null, null, null, null, null]);
    expect(pickKindOf("route")).toBe("route");
  });
});
