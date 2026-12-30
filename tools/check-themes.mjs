import { readFileSync } from 'node:fs'
import assert from 'node:assert/strict'

function luminance(rgb) {
  assert.equal(typeof rgb, 'string')
  assert.match(rgb, /^[0-9a-fA-F]{6}$/)
  const [r, g, b] = rgb.match(/../g).map(hex => {
    const x = parseInt(hex, 16) / 255
    return x <= 0.04045 ? x / 12.92 : ((x + 0.055) / 1.055) ** 2.4
  })
  return 0.2126*r + 0.7152*g + 0.0722*b
}

function check(file) {
  const data = readFileSync(file)
  assert(data.length <= 65536, '目录超过 64 KiB')
  const {schema, themes} = JSON.parse(new TextDecoder('utf8', {fatal: true}).decode(data))
  assert.equal(schema, 1)
  assert(Array.isArray(themes) && themes.length >= 1 && themes.length <= 100)
  const ids = new Map()
  for (const t of themes) {
    assert.deepEqual(Object.keys(t).sort(), ['end','id','motif','name','start','version'])
    assert.match(t.id, /^[a-z0-9][a-z0-9_-]{0,39}$/)
    assert(!ids.has(t.id), '重复 ID ' + t.id)
    ids.set(t.id, t)
    assert(Number.isInteger(t.version) && t.version > 0 && t.version <= 2147483647, t.id)
    assert(typeof t.name === 'string' && t.name.trim().length >= 1 && t.name.length <= 24 && !/\p{Cc}/u.test(t.name), t.id)
    assert(['none','spring','summer','autumn','winter'].includes(t.motif), t.id)
    const l = luminance(t.start)
    const ink = l < .18 ? 1 : l < .35 ? 0 : luminance('191a1c')
    for (const bg of [l, luminance(t.end)]) {
      assert((Math.max(bg,ink)+.05)/(Math.min(bg,ink)+.05) >= 4.5, '文字对比度不足 ' + t.id)
    }
  }
  return ids
}

const current = check(process.argv[2] ?? new URL('../themes/catalog.json', import.meta.url))
if (process.argv[3]) {
  for (const [id, before] of check(process.argv[3])) {
    const after = current.get(id)
    if (!after) continue
    assert(after.version >= before.version, '版本回退 ' + id)
    if (after.version === before.version) assert.deepEqual(after, before, '修改主题请递增版本 ' + id)
  }
}
console.log('OK · ' + current.size + ' themes')
