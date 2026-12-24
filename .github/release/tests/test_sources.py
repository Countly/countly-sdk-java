import re
import tempfile
import unittest
from pathlib import Path

from plan import plan_for_tag
from sources import changelog_section, check_version_sources, clip_notes, release_notes
from tests.support import repository_config, write_core, write_file


class SourcesTest(unittest.TestCase):
    def setUp(self):
        self.config = repository_config()
        self.root = Path(tempfile.mkdtemp())

    def write(self, relative, text):
        """Writes a file of the fake checkout."""
        write_file(self.root, relative, text)

    def write_sdk(self, properties_version, gradle_version, java_version, changelog):
        """Writes the three version sources and the changelog."""
        write_core(self.root, properties_version, gradle_version, java_version, changelog)

    def test_matching_sources(self):
        self.write_sdk("26.8.1", "26.8.1", "26.8.1", "## 26.8.1\n* Fixed things.\n")
        self.assertEqual(check_version_sources(self.root, plan_for_tag(self.config, "26.8.1"), self.config), [])

    def test_mismatches_are_reported_once(self):
        self.write_sdk("26.8.1", "26.8.0", "26.8.2", "## XX.XX.XX\n")
        problems = check_version_sources(self.root, plan_for_tag(self.config, "26.8.1"), self.config)
        self.assertEqual(problems, [
            "build.gradle: version is 26.8.0, the tag says 26.8.1",
            "sdk-java/src/main/java/ly/count/sdk/java/Config.java: version is 26.8.2, the tag says 26.8.1",
            "CHANGELOG.md: no '## 26.8.1' heading",
            "CHANGELOG.md: still has a '## XX.XX.XX' heading; move its lines under '## 26.8.1'",
        ])

    def test_candidates_need_no_changelog_heading(self):
        self.write_sdk("26.8.1-rc1", "26.8.1-rc1", "26.8.1-rc1", "## XX.XX.XX\n")
        self.assertEqual(check_version_sources(self.root, plan_for_tag(self.config, "26.8.1-rc1"), self.config), [])

    def test_windows_line_endings_are_accepted(self):
        self.write_sdk("26.8.1\r", "26.8.1", "26.8.1", "## 26.8.1\r\n")
        self.assertEqual(check_version_sources(self.root, plan_for_tag(self.config, "26.8.1"), self.config), [])

    def test_ui_uses_its_own_version_and_changelog(self):
        self.write_sdk("26.9.0", "26.9.0", "26.9.0", "## 26.9.0\n")
        self.write("sdk-java-ui/gradle.properties", "POM_ARTIFACT_ID=java-ui\nVERSION_NAME=26.8.1\n")
        self.write("sdk-java-ui/CHANGELOG.md", "## 26.8.1\n* Fixed the survey card.\n")
        self.assertEqual(check_version_sources(self.root, plan_for_tag(self.config, "ui-26.8.1"), self.config), [])
        self.assertEqual(check_version_sources(self.root, plan_for_tag(self.config, "26.9.0"), self.config), [])

    def test_ui_mismatches_are_reported(self):
        self.write("sdk-java-ui/gradle.properties", "POM_ARTIFACT_ID=java-ui\nVERSION_NAME=26.8.0\n")
        self.write("sdk-java-ui/CHANGELOG.md", "## 26.8.0\n")
        self.assertEqual(check_version_sources(self.root, plan_for_tag(self.config, "ui-26.8.1"), self.config), [
            "sdk-java-ui/gradle.properties: version is 26.8.0, the tag says 26.8.1",
            "sdk-java-ui/CHANGELOG.md: no '## 26.8.1' heading",
        ])

    def test_a_changelog_section_ends_at_the_next_heading_and_keeps_its_lines(self):
        text = "## XX.XX.XX\n\n* New.\n  ```groovy\n  code\n  ```\n\n## 26.8.0\n* Old.\n"
        self.assertEqual(changelog_section(text, "XX.XX.XX"), "* New.\n  ```groovy\n  code\n  ```\n")
        self.assertEqual(changelog_section(text, "26.8.0"), "* Old.\n")
        self.assertIsNone(changelog_section(text, "26.9.0"))
        fenced = "## 26.9.0\r\n* Add the repository:\r\n```markdown\r\n## Not a release\r\n```\r\n## 26.8.0\r\n"
        self.assertEqual(changelog_section(fenced, "26.9.0"), "* Add the repository:\n```markdown\n## Not a release\n```\n")

    def test_a_section_with_a_snippet_on_one_line_or_a_block_on_a_bullet_ends_at_the_next_heading(self):
        """Only a line that leaves its code block open or closes one counts, wherever the backticks stand in it."""
        self.assertEqual(changelog_section("## 26.9.0\n* Run:\n```make```\n## 26.8.0\n* Old.\n", "26.9.0"), "* Run:\n```make```\n")
        self.assertEqual(changelog_section("## 26.9.0\n* ```markdown\n## No release\n  ```\n## 26.8.0\n* Old.\n", "26.9.0"), "* ```markdown\n## No release\n  ```\n")

    def test_relative_links_of_the_notes_point_to_the_files_at_the_tag(self):
        """The announcement and the release page are read outside the repository, where a relative link leads nowhere."""
        self.write("CHANGELOG.md", "## 26.8.1\n* See the [UI](sdk-java-ui/CHANGELOG.md).\n")
        self.write("sdk-java-ui/CHANGELOG.md", "## 26.8.1\n* See the [SDK](../CHANGELOG.md#2681), the [docs](https://support.countly.com/a#b) and `a(b)`.\n")
        blob = f"https://github.com/{self.config['repository']}/blob"
        self.assertEqual(release_notes(self.root, plan_for_tag(self.config, "26.8.1"), self.config),
                         (f"* See the [UI]({blob}/26.8.1/sdk-java-ui/CHANGELOG.md).\n", []))
        self.assertEqual(release_notes(self.root, plan_for_tag(self.config, "ui-26.8.1"), self.config),
                         (f"* See the [SDK]({blob}/ui-26.8.1/CHANGELOG.md#2681), the [docs](https://support.countly.com/a#b) and `a(b)`.\n", []))

    def test_notes_that_fit_are_not_clipped(self):
        """Notes exactly as long as the limit come back unchanged, without the tail."""
        notes = "* Added a.\n\n* Fixed b."
        self.assertEqual(clip_notes(notes, len(notes), "...\nmore"), notes)

    def test_clipped_notes_keep_whole_lines_and_end_with_the_tail(self):
        """The cut falls after the last whole line that fits with the tail: two lines fill a limit of 30 exactly, so one
        character less leaves one line."""
        notes = "* Added a.\n* Added b.\n\n* Fixed c.\n* Fixed d."
        clipped = clip_notes(notes, 30, "...\nmore")
        self.assertEqual(clipped, "* Added a.\n* Added b.\n...\nmore")
        self.assertEqual(len(clipped), 30)
        self.assertEqual(clip_notes(notes, 29, "...\nmore"), "* Added a.\n...\nmore")

    def test_clipping_drops_the_blank_line_before_the_tail(self):
        """A blank line kept just before the cut does not end up between the notes and the tail."""
        notes = "* Added a.\n\n* Fixed c.\n* Fixed d."
        self.assertEqual(clip_notes(notes, 25, "...\nmore"), "* Added a.\n...\nmore")

    def test_a_line_longer_than_the_limit_is_cut_after_a_word(self):
        """A line that cannot fit is cut inside, also after a short first line, so the notes never shrink to the tail."""
        self.assertEqual(clip_notes("* Added a long line without an end.", 30, "...\nmore"), "* Added a long line\n...\nmore")
        self.assertEqual(clip_notes("New:\nAdded a long line without an end.", 30, "...\nmore"), "New:\nAdded a long\n...\nmore")

    def test_a_long_word_is_cut_at_the_limit(self):
        """A line without a blank to cut at fills the limit exactly."""
        clipped = clip_notes("* " + "a" * 40 + "\n* Fixed b.", 30, "...\nmore")
        self.assertEqual(clipped, "* " + "a" * 19 + "\n...\nmore")
        self.assertEqual(len(clipped), 30)

    def test_a_code_block_that_crosses_the_cut_is_left_out(self):
        """The block goes together with the line it starts on, and one that ends before the cut stays."""
        block = "  ```xml\n  <a/>\n  <b/>\n  ```"
        self.assertEqual(clip_notes(f"* Added a long line:\n{block}\n* Fixed b.", 45, "...\nmore"), "* Added a long line:\n...\nmore")
        self.assertEqual(clip_notes(f"* Added a long line.\n* ```xml\n  <a/>\n  <b/>\n  ```\n* Fixed b.", 45, "...\nmore"), "* Added a long line.\n...\nmore")
        self.assertEqual(clip_notes(f"* Added a:\n{block}\n* Fixed b.\n* Fixed c.", 50, "...\nmore"), f"* Added a:\n{block}\n...\nmore")

    def test_a_code_block_never_costs_more_than_half_of_the_notes(self):
        """A block that starts early is cut inside, and a snippet that ends on its own line is no open block."""
        lines = "  line\n" * 20
        self.assertEqual(clip_notes(f"* A:\n  ```\n{lines}  ```", 60, "...\nmore"), "* A:\n  ```\n" + "  line\n" * 5 + "...\nmore")
        self.assertEqual(clip_notes(f"* A:\n  ```make```\n{lines}", 60, "...\nmore"), "* A:\n  ```make```\n" + "  line\n" * 4 + "...\nmore")

    def test_a_missing_changelog_is_reported(self):
        self.write_sdk("26.9.0", "26.9.0", "26.9.0", "")
        (self.root / "CHANGELOG.md").unlink()
        self.assertEqual(check_version_sources(self.root, plan_for_tag(self.config, "26.9.0"), self.config), ["CHANGELOG.md does not exist"])

    def test_every_version_source_is_found_in_this_checkout(self):
        root = Path(__file__).resolve().parents[3]
        for spec in self.config["artifacts"].values():
            for source in spec["versionSources"]:
                with self.subTest(file=source["file"]):
                    text = (root / source["file"]).read_text(encoding="utf-8")
                    self.assertIsNotNone(re.search(source["regex"], text, re.MULTILINE))


if __name__ == "__main__":
    unittest.main()
