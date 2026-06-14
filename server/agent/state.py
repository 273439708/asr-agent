"""座舱 Agent 共享状态。

与 Python 端到端版的区别:ASR 在 Android 客户端完成(Zipformer 流式),
服务端只收转写后的文本,因此入口是 transcript 而非 audio_path。
messages 用 add_messages reducer 累积对话/工具消息。
"""

from typing import Annotated, TypedDict

from langgraph.graph.message import add_messages


class CockpitState(TypedDict, total=False):
    transcript: str          # 客户端 ASR 转写后的指令文本(服务端入口)
    messages: Annotated[list, add_messages]  # system/user/ai/tool 消息流
    tool_calls_log: list     # [(工具名, 入参, 返回)]，执行轨迹(回传客户端展示)
    final_reply: str         # 给用户的最终自然语言回复
