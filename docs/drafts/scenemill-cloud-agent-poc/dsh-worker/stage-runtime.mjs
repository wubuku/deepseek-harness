/**
 * Stage the Worker runtime closure into a self-contained directory.
 *
 * The Worker imports a subset of the DSH workspace plus third-party packages.
 * Hand-maintaining that list in the Dockerfile drifts as soon as a package
 * gains a dependency: the image then starts with `ERR_MODULE_NOT_FOUND` while
 * every host test still passes. This script derives the closure from the
 * Worker's own imports instead, and stages third-party transitive dependencies
 * recursively so a missing runtime dependency fails the build instead of the
 * first request.
 *
 * Workspace packages are copied without their `node_modules`, whose entries are
 * pnpm symlinks relative to the host store and therefore unusable in an image.
 * Third-party packages are copied as real directories so resolution from any
 * copied package reaches `<dest>/node_modules`.
 *
 * Usage: node stage-runtime.mjs <repoRoot> <destDir>
 */

import fs from 'node:fs'
import path from 'node:path'

const SCOPE = '@deepseek-ai/'
const [repoRoot, destDir] = process.argv.slice(2)
if (!repoRoot || !destDir) throw new Error('usage: node stage-runtime.mjs <repoRoot> <destDir>')

const workerSrc = path.join(repoRoot, 'docs/drafts/scenemill-cloud-agent-poc/dsh-worker/src')
const workerRoot = path.join(repoRoot, 'docs/drafts/scenemill-cloud-agent-poc/dsh-worker')

/**
 * Collect the `@deepseek-ai/*` specifiers the Worker imports.
 *
 * @returns {Set<string>} package names, not specifiers with subpaths
 */
function workerEntryPoints() {
  const names = new Set()
  const walk = (dir) => {
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      const full = path.join(dir, entry.name)
      if (entry.isDirectory()) {
        if (entry.name === 'test') continue
        walk(full)
        continue
      }
      if (!entry.name.endsWith('.mjs')) continue
      const source = fs.readFileSync(full, 'utf8')
      for (const match of source.matchAll(
        /from\s+['"](@deepseek-ai\/[^'"]+)['"]|import\(\s*['"](@deepseek-ai\/[^'"]+)['"]\s*\)/g,
      )) {
        const specifier = match[1] ?? match[2]
        const parts = specifier.split('/')
        names.add(`${parts[0]}/${parts[1]}`)
      }
    }
  }
  walk(workerSrc)
  return names
}

/** @returns {Map<string, string>} manifest name to directory, for every workspace package */
function workspacePackages() {
  const byName = new Map()
  const add = (dir) => {
    const manifest = path.join(dir, 'package.json')
    if (!fs.existsSync(manifest)) return
    const { name } = JSON.parse(fs.readFileSync(manifest, 'utf8'))
    if (typeof name === 'string' && name.startsWith(SCOPE)) byName.set(name, dir)
  }
  for (const group of fs.readdirSync(path.join(repoRoot, 'vendor'), { withFileTypes: true })) {
    if (group.isDirectory()) add(path.join(repoRoot, 'vendor', group.name))
  }
  for (const group of fs.readdirSync(path.join(repoRoot, 'packages'), { withFileTypes: true })) {
    if (!group.isDirectory()) continue
    const groupDir = path.join(repoRoot, 'packages', group.name)
    for (const pkg of fs.readdirSync(groupDir, { withFileTypes: true })) {
      if (pkg.isDirectory()) add(path.join(groupDir, pkg.name))
    }
  }
  return byName
}

const byName = workspacePackages()
const workspace = new Set()
const external = new Set()
const queue = [...workerEntryPoints()]
const missing = []

while (queue.length > 0) {
  const name = queue.pop()
  if (workspace.has(name)) continue
  const dir = byName.get(name)
  if (dir === undefined) {
    missing.push(name)
    continue
  }
  workspace.add(name)

  const manifest = JSON.parse(fs.readFileSync(path.join(dir, 'package.json'), 'utf8'))
  for (const section of ['dependencies', 'peerDependencies']) {
    for (const [dependency, spec] of Object.entries(manifest[section] ?? {})) {
      if (manifest.peerDependenciesMeta?.[dependency]?.optional) continue
      if (dependency.startsWith(SCOPE)) {
        queue.push(dependency)
      } else if (spec !== 'workspace:*') {
        external.add(dependency)
      }
    }
  }
}

if (missing.length > 0) {
  throw new Error(`workspace packages not found: ${missing.join(', ')}`)
}

