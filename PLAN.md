# 开发计划 — 端侧语音座舱助手 Demo

> 本项目在 AsrDemo 初代 **Zipformer 流式 ASR**(RTF≈0.2)之上,叠加 **DeepSeek Function Calling** Agent 层,
> 跑通「语音转写 → 意图识别 → 工具调用 → 执行反馈」端云协同链路。规格见 `AGENT.md`。
>
> ⚠️ 个人学习性 Demo:工具为内存状态机模拟、非真实车机,只验证链路打通,不代表量产能力。

## 愿景

用一条可演示的真机链路证明端云协同价值:端侧低延迟 ASR + 云端强意图理解 + 本地兜底健壮性。

## 当前基线(已就绪)

| 项 | 端 | 状态 |
|---|---|---|
| Zipformer 流式 ASR(sherpa-onnx v1.13.2,RTF≈0.2,边说边出字) | client | ✅ 沿用 AsrDemo 初代,真机已验证 |
| 标点恢复(CT-Transformer)+ 文本后处理(大小写/中英空格) | client | ✅ |
| 实时 RTF 显示 | client | ✅ |
| `RECORD_AUDIO` 权限 | client | ✅ |
| LangGraph ReAct 图 + DeepSeek bind_tools + 9 工具 + 车辆状态机 | server | ✅ 复用个人 Python 项目,`smoke_test.py` 纯文本冒烟可跑 |
| FastAPI `/health`、`/chat`(text → reply+轨迹+状态增量) | server | ✅ |
| client→server HTTP 接入 / 本地兜底 / UI 三类卡片 | client | ⬜ 待建 |

> 注:AAR 与模型按 `.gitignore` 不入库,首次构建需按 `AGENT.md` 取回。
> server 的 9 工具、多意图、越界拒绝在 Python 侧已就绪,client 侧只需把定稿文本送过去并渲染结果。

## 里程碑

### Phase 0 — 工程准备(配置,无业务代码)

- [ ] `local.properties` 加 `SERVER_BASE_URL`;`build.gradle.kts` 注入 `BuildConfig.SERVER_BASE_URL`,开启 `buildConfig = true`。
- [ ] `AndroidManifest.xml` 加 `<uses-permission android:name="android.permission.INTERNET"/>`。
- [ ] version catalog 加 OkHttp 4.12.0;`client/app/build.gradle.kts` 加依赖。
- [ ] 取回 AAR + ASR/标点模型,跑通现有 ASR 基线一次(确认基线未坏)。
- [ ] server:`pip install -r requirements.txt`、`cp .env.example .env` 填 deepseek 密钥、`python smoke_test.py` 全绿、`uvicorn` 起服务。

**验收**:client 能编译安装、录音出字 + RTF 正常、`BuildConfig.SERVER_BASE_URL` 可读到;server `smoke_test.py` 全部用例通过、`/health` 返回 ok。

### Phase 1 — client 接 server,单指令打通(MVP)

- [ ] `agent/AgentApiClient.kt`:OkHttp `POST {SERVER_BASE_URL}/chat`,body `{"text": ...}`,
      解析 `{reply, tool_calls[], changes[]}`;连接 3s / 读取 8s 超时。
- [ ] `MainActivity.kt`:endpoint 定稿整句文本 → `AgentApiClient` → 结果上屏(先复用现有卡片)。

**验收**:说"导航去天府广场",真机走通 端侧 ASR → POST server → DeepSeek 工具执行 → 自然语言反馈上屏,server 端 VEHICLE 状态被改写。

### Phase 2 — 多意图 / 越界在真机验证

- [ ] 自建小批量口述用例:正常 / 多意图 / 越界,真机走 server 链路记录命中情况。
- [ ] 校核 server 返回的 `tool_calls[]` 与 `changes[]` 在 client 正确呈现。

**验收**:"开空调到 24 度再把车窗降一半" 真机拆成 2 次工具调用并回显;"打开天窗" 被明确拒绝、不乱调。
(注:多意图与越界拒绝逻辑已在 server 实现,本阶段是端到端真机验证而非新建逻辑。)

### Phase 3 — 本地兜底 + UI 三类卡片 + 可观测

- [x] `agent/LocalIntentFallback.kt`:全部 9 个工具高频单意图关键词/正则兜底(与 `tools.py` 对齐)。
- [ ] `AgentApiClient` 超时或异常 → 自动切 `LocalIntentFallback`,断网可用。
- [ ] UI 区分三类卡片:用户话术 / 工具调用(名+参数+结果) / 助手反馈。
- [ ] 同屏显示端侧 ASR RTF 与一次云端往返耗时。
- [ ] 飞行模式下验证断网兜底可用。

**验收**:断网时核心指令仍能本地命中执行;UI 清晰展示链路各段与耗时。

### Phase 4 — 补齐与收尾(可选)

- [x] client 兜底覆盖面:已补齐至 server 全部 9 工具(多意图/越界仍依赖云端)。
- [ ] 录一段演示 GIF / 截图;更新 `README` 与简历项目条目。
- [ ] (可选)端侧轻量意图模型替代部分云端调用,做纯离线对比。

## 项目结构

```
asr-agent/
├── AGENT.md                 # 项目规格(端云协同 + 工具契约)
├── PLAN.md                  # 本开发计划
├── client/                  # Android(端侧 ASR + UI + 兜底)
│   └── app/src/main/java/com/example/asrdemo/
│       ├── MainActivity.kt          # 现有,Phase 1 接线送 server
│       ├── SherpaAsrEngine.kt       # 现有
│       ├── TextPostProcessor.kt     # 现有
│       └── agent/                   # 新增(Phase 1+)
│           ├── AgentApiClient.kt      # OkHttp POST /chat
│           └── LocalIntentFallback.kt # 断网兜底(Phase 3)
└── server/                  # Python(LangGraph + DeepSeek + 模拟车控)✅ 已就绪
    ├── app.py / smoke_test.py / requirements.txt / .env.example
    └── agent/{tools,llm,state,graph,memory}.py
```

## 状态汇总

- [x] client ASR 流式基线就绪(Zipformer,RTF≈0.2)。
- [x] server 全量就绪(LangGraph + DeepSeek + 9 工具 + FastAPI,`smoke_test.py` 可跑)。
- [ ] **下一步**:Phase 0 工程准备(`SERVER_BASE_URL` 注入 + INTERNET 权限 + OkHttp;server 起服务),再做 Phase 1 client 接 server MVP。
