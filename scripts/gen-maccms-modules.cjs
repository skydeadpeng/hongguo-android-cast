#!/usr/bin/env node
'use strict';
// Generates one MacCMS (api.php/provide/vod) source module per provider from
// scripts/templates/maccms-module.js and refreshes vendor/source-modules/index.json hashes.
const fs = require('node:fs');
const path = require('node:path');
const { createHash } = require('node:crypto');

const ROOT = path.resolve(__dirname, '..');
const VENDOR = path.join(ROOT, 'vendor', 'source-modules');
const TEMPLATE = fs.readFileSync(path.join(__dirname, 'templates', 'maccms-module.js'), 'utf8');

// id, display name, description, API base (https), adult flag.
const PROVIDERS = require('./maccms-providers.json');

const sha = file => createHash('sha256').update(fs.readFileSync(file)).digest('hex');
const indexFile = path.join(VENDOR, 'index.json');
const index = JSON.parse(fs.readFileSync(indexFile, 'utf8'));

for (const p of PROVIDERS) {
  const dir = path.join(VENDOR, p.id);
  fs.mkdirSync(dir, { recursive: true });
  const host = new URL(p.api).hostname;
  const manifest = {
    id: p.id, name: p.name, version: '1.0.0', description: p.description,
    runtime: 'js', api: 1, adult: !!p.adult,
    hosts: [host], capabilities: ['search'], aliases: [host],
    baseUrl: new URL(p.api).origin, allowEmptyCatalog: true, mediaReferer: 'none',
  };
  fs.writeFileSync(path.join(dir, 'manifest.json'), JSON.stringify(manifest, null, 2) + '\n');
  fs.writeFileSync(path.join(dir, 'main.js'), TEMPLATE.replace('__API_BASE__', p.api).replace('__NAME__', p.name));
  const entry = {
    id: p.id, name: p.name, version: '1.0.0', description: p.description, api: 1, adult: !!p.adult,
    repo: 'local/maccms', tag: 'v1.0.0',
    sha256: { 'manifest.json': sha(path.join(dir, 'manifest.json')), 'main.js': sha(path.join(dir, 'main.js')) },
  };
  index.modules = index.modules.filter(m => m.id !== p.id);
  index.modules.push(entry);
}
fs.writeFileSync(indexFile, JSON.stringify(index, null, 2) + '\n');
console.log('MACCMS_MODULES ' + PROVIDERS.map(p => p.id).join(','));
