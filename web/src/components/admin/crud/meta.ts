// Entity metadata: ONE entry per master-data table produces its list, filter, create and edit pages and the BFF writes.
// Field names are typed against the generated contract schemas (Row, Write, Patch), so a contract rename that touches a
// field the portal edits fails `tsc` here, in the same build (docs/24 s13.2).
import type { ApiPath, Role } from "@/contract/types";
import type { MessageKey } from "@/lib/i18n";
import type { RoleList } from "@/lib/auth/roles";
import type { AssetPurpose } from "@/lib/admin/tutorials";

export type MasterGroup = "geography" | "routes" | "products" | "people" | "outlets" | "lists";
export const MASTER_GROUPS: readonly MasterGroup[] = ["geography", "routes", "products", "people", "outlets", "lists"];

type Name<T> = Extract<keyof T, string>;

/** A reference to another table: the form shows a select filled from that table's list operation. */
export interface RefMeta {
  /** List path of the referenced table (typed against the contract). */
  path: ApiPath;
  /** GET-one path with `{id}` of the referenced table: labels a single value without loading the whole table (summaries). */
  get?: ApiPath;
  /** Path parameters of that list path, e.g. { level: "zone" }. */
  params?: Record<string, string>;
  /** Options come from the code list with this key (GET /v1/admin/code-lists, one call for all lists) instead of a paged table. Items without a value member are left out. */
  codeList?: string;
  /** Member holding the value (default "id"; "code" for a filter by code). */
  value?: string;
  /** The table is too long to load whole (clusters, routes): options are the rows of the record's zone (`zone_id` of the list operation). */
  byZone?: boolean;
  /** Members shown, joined with " · " (default ["name"]). */
  label?: readonly string[];
}

interface FieldBase {
  labelKey: MessageKey;
  /** `tags` (read-only column): a list of codes shown as chips, each labelled through `optionKeys` (outlet request flags). A code with no key shows as given. */
  /** `ref` stores an integer id and shows a select (see `ref`). `bool` is a yes/no select. */
  kind: "text" | "int" | "enum" | "timestamp" | "ref" | "bool" | "date" | "mask" | "number" | "asset" | "tags";
  /** Heading of the form section this field sits under (outlet detail: basic, address, business, additional). */
  section?: MessageKey;
  /** `mask`: one label per bit, bit 0 first; the value is the sum of the ticked bits. */
  maskBits?: readonly MessageKey[];
  ref?: RefMeta;
  /** `asset`: purpose of the upload ticket (ASSET_RULES) and the row member holding the current file URL (preview). The stored value is the asset UUID. */
  asset?: { purpose: AssetPurpose; previewKey: string };
  /** Minimum length in characters (code points), the contract's minLength. */
  minLength?: number;
  /** false: show a ref column as its plain id (no lookup of the whole referenced table just to label rows). */
  refLabels?: boolean;
  /** Regular expression of a valid value (the contract's `pattern`). */
  pattern?: string;
  /** Bengali digits typed by the user are converted to ASCII before validation (phone numbers, codes). */
  normalizeDigits?: boolean;
  /** A phone number: repaired by normalisePhone (Bengali digits, +880, missing leading zero) before the pattern check; an unusable value stays an error. */
  phone?: boolean;
  /** Required when creating. */
  required?: boolean;
  /** Required enum with no preselected option: the user must choose (outlet channel, docs/34 s2). */
  noDefault?: boolean;
  /** Empty input is sent as null. */
  nullable?: boolean;
  maxLength?: number;
  min?: number;
  max?: number;
  /** Date must be today (Dhaka) or later: nothing historic is rewritten (ERR_MASTER_EFFECTIVE_DATE_PAST). */
  futureOnly?: boolean;
  options?: readonly string[];
  optionKeys?: Record<string, MessageKey>;
  /** Show as a list column. */
  column?: boolean;
  /** tso-manual W1 (FB-12): the value is a media UUID; the list and the action summary show its picture through
   *  GET /v1/media/{uuid}/read-url (a short-lived URL read on the server; a failed read leaves a dash). */
  media?: boolean;
}

export type FieldMeta<Row, Write, Patch> =
  | (FieldBase & { mode?: "rw"; name: Name<Row> & Name<Write> & Name<Patch> })
  | (FieldBase & { mode: "create-only"; name: Name<Row> & Name<Write> })
  | (FieldBase & { mode: "update-only"; name: Name<Patch> })
  | (FieldBase & { mode: "readonly"; name: Name<Row> })
  /** Accepted by create and update but not returned in the row (a file bound by id; the row carries only its URL). */
  | (FieldBase & { mode: "write-only"; name: Name<Write> & Name<Patch> });

export interface FilterMeta {
  /** Query parameter of the list operation (must exist in the contract; typed by the entity's list path). */
  param: string;
  kind: "int" | "enum" | "search" | "ref" | "date";
  ref?: RefMeta;
  labelKey: MessageKey;
  options?: readonly string[];
  optionKeys?: Record<string, MessageKey>;
}

