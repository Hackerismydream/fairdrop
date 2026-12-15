// Build against one known Git tree. The working checkout can have edits or be behind main.
import {execFileSync} from 'node:child_process'
import {readFileSync} from 'node:fs'
import {stripTypeScriptTypes} from 'node:module'
import {resolve} from 'node:path'
import {pathToFileURL} from 'node:url'

const web = process.env.HTX_WEB
  ? pathToFileURL(resolve(process.env.HTX_WEB)+'/')
  : new URL('../../../../../huangtongxue/web/',import.meta.url)
const git = (...args)=>execFileSync('git',args,{cwd:web,maxBuffer:4*1024*1024})
const ref = process.env.HTX_REF || 'origin/main'
const rev = git('rev-parse','--verify',ref+'^{commit}').toString().trim()
const source = name=>git('show',rev+':web/'+name)
const asset = name=>source('public/mascot/'+name).toString('base64')
const site = stripTypeScriptTypes(source('lib/site.ts').toString())
const {NAV,SITE} = await import('data:text/javascript;base64,'+Buffer.from(site).toString('base64'))
const origin = 'https://huangtongxueh.com'
const file = path=>new URL(path,web)
export const {marked}=await import(file('node_modules/marked/lib/marked.esm.js'))
export const siteTitle = SITE.title
export const favicon = 'data:image/png;base64,'+asset('htx-icon-64.png')
const avatar = 'data:image/webp;base64,'+asset('htx-avatar.webp')
const styleFiles = [...source('app/layout.tsx').toString().matchAll(/import ['"]\.\/(.+?\.css)['"]/g)].map(match=>match[1])
if(!styleFiles.includes('paper.css'))throw Error('Missing paper.css in '+ref+' at '+rev)
console.log('huangtongxue',ref,rev.slice(0,10),styleFiles.join(', '))

// Noto Serif SC 5.3.2, regular. Only headings and book titles use the serif face.
const fonts = 'node_modules/@fontsource/jetbrains-mono/'
const local = name=>new URL('./fonts/'+name,import.meta.url)
function face(family,weight,path){
  const data=readFileSync(path).toString('base64')
  return `@font-face{font-family:"${family}";font-weight:${weight};font-display:swap;src:url(data:font/woff2;base64,${data}) format("woff2")}`
}
export const siteStyles = [
  '/* '+readFileSync(file(fonts+'LICENSE'),'utf8')+' */',
  ...[400,500,700].map(n=>face('JetBrains Mono',n,file(fonts+'files/jetbrains-mono-latin-'+n+'-normal.woff2'))),
  '/* '+readFileSync(local('OFL-NotoSerifSC.txt'),'utf8')+' */',
  face('Noto Serif SC',400,local('chinese-simplified.woff2')),
  face('Noto Serif SC',400,local('latin.woff2')),
  ...styleFiles.map(name=>source('app/'+name).toString().replace(/\/\*[\s\S]*?\*\//g,''))
].join('\n').replace(/[ \t]+$/gm,'')

const icon = body=>`<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" aria-hidden="true">${body}</svg>`
export const searchIcon=icon('<circle cx="11" cy="11" r="7"/><path d="M20 20l-3.5-3.5"/>')
export const menuIcon=icon('<path d="M4 7h16M4 12h16M4 17h16"/>')
const theme=`<button type="button" class="theme-btn" aria-label="切换深色和浅色" title="切换深色和浅色">
  <span class="i-sun"><svg viewBox="0 0 16 16" width="16" height="16" aria-hidden="true"><path fill="currentColor" d="M5 5h6v6H5zM7 0h2v3H7zM7 13h2v3H7zM0 7h3v2H0zM13 7h3v2h-3zM2 2h2v2H2zM12 2h2v2h-2zM2 12h2v2H2zM12 12h2v2h-2z"/></svg></span>
  <span class="i-moon"><svg viewBox="0 0 16 16" width="16" height="16" aria-hidden="true"><path fill="currentColor" d="M6 1h5v1h2v1h1v1H9v1H8v6h1v1h5v1h-1v1h-2v1H6v-1H4v-1H3v-1H2V9H1V6h1V4h1V3h1V2h2z"/></svg></span>
</button>`
const brand=`<a class="brand" href="${origin}/" target="_blank" rel="noopener noreferrer" aria-label="${SITE.title} 首页">
  <span class="brand-face" aria-hidden="true"><img src="${avatar}" alt="" width="30" height="30"></span><span class="brand-name">${SITE.title}</span><span class="brand-cn">${SITE.cn}</span></a>`
const navigation=NAV.map(([href,name])=>`<a href="${origin}${href}" target="_blank" rel="noopener noreferrer"${href==='/courses'?' aria-current="page"':''}>${name}</a>`).join('')

export const header = `
<a href="#main" class="skip">跳到正文</a>
<input type="checkbox" id="nav-open" hidden>
<header class="hd">
  <div class="hd-in">
    <button class="hd-menu" aria-label="打开导航" aria-controls="drawer" aria-expanded="false">${menuIcon}</button>
    ${brand}
    <nav class="hd-nav" aria-label="主导航">${navigation}</nav>
    <div class="hd-util">
      <button class="hd-search" type="button" aria-haspopup="dialog" aria-label="搜索本书">${searchIcon}<span>搜索</span><kbd class="hd-kbd">⌘ K</kbd></button>
      <a class="hd-login" href="#book">导读</a>
      <a class="hd-vip" href="#book-s3"><span>目录</span></a>
      ${theme}
    </div>
  </div>
  <div class="read-progress" aria-hidden="true"><i id="progress"></i></div>
</header>
<label class="nav-scrim" for="nav-open" aria-hidden="true"></label>
<nav id="drawer" class="nav-drawer" aria-label="手机导航">${brand}${navigation}</nav>`
export const sideBook = count => `<a class="side-book" href="#book">
  <b>FairDrop</b><em>${count} 篇 · 后端项目</em>
</a>
<div class="side-prog" hidden><span class="pxbar"><i></i></span><em></em></div>
<label class="sn-filter">${searchIcon}<input type="search" placeholder="在本书里找" aria-label="筛选目录"></label>`
export const palette = `<dialog id="palette" class="pal-box" aria-label="搜索本书">
  <div class="pal-in">${searchIcon}<input type="search" placeholder="搜章节、正文" aria-label="搜索章节和正文" autocomplete="off" autofocus><button class="close-search" aria-label="关闭搜索"><kbd>Esc</kbd></button></div>
  <div class="pal-list" role="listbox" aria-label="匹配章节"></div>
  <div class="pal-empty" hidden>没有找到相关章节</div><div class="pal-foot"><span><kbd>↑</kbd> <kbd>↓</kbd> 选择</span><span><kbd>↵</kbd> 打开</span><a class="pal-all" href="#book-s3">全书目录 →</a></div>
</dialog>`
