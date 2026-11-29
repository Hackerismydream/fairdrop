export const meta = {
  name: 'fairdrop-build',
  description: 'fairdrop 按模块串行构建：每个模块实现 → 两个审查各看 diff → 修复 → 核对并快进合进 main，再推 origin main',
  phases: [
    { title: '实现', detail: '在独立工作区实现模块、跑全量测试、提交到 feat/<id>' },
    { title: '审查', detail: '正确性与并发、需求与安全两个视角各看 diff' },
    { title: '修复', detail: '处理 must-fix 和 should-fix' },
    { title: '合并', detail: '核对 must-fix 都已解决，rebase、全量测试、快进合并' },
  ],
}

const HOME = '~/code/fairdrop/docs/handoff'
const COMMON = `${HOME}/build/_common.md`
const specOf = (id) => `${HOME}/build/${id}.md`

const IMPL_SCHEMA = {
  type: 'object',
  properties: {
    ready: { type: 'boolean', description: '实现完成、全量测试通过、可以审查' },
    branch: { type: 'string' },
    head: { type: 'string' },
    summary: { type: 'string', description: '做了什么，关键设计决定和理由（简洁）' },
    tests: { type: 'string', description: '后端、前端、e2e 各跑了多少、结果' },
    acceptance: { type: 'array', items: { type: 'object', properties: { item: { type: 'string' }, status: { type: 'string', enum: ['done', 'partial', 'not-done'] }, evidence: { type: 'string' } }, required: ['item', 'status', 'evidence'] } },
    schemaChanges: { type: 'string', description: '对已有表的改动和新表，没有写「无」' },
    apiChanges: { type: 'string', description: '对已有接口的改动和新接口' },
    containersRecreated: { type: 'string' },
    benchSmoke: { type: 'string' },
    courseNotes: { type: 'string', description: '写课程的聊天需要同步的地方（被课程摘过的代码、改了的行为、改了的文档标题）' },
    deviations: { type: 'string', description: '和模块说明不一致的地方及理由' },
    openIssues: { type: 'string' },
  },
  required: ['ready', 'branch', 'head', 'summary', 'tests', 'acceptance', 'schemaChanges', 'apiChanges', 'courseNotes', 'deviations', 'openIssues'],
}

const REVIEW_SCHEMA = {
  type: 'object',
  properties: {
    summary: { type: 'string' },
    findings: {
      type: 'array',
      items: {
        type: 'object',
        properties: {
          severity: { type: 'string', enum: ['must-fix', 'should-fix', 'nit'] },
          file: { type: 'string' },
          line: { type: 'number' },
          problem: { type: 'string' },
          evidence: { type: 'string', description: '怎么确认的：读了哪段代码、跑了什么、看到什么' },
          fix: { type: 'string' },
        },
        required: ['severity', 'file', 'problem', 'evidence', 'fix'],
      },
    },
  },
  required: ['summary', 'findings'],
}

const FIX_SCHEMA = {
  type: 'object',
  properties: {
    fixed: { type: 'array', items: { type: 'string' } },
    notFixed: { type: 'array', items: { type: 'object', properties: { finding: { type: 'string' }, reason: { type: 'string' } }, required: ['finding', 'reason'] } },
    head: { type: 'string' },
    tests: { type: 'string' },
  },
  required: ['fixed', 'notFixed', 'head', 'tests'],
}

const MERGE_SCHEMA = {
  type: 'object',
  properties: {
    merged: { type: 'boolean' },
    unresolved: { type: 'array', items: { type: 'string' }, description: '还没解决的 must-fix；有的话不合并' },
    mainHead: { type: 'string' },
    commits: { type: 'array', items: { type: 'string' }, description: '合进 main 的提交，短哈希加标题' },
    tests: { type: 'string' },
    schemaChanges: { type: 'string' },
    apiChanges: { type: 'string' },
    courseNotes: { type: 'string' },
    containersRecreated: { type: 'string' },
    openIssues: { type: 'string' },
  },
  required: ['merged', 'unresolved', 'mainHead', 'commits', 'tests', 'schemaChanges', 'apiChanges', 'courseNotes', 'openIssues'],
}

const modules = (args && args.modules) || []
const deps = (args && args.deps) || {}
const failed = new Set((args && args.failed) || [])
const results = []

