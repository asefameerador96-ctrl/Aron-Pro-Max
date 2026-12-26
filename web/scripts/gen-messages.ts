// Writes one JSON file per language from the message sources (src/lib/i18n/messages-*.ts), so a browser downloads only the
// language it shows (D-PORTAL-PARITY-08). Runs before `next dev` and `next build`; the output (.i18n/) is not committed.
import { mkdirSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { bn } from "../src/lib/i18n/messages-bn";
import { en } from "../src/lib/i18n/messages-en";

const dir = fileURLToPath(new URL("../.i18n/", import.meta.url));
mkdirSync(dir, { recursive: true });
writeFileSync(`${dir}bn.json`, JSON.stringify(bn));
writeFileSync(`${dir}en.json`, JSON.stringify(en));
