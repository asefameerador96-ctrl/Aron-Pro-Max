// Promotion setup (lane portal-target-kpi, on S-PROMO1's v1 rules): the server's field pointers and codes map to the form's fields and messages.
import { describe, expect, it } from "vitest";
import { serverErrorKey, serverField } from "@/lib/admin/offers";
import { KNOWN_FLAGS } from "@/lib/dash/flagged-memos";
import { en } from "@/lib/i18n/messages-en";
import { bn } from "@/lib/i18n/messages-bn";

describe("server pointers and codes of the offer form", () => {
  it("reads the member from every pointer spelling the server uses", () => {
    expect(serverField("body.discount_bp")).toBe("discount_bp");
    expect(serverField("/discount_bp")).toBe("discount_bp");
    expect(serverField("reward_qty_base")).toBe("reward_qty_base");
    expect(serverField("body.qualifying/0/product_id")).toBe("qualifying");
  });
  it("gives the v1 codes a message of their own and everything else the generic one", () => {
    for (const c of ["not_a_multiple_of_pack_factor", "exceeds_threshold", "reward_not_a_qualifying_sku", "before_valid_from", "not_supported", "channel_not_supported", "not_applicable"]) {
      const k = serverErrorKey(c);
      expect(k).toBe(`disc.srv.${c}`);
      expect(en[k]).toBeTruthy();
      expect(bn[k]).toBeTruthy();
    }
    expect(serverErrorKey("something_new")).toBe("disc.err.invalid");
    expect(serverErrorKey(undefined)).toBe("disc.err.invalid");
  });
  it("no flag label contains the word From, which would make getByLabel('From') ambiguous on the flagged-memos filter", () => {
    for (const f of KNOWN_FLAGS) expect(/from/i.test((en as Record<string, string>)[`flagged.flag.${f}`] ?? ""), f).toBe(false);
  });
  it("the promotion flags of flagged memos have English and Bangla labels", () => {
    for (const f of ["promo_mismatch", "promo_not_applied", "promo_incomplete"]) {
      expect((KNOWN_FLAGS as readonly string[]).includes(f)).toBe(true);
      expect((en as Record<string, string>)[`flagged.flag.${f}`]).toBeTruthy();
      expect((bn as Record<string, string>)[`flagged.flag.${f}`]).toBeTruthy();
    }
  });
});
