#!/usr/bin/env bash
# Runs the JVM suites on the phone or in CI. The parser, the codecs and the
# other pure classes have no Android dependency, so this needs no device, no
# Gradle and no test framework - only a javac.
#
# The suites are found, not listed: a new `*Test.java` runs here without editing
# this script or build.gradle.kts. The app sources are compiled too, against the
# same android.jar build.sh uses when one is available, but the *run* classpath
# has only the test output and the pure-Java vendored Termux jars on it. A suite
# that reaches an Android API by accident therefore fails with
# NoClassDefFoundError instead of passing quietly.
#
# Two things make this fast, borrowed from android-accessible-terminal's
# terminal/test.sh: javac runs again only when the file list or an mtime changed
# (a deleted suite must not leave a stale class behind), and every suite runs in
# one JVM through SuiteRunner.
#
#   bash tests/unit.sh
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/.." && pwd)
work=$here/out/unit
listing=$here/out/unit.sources
mkdir -p "$here/out"

# build.sh reads ANDROID_JAR, then the newest installed platform, then a jar
# beside the script. Keep the same order: a stale android.jar at the repository
# root must not win over an SDK platform that the app actually targets. CI sets
# ANDROID_HOME/ANDROID_SDK_ROOT instead of keeping the SDK under $HOME, so both
# are searched before the local Termux default.
android_jar=${ANDROID_JAR:-}
if [ -z "$android_jar" ]; then
    # `sort -V` matters: a plain lexicographic tail would put android-9 after
    # android-35, and an older jar then fails on constants the app uses.
    for sdk in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" "$HOME/android-sdk"; do
        if [ -n "$sdk" ]; then
            android_jar=$(ls -1 "$sdk"/platforms/*/android.jar 2>/dev/null \
                | sort -V | tail -1 || true)
        fi
        if [ -n "$android_jar" ]; then
            break
        fi
    done
fi
for candidate in "$here/android.jar" "$root/android.jar"; do
    if [ -z "$android_jar" ] && [ -f "$candidate" ]; then
        android_jar=$candidate
    fi
done
if [ -n "$android_jar" ] && [ ! -f "$android_jar" ]; then
    android_jar=
fi

# The Termux result parser and contract are the published 0.1.0 library, read
# from the same vendored pin build.sh dexes. The AAR's classes are not needed
# on the run classpath: the suites only touch the pure-Java parser.
termux_libs=$root/third_party/termux-libs
termux_version=$(cat "$termux_libs/VERSION")
termux_result_jar=$termux_libs/termux-result-$termux_version.jar
termux_command_jar=$termux_libs/termux-run-command-$termux_version-classes.jar

# MainActivity imports the published AAT TerminalView, so the app compile also
# needs the byte-identical classes.jar pin that build.sh dexes. No suite runs
# Android view code; this stays on the compile classpath only.
aat_libs=$root/third_party/aat-libs
aat_version=$(cat "$aat_libs/VERSION")
aat_classes_jar=$aat_libs/android-accessible-terminal-$aat_version-classes.jar

for jar in "$termux_result_jar" "$termux_command_jar" "$aat_classes_jar"; do
    if [ ! -f "$jar" ]; then
        echo "FAIL missing $jar; restore its third_party pin" >&2
        exit 1
    fi
done
lib_cp=$termux_result_jar:$termux_command_jar
compile_lib_cp=$lib_cp:$aat_classes_jar

# With a jar, compile the whole app: the suites may then reach any class and
# the run classpath still has no android.jar. Without one, keep only the sources
# that do not import android.* and skip the suites whose subjects do: the
# identity and certificate classes import android.content.Context, so their
# tests cannot compile when those classes are omitted.
jar_only_test() {
    case "$(basename "$1")" in
        IdentityTest.java|CertificateTest.java) return 0 ;;
        *) return 1 ;;
    esac
}

if [ -n "$android_jar" ]; then
    mapfile -t sources < <(find "$root/src" -name '*.java' | sort)
    echo "android.jar: $android_jar"
else
    sources=()
    while IFS= read -r file; do
        if ! grep -q '^import android\.' "$file"; then
            sources+=("$file")
        fi
    done < <(find "$root/src" -name '*.java' | sort)
    echo "android.jar: not found; compiling Android-free sources only"
    echo "skipped (needs android.jar): IdentityTest CertificateTest"
fi

# TestSupport and SuiteRunner are compiled but not discovered as suites. The
# two suites that compile against an Android-importing subject are left out of
# both lists when there is no jar to compile that subject against.
test_sources=()
tests=()
while IFS= read -r file; do
    if [ -z "$android_jar" ] && jar_only_test "$file"; then
        continue
    fi
    test_sources+=("$file")
    if [[ "$file" == "$here"/unit/java/*Test.java ]]; then
        tests+=("$file")
    fi
done < <(find "$here/unit" -name '*.java' | sort)

if [ "${#tests[@]}" -eq 0 ]; then
    echo "FAIL no runnable *Test.java under $here/unit/java" >&2
    exit 1
fi

# The cache key is the sorted file list plus each file's mtime and size. A
# deleted suite changes the list, so the stale class cannot survive; an edit
# changes the mtime. The jar is part of the key for the same reason.
current=$listing.new
{
    printf 'android.jar=%s' "${android_jar:-none}"
    if [ -n "$android_jar" ]; then
        printf ' %s' "$(stat -c '%Y:%s' "$android_jar")"
    fi
    printf '\n'
    for jar in "$termux_result_jar" "$termux_command_jar" "$aat_classes_jar"; do
        printf '%s %s\n' "$(stat -c '%Y:%s' "$jar")" "$jar"
    done
    for file in "${sources[@]}" "${test_sources[@]}"; do
        printf '%s %s\n' "$(stat -c '%Y:%s' "$file")" "$file"
    done
} > "$current"

if [ ! -f "$listing" ] || [ ! -d "$work" ] || ! cmp -s "$current" "$listing"; then
    # Drop the old key before javac: a failed compile must not leave a listing
    # that matches the partially filled output on the next run.
    rm -f "$listing"
    rm -rf "$work"
    mkdir -p "$work"
    javac_args=(-nowarn --release 17 -encoding UTF-8 -d "$work")
    if [ -n "$android_jar" ]; then
        javac_args+=(-cp "$android_jar:$compile_lib_cp")
    else
        javac_args+=(-cp "$lib_cp")
    fi
    javac "${javac_args[@]}" "${sources[@]}" "${test_sources[@]}"
    mv "$current" "$listing"
    echo "javac: compiled ${#sources[@]} app and ${#test_sources[@]} test sources"
else
    rm -f "$current"
    echo "javac: skipped (file list and mtimes unchanged)"
fi

classes=()
for file in "${tests[@]}"; do
    class=${file#"$here/unit/java/"}
    class=${class%.java}
    classes+=("${class//\//.}")
done

# No android.jar here on purpose: see the comment at the top.
java -cp "$work:$lib_cp" io.github.mbanucu.wirelessadbkeeper.harness.SuiteRunner "${classes[@]}"
