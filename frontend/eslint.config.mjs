import tseslint from 'typescript-eslint';

// A code the server owns: LegalEntity or currency (PAR, EUR) or institution (BI-01).
const CODE = "Literal[value=/^([A-Z]{3}|[A-Z]{2}-[0-9]{2})$/]";
const message =
  'Hard-coded server-owned code: read LegalEntities, currencies and institutions through the API contract.';
// Positions where a literal becomes data (list, default value); comparisons, call
// arguments and union types stay allowed, so contract enum values like 'ALL' pass.
const codeAsData = [
  `ArrayExpression > ${CODE}`,
  `Property > ${CODE}.value`,
  `PropertyDefinition > ${CODE}.value`,
  `VariableDeclarator > ${CODE}.init`,
].map((selector) => ({ selector, message }));

export default [
  { ignores: ['**/generated/**', 'dist/**', '.angular/**', 'node_modules/**'] },
  {
    files: ['src/app/**/*.ts', 'projects/**/*.ts'],
    ignores: ['**/*.spec.ts'],
    languageOptions: { parser: tseslint.parser },
    rules: { 'no-restricted-syntax': ['error', ...codeAsData] },
  },
];
