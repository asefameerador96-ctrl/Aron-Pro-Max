#!/usr/bin/env node
// Structure-only reader for SQL dump files (D-OWNER-APSIS-DUMP-02).
//
// Streams each .sql file byte by byte through a small SQL lexer and writes ONLY:
//   - CREATE ... ; and ALTER ... ; statements (table definitions, keys, indexes)
//   - per table: number of INSERT statements, number of row tuples, and the INSERT column list (names only)
//   - counts of the other statement kinds by their first keyword
//   - file size, byte-order mark, the dump tool / server version comment lines
//   - the session settings of the dump header (SET TIME_ZONE / NAMES / SQL_MODE inside /*!NNNNN ... */)
// It never writes, prints or keeps a value from an INSERT: once the VALUES keyword is met the lexer only
// counts parentheses and quotes. Output goes to the folder given as the first argument, which must be
// OUTSIDE the repository (the script refuses a folder inside a git work tree).
//
// Usage: node extract-structure.mjs <out-dir> <dump.sql> [<dump.sql> ...]
import fs from 'node:fs';
import path from 'node:path';

const [outDir, ...files] = process.argv.slice(2);
if (!outDir || files.length === 0) {
  console.error('usage: node extract-structure.mjs <out-dir> <dump.sql> [...]');
  process.exit(2);
}
for (let d = path.resolve(outDir); ; d = path.dirname(d)) {
  if (fs.existsSync(path.join(d, '.git'))) {
    console.error('refusing: the output folder is inside a git work tree (' + d + ')');
    process.exit(2);
  }
  if (path.dirname(d) === d) break;
}
fs.mkdirSync(outDir, { recursive: true });

const CHUNK = 16 * 1024 * 1024;
const HEAD_CAP = 64; // bytes kept to classify a statement
const DDL_CAP = 512 * 1024; // a CREATE/ALTER larger than this is cut and flagged
const PREFIX_CAP = 64 * 1024; // INSERT text before VALUES (table + column names)
const HEADER_OK = /^--\s*(MySQL dump|MariaDB dump|Server version|Dump completed|phpMyAdmin SQL Dump|Navicat|HeidiSQL|SQLyog|Dumping (data|structure) for table|Table structure for table)/i;

