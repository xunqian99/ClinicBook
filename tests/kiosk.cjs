// Browser contract for a running local demo. Run only against a disposable database.
const assert = require('node:assert/strict')
const { chromium } = require('playwright')
const url = process.env.KIOSK_URL || 'http://127.0.0.1:18091/'
assert.equal(new URL(url).hostname,'127.0.0.1')
async function main(){
  const browser=await chromium.launch({channel:'chrome',headless:true})
  const errors=[]
  async function widths(p){
    for(const width of [1440,1024,768,390,320]){
      await p.setViewportSize({width,height:900})
      assert.equal(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1),true,'overflow at '+width)
    }
    await p.setViewportSize({width:1280,height:800})
  }
  async function page(n){
    const p=await browser.newPage()
    p.on('pageerror',e=>errors.push(e.message))
    await p.goto(url)
    await p.getByRole('button',{name:'登录',exact:true}).click()
    await p.getByLabel('手机号').fill('1880000000'+n)
    await p.getByRole('button',{name:'获取验证码'}).click()
    await p.getByRole('button',{name:'确认登录'}).click()
    await p.getByText('退出登录').waitFor({timeout:5000})
    return p
  }
  try {
    const admin=await page(0)
    await admin.getByRole('button',{name:'排班管理'}).click()
    await widths(admin)
    await admin.getByLabel('号源数量').fill('1')
    await admin.getByRole('button',{name:'保存草稿'}).click()
    await admin.getByRole('button',{name:'发布排班'}).first().click()
    await admin.getByText('已发布',{exact:true}).first().waitFor()
    const a=await page(1)
    a.on('dialog',d=>d.accept())
    await widths(a)
    await a.getByRole('navigation').getByRole('button',{name:'预约挂号'}).and(a.locator('[aria-current="page"]')).waitFor()
    await a.getByRole('button',{name:'心血管内科',pressed:true}).waitFor()
    await a.getByRole('button',{name:/明天/,pressed:true}).waitFor()
    await a.getByRole('button',{name:'预约',exact:true}).first().click()
    await a.getByText('已预约',{exact:true}).first().waitFor()
    const b=await page(2)
    b.on('dialog',d=>d.accept())
    await b.getByRole('button',{name:'候补',exact:true}).first().click()
    await b.getByText('等待中',{exact:true}).first().waitFor()
    await a.getByRole('button',{name:'退号',exact:true}).first().click()
    await b.getByRole('button',{name:'刷新',exact:true}).click()
    await b.getByRole('button',{name:'确认留号'}).first().click()
    await b.getByText('已预约',{exact:true}).first().waitFor()
    await widths(b)
    admin.on('dialog',d=>d.type()==='prompt'?d.accept('复诊门诊调整'):d.accept())
    await admin.getByRole('button',{name:'停诊',exact:true}).first().click()
    await admin.getByText('已停诊',{exact:true}).first().waitFor()
    await b.getByRole('button',{name:'刷新',exact:true}).click()
    await b.getByText(/复诊门诊调整/).first().waitFor()
    await b.getByRole('button',{name:'退出登录'}).click()
    await b.getByRole('button',{name:'登录',exact:true}).waitFor()
    assert.equal(await b.getByText('示例乙',{exact:false}).count(),0)
    assert.deepEqual(errors,[])
    console.log('PASS: draft, publish, book, queue, cancel, confirm, shutdown, widths, selection states and logout')
  }finally{await browser.close()}
}
main().catch(e=>{console.error(e);process.exitCode=1})
