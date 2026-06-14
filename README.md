# 端侧语音座舱助手 Demo（端云协同）

> 一条可在 Android 真机演示的链路:**端侧 Zipformer 流式 ASR（RTF≈0.2,边说边出字）** →
> **云端 LangGraph + DeepSeek Function Calling** 做意图识别与工具路由 → **本地规则兜底** 保证断网可用。
>
> ⚠️ 个人学习性 Demo:9 个工具均为**内存状态机模拟**,非真实车机。只验证
> 「语音转写 → 意图识别 → 工具调用 → 执行反馈」端到端跑通,不代表量产能力。

## 为什么是端云协同

| 段 | 放哪 | 理由 |
|---|---|---|
| 流式 ASR | 端侧（Android） | 低延迟、离线、音频不出设备(只上传文本,保护隐私) |
| 意图理解 + Function Calling | 云端（Python） | DeepSeek 强意图理解,免去端侧大模型的内存/RTF 代价 |
| 核心指令兜底 | 端侧（规则） | 断网/服务端不可用时,全部 9 个工具的高频单意图仍能命中执行 |

## 架构

```
client (Android)
  麦克风 → AudioRecord(16kHz mono PCM16)
    → SherpaAsrEngine  Zipformer 流式 ASR(RTF≈0.2,边说边出字)
      → endpoint 定稿整句文本
        ├─ 在线 → AgentApiClient: POST /chat {"text": ...}  ──HTTP──┐
        └─ 超时/异常 → LocalIntentFallback 规则匹配 → 本地执行       │
                                                                    │
server (Python)                                                     ▼
  FastAPI /chat → 短期记忆(全局单会话:近6轮 / 5分钟TTL)注入历史 → LangGraph ReAct 图
    └─ agent_node → DeepSeek(bind_tools, function calling)
        ├─ 有 tool_calls → tools_node 改 VEHICLE 状态 → 回填 → 二轮 → 自然语言回复
        └─ 无 tool_calls → 直接回复(闲聊 / 越界诚实拒绝)
    → 返回 {reply, tool_calls[], changes[]}

client 收到响应 → UI 三类卡片:用户话术 / 工具调用(名+参数+结果) / 助手反馈
                + 端侧 ASR RTF + 一次云端往返耗时
```

## 支持的 9 种工具

server 端共 9 个模拟原子能力,分三域(车控 / 导航 / 媒体);客户端离线兜底已全部覆盖其高频单意图。

| # | 工具 | 域 | 参数 | 示例说法 | 断网兜底 |
|---|---|---|---|---|---|
| 1 | `set_climate_temperature` | 车控 | `temperature` 16–32 | 「空调调到 24 度」 | ✓ |
| 2 | `set_climate_power` | 车控 | `on` true/false | 「打开空调」「关闭空调」 | ✓ |
| 3 | `control_window` | 车控 | `position`(主驾/副驾/左后/右后/全部)/ `open_percent` 0–100 | 「把副驾车窗降一半」 | ✓ |
| 4 | `set_seat_heating` | 车控 | `seat`(主驾/副驾)/ `level` 0–3 | 「主驾座椅加热开到 3 档」 | ✓ |
| 5 | `navigate_to` | 导航 | `destination` | 「导航去天府广场」 | ✓ |
| 6 | `find_nearby` | 导航 | `category`(加油站/充电站/餐厅/停车场/超市) | 「附近有充电站吗」 | ✓ ※模拟数据 |
| 7 | `media_play` | 媒体 | `query` | 「播放周杰伦」 | ✓ |
| 8 | `set_media_volume` | 媒体 | `volume` 0–100 | 「音量调到 60」 | ✓ |
| 9 | `media_pause` | 媒体 | — | 「暂停」 | ✓ |

> **断网兜底**:`client/.../agent/LocalIntentFallback.kt` 用关键词/正则在端侧匹配上述 9 种工具的
> 高频单意图,返回话术/参数与 `server/agent/tools.py` 一一对齐。`find_nearby` 断网无地图 API,
> 沿用 server 同款模拟 POI 结果。多意图拆分、复杂/口语化表述、越界判断断网时仍依赖云端 LLM。
>
> **越界诚实拒绝**:对天窗、天气、不支持的硬件等指令,由 system prompt 约束 LLM 不幻觉调用,
> 明确告知「只能处理车控/导航/媒体类指令」。

## 技术栈

