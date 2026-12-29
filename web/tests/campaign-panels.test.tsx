// The campaign screens' states (lane promo-portal): the lifecycle panel per phase, the stored-only caps note and the empty states of the form, in English
// and in Bangla (a long Bangla sentence wraps: the notes carry no fixed width), and the preview form.
import { describe, expect, it, vi } from "vitest";
import { CampaignFormView } from "@/components/admin/campaign-form";
import { CampaignLifecyclePanel } from "@/components/admin/campaign-lifecycle-panel";
import { CampaignSimulator } from "@/components/admin/campaign-simulator";
import { emptyCampaignForm } from "@/lib/admin/campaigns";
import { html, text } from "./helpers/render";

vi.mock("next/navigation", () => ({ useRouter: () => ({ refresh: () => undefined, push: () => undefined }) }));

const panel = (over: Partial<Parameters<typeof CampaignLifecyclePanel>[0]> = {}) => <CampaignLifecyclePanel campaignId={7} phase="draft" moves={["submit", "end", "clone"]} approvalRequestId={null} madeByYou={false} {...over} />;

describe("lifecycle panel", () => {
  it("a draft offers publish, discard and clone; the end move reads as discarding a draft", () => {
    const out = html(panel(), "en");
    for (const m of ["submit", "end", "clone"]) expect(out).toContain(`data-testid="cl-${m}"`);
    expect(text(out)).toContain("Discard draft");
  });
  it("a live campaign offers pause, end and clone; a paused one resume; an ended one only clone", () => {
    expect(html(panel({ phase: "live", moves: ["pause", "end", "clone"] }), "en")).toContain('data-testid="cl-pause"');
    expect(html(panel({ phase: "paused", moves: ["resume", "end", "clone"] }), "en")).toContain('data-testid="cl-resume"');
    const ended = html(panel({ phase: "ended", moves: ["clone"] }), "en");
    expect(ended).toContain('data-testid="cl-clone"');
    expect(ended).not.toContain('data-testid="cl-pause"');
  });
  it("a pending campaign says it waits for its approval and links the request; the preparer is told why they cannot publish", () => {
    const pending = html(panel({ phase: "pending", moves: [], approvalRequestId: 42 }), "en");
    expect(pending).toContain('data-testid="cl-pending"');
    expect(pending).toContain('href="/admin/approvals/42"');
    const maker = html(panel({ madeByYou: true }), "bn");
    expect(maker).toContain('data-testid="cl-maker"');
    expect(text(maker)).toContain("চূড়ান্ত অনুমোদন দিতে পারবেন না");
  });
  it("nothing to offer and not pending renders nothing", () => {
    expect(html(panel({ phase: "draft", moves: [] }), "en")).toBe("");
  });
});

describe("form states", () => {
  const props = { mode: "create" as const, initial: emptyCampaignForm(), nodes: { wing: [], division: [], territory: [], zone: [], route: [], sub_channel: [] }, products: { category: [], brand: [], variant: [], sku: [] }, offers: [], offersFailed: false, backHref: "/admin/campaigns" };
  it("empty: everywhere, every product, no programme to attach, and the caps are said to be stored only, in both languages", () => {
    const en = html(<CampaignFormView {...props} />, "en");
    for (const id of ["cf-scope-none", "cf-products-none", "cf-offers-none", "cf-offers-free-none", "cf-limits-note"]) expect(en).toContain(`data-testid="${id}"`);
    expect(text(en)).toContain("Nothing enforces these fields");
    const bn = html(<CampaignFormView {...props} />, "bn");
    expect(text(bn)).toContain("এগুলো পড়ে না");
    expect(bn).toContain('lang="bn"');
  });
  it("a failed programme load is announced and keeps the form usable", () => {
    const out = html(<CampaignFormView {...props} offersFailed />, "en");
    expect(out).toContain('data-testid="cf-offers-failed"');
    expect(out).toContain('data-testid="cf-submit"');
  });
});

describe("preview form", () => {
  it("shows the basket form with the base-unit note and no result before it is run", () => {
    const out = html(<CampaignSimulator campaignId={7} />, "en");
    expect(out).toContain('data-testid="sim-form"');
    expect(out).not.toContain('data-testid="sim-result"');
    expect(text(out)).toContain("Quantities are base units");
    expect(text(html(<CampaignSimulator campaignId={7} />, "bn"))).toContain("বেস ইউনিট");
  });
});
