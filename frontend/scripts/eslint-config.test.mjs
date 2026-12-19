// Locks the lint rule that keeps server-owned codes (LegalEntity, currency, institution)
// out of production code: they must come through the API contract.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ESLint } from 'eslint';

const eslint = new ESLint({ cwd: new URL('..', import.meta.url).pathname });

async function flaggedLines(code, filePath = 'src/app/features/x/x.component.ts') {
  const [result] = await eslint.lintText(code, { filePath });
  const lines = result.messages.filter((m) => m.ruleId === 'no-restricted-syntax').map((m) => m.line);
  return [...new Set(lines)];
}

const flagged = [
  ['hard-coded client list (the grant-client-picker escape)', "const CLIENT_CODES = ['PAR', 'SIN'];"],
  ['scalar default in a form-control array', "const f = { clientLegalEntityCode: ['PAR', Validators.required] };"],
  ['object property default', "const form = { currency: 'EUR' };"],
  ['class field default', "class C { legalEntityCode = 'LOC'; }"],
  ['variable default', "const hub = 'LOC';"],
  ['institution code', "const codes = new Set(['BI-01']);"],
];

for (const [name, code] of flagged) {
  test(`flags: ${name}`, async () => {
    assert.deepEqual(await flaggedLines(code), [1]);
  });
}

const allowed = [
  ['union type of enum values', "type View = 'NEAR_TERM' | 'ALL';"],
  ['comparison with an enum value', "const all = mode() === 'ALL';"],
  ['call argument', "mode.set(show ? 'ALL' : 'NEAR_TERM');"],
  ['longer words', "const x = { orderType: 'TERM', role: 'TRADER' };"],
];

for (const [name, code] of allowed) {
  test(`allows: ${name}`, async () => {
    assert.deepEqual(await flaggedLines(code), []);
  });
}

test('skips spec files', async () => {
  assert.deepEqual(await flaggedLines("const c = ['PAR'];", 'src/app/x/x.component.spec.ts'), []);
});

test('skips generated files', async () => {
  assert.deepEqual(await flaggedLines("const c = ['PAR'];", 'src/app/core/api/generated/x.ts'), []);
});
