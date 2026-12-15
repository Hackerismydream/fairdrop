const one=(selector,root=document)=>root.querySelector(selector)
const all=(selector,root=document)=>Array.from(root.querySelectorAll(selector))
const side=one('.side'), filter=one('.sn-filter input')
const chapters=all('.sn-link'), groups=all('.sn details')
const anchorTop=()=>parseFloat(getComputedStyle(document.documentElement).scrollPaddingTop)
let active, headings=[], outline=[], offset=0
function save(key,value){
 try{localStorage.setItem(key,value)}catch{}
}
const visited=new Set()
try{
 const ids=JSON.parse(localStorage.getItem('fairdrop:visited')||'[]')
 chapters.forEach(a=>{if(ids.includes(a.hash))visited.add(a.hash)})
}catch{}
function readingProgress(){
 if(active.id!=='book'){
  visited.add('#'+active.id)
  save('fairdrop:visited',JSON.stringify([...visited]))
 }
 chapters.forEach(a=>a.classList.toggle('is-read',visited.has(a.hash)))
 const meter=one('.side-prog')
 meter.hidden=!visited.size
 one('i',meter).style.setProperty('--p',visited.size/chapters.length*100+'%')
 one('em',meter).textContent='读过 '+visited.size+'/'+chapters.length
}
function update(){
 if(!active)return
 const top=anchorTop()+18
 const max=document.documentElement.scrollHeight-innerHeight
 const end=max>0&&scrollY>=max-2
 const key=end?headings.at(-1):headings.filter(h=>h.getBoundingClientRect().top<=top).pop()
 one('#progress').style.width=(max>0?Math.max(0,Math.min(100,scrollY/max*100)):0)+'%'
 for(const a of outline){
  const on=a.hash==='#'+key?.id
  a.classList.toggle('is-on',on)
  if(on)a.setAttribute('aria-current','location')
  else a.removeAttribute('aria-current')
 }
}
let prior
function filterChapters(){
 const query=filter.value.trim().toLowerCase()
 if(query&&!prior)prior=groups.map(g=>g.open)
 let count=0
 groups.forEach((g,i)=>{
  const match=one('summary',g).textContent.toLowerCase().includes(query)
  const rows=all('li',g)
  rows.forEach(li=>li.hidden=!match&&!li.textContent.toLowerCase().includes(query))
  g.parentNode.hidden=rows.every(li=>li.hidden)
  if(!g.parentNode.hidden)count++
  if(query)g.open=true
  else if(prior)g.open=prior[i]
 })
 one('.sn-empty').hidden=count>0
 if(compact.matches)outlineBox.hidden=!!query
 if(!query)prior=undefined
}
filter.oninput=filterChapters
function setMenu(name,show){
 one('#'+name+'-open').checked=show
 one(name==='side'?'#menu':'.hd-menu').setAttribute('aria-expanded',String(show))
}
function closeMenus(){setMenu('side',false);setMenu('nav',false)}
one('#menu').onclick=()=>setMenu('side',true)
one('.hd-menu').onclick=()=>setMenu('nav',true)
for(const name of ['side','nav'])one('#'+name+'-open').onchange=closeMenus
// A srcdoc frame can keep the OS preference after the reader overrides it.
function syncTheme(){
 const scheme=getComputedStyle(document.documentElement).colorScheme
 for(const frame of all('iframe.widget')){
  frame.contentDocument.documentElement.style.colorScheme=scheme
 }
}
window.addEventListener('load',syncTheme)
matchMedia('(prefers-color-scheme: dark)').addEventListener('change',syncTheme)
one('.theme-btn').onclick=()=>{
 const root=document.documentElement
 const dark=getComputedStyle(root).colorScheme==='dark'
 root.dataset.theme=dark?'light':'dark'
 save('htx:theme',root.dataset.theme)
 syncTheme()
}

const compact=matchMedia('(max-width:1200px)')
const outlineBox=one('.otl')
const reader=one('.reader')
function positionOutline(){
 outlineBox.hidden=compact.matches&&!!filter.value
 outlineBox.classList.toggle('mobile-outline',compact.matches)
 if(compact.matches)one('.sn-filter').after(outlineBox)
 else reader.append(outlineBox)
}
compact.onchange=positionOutline
positionOutline()
function go(){
 closeMenus()
 const target=document.getElementById(location.hash.slice(1))
 const last=active
 active=target?.closest('article')||(target?.id==='main'&&active)||one('article')
 if(last!==active||prior){
  filter.value=''
  filterChapters()
  all('article').forEach(a=>a.hidden=a!==active)
  all('[data-page]').forEach(a=>a.hidden=a.dataset.page!==active.id)
  headings=all('h2',active)
  outline=all('.section-list:not([hidden]) li a')
  for(const a of chapters){
   const current=a.hash==='#'+active.id
   a.classList.toggle('is-cur',current)
   if(current)a.setAttribute('aria-current','page')
   else a.removeAttribute('aria-current')
  }
  const current=one('.is-cur',side)||one('.side-book')
  const group=current.closest('details')
  if(group)group.open=true
  readingProgress()
  const pos=current.getBoundingClientRect().top-side.getBoundingClientRect().top
  if(!group||compact.matches)side.scrollTop=0
  else if(pos<0||pos+42>side.clientHeight)side.scrollTop+=pos-side.clientHeight/2
  document.title=one('h1',active).textContent+' · FairDrop · 黄同学'
 }
 if(target&&target!==active&&active.contains(target))target.scrollIntoView({block:'start'})
 else scrollTo(0,0)
 update()
}
window.addEventListener('message',e=>{
 const h=e.data?.height
 if(e.data?.type!=='fd-height'||!Number.isInteger(h)||h<50||h>1800)return
 const frame=all('iframe').find(f=>f.contentWindow===e.source)
 if(!frame||Number(frame.height)===h)return
 const anchor=document.getElementById(location.hash.slice(1))
 const atAnchor=anchor?.closest('article')===active&&Math.abs(anchor.getBoundingClientRect().top-anchorTop())<3
 frame.height=h
 if(atAnchor)anchor.scrollIntoView({block:'start'})
 update()
})
for(const button of all('[data-delta]'))button.onclick=()=>{
 offset=Math.min(6,Math.max(-2,offset+Number(button.dataset.delta)))
 reader.style.setProperty('--offset',offset+'px')
 all('[data-delta]').forEach(b=>b.disabled=b.dataset.delta==='1'?offset===6:offset===-2)
 update()
}
const zoom=one('#zoom')
all('figure button').forEach(b=>b.onclick=()=>{
 const source=one('img',b)
 const img=one('img',zoom)
 img.src=source.src
 img.alt=source.alt
 zoom.showModal()
})
zoom.onclick=()=>zoom.close()

