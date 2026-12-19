import { test } from 'node:test';
import assert from 'node:assert/strict';
import { findHardcodedCodeLists } from './check-hardcoded-codes.mjs';

const prod = 'src/app/features/x/x.component.ts';

test('flags a single-line list of three-letter codes', () => {
  const src = "const A = 1;\nconst CLIENT_CODES = ['PAR', 'SIN'];\n";
  assert.deepEqual(findHardcodedCodeLists(prod, src), [2]);
});

test('flags a multi-line list with a trailing comma', () => {
  const src = "const X = [\n  'EUR',\n  'USD',\n];\n";
  assert.deepEqual(findHardcodedCodeLists(prod, src), [1]);
});

test('ignores *.spec.ts fixtures', () => {
  assert.deepEqual(findHardcodedCodeLists('src/app/x/x.spec.ts', "['PAR', 'SIN']"), []);
});

test('ignores generated/ directories', () => {
  assert.deepEqual(
    findHardcodedCodeLists('src/app/core/api/generated/a.ts', "['PAR', 'SIN']"),
    []
  );
});

test('ignores tenor codes', () => {
  assert.deepEqual(findHardcodedCodeLists(prod, "const T = ['1M', '3M'];"), []);
});

test('ignores mixed arrays', () => {
  assert.deepEqual(findHardcodedCodeLists(prod, "const f = ['PAR', Validators.required];"), []);
});

test('ignores scalar defaults', () => {
  assert.deepEqual(findHardcodedCodeLists(prod, "const c = 'LOC'; const d = { currency: 'EUR' };"), []);
});
