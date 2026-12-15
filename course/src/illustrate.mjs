import {writeFileSync} from 'node:fs'
import {fileURLToPath} from 'node:url'
// 算法和系统设计图从 whiteboards/ 的 Excalidraw 文件导出，放在 figures/ 里。
const folder=fileURLToPath(new URL('../figures/',import.meta.url))
const ink='#25283c', sub='#605f6b',red='#bc3051',pink='#ffe0de',sand='#fff8ec',butter='#ffda78',green='#126a63',mint='#c9eedf',lilac='#e6e3fd',white='#fffefa',blue='#4258a2'
const g=(x,y,content,rot=0,scale=1)=>'<g transform="translate('+x+' '+y+') rotate('+rot+') scale('+scale+')">'+content+'</g>'
const rect=(x,y,w,h,c=white,r=12,s=ink,z=2)=>'<rect x="'+x+'" y="'+y+'" width="'+w+'" height="'+h+'" rx="'+r+'" fill="'+c+'" stroke="'+s+'" stroke-width="'+z+'"/>'
const o=(x,y,r,c=white,s=ink,z=2)=>'<circle cx="'+x+'" cy="'+y+'" r="'+r+'" fill="'+c+'" stroke="'+s+'" stroke-width="'+z+'"/>'
const path=(d,c='none',s=ink,z=2,more='')=>'<path d="'+d+'" fill="'+c+'" stroke="'+s+'" stroke-width="'+z+'" '+more+'/>'
const t=(x,y,label,size=19,c=ink,b=550,a='middle',mono=false)=>'<text x="'+x+'" y="'+y+'" font-size="'+size+'" font-weight="'+b+'" fill="'+c+'" text-anchor="'+a+'"'+(mono?' font-family="Menlo,Consolas,monospace"':'')+'>'+label+'</text>'
const dot=(x,y,r=3,c=ink)=>o(x,y,r,c,'none')
const arrow=(d,c=ink,z=2.3,dash=false)=>path(d,'none',c,z,'marker-end="url(#'+(c===green?'j':c===red?'r':'a')+')"'+(dash?' stroke-dasharray="6 6"':''))
const dash=(d)=>path(d,'none','#a39d9a',1.5,'stroke-dasharray="4 6"')
const pill=(x,y,w,s,c=pink,fg=ink,size=17)=>rect(x-w/2,y-18,w,36,c,18,'none')+t(x,y+6,s,size,fg,650)
const star=(x,y,r,c=butter)=>g(x,y,path('M0 -15 Q2 -2 13 0 Q2 2 0 15 Q-2 2 -13 0 Q-2 -2 0 -15Z',c,ink,1.6),9,r/15)
const R=(n,f)=>Array.from({length:n},(_,i)=>f(i)).join('')
const check=(x,y)=>g(x,y,o(0,0,14,green,'none')+path('M-6 0 l4 5 9 -10','none',white,3))
function fig(id,h,body,bg=sand) {
 const defs=[[ink,'a'],[green,'j'],[red,'r']].map(([c,i])=>'<marker id="'+i+'" viewBox="0 0 10 10" refX="8.5" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse"><path d="M0 0L10 5 0 10 2 5Z" fill="'+c+'"/></marker>').join('')
 writeFileSync(folder+id+'.svg','<svg xmlns="http://www.w3.org/2000/svg" width="800" height="'+h+'" viewBox="0 0 800 '+h+'" stroke-linecap="round" stroke-linejoin="round" font-family="PingFang SC, Noto Sans CJK SC, Microsoft YaHei, sans-serif"><defs>'+defs+'<pattern id="dots" width="16" height="16" patternUnits="userSpaceOnUse"><circle cx="4" cy="4" r="0.86" fill="#5d4a39" opacity="0.11"/></pattern></defs>'+rect(0,0,800,h,bg,19,'none')+rect(0,0,800,h,'url(#dots)',19,'none')+body+'</svg>')
}
const sneaker=`<g stroke="#382832" stroke-width="2.7" stroke-linejoin="round" stroke-linecap="round">
<path fill="#bd4538" d="M20 100Q14 87 23 66L24 30Q26 22 37 25L70 31L78 16L94 22L106 54L148 75Q188 75 188 98Z"/>
<path fill="#fffaf0" d="M39 95Q42 81 28 67L33 47L72 53L83 35Q101 59 149 77L149 92Z"/>
<path fill="#df6344" d="M19 77L51 70L67 97L18 97Z"/>
<path fill="#f5c55c" d="M56 82L81 58L94 63L79 79L121 69L100 87L62 89Z"/>
<path fill="#e66145" d="M124 91Q135 70 167 76Q190 78 190 94Z"/>
<path fill="#bd4538" d="M26 39L27 24L71 34L74 49Z"/>
<path d="M73 38L89 34M83 49L98 43M93 56L105 51M105 63L116 57M115 68L126 63" stroke-width="5.5" stroke="#382832"/>
<path d="M73 38L89 34M83 49L98 43M93 56L105 51M105 63L116 57M115 68L126 63" stroke-width="3" stroke="#fffcf2"/>
<path fill="#f0b95e" d="M16 99L190 87L191 99Q181 113 158 114L22 114Q14 112 16 99Z"/>
<path fill="#fffaef" d="M15 92Q77 92 112 94Q157 96 190 86L192 94Q176 106 146 106L16 106Z"/>
<path d="M33 101H57M71 101H87M28 114V110M39 114V110M50 114V110M132 114V110M143 114V110M154 114V110" stroke-width="2"/>
<circle cx="40" cy="34" r="4" fill="#f2bc5c"/>
</g>`
function shoe(x,y,k,rot=-5){
 return g(x,y,g(-103,-65,sneaker),rot,k*.67)
}
function ticket(x,y,w,lab,detail,color,angle=0){
 return g(x,y,rect(3,4,w,74,'#42372518',10,'none')+rect(0,0,w,74,color,10)+dash('M'+(w-25)+' 4v66')+
 t(16,31,lab,20,ink,700,'start')+t(16,57,detail,16,sub,500,'start')+R(6,i=>rect(w-18,15+i*8,11,i%2?2:4,ink,0,'none')),angle)
}
function box(x,y,w,title,note,c=white){
 return rect(x,y,w,80,c,12)+t(x+w/2,y+33,title,21,ink,700)+t(x+w/2,y+60,note,16,sub,500)
}
fig('01-counter',302,
 rect(31,27,736,247,'#e4c3ae',16,ink,2.4)+rect(27,22,736,247,white,16,ink,2.4)+
 rect(43,38,347,213,'#f9e1c8',11,'none')+o(214,143,96,'#fff1c7','none')+
 g(68,40,'<ellipse cx="150" cy="182" rx="124" ry="12" fill="#d6a98f"/>'+
 g(181,68,g(-103,-65,sneaker),8,.98)+g(114,128,g(-103,-65,sneaker),-7,1.07))+
 star(93,80,13)+star(340,172,11,white)+
 t(424,80,'红白篮球鞋',28,ink,760,'start')+t(730,80,'¥699',24,red,700,'end')+
 R(2,i=>g(425,119+i*40,t(0,0,[42,43][i]+' 码',20,ink,680,'start')+
 t(106,0,(i+2)+' 双',19,ink,560)+t(305,0,[5,2][i]+' 人已登记',18,sub,520,'end')))+
 dash('M425 179 H730')+
 t(425,211,'20:00',16,ink,600,'start',true)+t(730,211,'20:30',16,ink,600,'end',true)+
 t(578,211,'还剩 1 分钟',17,red,650)+
 rect(425,226,303,7,'#ebdfd4',4,'none')+rect(425,226,293,7,red,4,'none')+o(718,229,6,white,red,3))