| 端 | 组件 | 版本/说明 |
|---|---|---|
| client | sherpa-onnx | v1.13.2,Zipformer 双语流式 ASR + CT-Transformer 标点 |
| client | Kotlin / Compose | Kotlin 2.2.10 / Compose BOM 2026.02.01,AGP 9.2.1 / Gradle 9.4.1 |
| client | OkHttp | 4.12.0,POST `/chat` |
| client | ABI / SDK | arm64-v8a;compileSdk/targetSdk 36,minSdk 24 |
| server | LangGraph + langchain-openai | ReAct 图 + DeepSeek(OpenAI 兼容 Function Calling) |
| server | FastAPI + uvicorn | `/health`、`/chat` |

## 运行

### server（Python）

```bash
cd server
python -m venv .venv && source .venv/bin/activate   # Windows: .venv\Scripts\activate
pip install -r requirements.txt
cp .env.example .env        # 填 OPENAI_API_KEY(deepseek)、OPENAI_BASE_URL、COCKPIT_MODEL
python smoke_test.py        # 纯文本冒烟(车控/导航/媒体/多意图/越界),无需客户端/音频
uvicorn app:app --host 0.0.0.0 --port 8000
```

接口:
- `GET /health` → `{"status":"ok"}`
- `POST /chat` `{"text":"导航去天府广场"}` → `{transcript, reply, tool_calls[], changes[]}`
  - 默认延续会话(带短期记忆);`{"text":"...","reset":true}` 开启新对话(清空记忆 + 归零车况)

### 云端短期记忆(多轮指代)

server 默认每请求无状态;为支持多轮指代(「改成机场」「再高一档」),进程内维护一份
**全局单会话**对话历史(`agent/memory.py`),跨 `/chat` 累积,两条裁剪策略并用:

| 策略 | 阈值 | 作用 |
|---|---|---|
| 轮次窗口 | 最近 6 个用户轮 | 控 token;切片从 `HumanMessage` 起,避免拆散 AI(tool_calls)/ToolMessage 配对 |
| 时间窗口(TTL) | 5 分钟无活动 | 过期即清空 → 下次请求重来,符合「短期」定位 |

- **车况延续**:会话内不重置车况,因此 `changes[]` 反映本轮相对上一条的状态增量;`reset:true` 或 TTL 过期才归零。
- **system prompt** 由 agent 节点每轮即时前置,不写入持久历史,保证 ReAct 工具循环可重入且历史干净。
- 单会话演示用进程内 `list` + 线程锁,重启即失忆,无需落盘。多设备/多用户需改成按 `session_id` 分桶(本 Demo 不做)。

### client（Android）

AAR 与模型按 `.gitignore` 不入库,首次构建需取回:

