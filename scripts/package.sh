#!/usr/bin/env bash
# Builds the submission archive. Usage:
#
#   bash scripts/package.sh <姓名1> <学号1> <姓名2> <学号2>
#
# The archive is written to the project root and contains a single top-level
# folder with the same name. Build output (out/) and runtime data (data/) are
# never included; the receiver compiles from source.
set -euo pipefail

cd "$(dirname "$0")/.."

if [ "$#" -ne 4 ]; then
    echo "usage: bash scripts/package.sh <姓名1> <学号1> <姓名2> <学号2>" >&2
    exit 2
fi

NAME1=$1
ID1=$2
NAME2=$3
ID2=$4
STEM="分布式数据库课程项目_${NAME1}_${NAME2}"
STAGE="out/package/$STEM"
ZIP="$STEM.zip"

rm -rf out/package
mkdir -p "$STAGE"
cp README.md Makefile "$STAGE"/
cp -r conf src scripts docs "$STAGE"/

# Name each report after its author and fill in the identity placeholders.
REPORT_A="$STAGE/docs/技术报告-${NAME1}.md"
REPORT_B="$STAGE/docs/技术报告-${NAME2}.md"
mv "$STAGE/docs/技术报告-成员A.md" "$REPORT_A"
mv "$STAGE/docs/技术报告-成员B.md" "$REPORT_B"

escape() {
    printf '%s' "$1" | sed 's/[\/&]/\\&/g'
}

fill_report() {
    sed -i \
        -e "s/<姓名>/$(escape "$2")/g" \
        -e "s/<学号>/$(escape "$3")/g" \
        -e '/^> 提交前请把文件名改为/d' \
        "$1"
}

fill_report "$REPORT_A" "$NAME1" "$ID1"
fill_report "$REPORT_B" "$NAME2" "$ID2"

# The division-of-labor and LLM statements name both members. The first
# remaining placeholder belongs to member A, the second to member B.
for doc in "$STAGE/docs/分工说明.md" "$STAGE/docs/大模型使用说明.md"; do
    sed -i \
        -e "0,/<姓名>/s//$(escape "$NAME1")/" \
        -e "0,/<姓名>/s//$(escape "$NAME2")/" \
        "$doc"
done
sed -i \
    -e "0,/<学号>/s//$(escape "$ID1")/" \
    -e "0,/<学号>/s//$(escape "$ID2")/" \
    -e '/^> 提交前请把占位符替换/d' \
    "$STAGE/docs/分工说明.md"

rm -f "$ZIP"
if command -v python >/dev/null 2>&1; then
    python - "$STAGE" "$ZIP" <<'PY'
import os
import sys
import zipfile

stage, archive = sys.argv[1], sys.argv[2]
root = os.path.dirname(stage)
with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED) as zf:
    for folder, _, files in os.walk(stage):
        for name in sorted(files):
            path = os.path.join(folder, name)
            zf.write(path, os.path.relpath(path, root))
PY
elif command -v powershell.exe >/dev/null 2>&1; then
    powershell.exe -NoProfile -Command \
        "Compress-Archive -LiteralPath '$(cygpath -w "$STAGE")' -DestinationPath '$(cygpath -w "$ZIP")' -Force"
else
    echo "staged at $STAGE, but no zip tool (python or PowerShell) was found" >&2
    exit 1
fi

echo "created $ZIP"