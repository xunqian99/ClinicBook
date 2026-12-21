'use strict'
const iso = t => new Date(Number(t) + 28800000).toISOString()
const day = t => iso(t).slice(0, 10)
const inputTime = t => iso(t).slice(0, 16)
const time = t => iso(t).slice(11, 16)
const millis = value => Date.parse(value + '+08:00')
const stamp = (t, seconds=false) => iso(t).slice(0, seconds ? 19 : 16).replace('T', ' ')
const initial = () => ({from:'09:00', to:'09:30', capacity:10, opens:'', closes:'', cancels:''})
const messages = {
  INVALID_PHONE:'请输入有效的演示手机号', NOT_FOUND:'未找到该记录，请核对后刷新', LOGIN_REQUIRED:'登录已过期，请重新登录',
  FORBIDDEN:'无操作权限或验证码失效', INVALID_PERIOD:'请检查时段、放号及截止时间，确保所有时段在同一半天且互不重叠',
  DOCTOR_CONFLICT:'医生在该半天已有排班', NOT_DRAFT:'只有草稿可编辑', ALREADY_CLOSED:'已过挂号截止时间',
  CONFLICT:'数据已变化或已存在，请刷新核对', SLOTS_AVAILABLE:'当前仍有可约号源，请刷新后预约',
  ALLOCATING:'号源分配中，请稍后刷新', NOT_OPEN:'当前时段未开放', FULL:'当前时段已满，请刷新后候补',
  DUPLICATE:'同一就诊人在该班次已有预约或候补，请先核对记录', HOLD_INVALID:'本轮留号已失效，请刷新',
  CANCEL_WINDOW_CLOSED:'已过退号截止时间', NOT_WAITING:'候补状态已变化，请刷新'
}
const labels = {BOOKED:'已预约', CANCELLED:'已退号', STOPPED:'已停诊', STOP:'已停诊', DRAFT:'草稿', PUBLISHED:'已发布',
  WAITING:'等待中', WITHDRAWN:'已退出', DECLINED:'已放弃', HELD:'待确认', EXPIRED:'已超时', CLOSED:'已截止', CONFIRMED:'确认成功'}
const cleared = () => ({session:{}, patient:0, patients:[], delegates:[], appointments:[], queues:[], notices:[],
  shifts:[], pending:null, page:0, phone:'', otp:'', bindId:'', bindCode:'', code:'', error:'', loginError:'',
  departmentName:'', doctorName:'', doctorDept:null, editing:0, windows:[initial()], doctor:null})
