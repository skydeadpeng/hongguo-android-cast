#!/usr/bin/env node
'use strict';

/**
 * Generates android/source-modules-hot.json for selected module IDs from vendor/source-modules/.
 * Lowers main.js to Rhino-compatible runtime.js via build-android-source-modules.cjs and locks
 * exact SHA-256 digests so Android clients can hot-update domain/protocol fixes without an APK release.
 *
 * Usage:
 *   node scripts/export-source-modules-hot.cjs             # empty baseline (when APK includes latest)
 *   node scripts/export-source-modules-hot.cjs ikanbot modu # export hot bundle for specific module IDs
 */

const fs = require('node:fs');
const path = require('node:path');
const { createHash } = require('node:crypto');
const { forRhino, SOURCE_IDS } = require('./build-android-source-modules.cjs');

const ROOT = path.resolve(__dirname, '..');
const BUNDLE = path.join(ROOT, 'vendor', 'source-modules');
const OUT_FILE = path.join(ROOT, 'android', 'source-modules-hot.json');
const digest = (buf) => createHash('sha256').update(buf).digest('hex');

function exportHotManifest(selectedIds) {
  const index = JSON.parse(fs.readFileSync(path.join(BUNDLE, 'index.json'), 'utf8'));
  const byId = new Map((index.modules || []).map(m => [m.id, m]));
  const modules = [];

  for (const rawId of selectedIds) {
    const id = String(rawId || '').trim();
    if (!id) continue;
    if (id === 'hongguo' || !SOURCE_IDS.includes(id)) {
      throw new Error(`Unsupported hot-update module id: ${id}`);
    }
    const entry = byId.get(id);
    if (!entry) throw new Error(`Module not found in vendor/source-modules/index.json: ${id}`);
    const manifestBuf = fs.readFileSync(path.join(BUNDLE, id, 'manifest.json'));
    const mainBuf = fs.readFileSync(path.join(BUNDLE, id, 'main.js'));
    if (digest(manifestBuf) !== entry.sha256?.['manifest.json'] || digest(mainBuf) !== entry.sha256?.['main.js']) {
      throw new Error(`vendor/source-modules/${id} SHA-256 does not match vendor/source-modules/index.json`);
    }
    const manifest = JSON.parse(manifestBuf.toString('utf8'));
    const runtimeStr = forRhino(mainBuf.toString('utf8'), id);
    const runtimeBuf = Buffer.from(runtimeStr, 'utf8');
    modules.push({
      id,
      name: manifest.name || entry.name || id,
      version: manifest.version,
      adult: Boolean(manifest.adult),
      sha256: {
        'manifest.json': digest(manifestBuf),
        'runtime.js': digest(runtimeBuf),
      },
      manifestJson: manifestBuf.toString('utf8'),
      runtimeJs: runtimeStr,
    });
  }

  const payload = {
    schema: 1,
    updatedAt: new Date().toISOString(),
    note: '25 个内置外部影视来源模块热更新清单（仅下发版本号高于 APK 内置清单且通过 SHA-256 与沙箱校验的模块）',
    modules,
  };
  fs.writeFileSync(OUT_FILE, JSON.stringify(payload, null, 2) + '\n', 'utf8');
  return payload;
}

if (require.main === module) {
  const ids = process.argv.slice(2);
  const out = exportHotManifest(ids);
  console.log(`EXPORTED_HOT_SOURCE_MODULES count=${out.modules.length} file=${OUT_FILE}`);
}

module.exports = { exportHotManifest };
