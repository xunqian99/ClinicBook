// Optional local fixture for the web portal. Never edit or cancel an existing shift.
'use strict'
const origin = new URL(process.env.KIOSK_URL || 'http://127.0.0.1:8089/')
if(origin.hostname!=='127.0.0.1' || origin.protocol!=='http:')throw Error('仅供本机演示')
let token=''
async function call(path,body){
  const res=await fetch(origin.origin+'/api'+path,{method:body?'POST':'GET',redirect:'error',
    headers:{'Content-Type':'application/json',Authorization:token},
    body:body?JSON.stringify(body):undefined})
  const data=await res.json()
  if(!res.ok)throw Error(path+' '+data.error)
  return data
}
const examples=[
  ['心血管内科','林医生',[1,3,4,6],8],
  ['心血管内科','沈医生',[1,2,5],14],
  ['眼科','周医生',[1,2,4],8],
  ['儿科','陈医生',[1,3,6],9],
  ['呼吸内科','吴医生',[1,4],8],
  ['消化内科','张医生',[1,2,5],14],
  ['骨科','李医生',[1,3,4],8],
  ['神经内科','王医生',[1,2,6],14]
]
async function seed(){
  let catalog=await call('/catalog')
  if(!catalog.demo)throw Error('需开启本机模拟登录')
  const phone='18800000000'
  const {code}=await call('/auth/code',{phone})
  token=(await call('/auth/login',{phone,code})).token
  const shifts=(await call('/admin/shifts')).items
  if(shifts.length>=200)throw Error('演示排班过多，无法安全核对重复班次')
  let added=0
  for(const [department,name,days,hour] of examples){
    const findDept=()=>catalog.departments.find(d=>d.name===department)
    if(!findDept())catalog=await call('/admin/departments',{name:department})
    const dept=findDept().id
    const findDoctor=()=>catalog.doctors.find(d=>d.name===name && d.department===dept)
    if(!findDoctor())catalog=await call('/admin/doctors',{name,department:dept})
    const doctorId=findDoctor().id
    for(const offset of days){
      const date=new Date(catalog.now+28800000+offset*86400000).toISOString().slice(0,10)
      const half=hour<12?'AM':'PM'
      if(shifts.some(s=>s.doctor_id===doctorId && s.day_key===date && s.half_day===half))continue
      const start=Date.parse(date+'T'+String(hour).padStart(2,'0')+(hour===8?':30':':00')+':00+08:00')
      const periods=[4,3,5,2,6].map((capacity,i)=>{
        const starts=start+i*1800000
        return {starts,ends:starts+1800000,opens:i===4?start-12*3600000:catalog.now-60000,
          closes:starts-1800000,cancels:starts,capacity}
      })
      const {id}=await call('/admin/shifts',{doctorId,periods})
      await call('/admin/shifts/'+id+'/publish',{})
      added++
    }
  }
  console.log('新增演示班次',added)
}
seed().finally(async()=>{if(token)await call('/auth/logout',{})}).catch(e=>{console.error(e.message);process.exitCode=1})