fig('01-handoff',257,
 t(41,40,'21:00   抽签排名',18,sub,600,'start')+t(522,40,'21:30   付款截止',18,sub,600,'start')+
 ticket(40,64,198,'01    阿宁','拿到购买资格',pink,-2)+ticket(40,156,198,'02    小林','拿到购买资格',mint,1)+
 arrow('M249 101 H510',red)+pill(375,100,121,'超时未付',pink,red)+
 arrow('M249 195 H510',green)+pill(375,194,121,'已付款',mint,green)+
 ticket(525,63,232,'03    老周','候补第一位 · 现在能买',butter,1)+
 ticket(525,157,232,'02    小林','订单不变 · 可以领码',mint,-1))
fig('01-pickup',238,
 g(100,120,rect(-54,-86,108,172,ink,17)+rect(-46,-74,92,146,white,11,'none')+t(0,-42,'提货码',18)+R(9,i=>R(9,j=>((i*j+3*j+7*i+i*i+j*j)%11<5)?rect(-35+i*8,-22+j*8,8,8,ink,0,'none'):''))+R(3,i=>g(i===1?12:-36,i===2?26:-23,rect(0,0,24,24,white,0,ink,4)+rect(7,7,10,10,ink,0,'none'))),-5)+
 arrow('M171 115 C214 115 191 65 249 65')+arrow('M171 121 C214 121 191 173 249 173')+
 box(263,25,166,'柜台 A','第一次扫',white)+box(263,133,166,'柜台 B','同一张截图',white)+
 arrow('M439 65 H504',green)+arrow('M439 173 H504')+
 box(518,25,242,'已核销，可以交货','写下首次核销记录',mint)+box(518,133,242,'已领过，核对记录','返回同一份核销记录',butter))
