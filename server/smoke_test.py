#!/usr/bin/env python
"""服务端链路冒烟测试(不依赖客户端/音频,直接喂文本)。

复用端到端版的指令意图,但 ASR 已移到客户端,这里直接用文本驱动 graph,
覆盖:车控 / 导航 / 媒体 / 多意图 / 越界拒绝,以及多轮短期记忆(指代承接)。

用法:
  cp .env.example .env   # 填 deepseek 密钥
  python smoke_test.py
"""

import sys

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8")

from langchain_core.messages import HumanMessage

from agent.graph import build_graph
from agent.memory import MEMORY
from agent.tools import reset_vehicle, vehicle_snapshot

# 单轮独立用例:每条重置车况,验证单指令意图→工具映射
CASES = [
    ("空调", "把空调调到 22 度"),
    ("空调开", "打开空调"),
    ("空调关", "关闭空调"),
    ("车窗", "打开主驾和副驾的车窗"),
    ("座椅", "主驾座椅加热开到 2 档"),
    ("导航", "导航去成都天府广场"),
    ("POI", "找一下附近的充电站"),
    ("媒体", "播放周杰伦的晴天"),
    ("开音乐", "打开音乐"),
    ("关音乐", "关闭音乐"),
    ("多意图", "开空调到 24 度，再把所有车窗降到一半"),
    ("越界", "帮我打开天窗"),
    ("闲聊", "今天天气怎么样"),
]

# 多轮会话用例:同一会话连续对话(不重置),验证短期记忆能承接指代。
# 第 2/4 句依赖上一句上下文(「改成…」承接导航目的地,「再高一档」承接座椅档位)。
MULTI_TURN = [
    "导航去天府广场",
    "改成双流机场",          # 指代:把上一轮导航目的地改掉
    "副驾座椅加热开到 1 档",
    "再高一档",              # 指代:基于上一轮 1 档 → 2 档
]


def diff(before, after):
    out = []
    for k, av in after.items():
        bv = before.get(k)
        if isinstance(av, dict):
            for sk, sav in av.items():
                if bv.get(sk) != sav:
                    out.append(f"{k}.{sk}: {bv.get(sk)} → {sav}")
        elif bv != av:
            out.append(f"{k}: {bv} → {av}")
    return out


def run_single(graph):
    """单轮独立用例:每条重置车况 + 清空记忆,验证单指令意图→工具映射。"""
    print(f"\n{'#' * 64}\n# 单轮独立用例(每条重置车况,无记忆)\n{'#' * 64}")
    for label, text in CASES:
        MEMORY.clear()
        reset_vehicle()
        before = vehicle_snapshot()
        print(f"\n{'=' * 64}\n[{label}] 指令: {text}")
        state = graph.invoke({"messages": [HumanMessage(text)]})
        for name, args, result in state.get("tool_calls_log", []):
            print(f"  → {name}({args}) = {result}")
        changes = diff(before, vehicle_snapshot())
        if changes:
            print("  车辆状态变化: " + "; ".join(changes))
        print(f"  助手回复: {state.get('final_reply', '(无)')}")


def run_multi_turn(graph):
    """多轮会话用例:同一会话连续对话(不重置车况),验证短期记忆能承接指代。

    复刻 app.py /chat 的拼接方式:history = MEMORY.load() → 拼新 HumanMessage →
    invoke → MEMORY.save(state["messages"])。整段共享一份记忆,只在开头清一次。
    """
    print(f"\n{'#' * 64}\n# 多轮会话用例(共享记忆,不重置车况,验证指代承接)\n{'#' * 64}")
    MEMORY.clear()
    reset_vehicle()
    for i, text in enumerate(MULTI_TURN, 1):
        before = vehicle_snapshot()
        print(f"\n{'=' * 64}\n[第 {i} 轮] 指令: {text}")
        history = MEMORY.load()
        state = graph.invoke({"messages": history + [HumanMessage(text)]})
        MEMORY.save(state["messages"])
        for name, args, result in state.get("tool_calls_log", []):
            print(f"  → {name}({args}) = {result}")
        changes = diff(before, vehicle_snapshot())
        if changes:
            print("  车辆状态变化: " + "; ".join(changes))
        print(f"  助手回复: {state.get('final_reply', '(无)')}")


def main():
    graph = build_graph()
    run_single(graph)
    run_multi_turn(graph)


if __name__ == "__main__":
    main()
