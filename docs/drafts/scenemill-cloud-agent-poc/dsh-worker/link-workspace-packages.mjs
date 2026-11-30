/**
 * Link every copied workspace package into `node_modules/@deepseek-ai` by its
 * manifest name.
 *
 * The worker image copies `vendor/` and `packages/` plus the host dependency
 * store, but the root `node_modules/@deepseek-ai` links are not part of that
 * copy. Recreating them from the manifests keeps the Cordis plugin tree
 * resolving exactly as it does in a repository checkout.
 *
 * Usage: node link-workspace-packages.mjs <appRoot>
 */

import fs from 'node:fs'
import path from 'node:path'

const SCOPE = '@deepseek-ai/'
const root = process.argv[2]
if (!root) throw new Error('usage: node link-workspace-packages.mjs <appRoot>')

const scopeDir = path.join(root, 'node_modules', '@deepseek-ai')
fs.mkdirSync(scopeDir, { recursive: true })

/** @returns {string[]} every `<root>/<group>/<package>` directory that exists */
function workspacePackageDirs() {
  const dirs = fs
    .readdirSync(path.join(root, 'vendor'), { withFileTypes: true })
    .filter((entry) => entry.isDirectory())
    .map((entry) => path.join(root, 'vendor', entry.name))

  for (const group of fs.readdirSync(path.join(root, 'packages'), { withFileTypes: true })) {
    if (!group.isDirectory()) continue
    const groupDir = path.join(root, 'packages', group.name)
    for (const pkg of fs.readdirSync(groupDir, { withFileTypes: true })) {
      if (pkg.isDirectory()) dirs.push(path.join(groupDir, pkg.name))
    }
  }
  return dirs
}

let linked = 0
for (const dir of workspacePackageDirs()) {
  const manifest = path.join(dir, 'package.json')
  if (!fs.existsSync(manifest)) continue
  const { name } = JSON.parse(fs.readFileSync(manifest, 'utf8'))
  if (typeof name !== 'string' || !name.startsWith(SCOPE)) continue

  const link = path.join(scopeDir, name.slice(SCOPE.length))
  fs.rmSync(link, { force: true })
  fs.symlinkSync(path.relative(scopeDir, dir), link)
  linked += 1
}

console.log(`[scenemill-dsh-worker] linked ${linked} @deepseek-ai workspace packages`)