for (const id of modules) {
  const blockedBy = (deps[id] || []).filter((d) => failed.has(d))
  if (blockedBy.length) {
    log(`${id}：跳过，依赖 ${blockedBy.join('、')} 没有合进 main`)
    failed.add(id)
    results.push({ id, status: 'skipped', blockedBy })
    continue
  }

  log(`${id}：开始实现`)
  const impl = await agent(`你负责实现 fairdrop 的模块「${id}」。

先完整读两份文件：
1. ${COMMON}：所有模块通用的规则（工作区、合并、docker、密钥、个人项目的限制）。必须遵守。
2. ${specOf(id)}：这个模块的任务说明、验收标准、要交付的脚本、要支撑的简历条目。

然后：
- 在 ~/.cache/fairdrop-wt/${id} 建工作区和分支 feat/${id}（基于最新的本地 main）。已经存在就接着上次的进度做。
- 按任务说明把模块做完整：代码、测试、前端页面、迁移、文档、CHANGELOG、冒烟脚本。验收标准逐条做到。说明里留给你选的设计，选定以后写进文档和报告，说明理由。
- 做完跑全量：后端 make test（带 MVN_ARGS='-s ~/.cache/fairdrop-maven/settings.xml'），前端 make web-test，改了页面再跑 e2e。全部通过以后，提交到 feat/${id}。
- **不要合并进 main**。后面会有人独立审查你的 diff，再决定合不合。
- 如果有做不完或测不过的部分，ready 填 false，把卡在哪里写清楚。

报告要简洁、具体，不要贴大段代码。`, { label: `impl:${id}`, phase: '实现', schema: IMPL_SCHEMA, effort: 'high' })

  if (!impl || !impl.ready) {
    log(`${id}：实现没有完成，不审查、不合并`)
    failed.add(id)
    results.push({ id, status: 'impl-failed', impl })
    continue
  }

  const diffCmd = `git -C ~/code/fairdrop diff $(git -C ~/code/fairdrop merge-base main feat/${id}) feat/${id}`
  const reviewBase = `你在审查 fairdrop 模块「${id}」的实现。实现者的说明你看不到，只看代码。

先读：
- ${COMMON}：通用规则；
- ${specOf(id)}：这个模块的任务说明和验收标准。

改动在分支 feat/${id} 上，工作区是 ~/.cache/fairdrop-wt/${id}。看 diff 用：
${diffCmd}
需要看上下文，就去工作区读完整的文件。

**不要改任何文件，也不要提交。** 要验证某个怀疑，可以在工作区里跑单个测试或写临时测试，跑之前先拿 compose 锁（Makefile 里的 lock 目标；还没有锁的话就直接跑），跑完把临时文件删掉。

只报真正的问题，每条都要写出证据：读了哪段代码，或者跑了什么、看到了什么。没有把握的不报。
- must-fix 只留给这几类：会出错、会丢数据、有并发问题、有安全漏洞、违反了通用规则、验收标准没做到、把已有行为改坏了；
- should-fix 是值得修、但不修也能合的；
- nit 是小毛病。`

  const [revA, revB] = await parallel([
    () => agent(`${reviewBase}

## 你的视角：正确性、并发和数据
- 事务边界、条件更新、唯一索引、幂等，在并发、重试、重复消息下还成立吗？
- 失败路径：超时、进程被 kill、Redis 切主、MQ 重投、库写失败，状态会不会卡住或不一致？补偿和对账能不能兜住？
- 迁移：在新卷和旧卷上都对吗？能重复执行吗？schema.sql 和 test-drop-tables.sql 一致吗？
- 测试：真的测到了要测的东西吗？有没有永远会过的断言、依赖时间先后的不稳定断言、测完没清理的状态？
- 原来的功能（三种确认模式、核对模式、已有接口）有没有被改坏？
- 压测和演练脚本：口径和模块说明里的指标定义对得上吗？对照组公平吗？结果目录约定对吗？`, { label: `review:correctness:${id}`, phase: '审查', schema: REVIEW_SCHEMA, effort: 'high' }),
    () => agent(`${reviewBase}

## 你的视角：需求、安全和交付
- 验收标准逐条核对：每一条做到了吗，证据在哪？
- 鉴权：新接口的权限对吗（/api/admin 只给 ADMIN，公开接口标 @PublicApi，用户只能看到自己的数据）？有没有鉴权测试，覆盖了匿名、普通用户和路径绕过写法吗？
- 个人项目的限制：新增内容里有没有公司名、公司邮箱、内网源、本机绝对路径、密钥？新依赖是不是只来自 Maven Central 和 registry.npmjs.org？DeepSeek key 有没有进文件、日志或提交？
- 文档：README「已实现」「计划中」、docs、CHANGELOG 和代码一致吗？测试数在 README.md、docs/testing.md、docs/frontend.md 三处一致吗？有没有写没测过的数？有没有金句、「不是 A，而是 B」这类对照句？course/ 有没有被改？
- 前端：页面能用吗？有没有假数据或占位？错误和空状态处理了吗？
- 面试：这个模块撑的简历条目（见模块说明最后几节），设计能接住列出来的追问吗？哪里一问就穿？`, { label: `review:spec:${id}`, phase: '审查', schema: REVIEW_SCHEMA, effort: 'high' }),
  ])

  const allFindings = [...((revA && revA.findings) || []), ...((revB && revB.findings) || [])]
  const actionable = allFindings.filter((f) => f.severity === 'must-fix' || f.severity === 'should-fix')
  const mustCount = allFindings.filter((f) => f.severity === 'must-fix').length
  log(`${id}：审查发现 must-fix ${mustCount} 条，should-fix ${actionable.length - mustCount} 条`)

  let fixReports = []
  let merge = null
  let pending = actionable
  for (let round = 1; round <= 3; round++) {
    if (pending.length) {
      const fix = await agent(`你负责处理 fairdrop 模块「${id}」审查发现的问题。

先读：
- ${COMMON}：通用规则；
- ${specOf(id)}：这个模块的任务说明。

工作区是 ~/.cache/fairdrop-wt/${id}，分支是 feat/${id}。

要处理的问题（JSON）：
${JSON.stringify(pending, null, 1)}

- must-fix 必须修。修之前先确认问题确实存在，确认不存在就写进 notFixed，附上证据。
- should-fix 默认也修；不修要写理由。
- 修完跑全量测试（后端 make test 带 MVN_ARGS='-s ~/.cache/fairdrop-maven/settings.xml'，前端 make web-test，动了页面就跑 e2e），全部通过后提交到 feat/${id}。
- **不要合并进 main。**`, { label: `fix:${id}:${round}`, phase: '修复', schema: FIX_SCHEMA, effort: 'high' })
      fixReports.push(fix)
    }

    const mustNow = pending.filter((f) => f.severity === 'must-fix')
    merge = await agent(`你负责 fairdrop 模块「${id}」的最后一步：先核对，再合并。

先读：
- ${COMMON}：通用规则，尤其是「合并」一节；
- ${specOf(id)}：这个模块的任务说明和验收标准。

工作区是 ~/.cache/fairdrop-wt/${id}，分支是 feat/${id}。

1. **核对 must-fix。** 下面是审查提出的 must-fix，以及修复的报告。逐条去代码里确认真的解决了，不要只看报告。修复说「问题不存在」的，你自己判断这个说法对不对。
   must-fix：${JSON.stringify(mustNow, null, 1)}
   修复报告：${JSON.stringify(fixReports[fixReports.length - 1] || null, null, 1)}
   有没解决的，把它写进 unresolved，merged 填 false，**不要合并**，然后结束。
2. **核对通用规则。** 对 main 到 feat/${id} 的新增内容 grep 一遍：公司名、公司邮箱、内网源、本机绝对路径、密钥。有命中也算 unresolved。
3. 都没问题，就按「合并」一节做：rebase 到最新的 main，跑全量测试（后端、前端，动了页面就跑 e2e），然后 git -C ~/code/fairdrop merge --ff-only feat/${id}，再 git -C ~/code/fairdrop push origin main（被拒就先 pull --ff-only 再推，不用 force）。合并后删掉工作区，分支保留。
4. 报告里写清楚：合进 main 的提交列表、合并后的 main HEAD、测试数，以及给写课程那个聊天看的东西：对已有表和接口的改动、新表、新接口、改了的行为、被课程摘过的代码有没有变、改了的文档标题。`, { label: `merge:${id}:${round}`, phase: '合并', schema: MERGE_SCHEMA, effort: 'high' })

    if (merge && merge.merged) break
    const unresolved = (merge && merge.unresolved) || []
    if (!merge || !unresolved.length) break
    log(`${id}：第 ${round} 轮后还有 ${unresolved.length} 条没解决，再修一轮`)
    pending = unresolved.map((u) => ({ severity: 'must-fix', file: '', problem: u, evidence: '合并前核对时发现没解决', fix: '' }))
  }

  if (merge && merge.merged) {
    log(`${id}：已合进 main（${merge.mainHead}）`)
    results.push({ id, status: 'merged', merge, findings: { must: mustCount, should: actionable.length - mustCount }, implSummary: impl.summary, deviations: impl.deviations, benchSmoke: impl.benchSmoke })
  } else {
    log(`${id}：没有合并`)
    failed.add(id)
    results.push({ id, status: 'not-merged', merge, findings: allFindings.filter((f) => f.severity === 'must-fix') })
  }
}

return { run: args && args.run, results, failed: [...failed] }