// Build the search index from the visible text of each section, omitting widget source.
const palette=one('#palette'), query=one('input',palette), list=one('.pal-list')
const index=[]
for(const article of all('article')){
 const title=one('h1',article).textContent
 let section={id:article.id,number:article.id,title,subtitle:'',text:''}
 index.push(section)
 for(const node of one('.doc-body',article).children){
  if(node.tagName==='H2'){
   section={id:node.id,number:article.id,title,subtitle:node.firstChild.textContent,text:''}
   index.push(section)
  }else section.text+=(one('img',node)?.alt||node.title||node.textContent)+' '
 }
}
let selection=-1
function selectResult(n){
 if(!list.children.length)return
 list.children[selection]?.setAttribute('aria-selected','false')
 selection=(n+list.children.length)%list.children.length
 const link=list.children[selection]
 link.setAttribute('aria-selected','true')
 link.scrollIntoView({block:'nearest'})
}
function search(){
 const needle=query.value.trim().toLowerCase()
 list.replaceChildren()
 selection=-1
 const results=[]
 for(const item of index){
  const label=item.subtitle||item.title
  const match=label.toLowerCase().includes(needle)||item.number===needle
  const i=item.text.toLowerCase().indexOf(needle)
  if(needle?(!match&&i<0):!!item.subtitle)continue
  results.push({item,match,i})
 }
 results.sort((a,b)=>Number(b.match)-Number(a.match))
 for(const {item,match,i} of results){
  const a=document.createElement('a')
  a.className='pal-item'
  a.href='#'+item.id
  a.setAttribute('role','option')
  a.innerHTML='<span class="pal-ico"></span><span class="pal-t"><b></b><em></em></span><span class="pal-go">↵</span>'
  one('.pal-ico',a).textContent=item.number==='book'?'导读':item.number
  one('b',a).textContent=item.subtitle||item.title
  one('em',a).textContent=match&&item.subtitle?item.title:(i>12?'…':'')+item.text.slice(Math.max(0,i-12),Math.max(0,i)+70)
  list.append(a)
 }
 one('.pal-empty',palette).hidden=!!results.length
 if(results.length)selectResult(0)
}
function openSearch(){
 closeMenus()
 palette.showModal()
 query.value=''
 query.focus()
 search()
}
one('.hd-search').onclick=openSearch
one('.close-search').onclick=()=>palette.close()
palette.onclick=e=>{
 if(e.target.closest('a'))palette.close()
 if(e.target===palette){
  const r=palette.getBoundingClientRect()
  if(e.clientX<r.left||e.clientX>r.right||e.clientY<r.top||e.clientY>r.bottom)palette.close()
 }
}
query.oninput=search
query.onkeydown=e=>{
 if(e.key==='Enter')list.children[selection]?.click()
 if(['ArrowUp','ArrowDown'].includes(e.key)){
  e.preventDefault()
  selectResult(selection+(e.key==='ArrowUp'?-1:1))
 }
}
document.addEventListener('click',e=>{
 const a=e.target.closest('a[href^="#"]')
 if(a&&a.hash===location.hash){e.preventDefault();go()}
})
window.addEventListener('hashchange',go)
window.addEventListener('scroll',update,{passive:true})
window.addEventListener('resize',update)
window.addEventListener('keydown',e=>{
 if(e.key==='Escape')closeMenus()
 if((e.metaKey||e.ctrlKey)&&e.key.toLowerCase()==='k'&&!zoom.open){
  e.preventDefault()
  if(palette.open)palette.close()
  else openSearch()
 }
 if(palette.open||zoom.open||e.target.closest('input,button')||e.altKey||e.ctrlKey||e.metaKey||e.shiftKey)return
 if(e.key==='ArrowRight')one('.pg-next',active)?.click()
 if(e.key==='ArrowLeft')one('.pg-prev',active)?.click()
})
history.scrollRestoration='manual'
go()
