# CodeFrame - Multi-Language Code Parser

A Tree-sitter-based code parser that extracts structural information from source files across multiple programming languages.

## Project Purpose

CodeFrame emits deterministic, source-grounded structural facts for each file as JSONL analysis output.
A downstream tool uses this output to build a structural stub for LLM interpretation.

- The analyzer extracts deterministic, source-grounded structure (types, methods, fields, calls, document sections).
- The output can be partial or semantically incomplete by design, as long as structural signals are preserved.
- Downstream LLM/post-processing systems use these stubs to infer:
  1. **Business capability** (primary goal)
  2. Architectural and implementation patterns
  3. Anti-patterns and risk signals

## Supported Languages

- **Java** (.java)
- **JavaScript** (.js)
- **TypeScript** (.ts)
- **Python** (.py)
- **C#** (.cs)
- **C** (.c)
- **C++** (.cpp, .cc, .cxx, .h, .hpp, .hh, .hxx)
- **PHP** (.php)
- **Ruby** (.rb)
- **Rust** (.rs)
- **SQL** (.sql)
- **COBOL** (.cbl, .cob, .cpy)
- **Markdown** (.md, .markdown, .mkd, .mkdn, .mdwn, .mdown)
- **XML** (.xml)
- **YAML** (.yaml, .yml)

## Features

For each supported language, CodeFrame extracts:

- **Type Information**
  - Class/Interface declarations
  - Base classes (extends)
  - Implemented interfaces
  
- **Method Information**
  - Method/Function names
  - Parameters
  - Local variables
  - Method calls with object context

- **File-Level Elements**
  - Module/file-level constants and variables
  - Top-level function calls (outside any class/function)

## Usage

### Build the project

```bash
./gradlew build
```

### Run analysis (two arguments required)

CodeFrame requires two arguments: `<input-path>` and `<output-file>`.

```bash
# Gradle
./gradlew run --args="<input-path> <output-file>"

# Direct JAR
java -jar codeframe.jar <input-path> <output-file>
```

Examples:

```bash
# Analyze a single file, write to codeframe-out/analysis.jsonl
./gradlew run --args="src/main/java/org/example/MyClass.java codeframe-out/analysis.jsonl"

# Analyze an entire directory
./gradlew run --args="src/main/java codeframe-out/analysis.jsonl"

# Analyze the entire project
./gradlew run --args=". codeframe-out/analysis.jsonl"

# Run directly via java
java -jar codeframe.jar src codeframe-out/analysis.jsonl
```

### Docker

```bash
# Build
docker build -t codeframe-dev .

# Run (mount your code at /src)
docker run --rm -it -v "$PWD:/workspace" -v "/path/to/code:/src:ro" -w /workspace codeframe-dev

# Inside container
./gradlew run --args="/src /workspace/.out/analysis.jsonl"
```

### Output

The analysis results are written to the path you pass as the second argument (e.g., `/workspace/.out/analysis.jsonl`) in **JSONL format** (JSON Lines - one JSON object per line). Parent directories for the output file are created automatically, and `.out/` is gitignored by default.

### Summary artifacts

CodeFrame includes a Voyager summary generator that parses `results/*.jsonl` and emits:

- `results/summary.md`
- `results/summary.html`

Run it with:

```bash
# Unix/macOS
python3 codeframe-summary.py results

# Windows
py -3 codeframe-summary.py results
```

### Ignore patterns (.ignore)

- Location: project root `.ignore` (included in releases).
- Default contents:
  ```
  **node_modules**
  **.git**
  **.Designer.cs**
  **.Designer.vb**
  ```
- Syntax:
  - Blank lines and lines starting with `#` are ignored.
  - Globs supported: `*` (within a segment), `**` (across segments).
  - Paths are matched against normalized project paths relative to the input root.
- Examples:
  - `**node_modules**` → ignore anything under any node_modules folder.
  - `**.Designer.cs` → ignore files ending with `.Designer.cs` anywhere.
  - `src/generated/**` → ignore everything under `src/generated/`.

How it works:
- CodeFrame loads `.ignore` at startup using `dx-ignore` and filters files before analysis.
- If `.ignore` is missing, no files are excluded by ignore rules.

