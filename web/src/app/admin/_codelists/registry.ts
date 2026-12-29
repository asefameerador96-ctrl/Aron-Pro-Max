// Business code lists edited as whole lists through PUT /v1/admin/code-lists/{list_key} (classification F-ADM-011, task types
// F-ADM-021, QC fault types F-ADM-023, reason-code tables F-ADM-060). Codes are immutable and retired by valid_to, never deleted.
import type { CodeListKey } from "@/contract/types";
import type { MessageKey } from "@/lib/i18n";
import type { MasterGroup } from "@/components/admin/crud/meta";

export interface AttrSpec {
  key: string;
  labelKey: MessageKey;
  /** Fixed choices; absent = free text. A `list` choice joins its values with a comma. */
  options?: readonly string[];
  /** `list`: the server keeps an array (typed with commas here). `flag`: yes or no, kept as a boolean (left out when no). Default text. */
  type?: "text" | "list" | "flag";
  /** May be left empty. */
  optional?: boolean;
  /** Set once, when the item is added. */
  createOnly?: boolean;
}

export interface CodeListMeta {
  key: CodeListKey;
  labelKey: MessageKey;
  group: MasterGroup;
  attrs?: readonly AttrSpec[];
  /** A fixed set: labels and order can change, no code is added or retired (the server refuses it too). */
  fixed?: boolean;
  /** Retired by the attribute `retired`, not by a date, so the records that hold the code keep its label. */
  noEndDate?: boolean;
}

const L = (key: CodeListKey, group: MasterGroup, attrs?: readonly AttrSpec[], more: Partial<CodeListMeta> = {}): CodeListMeta => ({ key, labelKey: `codelist.${key}` as MessageKey, group, attrs, ...more });

// Every list of the contract (CodeListKey) has its editor here: the outlet classifications (F-ADM-011), the reason tables and task types (F-ADM-060, F-ADM-021),
// the QC fault types (F-ADM-023) and the support lists. An attribute the editor does not show (`system`, `ordinal`, `value`) is sent back as the server holds it.
export const CODE_LISTS: readonly CodeListMeta[] = [
  L("channel", "outlets", undefined, { fixed: true }),
  L("sub_channel", "outlets", [
    { key: "channel", labelKey: "codelist.attr.channel", options: ["GT", "DCC", "Astha", "RCC", "MT", "HoReCa"], createOnly: true },
    { key: "value", labelKey: "codelist.attr.value", createOnly: true },
    { key: "retired", labelKey: "codelist.attr.retired", type: "flag", optional: true },
  ], { noEndDate: true }),
  L("geo_class", "outlets", undefined, { fixed: true }),
  L("cluster_type", "outlets", [{ key: "value", labelKey: "codelist.attr.value" }]),
  L("outlet_close_reason", "outlets"),
  L("zero_sale_reason", "lists", [{ key: "outcome_hint", labelKey: "codelist.attr.outcome_hint", options: ["zero_sale_stock_ok", "closed", "owner_absent", "refused", "competitor_exclusive"] }]),
  L("visit_outcome", "lists"),
  L("force_reason", "lists", [{ key: "roles", labelKey: "codelist.attr.roles", type: "list", optional: true }]),
  L("edit_reason", "lists"),
  L("void_reason", "lists"),
  L("skip_reason", "lists"),
  L("call_photo_skip", "lists"),
  L("day_exception_reason", "lists"),
  L("stock_variance_reason", "lists"),
  L("submit_void_reason", "lists"),
  L("payment_mode", "lists"),
  L("qc_fault_type", "lists", [
    { key: "group", labelKey: "codelist.attr.group", options: ["MFC", "MKT"] },
    { key: "applies_to", labelKey: "codelist.attr.applies_to", type: "list", options: ["app,web", "app", "web"] },
  ]),
  L("task_type", "lists", [{ key: "roles", labelKey: "codelist.attr.roles", type: "list", optional: true }]),
  L("leave_type", "lists"),
  L("feedback_category", "lists"),
  L("ticket_issue_type", "lists", [
    { key: "priority", labelKey: "codelist.attr.priority", options: ["p1", "p2", "p3", "p4"] },
    { key: "hint_en", labelKey: "codelist.attr.hint", optional: true },
  ]),
  L("ticket_resolution_code", "lists"),
];

export function codeListByKey(key: string): CodeListMeta | undefined {
  return CODE_LISTS.find((l) => l.key === key);
}
