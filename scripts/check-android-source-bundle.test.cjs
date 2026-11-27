const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { createHash } = require('node:crypto');
const { test } = require('node:test');
const { build, SOURCE_IDS } = require('./build-android-source-modules.cjs');

const hash = data => createHash('sha256').update(data).digest('hex');
const original = path.resolve(__dirname, '../vendor/source-modules');

test('Android source assets retain pinned bytes, grading, and runtime hashes', () => {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'android-source-bundle-'));
  try {
    const bundle = path.join(directory, 'vendor');
    const output = path.join(directory, 'assets');
    fs.cpSync(original, bundle, { recursive: true });
    const modules = build(output, bundle);
    const assets = path.join(output, 'source-modules');
    // Modules return incrementally: the built set must match the bundle's own index,
    // stay on the allow-list, and keep absolute per-file hashes.
    const listed = JSON.parse(fs.readFileSync(path.join(original, 'index.json'), 'utf8')).modules.map(entry => entry.id);
    assert.deepEqual(modules.map(row => row.id), listed);
    assert.ok(modules.every(row => SOURCE_IDS.includes(row.id)));
    if (!listed.length) {
      assert.deepEqual(fs.readFileSync(path.join(assets, 'index.json'), 'utf8'), JSON.stringify({ format: 1, modules: [] }, null, 2) + '\n');
      return;
    }
    assert.deepEqual(JSON.parse(fs.readFileSync(path.join(assets, 'index.json'), 'utf8')).modules, modules);
    for (const entry of modules) {
      for (const name of ['main.js', 'manifest.json', 'runtime.js']) {
        const bytes = fs.readFileSync(path.join(assets, entry.id, name));
        assert.equal(hash(bytes), entry.sha256[name], `${entry.id}/${name}`);
        if (name !== 'runtime.js') assert.deepEqual(bytes, fs.readFileSync(path.join(original, entry.id, name)));
      }
    }
    const savedIndex = fs.readFileSync(path.join(assets, 'index.json'));
    const lastModuleMain = path.join(bundle, listed.at(-1), 'main.js');
    const originalMain = fs.readFileSync(lastModuleMain);
    fs.appendFileSync(lastModuleMain, '\n// tampered');
    assert.throws(() => build(output, bundle), /SHA-256 mismatch/);
    fs.writeFileSync(lastModuleMain, originalMain);
    assert.deepEqual(fs.readFileSync(path.join(assets, 'index.json')), savedIndex);
    const indexFile = path.join(bundle, 'index.json');
    const index = JSON.parse(fs.readFileSync(indexFile, 'utf8'));
    index.modules[0].adult = !index.modules[0].adult;
    fs.writeFileSync(indexFile, JSON.stringify(index));
    assert.throws(() => build(output, bundle), /source manifest is invalid/);
    index.modules[0].id = '../unknown';
    fs.writeFileSync(indexFile, JSON.stringify(index));
    // The allow-list or the identity check rejects it; either rejection is correct.
    assert.throws(() => build(output, bundle), /source (?:identity|index) is invalid/);
    assert.deepEqual(fs.readFileSync(path.join(assets, 'index.json')), savedIndex);
  } finally {
    fs.rmSync(directory, { recursive: true, force: true });
  }
});