### Configuration (codeframe-config.yml)

CodeFrame supports optional configuration via a `codeframe-config.yml` file in the project root.

**Available options:**

| Option | Type | Default | Description |
|--------|------|---------|-------------|
| `maxFileLines` | integer | 20000 | Maximum number of lines a file can have. Files exceeding this limit are skipped during analysis. |
| `analysisTimeoutSeconds` | positive integer | 60 | Per-file budget for source loading, parsing, and extraction. |
| `analysisWorkers` | positive integer | 4 in the shipped config | Maximum number of files with active deadlines. One spare thread can replace an expired worker. If omitted, CodeFrame uses up to 4 workers based on available processors. |
| `hideSqlTableColumns` | boolean | false | When true, SQL analysis output omits table column definitions for CREATE/ALTER TABLE operations. |
| `analyzers` | map | all enabled | Enable/disable specific language analyzers. See Analyzer Configuration below. |

**Analyzer Configuration:**

You can selectively enable/disable analyzers using the `analyzers` map. All analyzers are enabled by default.

**Available analyzer keys:** `java`, `javascript`, `typescript`, `python`, `csharp`, `c`, `cpp`, `php`, `sql`, `cobol`, `ruby`, `rust`, `markdown`, `xml`, `yaml`

**Example using the shipped defaults** ([codeframe-config.yml](codeframe-config.yml))

```yaml
maxFileLines: 20000
analysisTimeoutSeconds: 60
analysisWorkers: 4
hideSqlTableColumns: false

# Analyzer configuration
analyzers:
  java: true
  javascript: true
  typescript: true
  python: true
  csharp: true
  c: true
  cpp: true
  php: true
  sql: true
  cobol: true
  ruby: true
  rust: true
  markdown: true
  xml: true
  yaml: true
```

**Behavior:**
- If `codeframe-config.yml` is missing, default values are used.
- If the file exists but contains invalid YAML or missing/invalid values, defaults are applied silently.
- After file discovery and line-count filtering, the scan starts a deadline for each file it dispatches. At expiry CodeFrame requests cancellation and records a file error. A native parser may keep running until its next progress check or until the JVM exits. If every worker remains occupied by expired files, CodeFrame records an error for each remaining file and writes the completion record.

### Output Format

Output is **JSONL** (one JSON object per line) for memory efficiency and streaming.

The stream contains these records.
- `"run"` - Start metadata (timestamp, input path, file count)
- File analysis objects (one per file)
- `"error"` - A file CodeFrame could not analyze, with its path in `file` and the reason in `error`. Reasons include timeouts and parse errors.
- `"done"` - Completion metadata (duration, counts)

