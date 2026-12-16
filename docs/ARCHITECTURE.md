# Architecture

## Core Components

- **`Language`** - Enum defining supported languages with their file extensions
- **`LanguageRegistry`** - Central registry for language detection and analyzer creation
- **`LanguageAnalyzer`** - Interface for language-specific analyzers
- **`FileAnalysis`** - Model containing analysis results
- **`FileAnalyzer`** - Dispatches file analysis in the [scan JVM](adr/0001-analyze-files-in-one-jvm.md)

## Language Analyzers

Each language has a dedicated analyzer:

| Language | Analyzer | Parser |
|----------|----------|--------|
| Java | `JavaAnalyzer` | Tree-sitter |
| JavaScript | `JavaScriptAnalyzer` | Tree-sitter |
| TypeScript | `TypeScriptAnalyzer` | Tree-sitter |
| Python | `PythonAnalyzer` | Tree-sitter |
| C# | `CSharpAnalyzer` | Tree-sitter |
| C | `CAnalyzer` | Tree-sitter |
| C++ | `CppAnalyzer` | Tree-sitter |
| PHP | `PHPAnalyzer` | Tree-sitter |
| Ruby | `RubyAnalyzer` | Tree-sitter |
| Rust | `RustAnalyzer` | Tree-sitter |
| SQL | `SQLAnalyzer` | JSqlParser + ANTLR |
| COBOL | `COBOLAnalyzer` | ANTLR |
| Markdown | `MarkdownAnalyzer` | commonmark-java + GFM Tables + YAML Front Matter extension |
| XML | `XmlAnalyzer` | Java StAX (`javax.xml.stream`) |
| YAML | `YamlAnalyzer` | SnakeYAML |

## Design Decisions

### Why Tree-sitter?

- **Incremental, robust parsing**: Concrete syntax trees with stable node types across languages, suitable for structural extraction (`types`, `methods`, `fields`, `calls`).
- **Multi-language, consistent API**: A single parsing approach across Java, JS/TS, Python, C#, PHP simplifies analyzer design and maintenance.
- **Performance and memory**: Fast parsing with small memory footprint; aligns with streaming JSONL output to keep RAM low for large repos.
- **Runtime constraints**: Deterministic, offline-friendly tooling. Tree-sitter grammars are shipped as Maven artifacts, avoiding runtime downloads or external CLIs.

### Why tree-sitter-bonede Java bindings?

- **Bundled native libraries**: The `io.github.bonede:tree-sitter` artifacts include native binaries for Windows/Linux/macOS—no local C toolchain required.
- **Cross-OS compatibility**: Works identically on developer machines, Docker (Linux), and Windows hosts.
- **Portable**: Prebuilt natives make the analyzer ready-to-run without extra setup in sandboxed environments.

### Why JSqlParser + ANTLR for SQL?

SQL required a different approach than other languages:

1. **Tree-sitter SQL grammar**: Produced too many parser errors on real-world SQL files
2. **JSqlParser alone**: Parses DDL well but doesn't parse routine bodies (stored procedures, functions)
3. **ANTLR grammars for MySQL/PostgreSQL**: Couldn't find production-quality grammars

**Solution**: Hybrid approach using JSqlParser for DDL/DML structure, with ANTLR grammars for T-SQL and PL/SQL routine body analysis. See [SQL_SPEC.md](specs/SQL_SPEC.md) for details.

### Why commonmark-java for Markdown?

Markdown is document-structure analysis, not programming-language AST analysis.

- **Purpose-built AST parser**: `commonmark-java` provides block-oriented nodes (headings, paragraphs, code blocks, lists, tables) that map directly to the Markdown output model.
- **Source spans for line counting**: block node source spans are used to compute deterministic `lines` values.
- **Targeted extensions**: GFM tables extension is enabled for table detection; YAML front matter extension is enabled and front matter blocks are intentionally ignored in output.

See [MARKDOWN_SPEC.md](specs/MARKDOWN_SPEC.md) for exact Markdown output shape and scope.

### Why StAX for XML?

Built-in JDK pull parser: no new dependency, streaming, namespace-aware, exposes line numbers via `Location`, and external entities/DTDs are disabled for security. Multi-root XML fragments are parsed inside a synthetic wrapper so each top-level element becomes an entry in `roots`.

See [XML_SPEC.md](specs/XML_SPEC.md) for exact XML output shape and scope.

### Why JSONL output?

- **Memory efficient**: Constant memory usage regardless of codebase size
- **Streamable**: Process results line-by-line without loading entire file
- **Resumable**: Can stop/restart analysis without losing progress
- **Parallel-friendly**: Multiple threads can write safely