const copyDir = (from, to, { skipNodeModules = false, skipDirNames = [] } = {}) => {
  fs.mkdirSync(to, { recursive: true })
  for (const entry of fs.readdirSync(from, { withFileTypes: true })) {
    if (skipNodeModules && entry.name === 'node_modules') continue
    if (skipDirNames.includes(entry.name)) continue
    const source = path.join(from, entry.name)
    const target = path.join(to, entry.name)
    if (entry.isSymbolicLink()) {
      fs.symlinkSync(fs.readlinkSync(source), target)
    } else if (entry.isDirectory()) {
      copyDir(source, target, { skipNodeModules, skipDirNames })
    } else {
      fs.copyFileSync(source, target)
    }
  }
}

fs.rmSync(destDir, { recursive: true, force: true })
fs.mkdirSync(destDir, { recursive: true })

for (const name of workspace) {
  const from = byName.get(name)
  const relative = path.relative(repoRoot, from)
  copyDir(from, path.join(destDir, relative), { skipNodeModules: true })
}

// Copied packages import each other by manifest name, so the scope directory
// needs the same links a repository checkout has.
const scopeDir = path.join(destDir, 'node_modules', '@deepseek-ai')
fs.mkdirSync(scopeDir, { recursive: true })
for (const name of workspace) {
  const from = byName.get(name)
  fs.symlinkSync(
    path.relative(scopeDir, path.join(destDir, path.relative(repoRoot, from))),
    path.join(scopeDir, name.slice(SCOPE.length)),
  )
}

const stagedExternals = new Set()

/**
 * Resolve one external package to a real directory, preferring the store path
 * reachable from the declaring workspace package because the repository root
 * does not link every transitive third-party package.
 *
 * @param {string} name manifest name to resolve
 * @param {string | undefined} declaredBy workspace dir that depends on it
 * @returns {string} realpath of the package directory
 */
function resolveExternalSource(name, declaredBy) {
  const candidates = []
  if (declaredBy) candidates.push(path.join(declaredBy, 'node_modules', name))
  candidates.push(path.join(repoRoot, 'node_modules', name))
  for (const dir of byName.values()) candidates.push(path.join(dir, 'node_modules', name))

  for (const candidate of candidates) {
    if (fs.existsSync(candidate)) return fs.realpathSync(candidate)
  }
  throw new Error(`cannot resolve external package "${name}" inside ${repoRoot}`)
}

/**
 * Copy one external package and, recursively, the runtime dependencies it
 * declares. Skipping them would ship an image that fails at first import.
 *
 * @param {string} name manifest name to stage
 * @param {string | undefined} declaredBy workspace dir that depends on it
 */
function stageExternal(name, declaredBy) {
  if (stagedExternals.has(name)) return
  stagedExternals.add(name)

  // The repository root does not link every transitive third-party package;
  // resolve from a workspace package that depends on it, which always does.
  const source = resolveExternalSource(name, declaredBy)
  copyDir(source, path.join(destDir, 'node_modules', name), { skipNodeModules: true })

  const manifest = JSON.parse(fs.readFileSync(path.join(source, 'package.json'), 'utf8'))
  for (const dependency of Object.keys(manifest.dependencies ?? {}).sort()) {
    stageExternal(dependency, source)
  }
}

for (const name of [...external].sort()) {
  const declaredBy = [...workspace]
    .map((workspaceName) => byName.get(workspaceName))
    .find((dir) => {
      const manifest = JSON.parse(fs.readFileSync(path.join(dir, 'package.json'), 'utf8'))
      return name in (manifest.dependencies ?? {}) || name in (manifest.peerDependencies ?? {})
    })
  if (declaredBy === undefined) throw new Error(`no workspace package declares ${name}`)

  stageExternal(name, declaredBy)
}

fs.writeFileSync(
  path.join(destDir, 'runtime-closure.json'),
  `${JSON.stringify({ workspace: [...workspace].sort(), external: [...stagedExternals].sort() }, null, 2)}\n`,
)

// The Worker entrypoint lives beside the staged closure so it resolves the same
// `node_modules` as the copied packages. Test sources stay out of the runtime
// image; the closure derivation above skips them too.
copyDir(workerSrc, path.join(destDir, 'poc-worker', 'src'), { skipNodeModules: true, skipDirNames: ['test'] })
fs.copyFileSync(path.join(workerRoot, 'package.json'), path.join(destDir, 'poc-worker', 'package.json'))

console.log(
  `[stage-runtime] ${workspace.size} workspace packages, ${stagedExternals.size} external: ${[...stagedExternals].sort().join(', ')}`,
)
