# AGENT.md — 端侧语音座舱助手 Demo 规格

> 端云协同语音座舱助手 Demo,分 **client(Android)+ server(Python)** 两端:
> 端侧 Zipformer 流式 ASR(RTF≈0.2)负责低延迟转写,服务端 LangGraph + DeepSeek(OpenAI 兼容
> Function Calling)负责意图识别与工具路由,客户端本地规则兜底保证断网可用。
> 本文档供 AI Agent / 开发者快速理解项目。开发路线见 `PLAN.md`。
>
> ⚠️ 诚实边界:这是**个人学习性 Demo**。工具均为**内存状态机模拟**,非真实车机;
> 仅验证「语音转写 → 意图识别 → 工具调用 → 执行反馈」链路在 Android 真机跑通,不代表量产能力。

## 项目概述

- **目标**:在高性能 Android 设备(骁龙 888 / arm64-v8a)上,用语音驱动一组模拟座舱原子能力。
- **包名**:`com.example.asrdemo`
- **基础**:复用 AsrDemo 初代 **Zipformer 流式方案**(sherpa-onnx,RTF≈0.2,边说边出字),
  而非 Qwen3-ASR 整句方案(RTF 1.4–2.2,过慢,不适合实时交互)。
- **新增**:在 ASR 之上叠加 Agent 层(DeepSeek Function Calling + 本地兜底)。

## 架构:端云协同

```
┌─────────────────────────── client (Android) ───────────────────────────┐
 麦克风 → AudioRecord (16kHz mono PCM16, 100ms/帧)
   └─ SherpaAsrEngine.feed()  Zipformer 流式 ASR (RTF≈0.2, 边说边出字)
       └─ endpoint 定稿整句文本 (停顿 1.0s / 静音 2.4s / 最长 20s)
           ├─ 在线 → AgentApiClient: POST /chat {"text": ...}  ──HTTP──┐
           └─ 断网/超时 → LocalIntentFallback 规则匹配 → 本地执行     │
└──────────────────────────────────────────────────────────────────┼──────┘
                                                                     │
┌─────────────────────────── server (Python) ───────────────────────▼──────┐
 FastAPI /chat → LangGraph ReAct 图
   └─ agent_node → DeepSeek (bind_tools, function calling)
       ├─ 有 tool_calls → tools_node 执行模拟原子能力(改 VEHICLE 状态)→ 回填 → 二轮 → 自然语言回复
       └─ 无 tool_calls → 直接自然语言回复(闲聊 / 越界诚实拒绝)
   └─ 返回 {reply, tool_calls[], changes[]}
└────────────────────────────────────────────────────────────────────────┘
   client 收到响应 → UI:用户话术 / 工具调用 / 助手反馈 三类卡片 + ASR RTF + 往返耗时
```

**分工理由**
- **client 端侧 ASR**:低延迟、离线、保护隐私(音频不出设备,只上传文本)。
- **server 云端 Agent**:LangGraph + DeepSeek 强意图理解、Function Calling 成熟,免去端侧大模型的内存/RTF 代价;**直接复用个人 Python 项目的 9 个工具与车辆状态机**。
- **client 本地兜底**:断网或服务端不可用时,全部 9 个工具的高频单意图仍能规则命中执行。

## 技术栈(版本已锁定)

| 组件 | 版本 | 说明 |
|---|---|---|
| Gradle | 9.4.1 | |
| AGP | 9.2.1 | 内置 Kotlin,勿单独 apply `kotlin-android` |
| Kotlin | 2.2.10 | `kotlin-compose` 插件 |
| Compose BOM | 2026.02.01 | |
| JDK | JBR 21 | |
| sherpa-onnx | v1.13.2 | 官方 AAR,放 `app/libs/`(不入库) |
| OkHttp | 4.12.0 | DeepSeek HTTP 调用(待加入 version catalog) |
| compileSdk / targetSdk | 36 / 36 | |
| minSdk | 24 | |
| ABI | arm64-v8a | 仅打一个 ABI 缩小 APK |

