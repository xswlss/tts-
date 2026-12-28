#!/usr/bin/env bash
# Export actual production Kotlin geometry without a Gradle or Android build.
set -euo pipefail
source_file=$1
output=$2
tool_root=$3
cache="$tool_root/gradle-home/caches/modules-2/files-2.1"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
compiler_jars=()
for dependency in kotlin-compiler-embeddable-2.4.21 kotlin-daemon-embeddable-2.4.21 \
    kotlin-script-runtime-2.4.21 kotlin-stdlib-2.4.21 kotlinx-coroutines-core-jvm-1.10.2 annotations-23.0.0; do
    jar=$(find "$cache" -name "$dependency.jar" -print -quit)
    test -f "$jar"
    compiler_jars+=("$jar")
    if [[ $dependency == kotlin-stdlib-2.4.21 ]]; then stdlib=$jar; fi
done
python3 - "$source_file" "$tmp/Geometry.kt" <<'PY'
from pathlib import Path
import sys
src = Path(sys.argv[1]).read_text()
api = src[src.index("enum class MorphingSymbol"):src.index("@Composable\nfun MorphingIcon")]
pure = src[src.index("internal fun sanitizeProgress"):]
Path(sys.argv[2]).write_text("import kotlin.math.*\n" + api + pure + """
fun main() {
    for (symbol in listOf(MorphingSymbol.PLAY_PAUSE, MorphingSymbol.SEARCH_BACK)) {
        for (i in 0..96) {
            val g = computeSymbolGeometry(symbol, i / 96f)
            val paths = g.paths.joinToString(";") { path ->
                val points = path.points.joinToString(",") { "${it.x}:${it.y}" }
                "${path.style},${path.closed},${path.strokeWidth},$points"
            }
            println("$symbol|$i|$paths")
        }
    }
}
""")
PY
classpath=$(IFS=:; echo "${compiler_jars[*]}")
"$tool_root/jdk/bin/java" -cp "$classpath" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -classpath "$stdlib" -d "$tmp/classes" "$tmp/Geometry.kt"
"$tool_root/jdk/bin/java" -cp "$tmp/classes:$stdlib" GeometryKt > "$output"
