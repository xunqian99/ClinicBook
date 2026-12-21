function action(item,now){
  if(item.state==='STOPPED')return '已停诊'
  if(now<item.opens)return '未放号'
  if(now>=item.closes)return '已截止'
  if(!Number.isInteger(item.available)||item.available<0)return '暂时无法查询'
  return item.available>0?'预约':'候补'
}
function canConfirm(item,now){return item.state==='HELD' && now<item.expires}
function countdown(seconds){
  return [Math.floor(seconds/3600),Math.floor(seconds/60)%60,seconds%60]
    .map(n=>String(n).padStart(2,'0')).join(':')
}
function subscribe(request,template,onGrant){
  if(!template || !request)return Promise.resolve(false)
  return new Promise((resolve,reject)=>request({
    tmplIds:[template],
    success(result){
      if(!['accept','acceptWithAlert','acceptWithAudio'].includes(result[template]))return resolve(false)
      Promise.resolve(onGrant()).then(()=>resolve(true),reject)
    },
    fail(){resolve(false)}
  }))
}
module.exports={action,canConfirm,countdown,subscribe}