const names=['阿宁','小鹿','阿杰','老周','小夏','小林']
fig('01-compare',212,
 [names,[...names.slice(0,5),'小陈']].map((a,j)=>g(0,38+64*j,
 t(28,18,['看到成功','登记表里'][j],18,ink,650,'start')+a.map((n,i)=>pill(173+i*94,12,84,n,i===5?(j?pink:mint):white,i===5?(j?red:green):ink,18)).join('')+t(735,19,'6 人',21))).join('')+
 arrow('M643 171 V147',red)+t(621,182,'登记表里多了小陈，漏了小林',18,red,650,'end'))
fig('01-map',230,[
 ['01–05','业务和设计','卖什么，表怎么建'],['06–10','第一版登记','一个人怎么报名'],['11–16','并发与公平','十万人一起报名'],['17–20','AI 应用','客服能替人做什么'],['21–24','上线与求职','项目怎么讲明白']
].map(([num,title,note],i)=>g(88+156*i,0,
 (i<4?arrow('M33 86 H118'):'')+o(0,86,30,[pink,mint,butter,lilac,pink][i])+t(0,94,String(i+1),23,ink,700)+t(0,38,num,17,sub,600,'middle',true)+t(0,155,title,20,ink,700)+t(0,185,note,15,sub))).join(''))


const line=(x,y,w,c=ink,h=3)=>rect(x,y,w,h,c,h/2,'none')
const slip=(x,y,c,rot=0)=>g(x,y,rect(0,0,75,82,c,5)+t(37,27,'登记单',15,ink,700)+line(12,40,51)+line(12,51,42)+line(12,62,21),rot)
fig('02-screens',306,[
 ['提交登记','登记成功','消息已收下',green,mint],['马上查询','处理中','名单里暂时还没有',red,pink],['过一会儿再查','已登记','名字已在登记表里',green,mint]
].map(([a,b,c,d,e],i)=>g(i*260+140,0,
 rect(-98,26,196,248,white,25,ink,3)+rect(-25,37,50,6,ink,4)+t(0,75,a,18,sub,600)+
 rect(-83,94,166,114,e,14,'none')+(i===1?o(0,133,17,white,red,2.4)+path('M0 123 V133 L8 137','none',red,3):check(0,133))+
 t(0,187,b,24,d,700)+t(0,240,c,17)+line(-22,259,44)+ (i<2?arrow('M106 146 H155'):'')
 )).join(''),'#f3f2fc')
