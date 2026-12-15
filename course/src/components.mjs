import {writeFileSync,readFileSync} from 'node:fs'
import {createHash,createHmac} from 'node:crypto'
const css = readFileSync(new URL('./widgets.css',import.meta.url),'utf8')
function common(){
 window.$=s=>document.querySelector(s)
 window.choose=(buttons,start,draw)=>{
  const all=[...document.querySelectorAll(buttons)]
  function select(i){all.forEach((b,j)=>b.setAttribute('aria-pressed',String(i===j)));draw(i)}
  all.forEach((b,i)=>b.addEventListener('click',()=>select(i)))
  select(start)
 }
 new ResizeObserver(()=>{try {parent.postMessage({type:'fd-height',height:document.body.offsetHeight},'*')}catch{}}).observe(document.body)
}
function widget(id,title,tabs,html,script,data=null){
 const nav=tabs.length?'<nav aria-label="切换情形">'+tabs.map(x=>'<button>'+x+'</button>').join('')+'</nav>':''
 writeFileSync(new URL('../widgets/'+id+'.html',import.meta.url),'<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>'+title+'</title><style>'+css+'</style></head><body><main><header><h1>'+title+'</h1>'+nav+'</header>'+html+'</main><script>('+common.toString()+')();('+script.toString()+')('+JSON.stringify(data)+');</script></body></html>')
}
const names=['阿宁','小鹿','阿杰','老周','小夏','小林']
const ref=names.map((_,i)=>createHmac('sha256','FairDrop-classroom-reference-key').update('162:'+(i+1)).digest('hex').slice(0,16))
const draws=[2,3,1].map(n=>{
 const seed=createHash('sha256').update('FairDrop-demo-'+n).digest('hex')
 const ranks=ref.map((r,i)=>({i,ref:r,score:createHmac('sha256',Buffer.from(seed,'hex')).update('162:'+r).digest('hex')})).sort((a,b)=>a.score.localeCompare(b.score)||a.ref.localeCompare(b.ref))
 return {seed,ranks}
})
widget('01-queue','报名顺序和购买资格',['先到先得','登记抽签'],
 '<div class="slab" id="arrive"></div><svg class="slope" viewBox="0 0 600 75" preserveAspectRatio="none" aria-hidden="true"></svg><div class="slab" id="ranking"></div><p aria-live="polite" class="foot"></p>',
 function({names,order}){
  const tile=(n,note,type)=>'<div class="tile '+(n===5?'lin ':'')+type+'"><strong>'+names[n]+'</strong><small>'+note+'</small></div>'
  $('#arrive').innerHTML=names.map((_,i)=>tile(i,'第 '+(i+1)+' 个到','')).join('')
  choose('nav button',1,i=>{
   const seq=i?order:names.map((_,j)=>j)
   $('.slope').innerHTML=seq.map((n,j)=>{
    const start=n*100+50,end=j*100+50
    return '<path fill="none" d="M'+start+' 0 C'+start+' 35 '+end+' 40 '+end+' 75" stroke="'+(n===5?'var(--accent)':j<2?'var(--ok)':'var(--line)')+'" stroke-width="'+(n===5?3.5:1.8)+'"/>'
   }).reverse().join('')
   $('#ranking').innerHTML=seq.map((n,j)=>tile(n,j<2?(i?'中签':'抢到'):(i?'候补 '+(j-1):'未抢到'),j<2?'win':'')).join('')
   $('.foot').innerHTML=i?'第六个报名的小林抽到了<b class="hot">第二名</b>。如果前两名有人没付款，排在第三名的老周可以递补。':'按报名顺序卖给阿宁和小鹿以后，等<b class="hot">小林</b>打开页面就已经没货了。'
  })
 },{names,order:draws[2].ranks.map(r=>r.i)})
