# 一次性脚本：拉指定 run 的日志，写 full.txt。
import io
import os
import urllib.request
import zipfile

TOKEN = os.environ["GH_TOKEN"]
RID = "47941281828"
HEAD = {"Authorization": "Bearer " + TOKEN, "Accept": "application/vnd.github+json"}
URL = "https://api.github.com/repos/chshch1/TV-Store/actions/runs/%s/logs" % RID
raw = urllib.request.urlopen(urllib.request.Request(URL, headers=HEAD), timeout=60).read()
zf = zipfile.ZipFile(io.BytesIO(raw))
out = []
for name in zf.namelist():
    if not name.endswith(".txt"):
        continue
    out.append("### " + name)
    for line in zf.read(name).decode("utf-8", "replace").splitlines():
        out.append(line[:260])
open("full.txt", "w", encoding="utf-8").write("\n".join(out) + "\n")
print(len(out))
