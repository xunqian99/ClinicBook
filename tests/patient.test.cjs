const { test } = require('node:test')
const { strict: assert } = require('node:assert')
const path = require('node:path')
const fs = require('node:fs')
const vm = require('node:vm')
const root=path.join(__dirname,'../miniprogram/src')
const rules = require(path.join(root,'rules.js'))

test('server clock governs patient actions, including the exact expiry boundary',()=>{
  const item={state:'PUBLISHED',opens:10,closes:100,available:1}
  assert.equal(rules.action(item,9),'未放号')
  assert.equal(rules.action(item,10),'预约')
  assert.equal(rules.action({...item,available:0},20),'候补')
  assert.equal(rules.action(item,100),'已截止')
  assert.equal(rules.action({...item,state:'STOPPED'},50),'已停诊')
  assert.equal(rules.canConfirm({state:'HELD',expires:50},50),false)
  assert.equal(rules.canConfirm({state:'HELD',expires:50},49),true)
  assert.equal(rules.canConfirm({state:'EXPIRED',expires:50},49),false)
})
test('hold countdown distinguishes a full hour from the last minute and second',()=>{
  assert.equal(rules.countdown(3600),'01:00:00')
  assert.equal(rules.countdown(3599),'00:59:59')
  assert.equal(rules.countdown(60),'00:01:00')
  assert.equal(rules.countdown(1),'00:00:01')
  assert.equal(rules.countdown(0),'00:00:00')
})
test('a rejected subscription never calls the backend to grant it',async()=>{
  let tries=0
  const request = kind=>opts=>opts.success({tid:kind})
  for (const kind of ['reject','ban','filter']) {
    assert.equal(await rules.subscribe(request(kind),'tid',async()=>{tries++}),false)
  }
  assert.equal(tries,0)
  assert.equal(await rules.subscribe(request('accept'),'tid',async()=>{tries++}),true)
  assert.equal(tries,1)
})
test('all WXML actions exist and the home page supports both direct and standby actions',()=>{
  let page
  const read=ext=>fs.readFileSync(path.join(root,'pages/index/index.'+ext),'utf8')
  vm.runInNewContext(read('js'),{ Page:obj=>{page=obj},getApp:()=>({globalData:{apiBase:'http://127.0.0.1'}}),require:()=>rules,wx:{} })
  const handlers=[...read('wxml').matchAll(/(?:bind|catch):?\w+="([^"]+)"/g)].map(m=>m[1])
  for(const name of handlers)assert.equal(typeof page[name],'function',name)
  for(const name of ['book','exitQueue','decline','confirmHold','cancel','grant','logout'])assert.ok(handlers.includes(name),name)
})
test('patient history is cleared from memory when the session ends',()=>{
  let page
  vm.runInNewContext(fs.readFileSync(path.join(root,'pages/index/index.js'),'utf8'),{
    Page:o=>{page=o},getApp:()=>({globalData:{apiBase:'http://127.0.0.1'}}),require:()=>rules,wx:{removeStorageSync(){},showToast(){}},clearInterval(){}})
  page.setData=patch=>Object.assign(page.data,patch)
  page.setData({patient:1,appointments:[{}],queues:[{}],notices:[{}],patients:[{}]})
  page.reset()
  for (const key of ['appointments','queues','notices','patients']) assert.equal(page.data[key].length,0)
  assert.equal(page.data.patient,0)
})
test('a failed schedule refresh removes previously clickable results',async()=>{
  let page
  vm.runInNewContext(fs.readFileSync(path.join(root,'pages/index/index.js'),'utf8'),{
    Page:o=>{page=o},getApp:()=>({globalData:{apiBase:'http://localhost'}}),require:()=>rules,wx:{}})
  page.setData=patch=>Object.assign(page.data,patch)
  page.setData({department:1,schedules:[{available:0}]})
  page.api=async()=>{throw new Error('NETWORK')}
  await assert.rejects(()=>page.refresh(),/NETWORK/)
  assert.equal(page.data.schedules.length,0)
})
test('missing inventory is not a full period',()=>{
  assert.equal(rules.action({state:'PUBLISHED',opens:1,closes:10},2),'暂时无法查询')
})
test('patient navigation and inputs have accessible names and the current page is exposed',()=>{
  const xml=fs.readFileSync(path.join(root,'pages/index/index.wxml'),'utf8')
  assert.match(xml,/aria-selected=/)
  for(const tag of xml.match(/<input\b[^>]+>/g))assert.match(tag,/aria-label=/)
  for(const tag of xml.match(/<picker\b[^>]+>/g))assert.match(tag,/aria-label=/)
})
