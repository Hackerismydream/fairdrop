import { readFileSync,writeFileSync,mkdirSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
process.chdir(fileURLToPath(new URL('../',import.meta.url)))
import {marked,siteTitle,siteStyles,favicon,header,sideBook,menuIcon,palette} from './site.mjs'
const chapters=[
 ["01", "how-to-learn", "业务和设计"],
 ["02", "setup", "业务和设计"],
 ["03", "requirements", "业务和设计"],
 ["04", "schema", "业务和设计"],
 ["05", "architecture", "业务和设计"],
 ["06", "store-crud", "第一版登记"],
 ["07", "drop-admin", "第一版登记"],
 ["08", "login", "第一版登记"],
 ["09", "real-name", "第一版登记"],
 ["10", "first-registration", "第一版登记"],
 ["11", "load-testing", "并发与公平"],
 ["12", "registration", "并发与公平"],
 ["13", "draw", "并发与公平"],
 ["14", "payment", "并发与公平"],
 ["15", "fcfs", "并发与公平"],
 ["16", "pickup", "并发与公平"],
 ["17", "ai-gateway", "AI 应用"],
 ["18", "ai-rule-check", "AI 应用"],
 ["19", "ai-moderation", "AI 应用"],
 ["20", "ai-fan-agent", "AI 应用"],
 ["21", "go-live", "上线与求职"],
 ["22", "resume", "上线与求职"],
 ["23", "pitch", "上线与求职"],
 ["24", "interview-questions", "上线与求职"]
]
const read=path=>readFileSync(path,'utf8')
const svg=file=>'data:image/svg+xml;base64,'+readFileSync(file).toString('base64')
const escape=s=>s.replaceAll('&','&amp;').replaceAll('"','&quot;').replaceAll('<','&lt;').replaceAll('>','&gt;')
const articles=chapters.map(([id,file,topic])=>{
 const [h1,...lines]=read('chapters/'+id+'-'+file+'.md').trim().split('\n')
 return {id,topic,title:escape(h1.slice(2)),lines}
})
const parts=[...new Set(articles.map(a=>a.topic))].map(topic=>({
 topic, list:articles.filter(a=>a.topic===topic)
}))
const contents=parts.map(({topic,list})=>`<div class="bk-group" id="book-part-${list[0].id}">
 <h3>${topic}</h3><ol>${list.map(({id,title})=>`<li><span class="sn-num">${id}</span><a href="#${id}">${title}</a></li>`).join('')}</ol></div>`).join('')
const [bookTitle,...intro]=read('site/overview.md').trim().split('\n')
articles.unshift({id:'book',title:bookTitle.slice(2),topic:'全书导读',lines:intro})
// 主站和仓库里的章节链接指向整章。单页版有稳定的小节编号，可以直接定位到例子。
const examples=new Map([
 ['登记后换码的例子','12-s3'],
 ['付款赶上关单的那一刻','14-s2'],
 ['普通切主演练','12-s4'],
 ['等消息确认的那三秒','12-s2'],
 ['小林换码的例子','12-s3'],
 ['代抽线索的复核','19-s3'],
 ['重新算一遍','13-s4'],
])
const pages=articles.map(({id,topic,title,lines},i)=>{
 const toc=[]
 let html=marked.parse(lines.join('\n'),{gfm:true})
   .replace(/<h2>(.*?)<\/h2>/g,(_,label)=>{
     const key=id+'-s'+(toc.length+1)
     toc.push('<li class="lv2"><a href="#'+key+'">'+label+'</a></li>')
     return '<h2 id="'+key+'">'+label+'<a class="h-anchor" aria-label="本节链接" href="#'+key+'">#</a></h2>'
   })
   .replace(/<p><img src="\.\.\/(figures\/[^"]+)" alt="([^"]*)"><\/p>/g,(_,file,alt)=>{
     // Excalidraw 导出的 SVG 可能只标了 viewBox，尺寸也可能带小数。
     const [,width,height]=read(file).match(/<svg\b[^>]*\bviewBox="0 0 ([\d.]+) ([\d.]+)"/)
     const w=Math.round(width),h=Math.round(height)
     const key=file.split('/')[1].split('.')[0]
     return '<figure id="'+key+'"><button type="button" aria-label="放大图示"><img src="'+svg(file)+'" width="'+w+'" height="'+h+'" alt="'+alt+'"></button></figure>'
   })
   .replace(/<p>:::widget widgets\/([\w-]+)\.html height=(\d+)<\/p>/g,(_,key,h)=>{
     const source=read('widgets/'+key+'.html')
     const name=source.match(/<title>(.+?)<\/title>/)[1]
     return '<iframe class="widget" id="'+key+'" title="'+name+'" height="'+h+'" srcdoc="'+escape(source)+'"></iframe>'
   })
   .replace(/<a href="(?:\.\.\/chapters\/)?(\d\d)-[\w-]+\.md">([^<]+)<\/a>/g,(_,num,label)=>{
     const target=examples.get(label) || num
     return '<a href="#'+target+'">'+label+'</a>'
   })
   .replaceAll('<a href="https://','<a target="_blank" rel="noopener noreferrer" href="https://')
 if(html.includes(':::widget')||html.includes('../figures'))throw Error('Unresolved figure or widget in '+id)
 const neighbor=(index,prev)=>{
   const go=articles[index]
   if(!go)return '<span></span>'
   const rel=prev?'prev':'next'
   return `<a class="pg pg-${rel}" href="#${go.id}" rel="${rel}">
     <span>${prev?'<kbd>←</kbd> 上一篇':'下一篇 <kbd>→</kbd>'}</span><b>${go.title}</b></a>`
 }
 const text=lines.filter(l=>!l.startsWith('![')&&!l.startsWith(':::widget')).join('\n')
 const minutes=Math.max(1,Math.round(text.replace(/```[\s\S]*?```/g,'').length/450))
 const group=parts.find(part=>part.topic===topic)
 const trail=group ? `<a href="#book-part-${group.list[0].id}">${topic}</a>` : topic
 return {
   article:`<article id="${id}" class="doc" hidden>
    <nav class="crumbs" aria-label="面包屑"><a href="#book">FairDrop</a><span class="sep">/</span>${trail}</nav>
    <h1>${title}</h1>
    <div class="doc-meta"><span>黄同学</span><span>约 ${minutes} 分钟读完</span><span class="tag is-member">${id==='book'?parts.length+' 部分 · '+chapters.length+' 章':'第 '+id+' 章'}</span>
      <span class="type-tools"><button aria-label="缩小字号" title="缩小字号" data-delta="-1">A−</button><button aria-label="放大字号" title="放大字号" data-delta="1">A+</button></span>
    </div>
    <div class="doc-body">${html}</div>${id==='book'?'<div class="bk-toc">'+contents+'</div>':''}
    <nav class="pager" aria-label="上一篇和下一篇">${neighbor(i-1,true)}${neighbor(i+1,false)}</nav>
   </article>`,
   toc:`<div class="section-list" data-page="${id}" hidden><ul>${toc.join('')}</ul><a class="otl-top" href="#${id}">回到顶部</a></div>`
 }
})
const chapterLinks=parts.map(({topic,list})=>`<li><details open>
  <summary><span>${topic}</span></summary><ul>${list.map(({id,title})=>`<li>
  <a class="sn-link" href="#${id}"><span class="sn-num">${id}</span><span class="sn-t">${title}</span></a></li>`).join('')}</ul>
</details></li>`).join('')
const doc=`<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>FairDrop · ${siteTitle}</title><link rel="icon" href="${favicon}">
<script>try{const theme=localStorage.getItem('htx:theme');if(theme==='light'||theme==='dark')document.documentElement.dataset.theme=theme}catch{}</script>
<style>${siteStyles}\n${read('src/reader.css')}</style></head>
<body>
${header}
<div class="reader" data-book="fairdrop">
 <input type="checkbox" id="side-open" hidden>
 <aside class="side" id="contents" aria-label="FairDrop 目录">
  ${sideBook(chapters.length)}
  <ul class="sn">${chapterLinks}</ul>
  <p class="sn-empty" hidden>没有匹配的篇目</p>
 </aside>
 <label class="side-scrim" for="side-open" aria-hidden="true"></label>
 <main class="read" id="main">
  <div class="read-bar"><button id="menu" class="read-bar-btn" aria-expanded="false" aria-controls="contents">${menuIcon}目录</button><span>FairDrop</span></div>
  ${pages.map(p=>p.article).join('')}
 </main>
 <aside class="otl" aria-label="此页内容"><p class="otl-title">本页</p>${pages.map(p=>p.toc).join('')}</aside>
</div>
<dialog id="zoom" aria-label="图示大图"><button aria-label="关闭大图">×</button><img alt=""></dialog>
${palette}
<script>${read('src/reader.js')}</script>
</body></html>`
mkdirSync('preview',{recursive:true})
writeFileSync('preview/index.html',doc)
console.log('FairDrop ·',chapters.length,'chapters,',doc.match(/<figure /g).length,'figures,',doc.match(/<iframe /g).length,'widgets')