fig('02-desk',275,
 path('M32 197 H761','none',ink,3)+rect(45,192,711,12,'#d7b68d',3)+
 rect(71,67,145,124,white,9)+rect(82,79,123,36,pink,6,'none')+t(144,103,'会员  ·  小林',17,ink,650)+
 t(125,150,'实名通过',17)+check(182,144)+line(88,171,112,'#e3dfd8',6)+
 arrow('M236 117 Q258 98 287 124')+
 slip(306,68,white,-12)+slip(371,55,butter,9)+
 path('M294 110 H465 L449 191 H310Z','#f4ad98')+
 rect(323,131,114,36,sand,6)+t(380,155,'第六张小票',17,ink,700)+
 arrow('M478 124 H537',ink,2.3,true)+
 rect(550,32,187,138,white,10,ink,3)+rect(562,44,163,110,'#ddf3e6',5)+
 R(5,i=>dot(585,61+i*19,4,green)+line(603,59+i*19,[93,74,82,66,89][i],green,4))+
 path('M624 170 V184 H599 V191 H687 V184 H660 V170Z',ink)+
 t(144,240,'核对身份',20,ink,700)+t(380,240,'收件箱已收下',20,red,700)+t(644,240,'电脑里还只有五个人',20,green,700))
fig('02-two-paths',260,
 t(32,43,'直接写库',20,ink,700,'start')+
 rect(32,62,735,39,white,9)+rect(33,63,556,37,mint,8,'none')+
 t(295,88,'等数据库写完',18,green,650)+t(674,88,'答复小林',18)+check(587,81)+
 t(32,155,'先交给队列',20,ink,700,'start')+
 rect(32,171,735,39,white,9)+rect(33,172,218,37,butter,8,'none')+
 t(139,197,'等队列确认',18,ink,650)+t(327,197,'答复小林',18)+check(251,191)+
 dash('M251 211V234H739')+pill(544,231,245,'后台还要写数据库',mint,green,17))
fig('02-boxes',323,
 rect(241,26,532,270,'#fffdf9',16,'#858281',1.6)+t(745,55,'Docker Compose  ·  5 个容器',16,sub,550,'end')+
 box(22,122,159,'Java 应用','电脑上运行',lilac)+
 box(272,122,165,'Toxiproxy','转发和模拟故障',butter)+
 rect(272,50,165,48,mint,9)+t(354,81,'MySQL',19,ink,700)+
 arrow('M102 115V74H263')+t(179,62,'直接连接',16,sub)+
 arrow('M188 162H264')+
 ['Redis 主节点','RabbitMQ','Redis 从节点'].map((n,i)=>g(546,76+i*72,rect(0,0,188,48,[pink,butter,pink][i],10)+t(94,31,n,18,ink,650))).join('')+
 arrow('M445 146 H480V99H537')+arrow('M445 172H537')+
 arrow('M644 68V61 H510 V110 H499 V122 H445',red,2,true)+
 arrow('M355 210V244H537',red,2,true)+t(444,275,'虚线是主从复制经过的路径',16,red,550))


function dice(x,y,k,rotation=8) {
 return g(x,y,rect(4,5,64,64,'#d0ac91',13,ink,2.5)+rect(0,0,64,64,white,13,ink,2.5)+[[17,17],[47,17],[32,32],[17,47],[47,47]].map(([a,b])=>dot(a,b,5.2,red)).join(''),rotation,k)
}
fig('13-hidden',297,
 t(199,46,'只抽一次',21,ink,700)+dash('M391 23V274')+t(588,46,'试抽三次后公布第三次的结果',21,ink,700)+
 dice(160,79,1.25,-8)+star(125,120,13)+star(275,90,14)+
 arrow('M197 174V204')+
 pill(195,236,302,'公示    阿宁、小林',mint,green,21)+
 R(3,i=>g(0,i*50,t(454,92,'第'+(i+1)+'次',17,sub)+rect(507,65,227,38,i===2?mint:white,8,i===2?green:'#ddd6cd',1.4)+t(620,91,['阿杰、小鹿','小鹿、阿杰','阿宁、小林'][i],18,i===2?green:sub,650)+
 (i<2?path('M553 85 L692 81','none',red,2.4):check(739,84))))+
 pill(593,236,302,'公示    阿宁、小林',mint,green,21))