new Vue({
  el:'#app',
  data: { ...cleared(), labels, busy:false, demo:false, now:Date.now(), offset:0, date:day(Date.now()+86400000),
    planDate:day(Date.now()+86400000), last:Date.now(), schedule:[], department:0, departments:[], doctors:[] },
  computed:{
    tabs(){
      const names = ['预约挂号','我的预约','候补记录','站内通知','就诊人管理']
      if(this.session.admin) names.push('排班管理')
      const short=['挂号','我的号','候补','通知','就诊人','排班']
      return names.map((name,i)=>({name,short:short[i]}))
    },
    today(){return day(this.now)},
    days(){
      return Array.from({length:7},(_,i)=>{
        const t=this.now+i*86400000
        return {day:day(t), name:['今天','明天'][i] || '周'+'日一二三四五六'[new Date(t+28800000).getUTCDay()], label:day(t).slice(5).replace('-','/')}
      })
    },
    deptName(){return this.dept(this.department)},
    person(){return this.patients.find(p=>p.id===this.patient)},
    records(){return [[],this.appointments,this.queues,this.notices][this.page]||[]},
    activeHolds(){return this.queues.filter(q=>q.state==='HELD' && this.now<q.expires).length}
  },
  created(){
    this.run(async()=>{await this.catalog();await this.load()})
    setInterval(()=>{
      this.now=Date.now()+this.offset
      if(this.session.token && Date.now()-this.last>=120000) this.logout()
      if(this.session.token && !this.busy && [1,2,3].includes(this.page) && Date.now()-this.sync>5000) this.refresh()
    },1000)
    window.addEventListener('pagehide',()=>this.logout())
    window.addEventListener('pageshow',event=>{if(event.persisted)this.logout()})
  },
  methods:{
    stamp, time,
    recordLabel(r){
      const state=r.state||r.holdState||r.kind
      return state==='HELD' && this.now>=r.expires?'已到期':labels[state]
    },
    touch(){this.last=Date.now()},
    dept(id){return (this.departments.find(x=>x.id===id)||{}).name||'门诊排班'},
    async run(task){
      if(this.busy)return
      this.busy=true
      this.error=this.loginError=''
      try{await task()}catch(e){
        if(e.cancelled)return
        const reason=e.response && e.response.data.error
        if(e.response && e.response.status===401)this.logout()
        const msg=messages[reason]||'服务暂时不可用，请稍后刷新核对'
        if(this.$refs.login.open)this.loginError=msg
        else this.error=msg
      }finally{this.busy=false}
    },
    async api(path,body){
      const token=this.session.token
      const res=await axios({url:'/api'+path,method:body?'POST':'GET',data:body,timeout:12000,headers:{Authorization:token||''}})
      if(token!==this.session.token)throw {cancelled:true}
      return res.data
    },
    openLogin(){this.$refs.login.showModal()},
    sendCode(){this.run(async()=>{this.otp=(await this.api('/auth/code',{phone:this.phone})).code})},
    signIn(){this.run(async()=>{
      const session=await this.api('/auth/login',{phone:this.phone,code:this.otp})
      if(!this.$refs.login.open)return
      this.session=session
      this.$refs.login.close()
      this.touch()
      await this.load()
    })},
    logout(){
      const token=this.session.token
      Object.assign(this,cleared())
      if(this.$refs.login)this.$refs.login.close()
      if(this.$message)this.$message.closeAll()
      if(token)fetch('/api/auth/logout',{method:'POST',headers:{Authorization:token},keepalive:true}).catch(()=>{})
    },
    async catalog(){
      const c=await this.api('/catalog')
      this.offset=c.now-Date.now()
      this.now=c.now
      this.demo=c.demo
      this.departments=c.departments
      this.doctors=c.doctors
      if(!this.department && c.departments.length)this.department=c.departments[0].id
      if(!this.doctor && c.doctors.length)this.doctor=c.doctors[0].id
      this.doctorDept=this.department
    },
    async load(){
      this.sync=Date.now()
      if(!this.departments.length)await this.catalog()
      if(this.page===0 && this.department){
        this.schedule=[]
        if(this.date)this.schedule=(await this.api('/schedule?department='+this.department+'&date='+this.date)).items
      }
      if(!this.session.token)return
      if(this.page===5){this.shifts=(await this.api('/admin/shifts')).items;return}
      this.patients=(await this.api('/patients')).items
      if(!this.person){
        this.patient=(this.patients[0]||{}).id||0
        this.clearRecords()
      }
      if(!this.patient)return
      const r=await this.api('/records?patient='+this.patient)
      this.offset=r.now-Date.now()
      this.now=r.now
      this.appointments=r.appointments
      this.queues=r.queues
      this.notices=r.notices
      if(this.page===4 && this.person.owner===this.session.account){
        this.delegates=(await this.api('/patients/'+this.patient+'/delegates')).items.filter(a=>a!==this.session.account)
      }
      if(this.pending){
        try{
          const status=await this.api('/bookings/requests/'+this.pending.request)
          if(status.state!=='PENDING')this.pending=null
        }catch(e){if(!e.response||e.response.status!==404)throw e}
      }
    },
    refresh(){this.run(()=>this.load())},
    clearRecords(){
      this.delegates=[];this.queues=[];this.appointments=[];this.notices=[]
      this.pending=null;this.code=this.bindCode=this.bindId=''
    },
    switchPatient(){this.clearRecords();this.refresh()},
    go(i){
      if(this.busy)return
      if(i && !this.session.token)return this.openLogin()
      this.page=i
      this.refresh()
    },
    selectDept(id){this.department=id;this.refresh()},
    selectDate(date){this.date=date;this.refresh()},
    action(s){
      if(s.state==='STOPPED')return '已停诊'
      if(this.now<s.opens)return '未放号'
      if(this.now>=s.closes)return '已截止'
      if(!Number.isInteger(s.available)||s.available<0)return '暂时无法查询'
      return s.available>0?'预约':'候补'
    },
    book(s){
      if(!this.session.token)return this.openLogin()
      if(!this.patient)return this.go(4)
      const op=this.action(s)
      if(!['预约','候补'].includes(op))return
      if(!confirm([op+'确认　'+this.person.label,this.deptName+'　'+s.doctor,stamp(s.starts)+' – '+time(s.ends),'退号截止 '+stamp(s.cancels),
        op==='候补'?'登记后按顺序等待，留号需在截止前确认。':''].join('\n')))return
      const body={patient:this.patient,period:s.periodId}
      if(op==='候补')return this.run(async()=>{await this.api('/waitlist',body);this.page=2;await this.load()})
      if(this.pending){this.page=1;return this.refresh()}
      this.pending={...body,request:Date.now()+'-'+Math.random().toString(36).slice(2)}
      this.retry()
    },
    retry(){this.run(async()=>{
      try{
        const r=await this.api('/bookings',this.pending)
        if(r.state!=='PENDING')this.pending=null
        this.page=1
        await this.load()
      }catch(e){
        if(e.response && e.response.status<500)this.pending=null
        throw e
      }
    })},
    operate(title,path,tab){
      if(confirm('为 '+this.person.label+' 办理'+title+'？'))this.run(async()=>{await this.api(path,{});this.page=tab;await this.load()})
    },
    invite(){this.run(async()=>{this.code=(await this.api('/patients/'+this.patient+'/invite',{})).code})},
    bind(){this.run(async()=>{
      await this.api('/patients/'+this.bindId+'/bind',{code:this.bindCode})
      this.patient=this.bindId
      this.clearRecords();await this.load()
    })},
    revoke(accountId){
      if(confirm('撤销代办授权？现有的预约和队位将保留。'))this.run(async()=>{
        await this.api('/patients/'+this.patient+'/revoke',{accountId});await this.load()
      })
    },
    add(kind){this.run(async()=>{
      const name=kind==='doctors'?this.doctorName:this.departmentName
      await this.api('/admin/'+kind,{name,department:this.doctorDept})
      await this.catalog()
      this.doctorName=this.departmentName=''
      this.$message.success('添加成功')
    })},
    append(){
      const from=this.windows[this.windows.length-1].to
      this.windows.push({...initial(),from,to:time(millis(this.planDate+'T'+from)+1800000)})
    },
    newDraft(){this.editing=0;this.windows=[initial()]},
    save(){this.run(async()=>{
      const periods=this.windows.map(w=>{
        const starts=millis(this.planDate+'T'+w.from)
        return {starts,ends:millis(this.planDate+'T'+w.to),capacity:w.capacity,
          opens:w.opens?millis(w.opens):this.now,closes:w.closes?millis(w.closes):starts,cancels:w.cancels?millis(w.cancels):starts}
      })
      await this.api('/admin/shifts'+(this.editing?'/'+this.editing+'/edit':''),{doctorId:this.doctor,periods})
      this.newDraft();await this.load()
    })},
    inspect(s,edit){this.run(async()=>{
      const {periods}=await this.api('/admin/shifts/'+s.id)
      this.$set(s,'periods',periods)
      if(edit){
        this.editing=s.id;this.doctor=s.doctor_id;this.planDate=s.day_key
        this.windows=periods.map(w=>({from:time(w.starts),to:time(w.ends),capacity:w.capacity,
          opens:inputTime(w.opens),closes:inputTime(w.closes),cancels:inputTime(w.cancels)}))
        window.scrollTo(0,0)
      }
    })},
    publish(s){this.run(async()=>{await this.api('/admin/shifts/'+s.id+'/publish',{});await this.load()})},
    stop(s){this.run(async()=>{
      const path='/admin/shifts/'+s.id
      const r=await this.api(path+'/impact')
      const reason=prompt(s.day_key+' '+s.doctor+'\n停诊将取消 '+r.visits+' 笔预约、结束 '+r.held+' 笔留号和 '+r.waiting+' 笔候补。请填写通知原因。')
      if(reason && reason.trim() && confirm('确认停诊并逐人发送通知？')){
        await this.api(path+'/stop',{reason:reason.trim()})
        await this.load()
      }
    })}
  }
})
