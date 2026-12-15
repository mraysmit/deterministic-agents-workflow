package dev.mars.agent.skills;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SkillCatalogTest {

  private static void write(Path root, String dir, String text) throws IOException {
    Path folder = Files.createDirectories(root.resolve(dir));
    Files.writeString(folder.resolve("SKILL.md"), text);
  }

  @Test
  void loads_every_folder_containing_skill_md(@TempDir Path root) throws IOException {
    write(root, "alpha", "---\nname: alpha\ndescription: Alpha skill\n---\nDo alpha.");
    write(root, "beta", "---\nname: beta\ndescription: Beta skill\n---\nDo beta.");
    Files.createDirectories(root.resolve("not-a-skill"));
    Files.writeString(root.resolve("README.md"), "ignored");

    List<Skill> skills = SkillCatalog.fromDirectory(root);
    assertEquals(List.of("alpha", "beta"), skills.stream().map(Skill::name).toList());
    assertEquals("Do alpha.", skills.getFirst().body());
    assertTrue(skills.getFirst().location().endsWith("alpha/SKILL.md"));
  }

  @Test
  void lenient_rules_from_the_client_guide(@TempDir Path root) throws IOException {
    write(root, "mismatch", "---\nname: other-name\ndescription: Loads with a warning\n---\nx");
    write(root, "no-description", "---\nname: no-description\n---\nx");
    write(root, "bad-yaml", "---\nname: [unclosed\ndescription: d\n---\nx");
    write(root, "no-frontmatter", "Just text");
    write(root, "unnamed", "---\ndescription: Uses the folder name\n---\nx");

    List<String> names = SkillCatalog.fromDirectory(root).stream().map(Skill::name).toList();
    assertEquals(List.of("other-name", "unnamed"), names.stream().sorted().toList());
  }

  @Test
  void later_sources_override_earlier_ones(@TempDir Path bundled, @TempDir Path ops)
      throws IOException {
    write(bundled, "routing", "---\nname: routing\ndescription: Bundled\n---\nold");
    write(ops, "routing", "---\nname: routing\ndescription: Operator override\n---\nnew");

    SkillCatalog catalog = SkillCatalog.load(null, List.of(bundled, ops));
    assertEquals("new", catalog.get("routing").orElseThrow().body());
    assertEquals(List.of("routing"), catalog.names());
  }

  @Test
  void bundled_text_files_load_with_the_skill(@TempDir Path root) throws IOException {
    write(root, "kit", "---\nname: kit\ndescription: Has files\n---\nSee references/guide.md.");
    Path kit = root.resolve("kit");
    Files.createDirectories(kit.resolve("references/deep"));
    Files.writeString(kit.resolve("references/guide.md"), "# Guide");
    Files.writeString(kit.resolve("references/deep/table.csv"), "a,b");
    Files.createDirectories(kit.resolve("scripts"));
    Files.writeString(kit.resolve("scripts/run.sh"), "echo hi");
    Files.writeString(kit.resolve(".secret"), "hidden");
    Files.write(kit.resolve("logo.png"), new byte[] {(byte) 0x89, 'P', 'N', 'G', 0, 1});
    Files.write(kit.resolve("references/huge.md"), new byte[SkillCatalog.MAX_FILE_BYTES + 1]);

    Skill skill = SkillCatalog.fromDirectory(root).getFirst();
    assertEquals(List.of("references/deep/table.csv", "references/guide.md", "scripts/run.sh"),
        List.copyOf(skill.files().keySet()));
    assertEquals("# Guide", skill.files().get("references/guide.md"));
    assertTrue(skill.contentBlock().contains("<file>references/guide.md</file>"));
    assertTrue(skill.contentBlock().contains(AgentSkills.READ_FILE_TOOL));
    assertEquals(List.of(), SkillValidator.validate(skill));
  }

  @Test
  void a_skill_without_files_lists_no_resources() {
    Skill skill = SkillCatalog.parse("---\nname: a\ndescription: A\n---\nx", "a", "t")
        .orElseThrow();
    assertFalse(skill.contentBlock().contains("<skill_resources>"));
  }

  @Test
  void validator_flags_references_to_files_the_skill_does_not_have() {
    Skill skill = SkillCatalog.parse("""
        ---
        name: refs
        description: Refers to files.
        ---
        Read references/present.md first, then references/absent.md.
        """, "refs", "t").orElseThrow()
        .withFiles(java.util.Map.of("references/present.md", "ok"));
    List<String> problems = SkillValidator.validate(skill);
    assertEquals(1, problems.size(), problems.toString());
    assertTrue(problems.getFirst().contains("references/absent.md"));
  }

  @Test
  void missing_directory_is_skipped(@TempDir Path root) {
    assertEquals(List.of(), SkillCatalog.fromDirectory(root.resolve("absent")));
  }

  @Test
  void agent_skills_split_preloaded_from_activatable() {
    SkillCatalog catalog = SkillCatalog.of(List.of(
        SkillCatalog.parse("---\nname: a\ndescription: A\n---\nx", "a", "t").orElseThrow(),
        SkillCatalog.parse("---\nname: b\ndescription: B\n---\ny", "b", "t").orElseThrow()));
    AgentSkills skills = AgentSkills.of(catalog, List.of("a"));
    assertEquals(List.of("a"), skills.preloaded().stream().map(Skill::name).toList());
    assertEquals(List.of("b"), skills.activatable().stream().map(Skill::name).toList());
    assertTrue(skills.isPreloaded("a"));
    assertThrows(IllegalArgumentException.class, () -> AgentSkills.of(catalog, List.of("zzz")));
  }

  @Test
  void validator_enforces_the_specification() {
    Skill good = SkillCatalog.parse("""
        ---
        name: good-skill
        description: Does a thing. Use when the thing is needed.
        license: Apache-2.0
        metadata:
          owner: ops
        ---
        Instructions.
        """, "good-skill", "t").orElseThrow();
    assertEquals(List.of(), SkillValidator.validate(good));

    Skill bad = SkillCatalog.parse("""
        ---
        name: Bad--Name-
        description: d
        metadata: not-a-map
        model: gpt-4o
        ---
        x
        """, "other", "t").orElseThrow();
    List<String> problems = SkillValidator.validate(bad);
    assertTrue(problems.stream().anyMatch(p -> p.contains("a-z, 0-9")));
    assertTrue(problems.stream().anyMatch(p -> p.contains("must match its folder")));
    assertTrue(problems.stream().anyMatch(p -> p.contains("metadata")));
    assertTrue(problems.stream().anyMatch(p -> p.contains("unknown frontmatter field 'model'")));

    Skill longDescription = SkillCatalog.parse("---\nname: x\ndescription: "
        + "a".repeat(1025) + "\n---\nbody", "x", "t").orElseThrow();
    assertTrue(SkillValidator.validate(longDescription).stream()
        .anyMatch(p -> p.contains("1024")));
  }
}
