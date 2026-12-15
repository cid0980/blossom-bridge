"""Expose a small, redacted compiler failure in CI annotations and an issue."""
import pathlib, re, sys
log = pathlib.Path(sys.argv[1]).read_text(errors='replace').splitlines()
# Include the Gradle failure cause plus compiler diagnostics, not the entire CI log.
selected = []
for i, line in enumerate(log):
    if re.search(r'(^e: |error:|^FAILURE:|^\* What went wrong:|^Execution failed|^> (?:Could not|Compilation|Task|Process|A failure|Could not resolve))', line, re.I):
        selected.append(line)
        if line.startswith('* What went wrong:'):
            selected.extend(log[i+1:i+9])
selected = selected[:55]
if not selected:
    selected = ['No matching compiler diagnostic; final Gradle lines:'] + log[-25:]
# Avoid publishing bearer tokens or generic credential assignments, even if a tool prints one.
def redact(line):
    line = re.sub(r'(?i)(bearer\s+)[^\s]+', r'\1[REDACTED]', line)
    line = re.sub(r'(?i)((?:token|password|secret|api[_-]?key)\s*[=:]\s*)[^\s]+', r'\1[REDACTED]', line)
    return line[:400]
selected = [redact(line) for line in selected]
for line in selected[:10]:
    print('::error title=Gradle build failure::' + line.replace('%','%25').replace('\r','%0D').replace('\n','%0A'))
pathlib.Path('build-error.md').write_text('Automated error excerpt from a failed APK build. Full logs remain in Actions.\n\n```text\n' + '\n'.join(selected) + '\n```\n')