widget('02-confirm','消息队列的两次确认',['① 收到消息','② 写好名单'],
 '<div class="stations"><div class="station"><b>登记接口</b></div><div class="arrow">收到了<i></i></div><div class="station"><b>消息队列</b></div><div class="arrow">写好了<i></i></div><div class="station"><b>消费者</b></div></div><p class="band" aria-live="polite"></p><p class="foot">消息交给消费者以后，队列还会保留一份，直到消费者确认已经处理完。</p>',
 function(){
 choose('nav button',0,i=>{
  document.querySelectorAll('.arrow').forEach((a,j)=>a.classList.toggle('active',i===j))
  $('.band').innerHTML=i?'<b>消费者 → 消息队列</b>　这批登记已经写进数据库，队列可以把对应的消息删掉了。':'<b>消息队列 → 登记接口</b>　队列确认收下小林的登记，正常情况下接口就可以回复登记成功了。'
 })
})
widget('02-status','小林在不同时间查到的登记状态',['刚点下去','队列已收','写入完成'],
 '<div class="data" aria-live="polite"></div><p class="band"></p><p class="foot">图里用的是一次正常的登记，页面显示的状态取决于小林打开我的登记时，后台已经处理到了哪一步。</p>',
 function(){
  choose('nav button',1,i=>{
   const a=[['还没有','查不到','还没有登记'],['有了','查不到','处理中'],['有了','查到了','已登记']][i]
   $('.data').innerHTML=['Redis 标记','MySQL 记录','我的登记'].map((s,j)=>'<section><small>'+s+'</small><strong>'+a[j]+'</strong></section>').join('')
   $('.band').textContent=['请求还在路上，后端还没来得及给小林做标记。','小林提交时已经收到了成功答复，这时查数据库还没有记录，Redis 里倒是有他的登记标记。','数据库里找到了小林的登记，页面可以把第一次受理的时间和鞋码一起显示出来了。'][i]
  })
})

widget('13-seed','三次试抽的中签人和排名',[],
 '<p class="spread"><small>每次都取分数最小的两个人</small><small>示例发售 162</small></p><div class="choices"></div><div class="row"><b id="picked"></b><small>分数只显示前六位</small></div><div class="slab" style="margin:9px 0 15px"></div><div class="row actions"><button class="action">用这个种子复算</button><span class="feedback" aria-live="polite"></span></div><p class="foot">如果店家只公开第三次，小鹿能复算出相同的排名，却看不到前两次试抽。</p>',
 function({names,draws}){
 const who=x=>x.ranks.slice(0,2).map(r=>names[r.i]).join('、')
 const status=$('.feedback')
 let selection=2,revision=0
 $('.choices').innerHTML=draws.map((x,i)=>'<button>第 '+(i+1)+' 次<b>'+who(x)+'</b><span>'+(i===2?'小林中签':'小林没中')+'</span></button>').join('')
 choose('.choices button',2,i=>{
   selection=i; revision++
   const d=draws[i]
   $('#picked').textContent='第 '+(i+1)+' 次的完整排名'
   $('.slab').innerHTML=d.ranks.map(({score,i},index)=>'<div class="tile '+(index<2?'win ':'')+(i===5?'lin':'')+'"><strong>'+names[i]+'</strong><span class="finger">'+score.slice(0,6)+'</span></div>').join('')
   status.textContent='种子开头是 '+d.seed.slice(0,8)+'…'
 })
 $('.action').onclick=async()=>{
  const d=draws[selection],v=++revision
  try{
   const key=await crypto.subtle.importKey('raw',Uint8Array.from(d.seed.match(/../g),h=>parseInt(h,16)),{name:'HMAC',hash:'SHA-256'},false,['sign'])
   const scores=await Promise.all([...d.ranks].sort((a,b)=>a.i-b.i).map(async e=>{
    const bytes=await crypto.subtle.sign('HMAC',key,new TextEncoder().encode('162:'+e.ref))
    return {ref:e.ref,score:Array.from(new Uint8Array(bytes),b=>b.toString(16).padStart(2,'0')).join('')}
   }))
   scores.sort((a,b)=>a.score.localeCompare(b.score)||a.ref.localeCompare(b.ref))
   if(revision!==v)return
   const same=scores.every((s,i)=>s.ref===d.ranks[i].ref&&s.score===d.ranks[i].score)
   status.innerHTML=same?'<b class="good">6 个人的名次都对得上，中签的是'+who(d)+'。</b>':'排名对不上。'
  }catch{if(revision===v)status.textContent='浏览器没有开放本地加密功能，未能复算。'}
 }
 },{names,draws})