fig('13-roster',263,
 t(31,42,'用同一个种子试算两个账号的名次',20,ink,700,'start')+
 R(2,i=>g(0,77*i,
 t(85,103,i?'换成乙':'添上甲',18,ink,650)+arrow('M143 97H200')+
 [i?'乙':'阿宁',i?'阿宁':'小林',i?'小林':'甲','…'].map((n,j)=>g(213+j*105,70,
 rect(0,0,93,53,j<2?mint:white,9,j<2?green:ink,1.5)+t(46,34,n,19,n==='甲'||n==='乙'?red:ink,650))).join('')+
 t(707,104,i?'乙能中签':'甲没中',18,i?green:sub,650)))+
 path('M417 58V217','none',red,2,'stroke-dasharray="4 5"')+t(418,244,'只取前两名',16,red,650))
fig('13-time',284,
 t(36,43,'取得种子到公布名单',20,ink,700,'start')+t(762,43,'逐行复算一致',17,sub,550,'end')+
 ['10.993','10.767','10.899'].map((v,i)=>g(0,60*i,
 t(39,100,'第 '+(i+1)+' 场',18,ink,600,'start')+rect(124,79,334,26,'#ede7db',5,'none')+rect(124,79,Number(v)*334/12,26,i===2?green:'#74b6a1',5,'none')+
 t(565,99,v+' s',18,ink,650,'end',true)+check(614,92)+t(763,98,'10 万 / 10 万',17,green,650,'end'))).join('')+
 t(124,260,'0 秒',15,sub,500,'start')+t(458,260,'12 秒',15,sub,500,'end'))


fig('01-wait',272,
 t(35,48,'切主演练中第一次提交的结果（每轮 10 万人）',21,ink,700,'start')+
 t(755,48,'首次答复',17,sub,500,'end')+
 [94355,19181,94635].map((n,i)=>g(36,79+i*51,
 t(0,21,'第 '+(i+1)+' 轮',18,ink,650,'start')+
 rect(91,0,465,29,'#8bcdbb',5,'none')+
 rect(91,0,465*n/100000,29,butter,5,'none')+
 t(718,21,n.toLocaleString('en-US')+' 人要等',19,ink,650,'end'))).join('')+
 dot(135,241,8,butter)+t(155,247,'处理中',17,ink,550,'start')+
 dot(267,241,8,'#8bcdbb')+t(287,247,'登记成功',17,ink,550,'start')+
 t(753,247,'补登结束后，每轮 10 万人全部在册',17,green,600,'end'))

fig('03-clock',261,
 t(44,44,'小林在地铁上登记',22,ink,680,'start')+shoe(719,59,.58,11)+
 rect(50,128,699,9,mint,4,'none')+rect(478,128,271,9,pink,4,'none')+
 path('M478 66V237','none',red,2,'stroke-dasharray="5 5"')+pill(478,60,170,'20:30:00 截止',pink,red,17)+
 [['手机发出请求','20:29:58',120],['后台受理','20:29:59.800',347],['写入数据库','20:30:01',658]].map(([s,time,x],i)=>
 o(x,132,10,i===1?green:white,i===1?green:ink)+t(x,110,s,19,ink,650)+t(x,180,time,19,i===1?green:ink,650,'middle',true)).join('')+
 t(343,223,'赶上了',18,green,650)+t(652,223,'写进库时已经截止',17,sub))
fig('06-sign',244,
 g(42,36,
 rect(0,28,296,142,white,4)+rect(16,84,110,86,lilac,2)+rect(143,85,130,70,mint,3)+
 shoe(209,114,.38)+R(8,i=>rect(i*39-8,12,39,59,i%2?white:pink,9))+
 rect(41,-8,220,45,butter,9)+t(151,23,'球鞋店 · 南门店',19,ink,700)+
 g(57,131,rect(-48,-17,110,34,ink,4)+t(7,6,'暂停营业',16,white),-7))+
 ticket(413,37,322,'顾客选店','只列出还在营业的店',mint,-2)+
 ticket(410,128,320,'管理后台','仍有南门店的编号和地址',white,1.5))
