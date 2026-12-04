// Strings of the ladder promotions (lane promo-engine-2, D-PROMO2-01..; contract 1.59.0). Each key holds [English, Bangla] so the catalogues cannot
// drift; messages-en.ts and messages-bn.ts spread the two halves (tests/i18n.test.ts checks parity).
const pairs = {
  "disc.type.ladder": ["Ladder (slabs)", "ধাপভিত্তিক অফার"],
  "disc.stacking.additive": ["Always adds (on top of other offers)", "সবসময় যোগ হয় (অন্য অফারের সাথে)"],
  "filter.location.house": ["House", "হাউস"],
} as const;

export type Promo2MessageKey = keyof typeof pairs;

function half(i: 0 | 1): Record<Promo2MessageKey, string> {
  return Object.fromEntries(Object.entries(pairs).map(([k, v]) => [k, v[i]])) as Record<Promo2MessageKey, string>;
}

export const promo2En = half(0);
export const promo2Bn = half(1);
