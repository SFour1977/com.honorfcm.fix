"""极简 DEX 解析：列出 class_defs 里的类名 / 方法名，用于逆向 services.jar。

    python tools/dexlist.py classes.dex                   # 全部类名
    python tools/dexlist.py classes.dex --grep hihonor     # 只留匹配的类
    python tools/dexlist.py classes.dex --class Lcom/android/server/am/HnFreezerController; --methods
"""
import sys
import struct


def uleb(data, off):
    result = 0
    shift = 0
    while True:
        b = data[off]
        off += 1
        result |= (b & 0x7F) << shift
        if not b & 0x80:
            return result, off
        shift += 7


def mutf8(data, off):
    n, off = uleb(data, off)
    end = off + n
    raw = data[off:end]
    # 只处理 BMP + 常见字符，\x00 结尾
    try:
        s = raw.decode("utf-8")
    except UnicodeDecodeError:
        s = raw.decode("utf-8", "replace")
    if s.endswith("\x00"):
        s = s[:-1]
    return s, end


class Dex:
    def __init__(self, path):
        self.data = open(path, "rb").read()
        d = self.data
        assert d[:4] == b"dex\n", "not a dex"
        (self.string_ids_size, self.string_ids_off,
         self.type_ids_size, self.type_ids_off,
         self.proto_ids_size, self.proto_ids_off,
         self.field_ids_size, self.field_ids_off,
         self.method_ids_size, self.method_ids_off,
         self.class_defs_size, self.class_defs_off) = struct.unpack_from("<12I", d, 56)
        self.strings = []
        for i in range(self.string_ids_size):
            off = struct.unpack_from("<I", d, self.string_ids_off + 4 * i)[0]
            self.strings.append(mutf8(d, off)[0])
        self.types = []
        for i in range(self.type_ids_size):
            idx = struct.unpack_from("<I", d, self.type_ids_off + 4 * i)[0]
            self.types.append(self.strings[idx])
        self.methods = []
        for i in range(self.method_ids_size):
            cls, proto, name = struct.unpack_from("<HHI", d, self.method_ids_off + 8 * i)
            self.methods.append((self.types[cls], self.strings[name], proto))
        self.protos = []
        for i in range(self.proto_ids_size):
            shorty, ret, params_off = struct.unpack_from("<III", d, self.proto_ids_off + 12 * i)
            self.protos.append((ret, params_off))
        self.fields = []
        for i in range(self.field_ids_size):
            cls, typ, name = struct.unpack_from("<HHI", d, self.field_ids_off + 8 * i)
            self.fields.append((self.types[cls], self.types[typ], self.strings[name]))

    def static_fields(self, cls):
        """返回 cls 的静态字段 [(name, type_descriptor)]。"""
        out = []
        for i in range(self.class_defs_size):
            base = self.class_defs_off + 32 * i
            cls_idx = struct.unpack_from("<I", self.data, base)[0]
            if self.types[cls_idx] != cls:
                continue
            data_off = struct.unpack_from("<I", self.data, base + 24)[0]
            if not data_off:
                return out
            off = data_off
            counts = []
            for _ in range(4):
                v, off = uleb(self.data, off)
                counts.append(v)
            fidx = 0
            for _ in range(counts[0]):
                diff, off = uleb(self.data, off)
                _, off = uleb(self.data, off)
                fidx += diff
                owner, typ, name = self.fields[fidx]
                out.append((name, typ))
            return out
        return out

    def class_defs(self):
        for i in range(self.class_defs_size):
            cls_idx = struct.unpack_from("<I", self.data, self.class_defs_off + 32 * i)[0]
            yield self.types[cls_idx]

    def methods_of(self, cls):
        out = []
        for owner, name, proto in self.methods:
            if owner == cls:
                out.append((name, proto))
        return out

    def proto_str(self, proto_idx):
        ret, params_off = self.protos[proto_idx]
        params = []
        if params_off:
            # type_list: uint size; type_item[size]（type_item 是 ushort，不是 uleb128）
            size = struct.unpack_from("<I", self.data, params_off)[0]
            for i in range(size):
                idx = struct.unpack_from("<H", self.data, params_off + 4 + 2 * i)[0]
                params.append(self.types[idx])
        return jtype(self.types[ret]), params


PRIM = {"V": "void", "Z": "boolean", "B": "byte", "S": "short", "C": "char",
        "I": "int", "J": "long", "F": "float", "D": "double"}


def jtype(t):
    if t in PRIM:
        return PRIM[t]
    if t.startswith("["):
        return jtype(t[1:]) + "[]"
    if t.startswith("L"):
        return t[1:-1].replace("/", ".")
    return t


def main():
    path = sys.argv[1]
    d = Dex(path)
    args = sys.argv[2:]
    grep = None
    if "--grep" in args:
        grep = args[args.index("--grep") + 1]
    if "--class" in args:
        cls = args[args.index("--class") + 1].replace(".", "/")
        if not cls.startswith("L"):
            cls = "L" + cls + ";"
        for name, proto in sorted(d.methods_of(cls)):
            ret, params = d.proto_str(proto)
            print("%s(%s)%s" % (name, ", ".join(p[1:-1].replace("/", ".") for p in params), ret[1:-1].replace("/", ".")))
        return
    names = sorted(d.class_defs())
    if grep:
        names = [n for n in names if grep.lower() in n.lower()]
    for n in names:
        print(n[1:-1].replace("/", "."))


if __name__ == "__main__":
    main()
