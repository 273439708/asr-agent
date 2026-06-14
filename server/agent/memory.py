"""云端短期记忆(全局单会话)。

server 默认每请求无状态;为支持多轮指代(「改成机场」「再高一档」),在进程内维护
一份全局对话历史,跨 /chat 累积。两条裁剪策略并用,兼顾 token 与时效:

  - 轮次窗口:只保留最近 _MAX_TURNS 个「用户轮」(连同其 AI/工具消息)。切片必须从
    HumanMessage 起,避免拆散 AI(tool_calls)/ToolMessage 配对——否则 deepseek/OpenAI
    会因 tool_call 没有对应 tool 响应而报错。
  - 时间窗口:距上次活动超过 _TTL_SECONDS 视为过期,下次请求清空(短期记忆,断点重来)。

单会话演示用进程内 list + 线程锁(FastAPI 同步端点跑在线程池);重启即失忆,符合
「短期」定位,无需落盘。多设备/多用户场景需改成按 session_id 分桶,这里不做。
"""

import time
from threading import Lock

from langchain_core.messages import HumanMessage

_TTL_SECONDS = 300      # 5 分钟无活动则记忆过期
_MAX_TURNS = 6          # 最多保留最近 6 个用户轮


def _trim(messages: list) -> list:
    """按用户轮裁剪到最近 _MAX_TURNS 轮,切片从 HumanMessage 起以保全工具消息配对。"""
    human_idx = [i for i, m in enumerate(messages) if isinstance(m, HumanMessage)]
    if len(human_idx) <= _MAX_TURNS:
        return list(messages)
    return list(messages[human_idx[-_MAX_TURNS]:])


class ShortTermMemory:
    """进程内全局对话历史(不含 system prompt——由 agent 节点每轮即时前置)。"""

    def __init__(self) -> None:
        self._messages: list = []
        self._last: float = 0.0
        self._lock = Lock()

    def is_expired(self) -> bool:
        """有历史且距上次活动超过 TTL → 过期(交由上层清记忆并重置车况)。"""
        with self._lock:
            return bool(self._messages) and (time.time() - self._last > _TTL_SECONDS)

    def load(self) -> list:
        """返回当前累积历史的浅拷贝(供本轮拼接到新 HumanMessage 之前)。"""
        with self._lock:
            return list(self._messages)

    def save(self, messages: list) -> None:
        """落存本轮结束后的完整消息流(裁剪到轮次窗口),并刷新活动时间。"""
        with self._lock:
            self._messages = _trim(messages)
            self._last = time.time()

    def clear(self) -> None:
        """清空短期记忆(新对话/显式 reset/过期)。"""
        with self._lock:
            self._messages = []
            self._last = 0.0


# 全局单会话实例
MEMORY = ShortTermMemory()
