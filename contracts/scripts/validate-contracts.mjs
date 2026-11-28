#!/usr/bin/env node
// Validates GrowLoop contract artefacts (contracts/README.md "Validation"):
//  1. every *.schema.json compiles under JSON Schema 2020-12 in strict mode;
//  2. examples/<schema-name>/valid/*.json validate and examples/<schema-name>/invalid/*.json are rejected;
//  3. event examples carry no forbidden sensitive fields (05 §1, 06 §2).
// Exits non-zero on any failure.
import { readFileSync, readdirSync, statSync, existsSync } from 'node:fs';
import { join, relative, dirname, basename } from 'node:path';
import { fileURLToPath } from 'node:url';
import Ajv2020 from 'ajv/dist/2020.js';
import addFormats from 'ajv-formats';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const FORBIDDEN_EVENT_FIELDS = new Set([
  'password', 'otp', 'accesstoken', 'refreshtoken', 'token', 'code', 'redemptioncode', 'verificationtoken',
  'mobilenumber', 'phone', 'phonenumber', 'email', 'fullname', 'name', 'dateofbirth', 'dob',
]);

const walk = (dir) => readdirSync(dir).flatMap((entry) => {
  const path = join(dir, entry);
  if (entry === 'node_modules' || entry.startsWith('.')) return [];
  return statSync(path).isDirectory() ? walk(path) : [path];
});
const readJson = (path) => {
  try { return JSON.parse(readFileSync(path, 'utf8')); }
  catch (e) { throw new Error(`${relative(root, path)}: invalid JSON (${e.message})`); }
};

const ajv = new Ajv2020({ strict: true, allErrors: true });
addFormats(ajv);

const failures = [];
let checked = 0;
const schemaFiles = walk(root).filter((p) => p.endsWith('.schema.json'));
if (schemaFiles.length === 0) failures.push('no *.schema.json files found');

for (const schemaFile of schemaFiles) {
  const rel = relative(root, schemaFile);
  let validate;
  try {
    validate = ajv.compile(readJson(schemaFile));
    checked++;
  } catch (e) {
    failures.push(`${rel}: schema does not compile: ${e.message}`);
    continue;
  }
  const name = basename(schemaFile, '.schema.json');
  const exampleDir = join(dirname(schemaFile), 'examples', name);
  if (!existsSync(exampleDir)) {
    failures.push(`${rel}: missing examples directory examples/${name}/{valid,invalid}`);
    continue;
  }
  for (const kind of ['valid', 'invalid']) {
    const dir = join(exampleDir, kind);
    const files = existsSync(dir) ? readdirSync(dir).filter((f) => f.endsWith('.json')) : [];
    if (files.length === 0) failures.push(`${rel}: needs at least one ${kind} example in examples/${name}/${kind}`);
    for (const f of files) {
      const path = join(dir, f);
      const doc = readJson(path);
      const ok = validate(doc);
      checked++;
      if (kind === 'valid' && !ok) failures.push(`${relative(root, path)}: expected valid, got ${ajv.errorsText(validate.errors)}`);
      if (kind === 'invalid' && ok) failures.push(`${relative(root, path)}: expected to be rejected but it validated`);
      const isEventPayloadSchema = relative(root, schemaFile).startsWith('events/');
      if (isEventPayloadSchema && doc && typeof doc === 'object') {
        const bad = Object.keys(doc).filter((k) => FORBIDDEN_EVENT_FIELDS.has(k.toLowerCase()));
        if (bad.length) failures.push(`${relative(root, path)}: event payload contains forbidden field(s): ${bad.join(', ')}`);
      }
      if (doc && typeof doc.payload === 'object' && doc.payload !== null) {
        const bad = Object.keys(doc.payload).filter((k) => FORBIDDEN_EVENT_FIELDS.has(k.toLowerCase()));
        if (bad.length) failures.push(`${relative(root, path)}: event payload contains forbidden field(s): ${bad.join(', ')}`);
      }
    }
  }
}

if (failures.length) {
  console.error(`Contract validation FAILED (${failures.length} problem(s)):`);
  for (const f of failures) console.error(`  - ${f}`);
  process.exit(1);
}
console.log(`Contract validation passed: ${schemaFiles.length} schema(s), ${checked} check(s).`);
