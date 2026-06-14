#!/usr/bin/env python
"""座舱 Agent 服务端 HTTP API。

Android 客户端做端侧 Zipformer 流式 ASR,把定稿整句文本 POST 到这里;
服务端跑 LangGraph ReAct 图(意图识别 → Function Calling → 模拟车控),
返回自然语言回复 + 工具调用轨迹 + 车辆状态增量。

启动:
  pip install -r requirements.txt
  cp .env.example .env   # 填入 deepseek 密钥
  uvicorn app:app --host 0.0.0.0 --port 8000

接口:
  GET  /health                 健康检查
  POST /chat  {"text": "..."}  多轮指令(带短期记忆) → {reply, tool_calls, changes}
                               可选 {"reset": true} 开启新对话(清空记忆 + 归零车况)
"""

import sys

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8")

from fastapi import FastAPI
from langchain_core.messages import HumanMessage
from pydantic import BaseModel

from agent.graph import build_graph
from agent.memory import MEMORY
from agent.tools import reset_vehicle, vehicle_snapshot

app = FastAPI(title="Cabin Agent Server", version="1.0")
_graph = build_graph()


class ChatRequest(BaseModel):
    text: str
    reset: bool = False  # 默认延续会话(短期记忆);True=新对话:清空记忆 + 重置车况


class ToolCall(BaseModel):
    name: str
    args: dict
    result: str


class ChatResponse(BaseModel):
    transcript: str
    reply: str
    tool_calls: list[ToolCall]
    changes: list[str]


def _diff_state(before: dict, after: dict) -> list[str]:
    changes = []
    for k, av in after.items():
        bv = before.get(k)
        if isinstance(av, dict):
            for sk, sav in av.items():
                if bv.get(sk) != sav:
                    changes.append(f"{k}.{sk}: {bv.get(sk)} → {sav}")
        elif bv != av:
            changes.append(f"{k}: {bv} → {av}")
    return changes


@app.get("/health")
def health() -> dict:
    return {"status": "ok"}


@app.post("/chat", response_model=ChatResponse)
def chat(req: ChatRequest) -> ChatResponse:
    # 显式 reset 或短期记忆过期(5 分钟无活动)→ 新对话:清记忆 + 归零车况。
    # 会话内不重置车况,因此 changes[] 反映本轮相对上一条的状态增量。
    if req.reset or MEMORY.is_expired():
        MEMORY.clear()
        reset_vehicle()
    history = MEMORY.load()
    before = vehicle_snapshot()
    # 历史 + 本轮用户消息一并喂图;system prompt 由 agent 节点每轮即时前置。
    state = _graph.invoke({"messages": history + [HumanMessage(req.text)]})
    MEMORY.save(state["messages"])
    log = state.get("tool_calls_log", [])
    return ChatResponse(
        transcript=req.text,
        reply=state.get("final_reply", ""),
        tool_calls=[ToolCall(name=n, args=a, result=r) for n, a, r in log],
        changes=_diff_state(before, vehicle_snapshot()),
    )
