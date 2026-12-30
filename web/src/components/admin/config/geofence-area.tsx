"use client";
// The level and the place of the geofence page's GET form: the place is searched by code or name in the list of the chosen level.
import { useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import type { ConfigScopeType } from "@/lib/admin/types";
import { pickKindOf } from "@/lib/admin/pick";
import type { MessageKey } from "@/lib/i18n";
import { IdPicker } from "../kit/id-picker";

const cls = "rounded border border-slate-300 bg-white px-2 py-1.5 text-sm";

export function GeofenceArea({ levels, level: given, areaId, levelLabel }: { levels: ConfigScopeType[]; level: ConfigScopeType | ""; areaId: string; levelLabel: string }) {
  const { t } = useI18n();
  const [level, setLevel] = useState<string>(given);
  const kind = pickKindOf(level);
  return (
    <>
      <label className="text-sm">
        <span className="mb-1 block">{levelLabel}</span>
        <select name="level" value={level} onChange={(e) => setLevel(e.target.value)} className={cls}>
          <option value="">{t("geo.pick")}</option>
          {levels.map((l) => (
            <option key={l} value={l}>{t(`cfgc.scope.${l}` as MessageKey)}</option>
          ))}
        </select>
      </label>
      {level === "global" || level === "" ? null : (
        <label className="text-sm">
          <span className="mb-1 block">{t("geo.area_id")}</span>
          {kind ? <IdPicker key={level} id="geo-area" name="id" kind={kind} value={level === given ? areaId : ""} className={`${cls} w-64`} /> : <input name="id" defaultValue={areaId} inputMode="numeric" className={`${cls} w-32`} />}
        </label>
      )}
    </>
  );
}
