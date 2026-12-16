package org.dxworks.codeframe;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;

public class CodeframeConfig {

    private static final int DEFAULT_MAX_FILE_LINES = 20000;
    private static final int DEFAULT_ANALYSIS_TIMEOUT_SECONDS = 60;
    private static final int DEFAULT_ANALYSIS_WORKERS = Math.min(4, Runtime.getRuntime().availableProcessors());
    private static final String CONFIG_FILE_NAME = "codeframe-config.yml";
    private static final boolean DEFAULT_HIDE_SQL_TABLE_COLUMNS = false;

    private final int maxFileLines;
    private final boolean hideSqlTableColumns;
    private final Map<String, Boolean> analyzerConfig;
    private final int analysisTimeoutSeconds;
    private final int analysisWorkers;

    private CodeframeConfig(int maxFileLines, boolean hideSqlTableColumns, Map<String, Boolean> analyzerConfig,
                            int analysisTimeoutSeconds, int analysisWorkers) {
        this.maxFileLines = maxFileLines;
        this.hideSqlTableColumns = hideSqlTableColumns;
        this.analyzerConfig = Collections.unmodifiableMap(analyzerConfig);
        this.analysisTimeoutSeconds = analysisTimeoutSeconds;
        this.analysisWorkers = analysisWorkers;
    }

    public int getMaxFileLines() {
        return maxFileLines;
    }

    public boolean isHideSqlTableColumns() {
        return hideSqlTableColumns;
    }

    public int getAnalysisTimeoutSeconds() {
        return analysisTimeoutSeconds;
    }

    public int getAnalysisWorkers() {
        return analysisWorkers;
    }

    public boolean isAnalyzerEnabled(String languageName) {
        return analyzerConfig.getOrDefault(languageName.toLowerCase(), true);
    }

    List<Language> enabledLanguages() {
        return Arrays.stream(Language.values())
                .filter(language -> isAnalyzerEnabled(language.getName()))
                .toList();
    }

    public static CodeframeConfig load() {
        return load(Paths.get(CONFIG_FILE_NAME));
    }

    static CodeframeConfig load(Path configPath) {
        if (!Files.exists(configPath)) {
            return with(DEFAULT_MAX_FILE_LINES, DEFAULT_HIDE_SQL_TABLE_COLUMNS);
        }

        try {
            ObjectMapper yamlMapper = new ObjectMapper(new YAMLFactory());
            YamlConfig yamlConfig = yamlMapper.readValue(configPath.toFile(), YamlConfig.class);
            if (yamlConfig != null) {
                Boolean hideSqlTableColumns = yamlConfig.hideSqlTableColumns;

                boolean effectiveHideSqlTableColumns = (hideSqlTableColumns != null)
                        ? hideSqlTableColumns
                        : DEFAULT_HIDE_SQL_TABLE_COLUMNS;

                Map<String, Boolean> effectiveAnalyzerConfig = yamlConfig.analyzers != null
                        ? yamlConfig.analyzers
                        : getDefaultAnalyzerConfig();

                return new CodeframeConfig(positiveOrDefault(yamlConfig.maxFileLines, DEFAULT_MAX_FILE_LINES),
                        effectiveHideSqlTableColumns, effectiveAnalyzerConfig,
                        positiveYamlIntOrDefault(yamlConfig.analysisTimeoutSeconds, DEFAULT_ANALYSIS_TIMEOUT_SECONDS),
                        positiveYamlIntOrDefault(yamlConfig.analysisWorkers, DEFAULT_ANALYSIS_WORKERS));
            }
        } catch (IOException e) {
            // Fall through to default
        }

        return with(DEFAULT_MAX_FILE_LINES, DEFAULT_HIDE_SQL_TABLE_COLUMNS);
    }

    public static CodeframeConfig with(int maxFileLines, boolean hideSqlTableColumns) {
        return new CodeframeConfig(positiveOrDefault(maxFileLines, DEFAULT_MAX_FILE_LINES),
                hideSqlTableColumns, getDefaultAnalyzerConfig(), DEFAULT_ANALYSIS_TIMEOUT_SECONDS, DEFAULT_ANALYSIS_WORKERS);
    }

    private static int positiveOrDefault(Integer value, int defaultValue) {
        return value != null && value > 0 ? value : defaultValue;
    }

    private static int positiveYamlIntOrDefault(JsonNode value, int defaultValue) {
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt()) {
            return defaultValue;
        }
        return positiveOrDefault(value.intValue(), defaultValue);
    }

    private static Map<String, Boolean> getDefaultAnalyzerConfig() {
        Map<String, Boolean> defaultConfig = new HashMap<>();
        for (Language language : Language.values()) {
            defaultConfig.put(language.getName(), true);
        }
        return defaultConfig;
    }

    private static class YamlConfig {
        public Integer maxFileLines;
        public Boolean hideSqlTableColumns;
        public JsonNode analysisTimeoutSeconds;
        public JsonNode analysisWorkers;
        public Map<String, Boolean> analyzers;
    }
}