// only these session settings are kept from a conditional comment, never anything else
const SETTING_OK = /^!\d+\s+(SET\s+(?:TIME_ZONE|NAMES|SQL_MODE|character_set_client)\s*=?\s*[\w'+:, @-]{0,120})\s*$/i;

const Q1 = 0x27, Q2 = 0x22, BT = 0x60, BS = 0x5c, LP = 0x28, RP = 0x29, SEMI = 0x3b, NL = 0x0a,
  DASH = 0x2d, SLASH = 0x2f, STAR = 0x2a, HASH = 0x23;

function profile(file) {
  const fd = fs.openSync(file, 'r');
  const size = fs.fstatSync(fd).size;
  const buf = Buffer.alloc(CHUNK + 8);
  const cap = Buffer.allocUnsafe(DDL_CAP);
  const res = {
    file: path.basename(file), bytes: size, bom: 'none', header: [], statements: {}, ddl: [],
    settings: [], inserts: {}, anomalies: [], highBytesInStrings: 0, newlines: 0, maxStatementBytes: 0,
  };
  // lexer state
  let st = 0; // 0 code, 1 '..', 2 "..", 3 `..`, 4 -- comment, 5 /* */ comment
  let esc = false, depth = 0;
  let started = false, kind = '', capLen = 0, capturing = false, capLimit = HEAD_CAP;
  let stmtBytes = 0, valuesSeen = false, word = '', tuples = 0, insTable = '';
  let lineCap = null; // header comment line being collected (top of file only)
  let commentCount = 0;
  let blockCap = null; // start of a /*!NNNNN ... */ header comment (session settings only)

  const classify = () => {
    const head = cap.toString('latin1', 0, Math.min(capLen, HEAD_CAP)).replace(/^\s+/, '');
    const m = /^([A-Za-z_]+)(?:\s+([A-Za-z_]+))?/.exec(head);
    const k1 = m ? m[1].toUpperCase() : '(other)';
    if (k1 === 'CREATE' || k1 === 'ALTER') { kind = 'ddl'; capLimit = DDL_CAP; capturing = true; }
    else if (k1 === 'INSERT' || k1 === 'REPLACE') { kind = 'insert'; capLimit = PREFIX_CAP; capturing = true; }
    else { kind = 'other:' + k1 + (m && m[2] && /^(TABLE|TABLES|NAMES|DATABASE|KEYS)$/i.test(m[2]) ? ' ' + m[2].toUpperCase() : ''); capturing = false; }
  };
  const resolveInsert = () => {
    // cap holds the text before VALUES only: "INSERT INTO `t` (`a`,`b`) " - identifiers, never values
    const pre = cap.toString('utf8', 0, capLen);
    const m = /^\s*(?:INSERT|REPLACE)\s+(?:LOW_PRIORITY\s+|DELAYED\s+|HIGH_PRIORITY\s+|IGNORE\s+)*(?:INTO\s+)?((?:`[^`]+`|[\w$]+)(?:\.(?:`[^`]+`|[\w$]+))?)\s*(\(([^)]*)\))?/i.exec(pre);
    insTable = m ? m[1].replace(/`/g, '') : '(unparsed)';
    const t = res.inserts[insTable] || (res.inserts[insTable] = { statements: 0, rows: 0, columns: null });
    if (m && m[3] && !t.columns) t.columns = m[3].split(',').map((s) => s.trim().replace(/`/g, ''));
  };
  const endStatement = () => {
    if (!started) return;
    if (!kind) classify();
    if (stmtBytes > res.maxStatementBytes) res.maxStatementBytes = stmtBytes;
    if (kind === 'ddl') {
      let text = cap.toString('utf8', 0, capLen).trim();
      if (capLen >= DDL_CAP) { text = text.slice(0, 2000) + '\n/* CUT: statement larger than cap */'; res.anomalies.push('ddl statement over cap'); }
      res.ddl.push(text + ';');
      const k = /^\s*(\w+\s+\w+)/.exec(text); const key = k ? k[1].toUpperCase().replace(/\s+/g, ' ') : 'DDL';
      res.statements[key] = (res.statements[key] || 0) + 1;
    } else if (kind === 'insert') {
      if (!valuesSeen) { insTable = '(insert without VALUES)'; res.anomalies.push('insert without a VALUES keyword'); }
      const t = res.inserts[insTable] || (res.inserts[insTable] = { statements: 0, rows: 0, columns: null });
      t.statements++; t.rows += tuples;
    } else {
      res.statements[kind.slice(6)] = (res.statements[kind.slice(6)] || 0) + 1;
    }
  };
  const reset = () => { started = false; kind = ''; capLen = 0; capturing = false; capLimit = HEAD_CAP; stmtBytes = 0; valuesSeen = false; word = ''; tuples = 0; insTable = ''; depth = 0; };

  let carry = 0, pos = 0, first = true, lastReport = Date.now();
  for (;;) {
    const n = fs.readSync(fd, buf, carry, CHUNK, pos);
    pos += n;
    const eof = n === 0;
    const len = carry + n;
    if (first) {
      first = false;
      if (len >= 3 && buf[0] === 0xef && buf[1] === 0xbb && buf[2] === 0xbf) res.bom = 'utf-8';
      else if (len >= 2 && buf[0] === 0xff && buf[1] === 0xfe) res.bom = 'utf-16le';
      else if (len >= 2 && buf[0] === 0xfe && buf[1] === 0xff) res.bom = 'utf-16be';
      if (res.bom.startsWith('utf-16')) { res.anomalies.push('UTF-16 file: not lexed, convert to UTF-8 first'); break; }
    }
    if (eof) { buf[len] = 0x0a; buf[len + 1] = 0x0a; buf[len + 2] = 0x0a; }
    const lim = eof ? len : len - 2; // keep two bytes of look-ahead
    let i = 0;
    for (; i < lim; i++) {
      const c = buf[i];
      if (st === 1 || st === 2) {
        if (capturing && capLen < capLimit) cap[capLen++] = c;
        stmtBytes++;
        if (esc) esc = false;
        else if (c === BS) esc = true;
        else if (c === (st === 1 ? Q1 : Q2)) st = 0;
        else if (c > 0x7f) res.highBytesInStrings++;
        continue;
      }
      if (st === 0) {
        if (c === NL) res.newlines++;
        if (!started) {
          if (c <= 0x20 || c === SEMI || c === 0xef || c === 0xbb || c === 0xbf) continue;
          if (c === DASH && buf[i + 1] === DASH) { st = 4; i++; commentCount++; lineCap = commentCount <= 40 ? [] : null; continue; }
          if (c === HASH) { st = 4; lineCap = null; continue; }
          if (c === SLASH && buf[i + 1] === STAR) { st = 5; i++; blockCap = res.settings.length < 30 ? [] : null; continue; }
          started = true; capturing = true; capLimit = HEAD_CAP;
        } else {
          if (c === DASH && buf[i + 1] === DASH && buf[i + 2] <= 0x20) { st = 4; lineCap = null; continue; }
          if (c === SLASH && buf[i + 1] === STAR) { st = 5; i++; continue; }
        }
        stmtBytes++;
        if (!kind && capLen >= HEAD_CAP) classify();
        if (c === SEMI) { endStatement(); reset(); continue; }
        if ((kind === 'insert' || !kind) && !valuesSeen) {
          // look for the VALUES keyword outside quotes and parentheses
          const up = c & 0xdf;
          if (up >= 0x41 && up <= 0x5a) word += String.fromCharCode(up);
          else {
            if (depth === 0 && (word === 'VALUES' || word === 'VALUE')) { if (!kind) classify(); if (kind === 'insert') { valuesSeen = true; capturing = false; resolveInsert(); } }
            word = '';
          }
        }
        if (capturing && capLen < capLimit) cap[capLen++] = c;
        if (c === Q1) st = 1;
        else if (c === Q2) st = 2;
        else if (c === BT) st = 3;
        else if (c === LP) { if (depth === 0 && valuesSeen) tuples++; depth++; }
        else if (c === RP) { if (depth > 0) depth--; }
        continue;
      }
      if (st === 3) { if (capturing && capLen < capLimit) cap[capLen++] = c; stmtBytes++; if (c === BT) st = 0; continue; }
      if (st === 4) {
        if (c === NL) {
          res.newlines++; st = 0;
          if (lineCap) { const line = '--' + Buffer.from(lineCap).toString('latin1'); if (HEADER_OK.test(line) && res.header.length < 12) res.header.push(line.trim().slice(0, 100)); lineCap = null; }
        } else if (lineCap && lineCap.length < 120) lineCap.push(c);
        continue;
      }
      /* st === 5 */ if (c === STAR && buf[i + 1] === SLASH) {
        st = 0; i++;
        if (blockCap) { const t = Buffer.from(blockCap).toString('latin1'); const m = SETTING_OK.exec(t); if (m && !res.settings.includes(m[1])) res.settings.push(m[1]); blockCap = null; }
      } else if (blockCap && blockCap.length < 160) blockCap.push(c);
    }
    if (eof) break;
    carry = Math.max(0, len - i); // i can step one past lim after a two-byte token
    if (carry > 0) buf.copy(buf, 0, i, len);
    if (Date.now() - lastReport > 60000) { lastReport = Date.now(); console.log(`  ... ${res.file} ${(pos / size * 100).toFixed(0)}%`); }
  }
  fs.closeSync(fd);
  if (started) { res.anomalies.push('file ends inside a statement (kind ' + (kind || 'unclassified') + ', lexer state ' + st + ')'); endStatement(); }
  if (st === 1 || st === 2) res.anomalies.push('file ends inside a quoted string: the dump may be cut short or use another escape mode');
  return res;
}

const all = [];
for (const f of files) {
  const t0 = Date.now();
  const r = profile(f);
  r.seconds = Math.round((Date.now() - t0) / 1000);
  all.push(r);
  fs.writeFileSync(path.join(outDir, r.file + '.structure.json'), JSON.stringify(r, null, 1));
  const ins = Object.entries(r.inserts).map(([t, v]) => `${t}: ${v.statements} INSERT, ${v.rows} rows`).join('; ') || 'no INSERT';
  console.log(`${r.file} | ${(r.bytes / 1048576).toFixed(1)} MB | ddl ${r.ddl.length} | ${ins} | anomalies ${r.anomalies.length} | ${r.seconds}s`);
}
fs.writeFileSync(path.join(outDir, 'all-ddl.sql'), all.map((r) => `-- file: ${r.file}\n${r.ddl.join('\n\n')}\n`).join('\n'));
fs.writeFileSync(path.join(outDir, 'summary.json'), JSON.stringify(all.map(({ ddl, ...rest }) => rest), null, 1));
console.log('done: ' + all.length + ' files');