widget('13-clock','公示时间对抽签轮次的影响',[],
 '<div class="spread"><label for="when">名单承诺时间</label><output id="time" for="when"></output></div><input type="range" min="40" max="62" value="57" id="when"><div class="steps"><small>20:40</small><small>20:50 后需顺延</small><small>21:02</small></div><div class="data"></div><p class="foot" aria-live="polite"></p>',
 function(){
  const hm=m=>(20+Math.floor(m/60))+':'+String(m%60).padStart(2,'0')
  function draw(){
   const m=Number($('#when').value)
   const chosen=Math.max(60,m+10)
   $('#time').textContent=hm(m)
   $('#when').setAttribute('aria-valuetext',hm(m))
   $('.data').innerHTML=['原本约好','公示满 10 分钟','实际采用'].map((n,i)=>'<section><small>'+n+'</small><strong>'+hm([60,m+10,chosen][i])+'</strong></section>').join('')
   $('.foot').textContent=chosen>60?'为了留足 10 分钟公示，抽签要往后推 '+(chosen-60)+' 分钟。图里选的整分钟都刚好对应一轮随机数。':'原定的 21:00 满足公示时间，仍用原来约好的那一轮。'
  }
  $('#when').addEventListener('input',draw);draw()
})


widget('02-start','数据库配置对登记的影响',['少了表','连错库','正常'],
 '<div class="data" aria-live="polite"></div><p class="band"></p><p class="foot">三种情况下容器的健康检查都能通过，区别在于应用实际连上了哪个库，库里有没有建好登记表。</p>',
 function(){
  choose('nav button',0,i=>{
    const a=[['5 个正常','目标库','缺登记表'],['5 个正常','旧开发库','写错地方'],['5 个正常','目标库','查到小林']][i]
    const items=['容器检查','应用连到','登记结果']
    $('.data').innerHTML=items.map((item,j)=>'<section '+(i!==2&&j===2?'class="warn"':'')+'><small>'+item+'</small><strong>'+a[j]+'</strong></section>').join('')
    $('.band').textContent=[
      '应用可以正常连接 MySQL，消费者写入时却找不到登记表。',
      '假如程序在缺少地址时默认去连旧的开发库，小林的登记就可能写进旧库里那张同名的表。',
      '应用连到本次发售使用的库。消费者写完，小林的名字出现在这场发售的登记表里。'
    ][i]
  })
})

