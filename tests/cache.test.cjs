const { test } = require('node:test')
const { strict: assert } = require('node:assert')
const fs = require('node:fs')
const path = require('node:path')
const vm = require('node:vm')

const read = file => fs.readFileSync(path.join(__dirname,'..',file),'utf8')
const now=Date.now()
const slot={state:'PUBLISHED',starts:now+7200000,ends:now+9000000,opens:now-60000,closes:now+3600000,available:-1}
const api=async path=>{
  assert.ok(path.startsWith('/schedule?'),path)
  return {items:[slot],now,degraded:true}
}

test('web schedule stays available in read-only mode with an existing session',async()=>{
  let app
  vm.runInNewContext(read('src/main/resources/static/clinic.js'),{Vue:function(opts){app=opts}})
  const vmWeb={...app.data,...app.methods,session:{token:'test'},departments:[{}],department:1,api}
  for(const [name,get] of Object.entries(app.computed))Object.defineProperty(vmWeb,name,{get})
  await vmWeb.load()
  assert.equal(vmWeb.degraded,true)
  assert.equal(vmWeb.action(vmWeb.schedule[0]),'暂时无法查询')
  assert.equal(vmWeb.action({...slot,state:'STOPPED'}),'已停诊')
  assert.equal(vmWeb.action({...slot,closes:now}),'已截止')
  vmWeb.session={}
  vmWeb.api=async()=>({items:[{...slot,available:2}],now})
  await vmWeb.load()
  assert.equal(vmWeb.degraded,false)
  assert.equal(vmWeb.action(vmWeb.schedule[0]),'预约')
})

test('mini program keeps read-only results and refreshes live inventory after recovery',async()=>{
  let page
  vm.runInNewContext(read('miniprogram/src/pages/index/index.js'),{
    Page:o=>{page=o},getApp:()=>({globalData:{apiBase:''}}),require:()=>require('../miniprogram/src/rules'),wx:{}})
  page.setData=values=>Object.assign(page.data,values)
  page.setData({department:1,logged:true})
  page.api=api
  await page.refresh()
  assert.equal(page.data.degraded,true)
  assert.equal(page.data.schedules[0].action,'暂时无法查询')
  page.setData({logged:false})
  page.api=async()=>({items:[{...slot,available:0}],now})
  await page.refresh()
  assert.equal(page.data.degraded,false)
  assert.equal(page.data.schedules[0].action,'候补')
})
