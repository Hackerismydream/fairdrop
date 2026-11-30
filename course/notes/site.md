# 上站写法

这门课放在黄同学的站上，地址是 `/fairdrop`。站点的内容管道（站点仓库 `web/` 下的 `npm run content`）直接读这个课程目录，读的时候检查章、图和组件的写法，有一处不合规，整个构建就停下，什么都不发布。这份文件写这些规则，写章、改组件之前先看一遍。规则是站点那边定的，站点改了规则，这里跟着改。

## 1. 哪些东西上站

| 目录或文件 | 上不上站 | 说明 |
|---|---|---|
| `chapters/` | 上 | 只读文件名是「数字-名字.md」的章。章名取正文的一级标题，章号取文件名前面的数字 |
| `figures/` | 只上正文引用到的图 | 某一章里写了 `![…](../figures/x.png)` 的图才发布，同目录的竖版 `x-m.png` 跟着发布。只认 png、jpg、webp、gif、svg |
| `widgets/` | 只上正文嵌进去的组件 | 某一章里写了 `:::widget widgets/x.html` 的组件才发布。`_shared/` 不单独发布，构建时抄进每个组件（第 3 节） |
| `site/` | 上，要站点登记 | 只在站上出现的页。放进来以后，还要站点在配置里登记才会出现在目录里。现在还没有这种页，目录也还没建 |
| `README.md` | 不上 | 书首页由站点生成。章里链到 `../README.md` 的，站上换成书首页 `/fairdrop` |
| `notes/`、`drafts/` | 不上 | 构建不读 |
| `figures/gen/`、`figures/prompts/`、`figures/src/` | 不上 | 出图用的，哪一层都不发布 |

这几个目录里的隐藏文件（名字以 `.` 开头）和符号链接，构建都不读。

站上的目录按章号分组：第 1、6、11、22、27 章各开始一组，分法写在站点的配置里。第四版目录把面试准备从第 24 章挪到第 27 章，站点配置要跟着改成 27。课程 README 改了分部，要告诉站点主人一起改。

## 2. 窄屏换竖版

站上 560px 及以下的宽度用竖版。章里的图写成 `![替代文字](../figures/06-layers.png)` 时，构建去同目录找 `06-layers-m.png`，找到了就生成：

```html
<picture><source media="(max-width: 560px)" srcset="/media/fairdrop/06-layers-m.png"><img src="/media/fairdrop/06-layers.png" alt="替代文字"></picture>
```

- 章里只写横版，竖版不用写。没有竖版的图，窄屏也用横版。
- 只认上面这一种写法：地址以 `../figures/` 开头，圆括号里只有地址。地址后面加了说明文字（`![图](../figures/x.png "标题")`）、地址前后有空格、手写 `<img src="../figures/x.png">` 的，图不发布也不换竖版，站上是坏图，构建不报错。

## 3. 交互组件

组件是 `widgets/` 下直接放的 `.html` 文件，文件名只用字母、数字、`_`、`-`。站上发布的是一个独立的 HTML：构建把它引的 `_shared/` 样式和脚本原样抄进去。`_shared/` 本身不上站，站上访问不到。

### 3.1 引 `_shared` 只有两种写法

```html
<link rel="stylesheet" href="_shared/theme.css">
<script src="_shared/player.js"></script>
```

- 文件可以放在 `_shared/` 的子目录里。属性顺序、单双引号、大小写随意；`./_shared/x.js`、`/media/fairdrop/widgets/_shared/x.js` 也认。
- 标签上别的属性（比如 `media`、`charset`）会留在抄进来的 `<style>`、`<script>` 上。
- `<script>` 放在它要用到的元素后面，一般放在 `</body>` 前。

### 3.2 会让构建失败的写法