function panel(id,title,fields,cases,start=0){
 widget(id,title,cases.map(c=>c[0]),'<section aria-live="polite"><div class="receipt"></div><p class="foot"></p></section>',({fields,cases,start})=>{
  choose('nav button',start,i=>{
   const [label,rows,note,warn]=cases[i]
   $('.receipt').classList.toggle('warn',!!warn)
   $('.receipt').innerHTML=fields.map((k,j)=>'<div><span>'+k+'</span><b>'+rows[j]+'</b></div>').join('')
   $('.foot').textContent=note
  })
 },{fields,cases,start})
}
widget('03-places','42 码的两双鞋',['抽签登记','到货抢购'],'<div class="track"></div><div class="spread"></div><p class="foot"></p>',names=>{
 choose('nav button',0,i=>{
  $('.track').innerHTML=names.map((name,n)=>'<span class="'+(!i||n<2?'past':'')+'">'+name+'</span>').join('')
  $('.spread').innerHTML='<b>'+(i?'2 人占到库存':'6 人都能报名')+'</b><small>'+(i?'还剩 0 双':'中签名额 2 个')+'</small>'
  $('.foot').textContent=i?'假设系统按图里的顺序处理购买，阿宁和小鹿各买到一双，阿杰赶到时已经没货了。':'绿色表示登记已经收下。最后来的小林也能参加抽签，等到晚上九点才知道谁可以买。'
 })
},names)
panel('04-index','同一场登记两个鞋码',['已有记录','新请求','数据库的判断'],[
 ['场次和用户',['周五 · 小林 · 42 码','周五 · 小林 · 43 码','同一场已经登记过'],'用场次和用户识别重复，周五的第二次登记写不进去。到了周日，场次换了，小林还能报名。'],
 ['加上 SKU',['周五 · 小林 · 42 码','周五 · 小林 · 43 码','第二行也能写入'],'把 SKU 编号也放进唯一索引，两次登记的组合就不同了，小林能在同一场占两条。',true],
 ['只看用户',['周五 · 小林 · 42 码','周日 · 小林 · 42 码','连周日也被拒绝'],'如果只要求用户编号唯一，周五报过名的人以后就再也报不上了。',true]
])
function rangePanel(id,title,left,right,caption,min,max,value,fields,draw,step=1){
 const html='<label for="at">'+caption+'　<output for="at"></output></label><input id="at" type="range" min="'+min+'" max="'+max+'" value="'+value+'" step="'+step+'"><div class="scale"><span>'+left+'</span><span>'+right+'</span></div><div class="data">'+fields.map(s=>'<section><small>'+s+'</small><strong></strong></section>').join('')+'</div><p class="foot"></p>'
 widget(id,title,[],html,draw)
}
rangePanel('05-backlog','高峰持续十秒，随后没人再来','每秒 300 笔','每秒 1,500 笔','每秒收到',300,1500,900,['十秒内收到','十秒内写完','还在排队'],()=>{
 const update=()=>{
  const rate=+$('#at').value,total=rate*10,done=Math.min(total,6000),left=total-done
  $('output').value=rate+' 笔'
  document.querySelectorAll('strong').forEach((e,i)=>e.textContent=[total,done,left][i]+' 笔')
  $('.foot').textContent='假设数据库每秒稳定写入 600 笔。'+(left?'从第十秒起，即使没有新登记，写完积压的这些还要 '+Number((left/600).toFixed(1))+' 秒。':'这段时间数据库能跟上，到第十秒没有积压。')
 }; $('#at').oninput=update;update()
},30)
panel('06-form','南门店的保存结果',['门店名称','营业时间','接口答复'],[
 ['重名',['南门店','10:00 – 21:00','409　STORE_NAME_TAKEN'],'旧店已经停用，名字仍然保留着。管理员可以先查这家店的详情。',true],
 ['时间填反',['南门二店','21:00 – 10:00','400　营业开始时间要早于结束时间'],'两个时间都能单独读出来，放在一起却不符合当天营业的要求。表单校验在写数据库之前就发现了。',true],
 ['通过',['南门二店','10:00 – 21:00','201　新建成功'],'假设其他资料都填好了，也没有叫南门二店的旧记录。返回的门店资料里已经有了新编号。']
])
panel('07-state','草稿上的两个名额',['发布前','事务里的检查','提交之后'],[
 ['正常发布',['草稿 · 42 码 2 双','检查通过','已发布 · 预热登记时间'],'其他条件都满足。事务提交后，Redis 才会收到这场发售的开放和截止时间。'],
 ['没有鞋码',['草稿 · 没有鞋码','检查未通过，回滚','仍是草稿'],'同事打开的是旧页面。等发布拿到锁，店员已经删掉了所有鞋码，先前在事务里改过的状态也会撤销。',true],
 ['预热失败',['草稿 · 42 码 2 双','检查通过','已发布 · 等首次登记时补上'],'发布事务已经完成。第一次有人登记时，程序发现 Redis 缺少时间窗口，可以再从库里取一次。']
])
panel('08-session','小林从七点五十开始逛店',['19:50','20:10','20:25 请求我的登记'],[
 ['一直在逛',['登录成功','浏览公开页面，续期到 20:40','能认出小林'],'这里假设页面的请求带了有效令牌，续期也顺利完成。半小时是从最近一次续期算起的。'],
 ['没有访问',['登录成功','没有新请求','401　请重新登录'],'令牌在 20:20 到期。一直开着网页，期间没发过请求，服务端也就没有机会续期。',true],
 ['主动退出',['登录成功','退出时删除令牌','401　旧令牌已失效'],'即使在退出前刚刚成功续过期，这个令牌也用不了了。',true]
])
panel('09-bind','第二次提交实名资料',['第一次已绑定','第二次尝试','拦在哪一步'],[
 ['同一个账号',['账号甲 · 证件 A','账号甲 · 证件 B','账号甲已有摘要，不符合更新条件'],'两份证件算出来的摘要不同。只看摘要有没有重复，挡不住账号甲给自己换一份证件。'],
 ['同一份证件',['账号甲 · 证件 A','账号乙 · 证件 A','摘要已存在，违反唯一索引'],'账号乙自己还没有实名，更新条件满足。可证件 A 已经用在账号甲上了。']
])
rangePanel('10-cutoff','八点半截止的最后一毫秒','提前 2 毫秒','晚 1 毫秒','取到的应用时间',-20,10,-4,['截到毫秒','截止时间','受理结果'],()=>{
 const update=()=>{
  const k=+$('#at').value,v=String(10000+k).slice(-4).padStart(4,'0')
  const time=(k<0?'20:29:59.':'20:30:00.')+v
  $('output').value=time
  document.querySelectorAll('strong').forEach((s,i)=>s.textContent=[time.slice(3,-1),'30:00.000',k<0?'能登记':'已截止'][i])
  $('.foot').textContent=k<0?'省略小时后的两个时刻可以直接比较。受理时间取判定时的同一个毫秒值，即使稍后写入也不会改到八点半。':k===0?'正好等于截止时间，窗口已经关了。':'这次提交太晚了。即便之前报过名，这次提交也会在检查时间时停下来。'
 };$('#at').oninput=update;update()
})
rangePanel('11-tail','一百次请求里有几次特别慢','全部都快','十次很慢','耗时两秒的请求',0,10,4,['平均耗时','P95','P99'],()=>{
 const update=()=>{
  const n=+$('#at').value
  $('output').value=n+' 次'
  document.querySelectorAll('strong').forEach((e,i)=>e.textContent=[100+19*n,n>5?2000:100,n>1?2000:100][i]+' ms')
  $('.foot').textContent='其余 '+(100-n)+' 次都只用 100 毫秒。按耗时从短到长排，直接看第 95 个和第 99 个。'+(n>5?'现在两处都落在慢请求里。':n>1?'第 95 个仍很快，第 99 个已经要等两秒。':'哪怕有一次很慢，这两处也看不出来。')
 };$('#at').oninput=update;update()
})
widget('12-drill','切主后十万人的第一次答复',['第一轮','第二轮','第三轮'],'<div class="meter"><i></i><i></i></div><div class="scale"></div><div class="receipt"></div><p class="foot"></p>',data=>{
 choose('nav button',1,i=>{
  const [pending,missing,delay]=data[i]
  $('.meter i').style.width=(100-pending/1000)+'%'
  $('.meter i+i').style.width=pending/1000+'%'
  $('.scale').innerHTML='<b class="good">成功 '+(100000-pending).toLocaleString('en-US')+' 人</b><b class="hot">处理中 '+pending.toLocaleString('en-US')+' 人</b>'
  $('.receipt').innerHTML='<div><span>Stream 成功后缺席</span><b>'+missing+' 人</b></div><div><span>等队列确认，成功后缺席</span><b>0 人</b></div>'
  $('.foot').textContent='上面的色条只画等队列确认的普通主轮。算上后来的补登，最后一人第一次收到成功答复，已经是主轮结束后约 '+delay+' 秒。'
 })
},[[94355,32,173],[19181,126,37],[94635,90,173]])

