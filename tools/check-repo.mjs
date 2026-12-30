// Node 18+. Run from the repository root. Read-only, including for --staged.
import { execFileSync } from 'node:child_process'

const mode = process.argv[2] ?? '--staged'
if (!['--staged', '--head'].includes(mode) || process.argv.length > 3) {
  throw Error('Usage: node tools/check-repo.mjs [--staged|--head]')
}
const git = (...args) => execFileSync('git', args, { encoding: 'utf8', maxBuffer: 32 * 1024 * 1024 })
if (git('rev-parse', '--show-prefix').trim()) throw Error('请在仓库根目录执行')
const head = mode === '--head'
const entries = (head ? git('ls-tree', '-r', '-z', 'HEAD') : git('ls-files', '--stage', '-z')).split('\0').filter(Boolean)
const required = new Set([
  '.gitattributes', '.gitignore', 'README.md', 'CHANGELOG.md', 'LICENSE',
  'build.gradle.kts', 'gradle.properties', 'settings.gradle.kts', 'gradlew', 'gradlew.bat',
  'gradle/wrapper/gradle-wrapper.jar', 'gradle/wrapper/gradle-wrapper.properties',
  'app/build.gradle.kts', 'core/build.gradle.kts', 'app/src/main/AndroidManifest.xml',
  'docs/仓库目录指南.md', 'tools/check-repo.mjs'
])
const allowed = [
  /^app\/src\/(main|test|androidTest)\/java\/com\/fujixfer\/app\/(\w+\/)*\w+\.(kt|java)$/,
  /^core\/src\/(main|test)\/java\/com\/fujixfer\/core\/(\w+\/)*\w+\.(kt|java)$/,
  /^app\/src\/main\/res\/resources\.properties$/,
  /^app\/src\/main\/res\/[a-zA-Z0-9_+-]+\/[a-z0-9_]+(?:\.9)?\.(xml|png|webp|jpg|ttf|otf)$/,
  /^app\/src\/main\/assets\/licenses\/[\w.-]+\.txt$/,
  /^docs\/[^./\\][^/\\]*\.md$/,
  /^themes\/catalog\.json$/,
  /^tools\/check-themes\.mjs$/
]
const local = /(^|\/)(?:AGENTS\.md|MEMORY\.md|项目上下文\.md|local\.properties|keystore|build|dist|logs?|backups?|private|secrets?|\.env[^/]*)($|\/)/i
const found = new Set()
const errors = []
for (const entry of entries) {
  const split = entry.indexOf('\t')
  const [bits, , stage] = entry.slice(0, split).split(' ')
  const path = entry.slice(split + 1)
  if (!head && stage !== '0') errors.push('未解决冲突 ' + path)
  if (bits !== (path === 'gradlew' ? '100755' : '100644')) errors.push('异常权限、链接或子模块 ' + path)
  if (local.test(path) || /[\x00-\x1f]/.test(path) || !(required.has(path) || allowed.some(re => re.test(path)))) {
    errors.push('非公开路径 ' + JSON.stringify(path))
  }
  if (found.has(path.toLowerCase())) errors.push('路径大小写冲突 ' + path)
  found.add(path.toLowerCase())
}
for (const path of required) if (!found.has(path.toLowerCase())) errors.push('缺少 ' + path)
if (found.has('themes/catalog.json') !== found.has('tools/check-themes.mjs')) errors.push('主题目录与校验脚本须配套')
const diff = git('diff', '--no-ext-diff', '--no-textconv', '--no-color', '-U0',
  ...(head ? ['HEAD^', 'HEAD'] : ['--cached', 'HEAD']), '--')
let file = ''
for (const line of diff.split('\n')) {
  if (line.startsWith('+++ b/')) file = line.slice(6)
  else if (line.startsWith('+') && /-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----|github_pat_[a-zA-Z0-9_]{25,}|gh[pousr]_[a-zA-Z0-9]{30,}|(?:storePassword|keyPassword|api[_-]?key|access[_-]?token)\s*[:=]\s*["'][^"']+["']|[A-Z]:[\\/]Users[\\/]/i.test(line)) {
    errors.push('新增内容疑似凭据或个人路径，请人工核对 ' + file)
  }
}
if (errors.length) {
  for (const error of new Set(errors)) console.error(error)
  process.exitCode = 1
} else {
  console.log('OK ' + mode + ' · ' + entries.length + ' files · 请继续核对实际差异和发布范围')
}
