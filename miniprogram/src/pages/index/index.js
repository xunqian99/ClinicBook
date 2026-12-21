const rules=require('../../rules')
const base=getApp().globalData.apiBase
const labels={WAITING:'等待中',HELD:'待确认',BOOKED:'已预约',WITHDRAWN:'已退出',DECLINED:'已放弃',EXPIRED:'已超时',
  CLOSED:'已截止',STOP:'已停诊',STOPPED:'已停诊',CANCELLED:'已退号',CONFIRMED:'确认成功'}
const reasons={LOGIN_REQUIRED:'登录已过期',HOLD_INVALID:'本轮留号已失效',FORBIDDEN:'请检查办理权限',
  DUPLICATE:'本班次已有挂号或候补记录',SLOTS_AVAILABLE:'有可约号源，请刷新后预约',FULL:'号源已满，请刷新后候补',
  ALLOCATING:'号源分配中，请稍后刷新', CANCEL_WINDOW_CLOSED:'已过退号时间',NOT_OPEN:'不在放号时段内',WECHAT_NOT_CONFIGURED:'当前环境未配置微信登录',
  WECHAT_LOGIN_FAILED:'微信登录未成功',REQUEST_CONFLICT:'请核对本次申请'}
const iso=t=>new Date(Number(t)+8*3600000).toISOString()
const day=t=>iso(t).slice(0,10)
const hm=t=>iso(t).slice(11,16)
const info=s=>wx.showToast({title:s,icon:'none',duration:2500})
const ask=(title,content)=>new Promise(resolve=>wx.showModal({title,content,success:r=>resolve(r.confirm),fail:()=>resolve(false)}))
const slot=r=>({...r,when:day(r.starts)+' '+hm(r.starts)+'–'+hm(r.ends),cancelAt:r.cancels?iso(r.cancels).slice(5,16).replace('T',' '):'',status:labels[r.state||r.kind]||'已结束'})
Page({
  data:{tab:'排班',tabs:['排班','预约','候补','消息','就诊人'],patients:[],patient:0,patientLabel:'',
    degraded:false,schedules:[],departments:[],department:0,departmentLabel:'请选择科室',date:'',today:'',appointments:[],
    queues:[],notices:[],logged:false,account:0,loading:false,template:'',demo:false,bindId:'',bindCode:'',delegates:[],
    pending:'',now:0,invite:'',phone:'',error:''},
  onLoad(){
    this.offset=0
    this.session=wx.getStorageSync('clinicSession')||{}
    this.setData({date:day(Date.now()+86400000),today:day(Date.now()),logged:!!this.session.token,account:this.session.account||0})
    this.task(async()=>{
      const c=await this.api('/catalog')
      this.offset=c.now-Date.now()
      const d=c.departments[0]
      this.setData({departments:c.departments,department:d?d.id:0,departmentLabel:d?d.name:'暂无科室',template:c.template,demo:c.demo})
      await this.refresh()
    })
  },
  onShow(){
    clearInterval(this.timer)
    this.timer=setInterval(()=>{
      const now=this.clock()
      this.setData({now,queues:this.data.queues.map(r=>this.queue(r,now)),schedules:this.data.schedules.map(r=>this.period(r,now))})
      if(this.data.logged && this.data.tab!=='排班' && !this.data.loading && Date.now()-this.lastSync>=5000)this.reload()
    },1000)
  },
  onHide(){clearInterval(this.timer)},
  onUnload(){clearInterval(this.timer)},
  clock(){return Date.now()+(this.offset||0)},
  async task(fn){
    if(this.data.loading)return
    this.setData({loading:true,error:''})
    try{await fn()}catch(e){const msg=reasons[e.message]||'服务暂时不可用，请刷新重试';this.setData({error:msg});info(msg)}
    finally{this.setData({loading:false})}
  },
  api(path,body){
    return new Promise((resolve,reject)=>wx.request({
      url:base+path,method:body?'POST':'GET',data:body||{},header:{Authorization:this.session.token||''},
      success:r=>{
        if(r.statusCode===401)this.reset()
        if(r.statusCode!==200)return reject(Object.assign(new Error(r.data.error||'REQUEST_FAILED'),{status:r.statusCode}))
        resolve(r.data)
      },fail:()=>reject(new Error('NETWORK'))
    }))
  },
  reset(){
    this.session={}
    wx.removeStorageSync('clinicSession')
    this.setData({logged:false,account:0,patient:0,patientLabel:'',patients:[],appointments:[],queues:[],notices:[],
      delegates:[],pending:'',bindCode:'',bindId:'',phone:'',tab:'排班',invite:''})
  },
  logout(){this.task(async()=>{try{await this.api('/auth/logout',{})}finally{this.reset()}})},
  login(){this.task(async()=>{
    const auth=await new Promise((resolve,reject)=>wx.login({success:resolve,fail:reject}))
    await this.signed(await this.api('/auth/wechat',{code:auth.code}))
  })},
  demoLogin(){this.task(async()=>{
    const phone=this.data.phone
    const {code}=await this.api('/auth/code',{phone})
    await this.signed(await this.api('/auth/login',{phone,code}))
  })},
  async signed(session){
    this.session=session
    wx.setStorageSync('clinicSession',session)
    this.setData({logged:true,account:session.account})
    await this.refresh()
    if(!this.data.patient)this.setData({tab:'就诊人'})
  },
  queue(r,t){
    const can=rules.canConfirm(r,t)
    const remaining=can?Math.ceil((r.expires-t)/1000):0
    return {...slot(r),can,remaining,countdown:rules.countdown(remaining),
      until:r.expires?iso(r.expires).slice(5,19).replace('T',' '):'',
      status:r.state==='HELD'&&!can?'已到期':labels[r.state]}
  },
  period(r,t){return {...slot(r),action:rules.action(r,t),openAt:iso(r.opens).slice(5,16).replace('T',' '),closeAt:iso(r.closes).slice(5,16).replace('T',' ')}},
  async refresh(){
    this.lastSync=Date.now()
    if(this.data.department){
      try{
        const res=await this.api('/schedule?department='+this.data.department+'&date='+this.data.date)
        this.offset=res.now-Date.now()
        this.setData({degraded:res.degraded===true,schedules:res.items.map(r=>this.period(r,this.clock()))})
      }catch(e){this.setData({schedules:[],degraded:false});if(this.data.tab==='排班')throw e}
    }
    if(!this.data.logged || (this.data.tab==='排班' && this.data.degraded))return
    const people=(await this.api('/patients')).items
    const p=people.find(x=>x.id===this.data.patient)||people[0]
    if(!p || p.id!==this.data.patient)this.setData({invite:'',pending:''})
    this.setData({patients:people,patient:p?p.id:0,patientLabel:p?p.label:'',isOwner:!!p&&p.owner===this.data.account,
      delegates:[],appointments:[],queues:[],notices:[]})
    if(!p)return
    const r=await this.api('/records?patient='+p.id)
    this.offset=r.now-Date.now()
    this.setData({appointments:r.appointments.map(slot),queues:r.queues.map(q=>this.queue(q,r.now)),
      notices:r.notices.map(n=>n.holdState?this.queue({...n,state:n.holdState},r.now):slot(n))})
    if(this.data.isOwner)this.setData({delegates:(await this.api('/patients/'+p.id+'/delegates')).items.filter(id=>id!==this.data.account)})
    const pending=wx.getStorageSync(this.requestKey())
    if(pending){
      try{
        const status=await this.api('/bookings/requests/'+pending.request)
        if(status.state!=='PENDING'){wx.removeStorageSync(this.requestKey());this.setData({pending:''})}
        else this.setData({pending:pending.request})
      }catch(e){if(e.message!=='NOT_FOUND')throw e;this.setData({pending:pending.request})}
    }
  },
  reload(){this.task(()=>this.refresh())},
  input(e){this.setData({[e.currentTarget.dataset.field]:e.detail.value})},
  tab(e){if(!this.data.loading){this.setData({tab:e.currentTarget.dataset.tab});this.reload()}},
  changeDept(e){const d=this.data.departments[e.detail.value];this.setData({department:d.id,departmentLabel:d.name,schedules:[]});this.reload()},
  changeDate(e){this.setData({date:e.detail.value,schedules:[]});this.reload()},
  changePatient(e){
    const p=this.data.patients[e.detail.value]
    this.setData({patient:p.id,patientLabel:p.label,appointments:[],queues:[],notices:[],delegates:[],pending:'',invite:''})
    this.reload()
  },
  requestKey(){return 'clinicRequest:'+this.data.account+':'+this.data.patient},
  book(e){this.task(async()=>{
    const r=this.data.schedules[e.currentTarget.dataset.index]
    if(!this.data.patient)return info('请登录并选择就诊人')
    const what=rules.action(r,this.clock())
    if(!['预约','候补'].includes(what))return info(what)
    if(!await ask(what+'确认',this.data.patientLabel+'　'+this.data.departmentLabel+'　'+r.doctor+'\n'+r.when+'\n退号截止 '+iso(r.cancels).slice(5,16).replace('T',' ')))return
    const body={period:r.periodId,patient:this.data.patient}
    if(what==='候补'){
      await this.api('/waitlist',body)
      this.setData({tab:'候补'});info('已加入候补队列')
    }else{
      const key=this.requestKey(),prior=wx.getStorageSync(key)
      if(prior){this.setData({tab:'预约',pending:prior.request});return this.refresh()}
      body.request=Date.now()+'-'+Math.random().toString(36).slice(2)
      wx.setStorageSync(key,body)
      await this.submit(body)
    }
    await this.refresh()
  })},
  async submit(body){
    const key=this.requestKey()
    this.setData({pending:body.request})
    try{
      const res=await this.api('/bookings',body)
      if(res.state!=='PENDING'){wx.removeStorageSync(key);this.setData({pending:''})}
      this.setData({tab:'预约'})
      info(res.state==='BOOKED'?'挂号成功':res.state==='PENDING'?'结果核实中':'请查看记录')
    }catch(e){
      if(e.status===409||e.status===400){wx.removeStorageSync(key);this.setData({pending:''})}
      else if(this.data.logged)this.setData({tab:'预约'})
      throw e
    }
  },
  retry(){this.task(async()=>{
    const prior=wx.getStorageSync(this.requestKey())
    if(prior && await ask('核实原申请','将使用同一个请求号重新提交原预约。'))await this.submit(prior)
    await this.refresh()
  })},
  operate(e,action,path,tab){
    this.task(async()=>{
      if(!await ask(action,'就诊人 '+this.data.patientLabel+'，请核对后确认。'))return
      await this.api(path.replace('{id}',e.currentTarget.dataset.id),{})
      this.setData({tab});await this.refresh()
    })
  },
  exitQueue(e){this.operate(e,'退出候补','/waitlist/{id}/exit','候补')},
  decline(e){this.operate(e,'放弃留号','/holds/{id}/decline','候补')},
  confirmHold(e){this.operate(e,'确认留号','/holds/{id}/confirm','预约')},
  cancel(e){this.operate(e,'退号','/bookings/{id}/cancel','预约')},
  grant(e){
    const q=e.currentTarget.dataset.id
    this.task(async()=>{
      const ok=await rules.subscribe(wx.requestSubscribeMessage,this.data.template,()=>this.api('/waitlist/'+q+'/subscribe',{}))
      info(ok?'已订阅':'仍可在站内查看提醒')
    })
  },
  invite(){this.task(async()=>{this.setData({invite:(await this.api('/patients/'+this.data.patient+'/invite',{})).code})})},
  bind(){this.task(async()=>{await this.api('/patients/'+Number(this.data.bindId)+'/bind',{code:this.data.bindCode});this.setData({bindCode:'',bindId:''});await this.refresh()})},
  revoke(e){this.task(async()=>{if(await ask('撤销代办授权','已预约及排队记录将保留。')){await this.api('/patients/'+this.data.patient+'/revoke',{accountId:e.currentTarget.dataset.id});await this.refresh()}})}
})
