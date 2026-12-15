# 更新离线版

导读在 `site/overview.md`，正文在 `chapters/`。黄同学站从这里读取正文，按引用取用 `figures/` 和 `widgets/`。单页离线版由同一份正文生成，图片、组件和字体都内嵌在 `preview/index.html` 里。

用 Node.js 运行以下命令，工作目录为 `course/`。需要本地有黄同学站的 Git 仓库，且已在其 `web/` 下装好依赖。两个仓库默认放在同一目录下，路径不同时可用 `HTX_WEB` 指定站点的 `web/` 绝对路径。页面样式取自站点的 `origin/main`，也可用 `HTX_REF` 指定提交。

```sh
node src/illustrate.mjs
node src/components.mjs
node src/reader.mjs
```

第一条生成普通插图，第二条生成交互组件。只修改正文时运行最后一条即可。白板图单独保存在 `whiteboards/`，编辑后从 Excalidraw 导出同名 SVG 到 `figures/`，再生成离线版。

跨章链接写相对路径，例如 `[第 13 章](13-draw.md)`。主站会检查目标文件并生成站内地址。离线版把这些地址换成页内链接，部分案例还会按 `reader.mjs` 中的 `examples` 跳到具体小节。
