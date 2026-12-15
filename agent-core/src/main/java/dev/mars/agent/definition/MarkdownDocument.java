package dev.mars.agent.definition;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A Markdown file with YAML frontmatter — the shape shared by Agent Skills
 * ({@code SKILL.md}) and Anthropic-style agent definitions
 * ({@code agents/<name>.md}).
 *
 * <pre>
 * ---
 * name: example
 * description: What it is and when to use it.
 * ---
 * Markdown body.
 * </pre>
 *
 * @param frontmatter the parsed YAML mapping (insertion-ordered)
 * @param body        the trimmed Markdown after the closing delimiter
 */
public record MarkdownDocument(Map<String, Object> frontmatter, String body) {

  private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());

  public MarkdownDocument {
    // Not Map.copyOf: YAML allows null values ("model:") and order is useful.
    frontmatter = frontmatter == null ? Map.of()
        : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(frontmatter));
    body = body == null ? "" : body;
  }

  /**
   * Parses a document. The first line must be {@code ---}; frontmatter runs
   * to the next line that is exactly {@code ---}.
   *
   * @throws IllegalArgumentException if the delimiters are missing or the
   *         frontmatter is not a YAML mapping
   */
  public static MarkdownDocument parse(String text) {
    String normalized = text.replace("\r\n", "\n");
    if (normalized.startsWith("﻿")) normalized = normalized.substring(1);
    if (!normalized.startsWith("---\n")) {
      throw new IllegalArgumentException("Missing YAML frontmatter: file must start with '---'");
    }
    int end = normalized.indexOf("\n---", 3);
    while (end >= 0) {
      int lineEnd = end + 4;
      if (lineEnd == normalized.length() || normalized.charAt(lineEnd) == '\n') break;
      end = normalized.indexOf("\n---", end + 1);
    }
    if (end < 0) {
      throw new IllegalArgumentException("Unterminated YAML frontmatter: no closing '---'");
    }
    String yaml = normalized.substring(4, end + 1);
    String body = normalized.substring(Math.min(normalized.length(), end + 4)).strip();

    Map<String, Object> fields;
    try {
      fields = yaml.isBlank() ? Map.of()
          : YAML.readValue(yaml, new TypeReference<LinkedHashMap<String, Object>>() {});
    } catch (Exception e) {
      throw new IllegalArgumentException("Invalid YAML frontmatter: " + e.getMessage(), e);
    }
    return new MarkdownDocument(fields == null ? Map.of() : fields, body);
  }

  /** Returns a frontmatter value as a trimmed string, or {@code null}. */
  public String string(String key) {
    Object value = frontmatter.get(key);
    if (value == null) return null;
    String s = String.valueOf(value).strip();
    return s.isEmpty() ? null : s;
  }
}
