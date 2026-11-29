#!/data/data/com.termux/files/usr/bin/bash
# Checks the vendored Termux library pin and the bootstrap wiring around it.
#
# build.sh has no dependency resolution, so third_party/termux-libs is the only
# copy of termux-result/termux-run-command it sees. This test is device-free and
# offline: it verifies the recorded hashes, that build.sh compiles and dexes
# both jars, and that the app did not grow a second RUN_COMMAND parser or
# intent builder next to the library.
#
# The byte-for-byte comparison against Maven Central is `verifyVendoredTermux`
# in build.gradle.kts, which has the resolved artifacts to compare with.
#
# Wired into `./gradlew probe` (probeTermuxLibs).
set -u

ROOT=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd) || exit 1
LIBS=$ROOT/third_party/termux-libs

failures=0
check() {
    local what="$1" ok="$2"
    if [ "$ok" = 1 ]; then
        echo "ok   $what"
    else
        echo "FAIL $what"
        failures=$((failures + 1))
    fi
}

if [ ! -d "$LIBS" ]; then
    echo "FAIL missing $LIBS" >&2
    exit 1
fi

version=$(cat "$LIBS/VERSION" 2>/dev/null || true)
check "VERSION is 0.1.0" "$([ "$version" = "0.1.0" ] && echo 1 || echo 0)"

result_jar=$LIBS/termux-result-$version.jar
command_jar=$LIBS/termux-run-command-$version-classes.jar
check "termux-result jar is present" "$([ -f "$result_jar" ] && echo 1 || echo 0)"
check "termux-run-command classes jar is present" "$([ -f "$command_jar" ] && echo 1 || echo 0)"

# The recorded hashes are the pin. sha256sum -c also fails on a missing file.
if ( cd "$LIBS" && sha256sum -c SHA256SUMS >/dev/null 2>&1 ); then
    check "SHA256SUMS matches the vendored files" 1
else
    check "SHA256SUMS matches the vendored files" 0
fi

# The Gradle pin and the vendored pin must name the same release.
if grep -q "^\s*termux-result = \"$version\"" "$ROOT/gradle/libs.versions.toml" \
    && grep -q "^\s*termux-run-command = \"$version\"" "$ROOT/gradle/libs.versions.toml"; then
    check "libs.versions.toml names $version" 1
else
    check "libs.versions.toml names $version" 0
fi

check_file() {
    local what="$1" file="$2" pattern="$3"
    if [ -f "$file" ] && grep -q -- "$pattern" "$file"; then
        check "$what" 1
    else
        check "$what" 0
    fi
}

check_file "build.sh unpacks termux-result" "$ROOT/build.sh" \
    'jar xf "\$termux_result"'
check_file "build.sh unpacks termux-run-command" "$ROOT/build.sh" \
    'jar xf "\$termux_command"'
check_file "build.sh compiles against the bundled pin" "$ROOT/build.sh" \
    '--classpath "\$termux_bundle"'
check_file "build.sh dexes the bundled pin" "$ROOT/build.sh" \
    '--include "\$termux_bundle"'
check_file "tests/unit.sh puts the parser on the test classpath" "$ROOT/tests/unit.sh" \
    'termux_result_jar'
check_file "PinnedPort sends the library intent" \
    "$ROOT/src/io/github/mbanucu/wirelessadbkeeper/PinnedPort.java" \
    'TermuxCommand.builder'
check_file "PinnedPort reads the library contract" \
    "$ROOT/src/io/github/mbanucu/wirelessadbkeeper/PinnedPort.java" \
    'TermuxContract\.'
check_file "TermuxResultService parses with the library" \
    "$ROOT/src/io/github/mbanucu/wirelessadbkeeper/TermuxResultService.java" \
    'TermuxResult\.parse'
check_file "TermuxResultService uses the library result keys" \
    "$ROOT/src/io/github/mbanucu/wirelessadbkeeper/TermuxResultService.java" \
    'TermuxContract\.RESULT_'

# One implementation only: the local parser and the hand-built RUN_COMMAND
# extras must not grow back in src/.
if [ -e "$ROOT/src/io/github/mbanucu/wirelessadbkeeper/TermuxResult.java" ]; then
    check "no local TermuxResult in src/" 0
else
    check "no local TermuxResult in src/" 1
fi
for pattern in 'lastResultLine' 'parseValues' 'com\.termux\.RUN_COMMAND_PATH' \
    'com\.termux\.RUN_COMMAND_WORKDIR' 'RESULT_ERRMSG ='; do
    if grep -rq "$pattern" "$ROOT/src"; then
        check "src/ has no second RUN_COMMAND implementation ($pattern)" 0
    else
        check "src/ has no second RUN_COMMAND implementation ($pattern)" 1
    fi
done

# The jars are the published classes, not a copy of android.jar or a fat jar.
for jar in "$result_jar" "$command_jar"; do
    name=$(basename "$jar")
    if unzip -l "$jar" 2>/dev/null | grep -qE ' (android|androidx)/'; then
        check "$name bundles Android classes" 0
    else
        check "$name has no bundled Android classes" 1
    fi
done
if unzip -l "$result_jar" 2>/dev/null | grep -q 'io/github/mbanucu/termux/TermuxResult.class' \
    && unzip -l "$result_jar" 2>/dev/null | grep -q 'io/github/mbanucu/termux/TermuxContract.class'; then
    check "termux-result jar carries TermuxResult and TermuxContract" 1
else
    check "termux-result jar carries TermuxResult and TermuxContract" 0
fi
if unzip -l "$command_jar" 2>/dev/null | grep -q 'io/github/mbanucu/termux/TermuxCommand.class' \
    && unzip -l "$command_jar" 2>/dev/null | grep -q 'io/github/mbanucu/termux/TermuxIntentSpec.class'; then
    check "termux-run-command classes jar carries TermuxCommand and TermuxIntentSpec" 1
else
    check "termux-run-command classes jar carries TermuxCommand and TermuxIntentSpec" 0
fi

if [ "$failures" -eq 0 ]; then
    echo "OK"
    exit 0
fi
echo "$failures check(s) failed"
exit 1