| 写法 | 为什么不行 | 怎么改 |
|---|---|---|
| 引 `_shared` 脚本的 `<script>` 带 `defer`、`async` 或 `type="module"` | 抄进来以后脚本执行的时机会变 | 去掉这些属性，把 `<script>` 挪到用到的元素后面 |
| `_shared` 的文件里出现 `</script` 或 `</style`（不分大小写，JS、CSS 都查） | 抄进 HTML 以后，浏览器把它当成标签的结尾 | JS 字符串里写成 `'<\/script>'`；CSS 里不写这串字 |
| `_shared` 的 CSS 里，`url()`、`image-set()`、`@import` 指向 `data:`、`http(s)://` 以外的地址（相对路径、`/media/…`、`url(#id)` 都算） | 抄进组件以后，相对地址按组件的位置算，指不到原来的文件 | 图片照 3.3 写在组件自己的 `<style>` 里，或者换成 `data:`、站外地址；`url(#id)` 挪到组件自己的 `<style>` 里 |
| 除了 3.1 的两种标签，组件里还有地方指向 `_shared/`：`<img src>`、`<link rel="preload">`、`srcset`、`style` 属性、`image-set()`、`data-src` 都算 | `_shared/` 不上站，这些地址在站上打不开 | 图片照 3.3 的写法；样式、脚本用 3.1 的两种写法 |
| `_shared` 里引的文件不是 `.css`、`.js`，或者在隐藏目录里、是符号链接 | 只认普通的 `.css`、`.js` 文件 | 换成 `_shared/` 或它的普通子目录下的普通文件 |
| 用了 `<base href>` | 所有相对地址的位置都变了 | 删掉 `<base>` |

检查是从严的：任何属性值里、组件自己的 `<style>` 里，只要有一段像 `_shared/…` 的地址就报错，`alt`、`title` 这种文字属性和站外地址的查询参数（`?x=_shared/y`）也算。注释、`<script>` 里的代码、`<textarea>` 和 `<title>` 里的字不查，写示例没关系。

报错的一行写明是哪个组件、组件里原来写的地址、对应 `_shared` 里的哪个文件，冒号后面是原因和改法。

### 3.3 组件里用本书的图

图放进 `figures/`，章里和组件里各写一种地址：

| 写在哪 | 写法 |
|---|---|
| 章里 | `![替代文字](../figures/path.png)` |
| 组件里 | `url(/media/fairdrop/path.png)`，或者 `<img src="/media/fairdrop/path.png">` |

- 发布地址里没有 `figures/` 这一层，子目录照样保留：`figures/a/b.png` 发布成 `/media/fairdrop/a/b.png`。
- 组件里别写 `../figures/path.png`：在源目录里打得开，上站以后浏览器去请求 `/media/fairdrop/figures/path.png`，是 404。
- 这张图要在某一章的正文里引用过才会发布。只在组件里用、正文没用到的图，站上是坏图，构建不会提醒。

组件里指向下面这些地方的地址不查，原样保留：站内页面（`/fairdrop/06-store-crud`）、站点的公开文件（`/site.js`）、别的书的图（`/media/bud/…`）、站外地址、`data:`、`#锚点`、`?step=1`。不查也就不保证打得开，要自己点一遍。

## 4. 章节链接

章与章之间照常用文件名互链，在 GitHub 上看课程时点得通，构建时换成站上的地址。只认一种写法：

```markdown
下一章：[实名和资格](09-real-name.md)
每一章学完能做什么，见[课程目录](../README.md)。
```

- 直接写文件名，`./09-real-name.md` 也认。站上换成 `/fairdrop/09-real-name`；`../README.md` 换成书首页 `/fairdrop`。
- 整个链接（方括号、圆括号、地址）写在同一行里，不带 `#锚点`，地址后面不加说明文字。

下面这些写法会让构建失败，报错写明是哪个文件、第几行、链到哪里、怎么改：

| 写法 | 例子 | 怎么改 |
|---|---|---|
| 链到课程里没有的章 | `[第十三章](13-cache.md)` | 等那一章放进 `chapters/` 再加链接，之前只写章名 |
| 带锚点 | `[唯一索引](04-schema.md#二一步步写)`、`[目录](../README.md#目录)` | 去掉 `#…`。站上标题的锚点是 `s-1`、`s-2` 这样的编号，和 GitHub 上的对不上 |
| 带说明文字 | `[五](05-architecture.md "架构设计")` | 改成 `[五](05-architecture.md)` |
| 引用式 | `[五][arch]`，另有一行 `[arch]: 05-architecture.md` | 改成 `[五](05-architecture.md)`，删掉定义那一行。报错指向定义那一行 |
| 手写 `<a>` | `<a href="05-architecture.md">五</a>` | 改成 `[五](05-architecture.md)` |
| 别的写法 | 链接拆成两行、地址写成 `<05-architecture.md>`、圆括号里地址前后有空格、写成 `/fairdrop/05-architecture.md` | 改成写在一行里的 `[五](05-architecture.md)` |

