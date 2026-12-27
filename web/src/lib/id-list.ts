// A list of ids in a web address. Runs of three or more consecutive ids travel as a range ("5001-5040"), so "every zone but one"
// (1,048 ids) stays short enough for the gateway. Nothing is lost or added: a range names exactly the ids that were chosen.
const TOKEN = /^(\d{1,10})(?:-(\d{1,10}))?$/;
const MAX_ID = 2_147_483_647;

export function packIds(ids: readonly number[]): string {
  const sorted = [...new Set(ids)].sort((a, b) => a - b);
  const out: string[] = [];
  for (let i = 0; i < sorted.length; ) {
    let j = i;
    while (j + 1 < sorted.length && sorted[j + 1] === sorted[j]! + 1) j++;
    if (j - i >= 2) out.push(`${sorted[i]}-${sorted[j]}`);
    else for (let k = i; k <= j; k++) out.push(String(sorted[k]));
    i = j + 1;
  }
  return out.join(",");
}

/** The ids of a comma list with ranges, without repeats and at most [max]; anything that is not an id or an ascending range is dropped. */
export function unpackIds(text: string, max: number): number[] {
  const out = new Set<number>();
  for (const raw of text.split(",")) {
    const m = TOKEN.exec(raw.trim());
    if (!m) continue;
    const from = Number(m[1]);
    const to = m[2] === undefined ? from : Number(m[2]);
    if (to > MAX_ID) continue;
    for (let n = from; n <= to && out.size < max; n++) out.add(n);
  }
  return [...out];
}