**Example outputs:** See [approved test outputs](src/test/java/org/dxworks/codeframe/analyzer/) for real analysis results, e.g.:
- [Java sample](src/test/java/org/dxworks/codeframe/analyzer/java/JavaAnalyzeApprovalTest.analyze_Java_Sample.approved.txt)
- [C# sample](src/test/java/org/dxworks/codeframe/analyzer/csharp/CSharpAnalyzeApprovalTest.analyze_CSharp_DataClass.approved.txt)
- [SQL sample](src/test/java/org/dxworks/codeframe/analyzer/sql/SQLAnalyzeApprovalTest.analyze_SQL_Sample.approved.txt)
- [COBOL sample](src/test/java/org/dxworks/codeframe/analyzer/cobol/COBOLAnalyzeApprovalTest.analyze_COBOL_BasicProgram.approved.txt)
- [Markdown sample](src/test/java/org/dxworks/codeframe/analyzer/markdown/MarkdownAnalyzeApprovalTest.analyze_Basic.approved.txt)
- [XML sample](src/test/java/org/dxworks/codeframe/analyzer/xml/XmlAnalyzeApprovalTest.analyze_Simple.approved.txt)
- [YAML sample](src/test/java/org/dxworks/codeframe/analyzer/yaml/YamlAnalyzeApprovalTest.analyze_Generic.approved.txt)

### SQL Analysis

SQL file analysis uses a hybrid JSqlParser + ANTLR approach to support multiple dialects (PostgreSQL, MySQL, T-SQL, PL/SQL) without configuration.

For complete documentation on SQL support, see **[SQL_SPEC.md](docs/specs/SQL_SPEC.md)**.

### COBOL Analysis

COBOL file analysis extracts structural information including:
- Program identification and metadata
- File control entries and data definitions
- Data items and variables
- Sections and paragraphs
- Copy book statements
- Embedded SQL/CICS/IMS detection

For complete documentation on COBOL support, see **[COBOL_SPEC.md](docs/specs/COBOL_SPEC.md)**.

### Markdown Analysis

Markdown file analysis extracts document structure including:
- Preamble and heading hierarchy
- Block-level elements (paragraphs, code blocks, tables, lists, block quotes, thematic breaks, HTML blocks, images)
- Line spans for extracted elements

For complete documentation on Markdown support, see **[MARKDOWN_SPEC.md](docs/specs/MARKDOWN_SPEC.md)**.

### XML Analysis

XML file analysis extracts document structure including:
- Element hierarchy
- Attribute names
- Namespace declarations
- Line spans for extracted elements

For complete documentation on XML support, see **[XML_SPEC.md](docs/specs/XML_SPEC.md)**.

### YAML Analysis

YAML file analysis extracts document structure for all YAML files:

- YAML document roots and line spans
- Mapping, sequence, scalar, and alias nodes

For **OpenAPI and AsyncAPI YAML** documents, additional structural API-surface scalars are retained (for example operation identifiers, tags, and schema type names). Generic YAML scalar values are otherwise omitted.

For complete documentation on YAML support, see **[YAML_SPEC.md](docs/specs/YAML_SPEC.md)**.

## Architecture

See **[ARCHITECTURE.md](docs/ARCHITECTURE.md)** for details on core components and design decisions.

## Contributing

See **[CONTRIBUTING.md](docs/CONTRIBUTING.md)** for contributor workflow (adding languages, spec authoring process, testing conventions).
See **[EXTRACTION_CONTRACT.md](docs/EXTRACTION_CONTRACT.md)** for canonical shared extraction rules used across analyzers.

## Documentation Map

See **[docs/INDEX.md](docs/INDEX.md)** for the documentation source-of-truth map.

## Requirements

- Java 17+
- Included Gradle Wrapper (`./gradlew` or `gradlew.bat`)
- No native toolchain required (Tree-sitter natives are bundled via Maven artifacts)

## License

This project uses Tree-sitter and its language grammars, which are licensed under MIT.

## Limitations

### General

- Nested functions (e.g., arrow functions inside other functions, decorator wrappers) are NOT extracted as separate methods. Instead, their calls and local variables are captured in the parent function. This prevents duplicate function names and maintains correct semantic grouping
- Parameter modifiers (e.g., `final`, `ref`, `out`) are not captured
- Constructor calls (`new ...`) are not captured in `methodCalls`
- Loop header variables are not added to `localVariables`

### Language-Specific

- **JavaScript/TypeScript**: Destructured parameters emit leaf names only; dynamic imports ignored; constructor functions appear as methods; object literal methods (e.g., `const obj = { method() {} }`) are not extracted - only the containing variable is captured as a field; functions inside IIFEs are extracted as top-level methods (their enclosing scope is not tracked)
- **C#**: Events not handled; see test samples for details
- **Java**: Local/anonymous classes not extracted as separate types
- **Python**: Type aliases using `TypeAlias` annotation are captured with `kind: "type_alias"`. PEP 695 style (`type X = ...`) is not yet supported by the tree-sitter-python grammar
- **SQL**: See [SQL_SPEC.md](docs/specs/SQL_SPEC.md)
- **COBOL**: See [COBOL_SPEC.md](docs/specs/COBOL_SPEC.md)
- **Markdown**: Front matter is ignored in output; links and inline formatting are not emitted as dedicated elements. See [MARKDOWN_SPEC.md](docs/specs/MARKDOWN_SPEC.md)

## Testing

```bash
./gradlew test
```

See [CONTRIBUTING.md](docs/CONTRIBUTING.md) for testing workflow and conventions.