```bash
cd client
# 1) sherpa-onnx AAR
curl -L -o app/libs/sherpa-onnx-1.13.2.aar \
  https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.13.2/sherpa-onnx-1.13.2.aar
# 2) ASR 模型(mobile 版)→ app/src/main/assets/sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20/
#    encoder-epoch-99-avg-1.int8.onnx / decoder-epoch-99-avg-1.onnx / joiner-epoch-99-avg-1.int8.onnx / tokens.txt
# 3) 标点模型 → app/src/main/assets/punct-ct-transformer-zh-en/model.int8.onnx
# 4) server 地址(不入库)
echo "SERVER_BASE_URL=http://192.168.x.x:8000" >> local.properties
# 5) 构建安装
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

> 密钥与音频都不出端:DeepSeek API key 只在 `server/.env`,client 只上传定稿文本。

## 演示要点（真机录制脚本）

按这个顺序录,一条链路从单指令到断网兜底逐层展示能力:

1. **单指令打通(在线)**
   说「导航去天府广场」→ 端侧实时出字 → 上屏三类卡片(用户话术 / `navigate_to` 工具调用 / 助手反馈)
   → 顶部显示 `RTF≈0.2`,助手卡片显示 `云端 xxx ms` 往返耗时。
   *看点:端侧低延迟转写 + 云端意图理解一次走通,状态增量 `changes[]` 被改写。*

2. **多意图一句拆多次调用**
   说「开空调到 24 度再把车窗降一半」→ 一句话拆成 `set_climate_temperature` + `control_window` 两个工具调用顺序回显。
   *看点:LangGraph ReAct 图单句多 tool_calls 顺序执行。*

3. **越界诚实拒绝**
   说「打开天窗」→ 助手明确回复「只能处理车控/导航/媒体类指令」,**不乱调工具**。
   *看点:system prompt 约束下不幻觉调用。*

4. **断网本地兜底(飞行模式)** ★核心卖点
   开飞行模式,说「空调调到 26 度」/「打开空调」/「关闭音乐」/「导航去公司」/「播放周杰伦」/「关车窗」
   → `AgentApiClient` 超时 → 自动切 `LocalIntentFallback` 规则命中 → 助手卡片标「**离线兜底**」仍完成操作。
   *看点:云端不可用时核心指令(含开/关类纯开关意图)仍可用,体现端云协同的健壮性。*

5. **可观测对比**
   同屏对比:端侧 ASR `RTF`(始终显示)vs 云端往返 `ms`(在线时)。
   *看点:链路各段开销一目了然。*

### 兜底覆盖边界（诚实标注）

端侧 `LocalIntentFallback` 已覆盖 **server 全部 9 个工具** 的单意图、参数明确高频说法,
返回话术/参数与 `server/agent/tools.py` 一一对齐:

| 工具 | 兜底命中 |
|---|---|
| `set_climate_temperature` | 含「空调/温度」+ 数字 或 高/热/暖/低/冷/凉/最高/最低(含「高一点/低一点」口语) |
| `set_climate_power` | 含「空调」+ 开/打开/启动/关(不带温度与高低冷热程度词时才命中,避免与设温度冲突) |
| `set_seat_heating` | 含「座椅」+「加热」(可带主驾/副驾 + 档位 0–3 或 关/高/低) |
| `control_window` | 含「窗」+ 开/降/关/升(可带位置 + 开度数字/口语) |
| `media_play` / `set_media_volume` / `media_pause` | 「播放 X」(未指定曲目或「播放音乐/一首歌/打开音乐」→ 随机播放)/「音量…」/「静音」/「暂停」/「关闭音乐」→ 暂停 |
| `find_nearby` | 类别词(加油站/充电站/餐厅/停车场/超市)+ 附近/周边/找/查 |
| `navigate_to` | 「导航去/带我去/去 X」 |

> **数字与口语兼容**:温度/座椅档位/车窗开度/音量同时接受**阿拉伯数字与中文数字**——
> 「空调二十四度→24」「音量三十→30」;并支持相对口语「高一点/暖一点→26」「低一点/凉一点→22」。
>
> **口语开度/音量**:车窗与音量支持常用口语比例,不止数字——
> 「一半→50」「大半→70」「小半→30」「三分之一→33」「四分之三→75」「全开/开满/最大→100」「全关/关上→0」;
> 显式百分比「百分之五十→50」(优先于中文数字解析,避免「百」被截成 100)。
>
> **相对增减口语**:离线无车机状态镜像,带「一点/些」的相对说法给固定增量话术,不强行算绝对值——
> 音量「开大一点/调高些→声音增加了4」「小一点/调低些→声音减小了4」;
> 车窗「开大一点/降一点→车窗开大 20%」「关小一点/升一点→车窗关小 20%」。
> 明确数字/比例(「音量到 60」「车窗开到30%」「车窗一半」)仍走绝对值。
>
> `find_nearby` 断网无地图 API,沿用 server 同款模拟 POI 结果,仅供链路演示。

**断网时仍不覆盖**(只在线可用):多意图一句拆分、复杂/口语化表述、越界诚实拒绝
—— 这些仍依赖云端 LLM。命中失败时上层提示,不乱执行。

## 项目结构

```
asr-agent/
├── AGENT.md / PLAN.md / README.md
├── client/  Android(端侧 ASR + UI + 兜底)
│   └── app/src/main/java/com/example/asrdemo/
│       ├── MainActivity.kt        # Compose UI + AudioRecord;定稿文本 → server,三类卡片 + RTF/耗时
│       ├── SherpaAsrEngine.kt     # sherpa-onnx OnlineRecognizer + 标点
│       ├── TextPostProcessor.kt   # 大小写 / 中英空格 / 标点润色
│       └── agent/
│           ├── AgentApiClient.kt      # OkHttp POST /chat,3s 连接 / 8s 读取超时
│           └── LocalIntentFallback.kt # 断网兜底:正则/关键词 → 全部 9 工具高频单意图
└── server/  Python(LangGraph + DeepSeek + 模拟车控)
    ├── app.py / smoke_test.py / requirements.txt / .env.example
    └── agent/{tools,llm,state,graph,memory}.py   # memory: 全局单会话短期记忆
```