## 代码结构

```
asr-agent/
├── client/                          # Android(端侧 ASR + UI + 兜底)
│   └── app/src/main/java/com/example/asrdemo/
│       ├── MainActivity.kt          # Compose UI + AudioRecord;endpoint 定稿文本 → server
│       ├── SherpaAsrEngine.kt       # 【现有】sherpa-onnx:OnlineRecognizer + OfflinePunctuation
│       ├── TextPostProcessor.kt     # 【现有】大小写 / 中英边界空格 / 标点润色
│       └── agent/                   # 【新增】客户端 Agent 接入
│           ├── AgentApiClient.kt    # OkHttp:POST /chat,解析 {reply, tool_calls, changes}
│           └── LocalIntentFallback.kt  # 断网/超时兜底:正则/关键词 → 本地命中
└── server/                          # Python(LangGraph + DeepSeek + 模拟车控)
    ├── app.py                       # 【新增】FastAPI:/health、/chat(text → reply+轨迹)
    ├── smoke_test.py                # 【新增】纯文本冒烟测试(车控/导航/媒体/多意图/越界)
    ├── requirements.txt             # 【新增】langgraph / langchain-openai / fastapi / uvicorn
    ├── .env.example                 # OPENAI_API_KEY / OPENAI_BASE_URL / COCKPIT_MODEL
    └── agent/
        ├── tools.py                 # 9 个 @tool + VEHICLE 状态机
        ├── llm.py                   # 【复用·原样】ChatOpenAI(deepseek)bind_tools
        ├── state.py                 # 【复用·改】入口 transcript(去掉 audio_path)
        └── graph.py                 # 【复用·改】去掉 asr 节点,START→agent→tools 闭环
```

> **复用说明**:`tools.py`、`llm.py` 原样取自个人 Python 项目(`phase3-agent/agent/`);
> `state.py`、`graph.py` 仅做一处结构性改动——**移除 ASR 节点**(ASR 已下沉到 Android 客户端),
> 图入口从音频路径改为转写文本。`asr.py`(Qwen3-ASR ONNX 封装)**不再服务端使用**,故未迁入。

### server Agent 职责

- **tools.py**:9 个 `@tool` 装饰的模拟原子能力 + 模块级 `VEHICLE` 字典(模拟车机 ECU 内存);
  LangChain 自动从类型注解 + docstring 抽 JSON Schema 供 function calling。
- **llm.py**:`ChatOpenAI`(OpenAI 兼容,指向 deepseek)`.bind_tools(ALL_TOOLS)` 单例,`temperature=0` 稳定意图→工具映射。
- **graph.py**:ReAct 图 `START → agent → (tools ↔ agent)* → END`;支持单句多意图(一次多个 tool_calls 顺序执行)。
- **app.py**:FastAPI 包一层 HTTP;`/chat` 收 `{text}`,返回 `{reply, tool_calls[], changes[]}`。

### client Agent 职责

- **AgentApiClient**:OkHttp `POST {SERVER}/chat`,3s 连接 / 8s 读取超时;超时或异常 → 切兜底。
- **LocalIntentFallback**:对 server 全部 9 个工具的高频单意图做关键词/正则匹配,断网可用(返回话术/参数与 `tools.py` 对齐)。

### 工具集(server 端,对齐个人 Python 版的 9 个模拟原子能力)

| 工具(实际函数名) | 参数 | 模拟行为 |
|---|---|---|
| `set_climate_temperature` | `temperature` 16–32 | 空调温度 |
| `set_climate_power` | `on` true/false | 空调开关 |
| `control_window` | `position`(主驾/副驾/左后/右后/全部)/ `open_percent` 0–100 | 车窗开度 |
| `set_seat_heating` | `seat`(主驾/副驾)/ `level` 0–3 | 座椅加热 |
| `navigate_to` | `destination` | 导航目的地 |
| `find_nearby` | `category`(加油站/充电站/餐厅…) | 查找 POI(模拟) |
| `media_play` | `query` | 播放媒体 |
| `set_media_volume` | `volume` 0–100 | 媒体音量 |
| `media_pause` | — | 暂停播放 |

