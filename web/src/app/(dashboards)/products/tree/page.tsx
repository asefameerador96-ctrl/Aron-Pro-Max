import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { listProductNodes, listSkus } from "@/lib/dash/server";
import { LEVELS, buildTree, countLeaves, type Level, type Node, type TreeNode } from "@/lib/dash/products";
import { problemMessage, t, type Locale, type MessageKey } from "@/lib/i18n";
import { n } from "@/components/dash/tiles";

function Branch({ node, locale }: { node: TreeNode; locale: Locale }) {
  const leaf = node.children.length === 0;
  const card = (
    <span className="vp-node-card" data-level={node.level} data-status={node.status}>
      {node.level === "root" ? null : <span className="vp-node-level">{t(locale, `filter.product_type.${node.level}` as MessageKey)}</span>}
      <span className="vp-node-name">{node.label}</span>
      {node.status === "inactive" ? <span className="vp-node-level">{t(locale, "entity.status.inactive")}</span> : null}
      {leaf || node.level === "root" ? null : (
        <>
          <span className="vp-node-btn vp-node-expand">{t(locale, "pf.tree.expand")}</span>
          <span className="vp-node-btn vp-node-collapse">{t(locale, "pf.tree.collapse")}</span>
        </>
      )}
    </span>
  );
  if (leaf) return <li className="vp-node"><div className="vp-node-head">{card}</div></li>;
  return (
    <li className="vp-node">
      <details open={node.level === "root"}>
        <summary className="vp-node-head">{card}</summary>
        <ul className="vp-node-kids">
          {node.children.map((c) => (
            <Branch key={c.key} node={c} locale={locale} />
          ))}
        </ul>
      </details>
    </li>
  );
}

// Browse Product Tree (F-WEB-009): All Products expands from Category down to SKU, read-only.
export default async function ProductTreePage() {
  const [locale, session] = await Promise.all([getLocale(), requireSession()]);
  const [pages, skus] = await Promise.all([Promise.all(LEVELS.map((l) => listProductNodes(session.at, l))), listSkus(session.at)]);
  const failed = [...pages, skus].find((p) => !p.ok);
  if (failed && !failed.ok)
    return (
      <p role="alert" className="rounded bg-red-50 p-3 text-red-900">
        {problemMessage(locale, failed.problem.code)}
      </p>
    );
  const all = Object.fromEntries(LEVELS.map((l, i) => [l, pages[i]!.ok ? (pages[i] as { ok: true; data: { items: Node[] } }).data.items : []])) as Record<Level, Node[]>;
  const tree = buildTree(all, skus.ok ? skus.data.items : [], t(locale, "products.all"));
  return (
    <div data-testid="product-tree">
      <h1 className="text-[18px] font-bold text-(--vp-ink) md:sr-only">{t(locale, "pf.title.products_tree")}</h1>
      <p className="sr-only" data-testid="tree-count">
        {t(locale, "products.sku_count", { n: n(locale, countLeaves(tree)) })}
      </p>
      <div role="region" aria-label={t(locale, "pf.title.products_tree")} tabIndex={0} className="vp-tree focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus">
        <ul>
          <Branch node={tree} locale={locale} />
        </ul>
      </div>
    </div>
  );
}
