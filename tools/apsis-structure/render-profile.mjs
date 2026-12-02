#!/usr/bin/env node
// Turns the output folder of extract-structure.mjs into the sanitised Markdown profile that is safe for the
// public repository: table and column names, types, keys, engine/charset and counts. It reads only the
// *.structure.json files (which hold no row values) and never touches a dump file.
//
// Usage: node render-profile.mjs <out-dir-of-extract> <target.md>
import fs from 'node:fs';
import path from 'node:path';

const [dir, target] = process.argv.slice(2);
if (!dir || !target) { console.error('usage: node render-profile.mjs <extract-out-dir> <target.md>'); process.exit(2); }

const PII = /^(fullname|name|owner_name|email|password|web_password|username|contact_no|contact_number|nid|tin|trade_license|trade_license_no|address|image_url|lat|lon|latitude|longitude|base_lat|base_long|print_time_lat|print_time_long|location_remark|print_time_location_remark)$/;
const files = fs.readdirSync(dir).filter((f) => f.endsWith('.structure.json')).sort();
const tables = [];
for (const f of files) {
  const r = JSON.parse(fs.readFileSync(path.join(dir, f), 'utf8'));
  for (const ddl of r.ddl) {
    const m = /^CREATE TABLE `([^`]+)` \(([\s\S]*)\)\s*([^)]*);$/.exec(ddl);
    if (!m) { tables.push({ file: r.file, name: '(unparsed DDL)', cols: [], keys: [], opts: '', r }); continue; }
    const [, name, body, opts] = m;
    const cols = [], keys = [];
    for (const raw of body.split(/,\n/)) {
      const line = raw.trim();
      const c = /^`([^`]+)`\s+(.*)$/.exec(line);
      if (!c) { keys.push(line.replace(/\s+USING BTREE/g, '')); continue; }
      let rest = c[2];
      let comment = '';
      const cm = /\s+COMMENT '((?:[^'\\]|\\.|'')*)'$/.exec(rest);
      if (cm) { comment = cm[1].replace(/\\r|\\n/g, ' ').replace(/\s+/g, ' '); rest = rest.slice(0, cm.index); }
      const charset = /CHARACTER SET (\w+)(?: COLLATE (\w+))?/.exec(rest);
      rest = rest.replace(/\s*CHARACTER SET \w+(?: COLLATE \w+)?/, '');
      const type = /^(\w+(?:\([^)]*\))?(?: unsigned)?)/.exec(rest)[1];
      const tail = rest.slice(type.length).trim();
      const notNull = /NOT NULL/.test(tail);
      const def = /DEFAULT ('(?:[^']|'')*'|\S+)/.exec(tail);
      const extra = [/AUTO_INCREMENT/.test(tail) ? 'auto_increment' : '', /ON UPDATE CURRENT_TIMESTAMP/.test(tail) ? 'on update now' : ''].filter(Boolean).join(', ');
      cols.push({ name: c[1], type, charset: charset ? charset[1] + (charset[2] ? '/' + charset[2] : '') : '', notNull, def: def ? def[1] : '', extra, comment });
    }
    tables.push({ file: r.file, name, cols, keys, opts: opts.trim(), r });
  }
}

const esc = (s) => String(s).replace(/\|/g, '\\|');
const fmt = (n) => n.toLocaleString('en-US');
let totalBytes = 0, totalRows = 0;
const out = [];
out.push('# Apsis dump: structure profile (2026-12-02)', '');
out.push('Produced on the owner\'s laptop by `tools/apsis-structure/extract-structure.mjs` and `render-profile.mjs` (decision D-OWNER-APSIS-DUMP-02).');
out.push('**Structure only.** The reader streams each `.sql` file through a lexer and keeps the `CREATE TABLE` statements and counts; it never keeps,');
out.push('prints or writes a value of an `INSERT`. This file holds table names, column names, types, keys, defaults declared in the schema, and counts. No row data.');
out.push('Columns marked **PII** hold personal or sensitive data in the source (the mark is from the column NAME; no value was read).', '');
out.push('## Files', '', '| File | Bytes | Table | INSERT statements | Rows (tuples counted) | Largest statement (bytes) | Non-ASCII bytes inside strings | Anomalies |', '|---|---:|---|---:|---:|---:|---:|---|');
for (const t of tables) {
  const ins = t.r.inserts[t.name] || { statements: 0, rows: 0 };
  totalBytes += t.r.bytes; totalRows += ins.rows;
  out.push(`| ${t.file} | ${fmt(t.r.bytes)} | ${t.name} | ${fmt(ins.statements)} | ${fmt(ins.rows)} | ${fmt(t.r.maxStatementBytes)} | ${fmt(t.r.highBytesInStrings)} | ${t.r.anomalies.length ? esc(t.r.anomalies.join('; ')) : 'none'} |`);
}
out.push(`| **${tables.length} files** | **${fmt(totalBytes)}** (${(totalBytes / 1e9).toFixed(2)} GB, ${(totalBytes / 2 ** 30).toFixed(2)} GiB) | | | **${fmt(totalRows)}** | | | |`, '');
const hdr = new Set(); const stmts = {};
for (const t of tables) { t.r.header.filter((h) => /dump 10|Server version/i.test(h)).forEach((h) => hdr.add(h.replace(/^--\s*/, '').replace(/\s+/g, ' '))); for (const k in t.r.statements) stmts[k] = (stmts[k] || 0) + t.r.statements[k]; }
out.push('Dump tool and server (from the file header comments): ' + [...hdr].join('; ') + '.');
out.push('Statement kinds outside INSERT, all files: ' + Object.entries(stmts).map(([k, v]) => `${k} ${v}`).join(', ') + '. Byte-order marks: ' + [...new Set(tables.map((t) => t.r.bom))].join(', ') + '.');
out.push('INSERT statements carry no column list (`INSERT INTO t VALUES (...)`, extended form), so the column order of the `CREATE TABLE` is the load order.', '');
out.push('## Tables', '');
for (const t of tables) {
  const ins = t.r.inserts[t.name] || { statements: 0, rows: 0 };
  out.push(`### ${t.name}`, '', `Rows ${fmt(ins.rows)}; ${t.cols.length} columns; table options: \`${esc(t.opts)}\``, '');
  out.push('| # | Column | Type | Null | Default | Charset/collation | Notes |', '|---:|---|---|---|---|---|---|');
  t.cols.forEach((c, i) => out.push(`| ${i + 1} | ${c.name} | ${esc(c.type)} | ${c.notNull ? 'no' : 'yes'} | ${esc(c.def)} | ${c.charset} | ${[PII.test(c.name) && (c.name !== 'name' || /outlets|master_dep$/.test(t.name)) ? '**PII**' : '', c.extra, esc(c.comment)].filter(Boolean).join('; ')} |`));
  out.push('', 'Keys: ' + t.keys.map((k) => '`' + esc(k) + '`').join('; '), '');
}
fs.writeFileSync(target, out.join('\n') + '\n');
console.log(`wrote ${target}: ${tables.length} tables, ${fmt(totalRows)} rows, ${fmt(totalBytes)} bytes`);