/** An extra operation on one row (end an assignment, approve a request...): a POST with its own small form and reason. */
export interface ActionMeta {
  key: string;
  labelKey: MessageKey;
  /** Path with `{id}` (and the entity's params). */
  path: ApiPath;
  method?: "POST" | "PUT" | "PATCH";
  /** Send If-Match with the row version loaded by the action page (PATCH-style actions, e.g. reopen an outlet). */
  ifMatch?: boolean;
  /** Inputs of the action body (names typed against the action's request schema by defineAction). */
  fields: readonly (FieldBase & { name: string })[];
  /** Body member carrying the mandatory reason, or null when the action body has none. */
  reasonMember: string | null;
  reasonMax?: number;
  /** Members merged into the body as constants (e.g. { action: "unlock" } on a shared endpoint). */
  fixed?: Record<string, string>;
  /** Response members shown ONCE after success (a temporary password); the page stays open until the user closes it. */
  resultFields?: readonly string[];
  writeRoles?: RoleList;
  /** Show the action only for rows where this is true (server-evaluated). */
  when?: (row: Record<string, unknown>) => boolean;
}

/** Type-checks an action's field names against its request schema `Body`. */
export function defineAction<Body>(a: Omit<ActionMeta, "fields" | "reasonMember"> & { fields: readonly (FieldBase & { name: Name<Body> })[]; reasonMember: Name<Body> | null }): ActionMeta {
  return a as unknown as ActionMeta;
}

export interface EntityMeta<Row, Write, Patch> {
  /** URL slug: /admin/<slug>. */
  slug: string;
  /** Section of the master-data hub (/admin/master-data) this table is listed under. */
  group: MasterGroup;
  labelKey: MessageKey;
  singularKey: MessageKey;
  /** Values for `{placeholders}` of the paths other than `{id}`, e.g. { level: "zone" } for /v1/admin/geo/{level}. */
  params?: Record<string, string>;
  api: {
    collection: ApiPath;
    /** Item path with an `{id}` placeholder (PATCH). Omit for tables with no edit (assignments, holidays). */
    item?: ApiPath;
    /** GET one row, when the contract has it; otherwise the row is read through the list operation. */
    get?: ApiPath;
  };
  /** `entity` value of this table's rows in /v1/admin/audit. */
  auditEntity: string;
  idField: Name<Row>;
  /** A live preview under the form fields: the SKU pack sentence ("1 packet = 20 sticks"). */
  preview?: "sku-pack";
  /** "uuid" for tables keyed by a client UUID (outlet requests); default "int". */
  idKind?: "int" | "uuid";
  fields: readonly FieldMeta<Row, Write, Patch>[];
  filters: readonly FilterMeta[];
  readRoles: RoleList;
  writeRoles: RoleList;
  /**
   * Values only some roles may write (docs/24 s8.5: only SUPERADMIN writes ADMIN-role users). The BFF answers 403 and the form
   * hides the options for everyone else.
   */
  restrictedValues?: readonly { field: string; values: readonly string[]; unlessRoles: RoleList }[];
  /** Members of the loaded row shown (read-only) on the action and edit pages, so a decision is never taken blind. Dotted paths. */
  detailFields?: readonly { path: string; labelKey: MessageKey }[];
  /** false = no create page (rows come from elsewhere). Default true. */
  canCreate?: boolean;
  /** Plain links per row to custom pages (user scope...). Shown in the actions column to `roles` (default: the write roles). */
  links?: readonly { key: string; labelKey: MessageKey; href: (id: string) => string; roles?: RoleList; /** Show the link only for rows where this is true. */ when?: (row: Record<string, unknown>) => boolean }[];
  /** Extra row operations. */
  actions?: readonly ActionMeta[];
  /** Create returns a wrapper (e.g. { user, temporary_password }): the row is under this member and these members are shown once. */
  createResult?: { rowKey: string; show: readonly string[] };
  /** Maximum reason length where the contract is stricter than ChangeReason's 500 (e.g. 300). */
  reasonMax?: number;
  /**
   * Body member that carries the mandatory reason on UPDATE (the contract's `change_reason`).
   * The portal always demands a reason; this says where the contract takes it.
   */
  reasonOnUpdate: Name<Patch> | null;
  /**
   * Body member that carries the reason on CREATE, or null while the contract has none.
   * The reason is still required in the UI and by the BFF; with null it cannot be stored yet (a docs/requests/ item).
   */
  reasonOnCreate: Name<Write> | null;
}

/** Type-checks an entity against the contract schemas and returns it unchanged. */
export function defineEntity<Row, Write, Patch>(meta: EntityMeta<Row, Write, Patch>): AnyEntity {
  return meta as unknown as AnyEntity;
}

/** The erased form the generic engine works with (rows are plain records at runtime). */
export type AnyEntity = EntityMeta<Record<string, unknown>, Record<string, unknown>, Record<string, unknown>>;
export type AnyField = AnyEntity["fields"][number];

const ID_PATTERNS = { int: /^[0-9]{1,15}$/, uuid: /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/ };
export function validId(meta: AnyEntity, id: string): boolean {
  return ID_PATTERNS[meta.idKind ?? "int"].test(id);
}

export function entityCanEdit(meta: AnyEntity): boolean {
  return Boolean(meta.api.item) && meta.fields.some((f) => isWritable(f, "update"));
}

export function isWritable(f: AnyField, mode: "create" | "update"): boolean {
  const m = f.mode ?? "rw";
  if (m === "readonly") return false;
  if (m === "rw" || m === "write-only") return true;
  return mode === "create" ? m === "create-only" : m === "update-only";
}

/** Fill `{name}` placeholders of a contract path. */
export function resolvePath(template: string, params: Record<string, string | number> = {}): string {
  return template.replace(/\{(\w+)\}/g, (_m, k: string) => encodeURIComponent(String(params[k] ?? `{${k}}`)));
}

export function canRead(meta: AnyEntity, role: Role): boolean {
  return meta.readRoles.includes(role);
}
export function canWrite(meta: AnyEntity, role: Role): boolean {
  return meta.writeRoles.includes(role);
}
