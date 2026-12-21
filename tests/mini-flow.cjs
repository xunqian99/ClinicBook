// Node bridge for the mini program page. Runs real HTTP calls with fictional demo accounts.
// Use a dedicated, local database. Does not log in to WeChat or send any external message.
const fs = require('node:fs')
const vm = require('node:vm')
const assert = require('node:assert/strict')
const rules = require('../miniprogram/src/rules')
const base = new URL('/api',process.env.KIOSK_URL || 'http://127.0.0.1:18091/').href
assert.equal(new URL(base).hostname,'127.0.0.1')
const tick = () => new Promise(r=>setTimeout(r,20))
const at = (index=0,id='')=>({currentTarget:{dataset:{index,id}}})

async function actor(n) {
  const storage=new Map()
  let page
  const wx={
    getStorageSync:key=>storage.get(key),
    setStorageSync:(key,v)=>storage.set(key,v),
    removeStorageSync:key=>storage.delete(key),
    showModal:opts=>opts.success({confirm:true}),
    showToast(){},
    async request(opts){
      try{
        const res=await fetch(opts.url,{method:opts.method,headers:{...opts.header,'Content-Type':'application/json'},
          body:opts.method==='GET'?undefined:JSON.stringify(opts.data),redirect:'error'})
        opts.success({statusCode:res.status,data:await res.json()})
      }catch(err){opts.fail(err)}
    }
  }
  vm.runInNewContext(fs.readFileSync(__dirname+'/../miniprogram/src/pages/index/index.js','utf8'),{
    getApp:()=>({globalData:{apiBase:base}}),require:()=>rules,wx,Page:p=>{page=p}})
  page.setData=patch=>Object.assign(page.data,patch)
  page.perform=async (op,...args)=>{
    page[op](...args)
    for(let k=0;k<500 && page.data.loading;k++)await tick()
    assert.equal(page.data.loading,false,op+' timed out')
    assert.equal(page.data.error,'',op+' '+page.data.error)
  }
  await page.perform('onLoad')
  assert.equal(page.data.demo,true)
  page.data.phone='1880000000'+n
  await page.perform('demoLogin')
  assert.equal(page.data.logged,true)
  return page
}

async function main(){
  const admin=await actor(0)
  const starts=Date.parse(admin.data.date+'T09:00:00+08:00')
  const periods=[1,3,6].map((capacity,i)=>{
    const t=starts+i*1800000
    return {starts:t,ends:t+1800000,opens:Date.now()-60000,closes:t-60000,cancels:t,capacity}
  })
  const shift=await admin.api('/admin/shifts',{doctorId:1,periods})
  await admin.api('/admin/shifts/'+shift.id+'/publish',{})
  try{
    const a=await actor(1)
    const idx=a.data.schedules.findIndex(r=>r.shiftId===shift.id)
    assert.ok(idx>=0)
    await a.perform('book',at(idx))
    assert.equal(a.data.appointments[0].state,'BOOKED')
    const b=await actor(2),c=await actor(3)
    await b.perform('book',at(idx))
    await c.perform('book',at(idx))
    assert.equal(c.data.queues[0].ahead,1)
    await a.perform('cancel',at(0,a.data.appointments[0].id))
    await b.refresh()
    assert.equal(b.data.queues[0].can,true)
    const {remaining,countdown}=b.data.queues[0]
    assert.ok(remaining>3500 && remaining<=3600)
    assert.match(countdown,/^(01:00:00|00:5[89]:[0-5]\d)$/)
    await b.perform('decline',at(0,b.data.queues[0].holdId))
    await c.refresh()
    assert.equal(c.data.queues[0].can,true)
    await c.perform('confirmHold',at(0,c.data.queues[0].holdId))
    assert.equal(c.data.appointments[0].state,'BOOKED')
    assert.equal(c.data.queues[0].state,'BOOKED')
    await c.perform('logout')
    assert.equal(c.data.appointments.length,0)
    console.log('PASS: mini program demo HTTP flow including FIFO, decline, confirm and logout')
  }finally{
    await admin.api('/admin/shifts/'+shift.id+'/stop',{reason:'演示结束'})
  }
}
main().catch(e=>{console.error(e);process.exitCode=1})
