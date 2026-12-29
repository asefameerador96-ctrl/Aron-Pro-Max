import Link from "next/link";
import { Forbidden } from "@/components/forbidden";
import { AsthaListUpload } from "@/components/admin/shop-list-upload";
import { Card, PageHeading } from "@/components/admin/kit/page";
import { canWriteLoyalty } from "@/lib/admin/loyalty";
import { loadGrants } from "@/lib/admin/modules";
import { quarterOf } from "@/lib/admin/shop-list";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { businessDate, t } from "@/lib/i18n";

// The Astha retailers of a quarter by outlet code, with their month targets (putAsthaTargets). A shop with a target is an Astha outlet in the reports and on the phone.
export default async function AsthaRetailersPage() {
  const [session, locale] = await Promise.all([requireSession(), getLocale()]);
  const grants = await loadGrants(session.at, session.user.role);
  if (!canWriteLoyalty(session.user.role, grants)) return <Forbidden locale={locale} />;
  return (
    <div className="space-y-4" data-testid="astha-retailers-page">
      <PageHeading title={t(locale, "shl.astha.title")} intro={t(locale, "shl.astha.intro")} actions={<Link href="/admin/loyalty" className="text-body-strong text-accent hover:underline">{t(locale, "loy.back")}</Link>} />
      <Card><AsthaListUpload current={quarterOf(businessDate())} /></Card>
    </div>
  );
}
