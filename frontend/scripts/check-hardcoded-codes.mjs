// Fails when production TypeScript hard-codes an array of three-letter uppercase codes
// (e.g. ['PAR', 'SIN']): reference data the server owns must come through the contract.
import { readdirSync, readFileSync } from 'node:fs';
import { join, relative, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

const CODE_LIST = /\[\s*(?:(['"])[A-Z]{3}\1\s*,\s*)*(['"])[A-Z]{3}\2\s*,?\s*\]/g;

export function findHardcodedCodeLists(path, source) {
  const p = path.split(sep).join('/');
  if (p.endsWith('.spec.ts') || p.split('/').includes('generated')) {
    return [];
  }
  return [...source.matchAll(CODE_LIST)].map(
    (m) => source.slice(0, m.index).split('\n').length
  );
}

function* tsFiles(dir) {
  for (const e of readdirSync(dir, { withFileTypes: true })) {
    const full = join(dir, e.name);
    if (e.isDirectory()) {
      if (e.name !== 'node_modules') yield* tsFiles(full);
    } else if (e.name.endsWith('.ts')) {
      yield full;
    }
  }
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const root = join(fileURLToPath(import.meta.url), '..', '..');
  const hits = [];
  for (const base of ['src/app', 'projects']) {
    for (const file of tsFiles(join(root, base))) {
      const rel = relative(root, file);
      for (const line of findHardcodedCodeLists(rel, readFileSync(file, 'utf8'))) {
        hits.push(`${rel.split(sep).join('/')}:${line}`);
      }
    }
  }
  if (hits.length) {
    console.error('Hard-coded three-letter code list(s); read them through the API contract instead:');
    hits.forEach((h) => console.error(`  ${h}`));
    process.exit(1);
  }
}
