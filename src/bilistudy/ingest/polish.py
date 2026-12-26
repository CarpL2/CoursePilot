"""基于确定性术语表的字幕/转写纠偏模块。

原则：永远不修改 raw_text，仅生成可追溯、可重算的 polished_text。
"""

from __future__ import annotations

import json
import re
from dataclasses import dataclass
from pathlib import Path


@dataclass(frozen=True)
class PolishResult:
    polished_text: str
    replacements: dict[str, int]  # canonical_term -> 替换次数


class TerminologyPolisher:
    """确定性术语别名归一化器。

    aliases_map 格式: { "Vibe Coding": ["web coding", "外部coding", "外部课的", "外部扣顶"] }
    """

    def __init__(self, aliases_map: dict[str, list[str]] | None = None) -> None:
        self.aliases_map: dict[str, list[str]] = aliases_map or {}
        # 按别名长度降序排列，避免短词抢先匹配覆盖长词
        pairs: list[tuple[re.Pattern[str], str]] = []
        all_items: list[tuple[str, str]] = []
        for canonical, aliases in self.aliases_map.items():
            for alias in aliases:
                alias_clean = alias.strip()
                if alias_clean and alias_clean.lower() != canonical.lower():
                    all_items.append((alias_clean, canonical))

        all_items.sort(key=lambda x: len(x[0]), reverse=True)
        for alias, canonical in all_items:
            # 纯英文/数字短词加词边界，避免误伤其他单词内部子串
            if re.fullmatch(r"[A-Za-z0-9 _.-]+", alias):
                pattern = re.compile(rf"(?<![A-Za-z0-9]){re.escape(alias)}(?![A-Za-z0-9])", re.IGNORECASE)
            else:
                pattern = re.compile(re.escape(alias), re.IGNORECASE)
            pairs.append((pattern, canonical))
        self._compiled = pairs

    @classmethod
    def from_json(cls, path: Path | str) -> TerminologyPolisher:
        data = json.loads(Path(path).read_text(encoding="utf-8"))
        return cls(data)

    def polish(self, raw_text: str) -> PolishResult:
        text = raw_text
        counts: dict[str, int] = {}
        for pattern, canonical in self._compiled:
            text, n = pattern.subn(canonical, text)
            if n > 0:
                counts[canonical] = counts.get(canonical, 0) + n
        return PolishResult(polished_text=text, replacements=counts)
