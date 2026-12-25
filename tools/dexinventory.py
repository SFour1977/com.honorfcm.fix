"""导出 dex 的 类 -> 方法签名 清单，方便 grep。

    python tools/dexinventory.py work/services-*.dex -o work/services.txt
"""
import glob
import sys

sys.path.insert(0, __file__.rsplit("\\", 1)[0])
sys.path.insert(0, __file__.rsplit("/", 1)[0])
from dexlib import Dex, jtype  # noqa: E402


def main():
    args = sys.argv[1:]
    out = None
    if "-o" in args:
        i = args.index("-o")
        out = args[i + 1]
        del args[i:i + 2]
    files = []
    for a in args:
        files.extend(glob.glob(a))
    lines = []
    for f in files:
        d = Dex(f)
        for cls in sorted(d.class_defs()):
            lines.append("CLASS %s" % cls[1:-1].replace("/", "."))
            for name, proto in sorted(d.methods_of(cls)):
                ret, params = d.proto_str(proto)
                lines.append("  %s(%s)%s" % (
                    name,
                    ", ".join(jtype(p) for p in params),
                    ret,
                ))
    text = "\n".join(lines)
    if out:
        open(out, "w", encoding="utf-8").write(text)
        print("%s: %d lines" % (out, len(lines)))
    else:
        print(text)


if __name__ == "__main__":
    main()
