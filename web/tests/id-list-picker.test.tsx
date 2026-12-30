// The list picker of the KPI registry and the loyalty ladder: records are picked by code or name, nobody types a database id.
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { IdListPicker, idsOf, nextIds } from "@/components/admin/kit/id-list-picker";
import { I18nProvider } from "@/components/i18n-provider";

describe("IdListPicker", () => {
  it("adds a picked record once and keeps typed text that was not picked, so the form refuses it", () => {
    expect(nextIds("60", "76", true)).toBe("60, 76");
    expect(nextIds("60, 76", "76", true)).toBe("60, 76");
    expect(nextIds("60, ?bl", "?black", false)).toBe("60, ?black");
    expect(nextIds("60, ?black", "", false)).toBe("60");
    expect(nextIds("60, ?black", "76", true)).toBe("60, 76");
    expect(idsOf("60, ?black 5x, 7")).toEqual(["60", "7"]);
  });
  it("lists the stored records with a remove button each and one search box", () => {
    const html = renderToStaticMarkup(<I18nProvider locale="en"><IdListPicker id="b" kind="brand" value="60, 76" onChange={() => undefined} className="" testId="list" /></I18nProvider>);
    expect(html.match(/<li/g)).toHaveLength(2);
    expect(html.match(/<button type="button"/g)).toHaveLength(2);
    expect(html).toContain('role="combobox"');
  });
});
