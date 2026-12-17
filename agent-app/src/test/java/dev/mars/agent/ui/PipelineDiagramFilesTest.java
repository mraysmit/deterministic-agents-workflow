package dev.mars.agent.ui;

import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * docs/pipeline-flow.html carries copies of the files its notes link to,
 * because a page opened from disk cannot read other local files. These tests
 * fail when a copy no longer matches its file; scripts/embed-diagram-files.ps1
 * refreshes them.
 */
class PipelineDiagramFilesTest {

  private static final Pattern LINK = Pattern.compile("data-f=\"([^\"]+)\"");
  private static final Pattern BLOCK = Pattern.compile(
      "<script id=\"files\" type=\"application/json\">(.*?)</script>", Pattern.DOTALL);
  private static final String REFRESH = " Run scripts/embed-diagram-files.ps1.";

  @Test
  void every_linked_file_is_embedded_and_up_to_date() throws IOException {
    Path root = repositoryRoot();
    String page = Files.readString(root.resolve("docs/pipeline-flow.html"), StandardCharsets.UTF_8);

    Set<String> linked = new LinkedHashSet<>();
    Matcher link = LINK.matcher(page);
    while (link.find()) linked.add(link.group(1));
    assertFalse(linked.isEmpty(), "the page links to no files");

    Matcher block = BLOCK.matcher(page);
    assertTrue(block.find(), "the page has no <script id=\"files\"> block");
    String json = block.group(1);
    assertFalse(json.contains("</"), "an embedded file closes the script element early");
    JsonObject files = new JsonObject(json);

    assertEquals(linked, files.fieldNames(), "the embedded files differ from the linked ones." + REFRESH);
    for (String path : linked) {
      Path file = root.resolve(path);
      assertTrue(Files.isRegularFile(file), "the page links to " + path + ", which does not exist");
      String expected = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
      assertEquals(expected, files.getString(path), "the copy of " + path + " is out of date." + REFRESH);
    }
  }

  private static Path repositoryRoot() {
    for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
      if (Files.isRegularFile(dir.resolve("docs/pipeline-flow.html"))) return dir;
    }
    return fail("docs/pipeline-flow.html not found above " + Path.of("").toAbsolutePath());
  }
}