rangePanel('14-expiry','阿宁的付款截止时间是 21:30:00.000','提前 500 毫秒','迟 500 毫秒','数据库判定入账的时间',-500,500,0,['距到期','阿宁的款项','老周'],()=>{
 const update=()=>{
  const k=+$('#at').value
  $('output').value=(k<0?'21:29:59.':'21:30:00.')+String(1000+k).slice(-3)
  const parts=[k===0?'正好到期':Math.abs(k)+' ms'+(k<0?' 前':' 后'),k<0?'入账':'应退款',k<0?'继续候补':'轮到递补']
  document.querySelectorAll('strong').forEach((s,i)=>s.textContent=parts[i])
  $('.foot').textContent='假设渠道已扣款，阿宁没有主动放弃，递补期限还早。'+(k<0?'数据库判定时还没到期，这张订单可以变成已付款。':'即使关单任务还没来，付款条件也已经不成立。等关单和递补办完，老周才会看到自己的新订单。')
 };$('#at').oninput=update;update()
})
panel('15-late','最后一双鞋的库存预留',['小鹿的预留','库存能否退回','后来到达的消息'],[
 ['消费者先到',['R → P　已认领','不能按超时预留回收','同一单号不能重复建单'],'消费者不必等到发布端把状态改成 C。它先认领了，后面的任务就不能再把这一双鞋当作无人管的预留。'],
 ['补偿先到',['超过宽限，仍处在 R','退回这 1 双','旧单号不能再买走它'],'假设小夏已经抢到了退回的那一双。小鹿原来的消息即使这时才送到，也必须识别出它对应的预留已经被回收。']
])
panel('16-desk','南门店两台终端的扫码结果',['核销凭据','本次是否首次核销','柜台提示'],[
 ['2 号柜台',['14:03 · 2 号柜台','是','可以交货'],'假设 2 号柜台率先核销成功。凭据里留下了这次操作的时间和终端。'],
 ['1 号柜台',['14:03 · 2 号柜台','否','请勿再次交货'],'1 号柜台看到的是 2 号柜台的核销记录。若顾客说还没领到，店员可以去 2 号柜台核实。',true],
 ['2 号重试',['14:03 · 2 号柜台','否','请勿再次交货'],'沿用上一次的请求编号也不会再收到一次交货提示。记录能说明程序办过核销，实际有没有递出商品还得确认。',true]
])
widget('17-budget','当天预算只剩 8 分钱',['正常返回','连接失败','请求超时'],'<div class="track"></div><div class="scale"></div><div class="receipt"></div><p class="foot"></p>',()=>{
 choose('nav button',2,i=>{
  const fee=[2,0,5][i],remain=8-fee
  $('.track').innerHTML=Array.from({length:8},(_,j)=>j<fee?'<span class="current">'+(i===2?'暂扣':'计费')+'</span>':'<span class="past">可用</span>').join('')
  $('.scale').textContent='每格 1 分钱。第一笔发出时先占 5 分，其他实例当时只能用余下的 3 分。'
  $('.receipt').innerHTML='<div><span>结算后可用</span><b>'+remain+' 分</b></div><div><span>下一笔还要预留 5 分</span><b>'+(remain>=5?'余额够用':'余额不足')+'</b></div>'
  $('.foot').textContent=['实际只花了 2 分，原先多留的 3 分可以还给当天的预算。','这里指明确没连上对方。金额全部退回，发起尝试占用的次数另算。','请求可能已经被处理。没有拿到用量时按这次预留的 5 分估算，不能断定对方实际收了 5 分。'][i]
 })
})
panel('18-quote','同一份公告的三种抽取结果',['后台截止时间','模型给的引文','抽取值','这一项的结果'],[
 ['读对时间',['18:00','“20:30 截止登记”','20:30','发现不一致'],'原文确实有这句话。读出来的时间和后台相差两个半小时。',true],
 ['编了引文',['18:00','“18:00 截止登记”','18:00','引文核对失败'],'假设公告只写了“20:30 截止登记”。没有这段引文，即使时间和配置相同，也不能靠它放行。',true],
 ['抄对却读错',['18:00','“20:30 截止登记”','18:00','程序误判为一致'],'引文在公告里，值也对上了后台。仅凭这两次比较，还看不出值和它旁边的引文其实对不上。',true]
])
widget('19-eval','同样的 350 条帖子',['规则兜底','完整流程'],'<div class="spread"><b>150 条违规帖</b><output></output></div><div class="meter"></div><div class="scale"></div><div class="receipt"></div><p class="foot"></p>',()=>{
 choose('nav button',1,i=>{
  const found=i?150:107,review=i?1:32
  $('output').textContent='召回 '+(100*found/150).toFixed(1)+'%'
  $('.meter').innerHTML='<i style="width:'+100*found/150+'%"></i><i style="flex:1"></i>'
  $('.scale').innerHTML='<span>找出 '+found+' 条</span><span>漏掉 '+(150-found)+' 条</span>'
  $('.receipt').innerHTML='<div><span>200 条正常帖里转人工的</span><b>'+review+' 条</b></div>'
  $('.foot').textContent=i?'在这批题里，200 条正常帖没有一条被直接误拦。这里衡量的是帖子审核，不能用来说明关联账号的准确率。':'规则直接拦了 13 条违规帖，另外 94 条进人工复核，两项相加是 107。正常帖中也有 32 条要让人再看一遍。'
 })
})
widget('20-card','小林问起放弃中签',['只问规则','本人确认','再次确认'],'<div class="record"><small>示例订单　·　红白篮球鞋</small><p class="spread"><b>42 码 × 1</b><b>¥ 699.00</b></p><p>付款截止　21:30</p></div><div class="band"></div><p class="foot"></p>',()=>{
 choose('nav button',0,i=>{
  $('.band').textContent=['没有点击确认，订单仍待付款','本人在付款期限内确认放弃，订单已关闭','已办完，再次请求读回之前的办理结果'][i]
  $('.foot').textContent=['假如模型误解了小林的问题，给出了这张卡，只要小林没有确认，客服就没有权限替他放弃。','假设卡和订单都还有效，后端核对归属、认领确认单，再由订单服务处理。','第二次点击若赶在第一次还没办完，只会收到正在处理的提示。无论哪种情况都不该再让出一个名额。'][i]
 })
})
panel('21-restore','从同一个备份时刻恢复',['已入库的登记','排队中的持久消息','旧提货码'],[
 ['只还原数据库',['有','找不回','还需要原密钥'],'假如小林的登记已经得到队列确认，却还在等消费者写库，数据库的那份备份里就没有他。',true],
 ['三个卷',['有','能随完整队列卷恢复','缺原密钥，可能不可用'],'即使三个卷来自同一维护窗口，新生成的密钥也算不出同一份查找摘要。',true],
 ['配套恢复',['有','能随完整队列卷恢复','用原密钥核验'],'这里假设程序、镜像、配置和凭据也匹配。恢复点以后的新增登记不会自己出现在这份备份里。']
])
widget('22-lines','同一个项目，不同的个人经历',['读过源码','做过复算','改过逻辑'],'<div class="record"></div><p class="foot"></p>',()=>{
 choose('nav button',0,i=>{
  const [s,t]=[
   ['阅读 FairDrop 登记模块源码，分析 Redis 切主后首次登记的鞋码丢失对登记答复的影响。','这一句说的是代码分析。接下来的问题很可能是，为什么唯一索引还在，回给用户的鞋码却会错？'],
   ['在本地用公开名单和种子复算抽签结果，按 SKU 比对完整排名，检查中签名额和候补顺序。','这句适合确实做过复算的人。比对完整排名能看出第三、第四名互换，只对中签人就看不出来。'],
   ['给登记比对程序增加逐次回显检查，保留同一用户的多次成功答复，识别早先答复中的鞋码错误。','假设自己实现了这项改动。比较一个先回错鞋码、后来又回对的例子，就能说明旧程序遗漏了什么。']
  ][i]
  $('.record').innerHTML='<small>项目经历　·　FairDrop</small><p>'+s+'</p>'
  $('.foot').textContent=t
 })
})
panel('24-cache','一次成功登记在驱动日志里留下了什么',['业务查询','事务相关语句','合计'],[
 ['对照版本',['3 条 · 发售、SKU、用户','0 条','3 条 SQL'],'在这次比较里，对照版本会再向库里查一次 SKU。'],
 ['缓存版本',['2 条 · 发售状态、用户','5 条','7 条 SQL'],'SKU 资料可以复用。登记时仍要按最新发售状态判断，事务设置、提交和恢复也都出现在驱动记录里。这里没有测吞吐。']
])
