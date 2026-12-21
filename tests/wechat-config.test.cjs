const { test } = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')

const directory = path.resolve(__dirname, '../miniprogram')
const read = file => fs.readFileSync(path.join(directory, file), 'utf8')
const json = file => JSON.parse(read(file))
const local = fs.existsSync(path.join(directory, 'project.config.json'))

test('the patient client is a native WeChat Mini Program', () => {
  const config = json(local ? 'project.config.json' : 'project.config.example.json')
  assert.equal(config.compileType, 'miniprogram')
  assert.equal(config.miniprogramRoot, 'src/')
  assert.equal(config.setting.urlCheck, true)
  assert.equal(config.projectname, 'ClinicBook')
  if (local) assert.match(config.appid, /^wx[0-9a-f]{16}$/)
  if (process.env.CLINIC_WECHAT_APPID) assert.equal(config.appid, process.env.CLINIC_WECHAT_APPID)
})

test('the mini program package includes a valid entry page and its assets', () => {
  const app = json('src/app.json')
  assert.ok(app.pages.length)
  assert.match(read('src/app.js'), /App\s*\(/)
  json('src/' + app.sitemapLocation)
  for (const page of app.pages) {
    assert.match(read('src/' + page + '.js'), /Page\s*\(/)
    json('src/' + page + '.json')
    assert.ok(read('src/' + page + '.wxml').trim())
    assert.ok(read('src/' + page + '.wxss').trim())
  }
})