代码块、行内代码、`<!-- -->` 注释里的写法算原文举例，不改写、不报错。站外地址、`#widget:…` 这种以 `#` 开头的地址、图片，不按章节链接处理。

## 5. 前置知识框

每章开头、一级标题下面写一个前置知识框，紧跟着是 `abstract` 提示框。第 02 章是这样写的：

```markdown
# 环境准备

<callout kind="info" title="前置知识">
[这门课怎么学](01-how-to-learn.md)，知道参考项目和你自己的工程是什么关系；会在终端里敲命令。
</callout>

<callout kind="abstract" title="这一章做什么">
……
</callout>
```

构建出来，前置知识框是：

```html
<div class="co co-info"><p class="co-title">前置知识</p><p><a href="/fairdrop/01-how-to-learn">这门课怎么学</a>，知道参考项目和你自己的工程是什么关系；会在终端里敲命令。</p>
</div>
```

- 框里写从哪一章要带过来什么，写法照 [style.md](style.md) 第 3 节：一个链接加一句话，只链接已经写好的章，没写的只写章名。链接照第 4 节写。
- 不需要前置的章，框里写「不需要。」，第 01 章就是这样。
- 标题写「前置知识」，框和 `abstract` 之间只隔一个空行。站上会把这两个框并成文章开头的一块；标题写了别的、或者中间隔了别的内容，就显示成两个单独的框，构建不报错。
- 框里不用英文双引号（style.md 第 6.1 节）。

第 01 到 10 章已经改成这样。第 12 章的新稿合进来时，开头改成前置知识框。

## 6. 改完怎么自查

改了章、图或组件以后，用站点的构建跑一遍。下面这条命令读你工作区里的课程，生成到一个新的临时目录，不碰站点正在用的 `web/.content/`：

```bash
out="$(mktemp -d)"
(cd ~/code/huangtongxue/web && FAIRDROP_ROOT=<你的工作区>/course HTX_CONTENT_OUT="$out/content" npm run content) > "$out/log" 2>&1
echo "退出码 $?"; grep -nE '^Error|fairdrop(：| 的)' "$out/log"; tail -n 1 "$out/log"
```

- `<你的工作区>` 换成工作区的绝对路径。
- 合格的样子：退出码 0，`grep` 什么都没打出来，最后一行是「内容生成好了：……」。
- 退出码不是 0：构建停了，`grep` 打出来的以 `Error:` 开头的那一行就是原因。组件和链接的问题照第 3、4 节改；提示框的问题（比如 predict 没有正好一个 `[x]`）照 style.md 第 6.1 节改。
- 退出码是 0、`grep` 却打出了行：这是警告，比如正文引用的图或组件不存在、不能发布。构建照样生成，但那张图或那个组件在站上是坏的，也要改。
- 想看某一章生成了什么，打开 `$out/content/pages/fairdrop/NN-xxx.visitor.json`，`html` 那一项就是这一章的正文。
- `HTX_CONTENT_OUT` 每次给一个新的空目录。构建会把这个目录整个换掉，原来里面的东西会被删掉；写成相对路径会生成到站点仓库里面。
- 不要去掉 `HTX_CONTENT_OUT`。只带 `FAIRDROP_ROOT`、不带它，会生成到站点的 `.content/`，本机的站点预览马上读到你工作区里还没合进 main 的稿子。
- 本机预览读的是不带这两个变量时生成的 `.content/`，课程从 `~/code/fairdrop/course` 读。合进 main、`~/code/fairdrop` 更新以后，在 `~/code/huangtongxue/web` 跑一次不带变量的 `npm run content`，预览才是新的。线上要等站点重新部署。