> **越界诚实拒绝**:对天窗、天气、不支持的硬件等指令,LLM 不幻觉调用,由 system prompt 约束明确告知"只能处理车控/导航/媒体类指令"。
> 客户端兜底已覆盖全部 9 工具的高频单意图;多意图/复杂表述/越界判断断网时仍依赖云端。

## 配置与密钥

- **DeepSeek API key 在 server 端**(不在 Android):`server/.env` 写 `OPENAI_API_KEY=sk-xxx`
  (`OPENAI_BASE_URL=https://api.deepseek.com`、`COCKPIT_MODEL=deepseek-chat`),由 `agent/llm.py` 读取。
  音频与密钥都不出端:client 只上传文本,LLM 调用在 server 完成。
- **client 端服务地址**:server 的 `http://<host>:8000` 写入 `local.properties` 的 `SERVER_BASE_URL=...`,
  经 `build.gradle.kts` 注入 `BuildConfig.SERVER_BASE_URL`,运行时由 `AgentApiClient` 读取。
- 新增权限:`AndroidManifest.xml` 加 `<uses-permission android:name="android.permission.INTERNET"/>`(及 ASR 已有的 `RECORD_AUDIO`)。

## 构建与部署

### server(Python)

```bash
cd server
python -m venv .venv && source .venv/bin/activate   # Windows: .venv\Scripts\activate
pip install -r requirements.txt
cp .env.example .env        # 填 OPENAI_API_KEY(deepseek)
python smoke_test.py        # 纯文本冒烟,无需客户端/音频
uvicorn app:app --host 0.0.0.0 --port 8000
```

### client(Android)

```bash
cd client
# 1) 取回 sherpa-onnx AAR(不入库)
curl -L -o app/libs/sherpa-onnx-1.13.2.aar \
  https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.13.2/sherpa-onnx-1.13.2.aar

# 2) 放置 ASR 模型(mobile 版)到 app/src/main/assets/
#    sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20/
#      encoder-epoch-99-avg-1.int8.onnx / decoder-epoch-99-avg-1.onnx / joiner-epoch-99-avg-1.int8.onnx / tokens.txt
# 3) 放置标点模型到 app/src/main/assets/punct-ct-transformer-zh-en/model.int8.onnx

# 4) 配置 server 地址(不入库)
echo "SERVER_BASE_URL=http://192.168.x.x:8000" >> local.properties

# 5) 构建并安装
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.example.asrdemo/.MainActivity
```

## 关键设计

- **流式优先**:partial 文本实时刷新保证体感;仅对 endpoint 定稿整句送 Agent,避免半句误触发工具。
- **音频不出端**:仅文本上传云端,音频留在设备。
- **多轮回填**:工具执行结果以 `role=tool` 回填,由 LLM 生成贴合上下文的自然语言反馈。
- **可降级**:云端不可用时核心指令走本地兜底,体现端云协同的健壮性。
- **可观测**:UI 同时显示端侧 ASR RTF 与一次云端往返耗时,用于演示链路各段开销。

## 现状与下一步

- ✅ **client 基础**:Zipformer 流式 ASR + 标点 + RTF 显示(沿用 AsrDemo 初代,真机已验证)。
- ✅ **server 全量**:LangGraph + DeepSeek + 9 工具 + 车辆状态机已复用就绪;
  `app.py`(FastAPI `/health`、`/chat`)+ `smoke_test.py` 纯文本冒烟可跑(覆盖车控/导航/媒体/多意图/越界)。
- ⬜ **client Agent 接入**:`AgentApiClient`(OkHttp POST `/chat`)+ `LocalIntentFallback`(断网兜底)
  + MainActivity 将 endpoint 定稿文本送 server + UI 三类卡片(用户话术/工具调用/助手反馈)。详见 `PLAN.md`。
