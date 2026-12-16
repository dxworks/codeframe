# Analyze Files in One JVM

CodeFrame runs file analysis on a bounded thread pool inside the scan JVM. The scan coordinator tracks deadlines and owns the output stream. Tree-sitter observes the deadline through its progress callback. See [CLI configuration](../../README.md#configuration-codeframe-configyml) for timeout and worker behavior.

This keeps startup within the normal CodeFrame launcher while allowing the scan to finish when a parser stops making progress.

## Alternative considered

Separate JVM workers would let CodeFrame terminate a worker when its file exceeds the deadline. We dropped this approach to keep the entire scan in one JVM.
