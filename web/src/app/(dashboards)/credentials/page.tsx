import { ChangePasswordForm } from "@/components/change-password-form";
import { getLocale } from "@/lib/auth/service";
import { tv } from "@/lib/i18n/messages-reports-vendor";

/** Our own sample of the shape of a good password. */
const EXAMPLE = "NodiTeNouka27Bd";

/** Change Password (F-WEB-033) as the current portal has it: the guideline in a blue box, then the three fields in the middle of a grey card. */
export default async function CredentialsPage() {
  const locale = await getLocale();
  return (
    <div className="space-y-5 md:-mx-2.5" data-testid="credentials">
      <h1 className="text-[18px] font-bold text-(--vp-ink) md:sr-only">{tv(locale, "rv.pw.title")}</h1>
      <section className="vp-guide" data-testid="password-guideline">
        <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" aria-hidden="true"><circle cx="12" cy="12" r="11" /><path d="M12 11v6M12 7v1" /></svg>
        <div>
          <h2 className="text-[16px] font-bold text-(--vp-ink)">{tv(locale, "rv.pw.guideline")}</h2>
          <ul>
            {(["rv.pw.length", "rv.pw.mixed", "rv.pw.history", "rv.pw.wait", "rv.pw.example"] as const).map((k) => <li key={k}>{tv(locale, k)}</li>)}
            <li className="font-bold" lang="en">{EXAMPLE}</li>
          </ul>
        </div>
      </section>
      <section className="vp-card vp-card-fit"><div className="bg-[#fafafa] px-4 py-12"><ChangePasswordForm page /></div></section>
    </div>
  );
}
