"""把 test.html 包成 src/hal/page.h，讓 XIAO 直接提供手機測試頁。改完 test.html 後執行：py -3 web/build.py"""
from pathlib import Path

here = Path(__file__).resolve().parent
html = (here / "test.html").read_text(encoding="utf-8")
assert ')PAGE"' not in html
# 一段字串太長有些編譯器不收，所以每 8000 個字切一段；相鄰的字串會自動接起來
parts = [html[i:i + 8000] for i in range(0, len(html), 8000)]
body = "\n".join(f'R"PAGE({p})PAGE"' for p in parts)
(here.parent / "src/hal/page.h").write_text(
    "// 由 web/build.py 從 web/test.html 產生，不要直接改這個檔\n#pragma once\n\n"
    f"static const char TEST_PAGE[] =\n{body};\n", encoding="utf-8", newline="\n")
print(f"page.h：{len(html.encode('utf-8'))} bytes")
