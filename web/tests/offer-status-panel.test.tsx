// The status panel states (portal-discount-web): the past-valid_to activation block and the Super-Admin-only note.
import { describe, expect, it, vi } from "vitest";
import { OfferStatusPanel } from "@/components/admin/offer-status-panel";
import { html, text } from "./helpers/render";

vi.mock("next/navigation", () => ({ useRouter: () => ({ refresh: () => undefined, push: () => undefined }) }));

describe("offer status panel", () => {
  it("a draft whose end date is in the past explains why it cannot be activated and the button is disabled", () => {
    const out = html(<OfferStatusPanel offerId={1} moves={["active"]} pastEnd superOnlyNote={false} />, "en");
    expect(out).toContain('data-testid="os-past"');
    expect(text(out)).toContain("The end date is in the past, so it cannot be activated");
    expect(/<button[^>]*data-testid="os-active"[^>]*>/.exec(out)?.[0]).toContain('aria-disabled="true"');
  });
  it("an end date today or later shows no block and an enabled button", () => {
    const out = html(<OfferStatusPanel offerId={1} moves={["active"]} pastEnd={false} superOnlyNote={false} />, "en");
    expect(out).not.toContain('data-testid="os-past"');
    expect(/<button[^>]*data-testid="os-active"[^>]*>/.exec(out)?.[0]).not.toContain('aria-disabled="true"'); // (the class list names aria-disabled: variants)
  });
  it("an ADMIN looking at a draft sees the Super-Admin-only note and no activate button", () => {
    const out = html(<OfferStatusPanel offerId={1} moves={[]} pastEnd={false} superOnlyNote />, "en");
    expect(text(out)).toContain("Only a Super Admin can activate a draft");
    expect(out).not.toContain('data-testid="os-active"');
  });
  it("the creator or editor of a draft sees why it cannot be activated by them, in both languages, and the button is disabled", () => {
    const en = html(<OfferStatusPanel offerId={1} moves={["active"]} pastEnd={false} superOnlyNote={false} madeByYou />, "en");
    expect(en).toContain('data-testid="os-maker"');
    expect(text(en)).toContain("You created or edited this programme, so you cannot activate it");
    expect(/<button[^>]*data-testid="os-active"[^>]*>/.exec(en)?.[0]).toContain('aria-disabled="true"');
    expect(text(html(<OfferStatusPanel offerId={1} moves={["active"]} pastEnd={false} superOnlyNote={false} madeByYou />, "bn"))).toContain("সক্রিয় করতে পারবেন না");
    // a different Super Admin sees no such note and an enabled button; the end move of a maker is not affected
    const other = html(<OfferStatusPanel offerId={1} moves={["active"]} pastEnd={false} superOnlyNote={false} madeByYou={false} />, "en");
    expect(other).not.toContain('data-testid="os-maker"');
    expect(/<button[^>]*data-testid="os-active"[^>]*>/.exec(other)?.[0]).not.toContain('aria-disabled="true"');
    expect(html(<OfferStatusPanel offerId={1} moves={["inactive"]} pastEnd={false} superOnlyNote={false} madeByYou />, "en")).not.toContain('data-testid="os-maker"');
  });
  it("an active programme offers only the end move, in Bangla too; with nothing to show the panel is absent", () => {
    const bn = html(<OfferStatusPanel offerId={1} moves={["inactive"]} pastEnd superOnlyNote={false} />, "bn");
    expect(bn).toContain('data-testid="os-inactive"');
    expect(bn).not.toContain('data-testid="os-active"');
    expect(html(<OfferStatusPanel offerId={1} moves={[]} pastEnd={false} superOnlyNote={false} />, "en")).toBe("");
  });
});