fig('11-pause',270,
 rect(307,29,212,211,pink,8,'none')+t(410,59,'服务停顿了两秒',18,red,650)+
 [101,189].map((y,i)=>t(30,y+6,i?'顾客陆续到达':'固定的并发位置',18,ink,640,'start')+arrow('M198 '+y+'H759')+
 R(16,j=>i||j<3||j>8?o(209+34*j,y,8,i?butter:mint):'')).join('')+
 t(414,130,'都还在等答复',16,red,600)+t(414,226,'又有人排进来了',16,red,600)+t(695,246,'时间',16,sub))
fig('14-slot',310,
 t(32,44,'42 码的两份名额',21,ink,700,'start')+shoe(722,51,.42)+
 t(35,114,'名额一',18,ink,650,'start')+t(35,240,'名额二',18,ink,650,'start')+
 ticket(130,74,172,'阿宁','过期未付',pink,-2)+ticket(363,72,172,'老周','假设也没付',butter,1.5)+ticket(594,73,169,'小夏','新的待付款单',mint,-1.5)+
 arrow('M314 111 H350')+arrow('M547 111H579')+
 ticket(130,199,172,'小林','已付款',mint,-2)+line(331,237,414,green,2)+check(745,238)+t(527,218,'一直是小林的那一张订单',18,green,650))
fig('15-cart',234,
 t(40,39,'周五之后的补货',20,ink,680,'start')+
 R(4,i=>g(83+i*84,113,shoe(0,0,.59,i%2?4:-4)+rect(-38,22,76,46,i===3?pink:butter,4)+star(0,42,11,white)))+
 rect(425,33,334,169,white,14)+t(448,72,'我的订单',20,ink,670,'start')+pill(662,65,137,'生成中',butter,ink,17)+
 line(446,94,292,'#ded8cd',1.5)+t(447,130,'红白篮球鞋 · 42 码 × 1',19,ink,600,'start')+t(447,168,'订单号已经有了，稍后可以付款',16,sub,500,'start'))
fig('18-ad',254,
 g(36,35,rect(0,0,344,179,white,9)+rect(139,-10,65,20,butter,3,'none')+t(28,43,'本周发售公告',21,ink,700,'start')+
 shoe(278,92,.76)+t(29,89,'周五 20:30',22,red,680,'start')+t(29,123,'登记截止',19,ink,570,'start')+path('M26 97 Q92 100 142 97','none',red,2.1),-2)+
 g(430,39,rect(0,0,329,178,white,9)+t(26,41,'后台设置',20,ink,680,'start')+
 t(26,82,'截止时间',17,sub,500,'start')+rect(26,94,276,52,lilac,7,'none')+t(45,128,'周五 18:00',21,ink,660,'start')+o(275,120,12)+path('M275 111V120L283 125'),1))
fig('20-sets',295,
 t(34,40,'客服评测的 200 道题',21,ink,680,'start')+
 rect(45,113,152,73,butter,8)+rect(204,113,380,73,white,7)+rect(591,113,162,73,lilac,7)+
 t(121,157,'办事题 30',18,ink,640)+t(394,157,'普通题里不办事的 140 道',19,ink,640)+t(672,157,'隔离题 30',18,ink,640)+
 path('M46 101V85H583V101','none',green,2.5)+t(318,74,'普通题共 170 道',18,green,650)+
 path('M206 202V219H754V202','none',red,2.5)+t(479,252,'不该发确认卡的共 170 道',18,red,650))
fig('23-replies',273,
 t(32,42,'如果只留最后一次成功答复',21,ink,680,'start')+
 ticket(35,89,203,'第一次 · 43 码','与最终登记不符',pink,-3)+ticket(291,80,205,'第二次 · 42 码','这一次回对了',mint,2)+
 arrow('M249 119H278')+arrow('M514 121H551')+rect(564,84,204,77,white,8)+t(667,117,'数据库',16,sub)+t(667,145,'小林 · 42 码',20,ink,700)+
 path('M117 174V218H670V176','none',red,2,'stroke-dasharray="5 4"')+rect(219,197,355,39,pink,12,'none')+t(396,223,'第一条也得跟库里这一行比',18,red,640))
