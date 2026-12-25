"""拿固件（services.jar / framework.jar）核对每个 hook 点是否真的存在。

    python tools/verify_targets.py --firmware ..\\honor-fcm-analysis\\honor-fcm

只读取 dex 的 class_defs / method_ids，不改任何东西；输出一张表：
hook 点、类、方法签名、在哪个 dex、结论。任何一个必需项缺失都会以退出码 1 结束。
"""

import argparse
import os
import sys
import tempfile
import zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from dexlib import Dex, jtype  # noqa: E402


def dex_files(jar):
    out = []
    with zipfile.ZipFile(jar) as z:
        for n in z.namelist():
            if n.startswith("classes") and n.endswith(".dex"):
                out.append((n, z.read(n)))
    return out


class Index:
    def __init__(self, firmware):
        self.methods = {}
        self.classes = set()
        self.enums = {}
        work = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "work", "fw")
        os.makedirs(work, exist_ok=True)
        for jar in ("services.jar", "framework.jar"):
            path = os.path.join(firmware, jar)
            if not os.path.exists(path):
                continue
            for name, data in dex_files(path):
                f = os.path.join(work, jar + "-" + name)
                with open(f, "wb") as out:
                    out.write(data)
                d = Dex(f)
                for cls in d.class_defs():
                    self.classes.add(cls)
                    for mname, proto in d.methods_of(cls):
                        ret, params = d.proto_str(proto)
                        key = (cls, mname, tuple(jtype(p) for p in params))
                        self.methods[key] = jar + "!" + name
                for cls in d.class_defs():
                    for fname, ftype in d.static_fields(cls):
                        if ftype == cls:
                            self.enums.setdefault(cls, set()).add(fname)

    def has_class(self, cls):
        return ("L%s;" % cls.replace(".", "/")) in self.classes

    def find_method(self, cls, name, params=None):
        c = "L%s;" % cls.replace(".", "/")
        for (owner, mname, ps), where in self.methods.items():
            if owner != c or mname != name:
                continue
            if params is None or ps == tuple(params):
                return where, ps
        return None, None


CHECKS = [
    # (说明, 类, 方法, 参数, 必需?)
    ("FCM 广播放行", "com.android.server.am.BroadcastController",
     "broadcastIntentLocked", None, True),
    ("PG 下发保活", "com.android.server.pg.PGManagerService",
     "notifyGoogleKeepAlive", ["java.lang.String", "boolean"], True),
    ("PG 冻结入口", "com.android.server.pg.PGManagerService",
     "freezeAppProcesses", None, True),
    ("PG 掐 GMS wakelock", "com.android.server.pg.PGGoogleServicePolicy",
     "isGmsWakeLockFilterTag", ["int", "java.lang.String", "android.os.WorkSource"], True),
    ("荣耀闹钟推迟判定", "com.android.server.HwServiceFactory",
     "shouldDeferAlarm", ["java.lang.Object"], True),
    ("AOSP 冻结路径", "com.android.server.am.CachedAppOptimizer$FreezeHandler",
     "freezeProcess", ["com.android.server.am.ProcessRecord"], True),
    ("冻结最后一道（boot class）", "android.os.Process",
     "setProcessFrozen", ["int", "int", "boolean"], True),
    ("荣耀 AMS 扩展工厂", "com.android.server.HwServiceExFactory",
     "getHwActivityManagerServiceEx", [], True),
    ("冻结接口", "com.android.server.am.IHwActivityManagerServiceEx",
     "setProcessFrozen", ["int", "int", "boolean",
                          "com.android.server.am.IHnFrozenAppService$FreezerReason"], True),
    ("强制解冻接口", "com.android.server.am.IHwActivityManagerServiceEx",
     "setProcessUnfrozenForced", ["int", "int",
                                  "com.android.server.am.IHnFrozenAppService$FreezerReason"], True),
    ("保活状态接口", "com.android.server.am.IHwActivityManagerServiceEx",
     "pgUpdateAppFreezeState", ["java.lang.String", "boolean"], False),
]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--firmware", required=True, help="含 services.jar / framework.jar 的目录")
    args = ap.parse_args()

    idx = Index(args.firmware)
    print("%-26s %-58s %s" % ("hook", "签名", "结果"))
    print("-" * 110)
    missing = []
    for desc, cls, method, params, required in CHECKS:
        if not idx.has_class(cls):
            print("%-26s %-58s %s" % (desc, cls + "#" + method, "MISSING CLASS"))
            if required:
                missing.append(desc)
            continue
        where, actual = idx.find_method(cls, method, params)
        if where is None:
            print("%-26s %-58s %s" % (desc, cls + "#" + method, "MISSING METHOD"))
            if required:
                missing.append(desc)
            continue
        print("%-26s %-58s %s" % (desc, method + "(" + ",".join(actual) + ")", "OK " + where))

    enum_cls = "Lcom/android/server/am/IHnFrozenAppService$FreezerReason;"
    names = idx.enums.get(enum_cls, set())
    print("\nFreezerReason 常量: %s" % (", ".join(sorted(names)) if names else "?"))
    if "PG" not in names:
        missing.append("FreezerReason.PG")

    if missing:
        print("\nFAIL: " + ", ".join(missing))
        sys.exit(1)
    print("\nOK: 全部必需 hook 点都在固件里")


if __name__ == "__main__":
    main()
