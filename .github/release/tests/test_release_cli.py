import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from plan import plan_for_tag
from release import DISCORD_NOTES_LIMIT, SLACK_NOTES_LIMIT
from sources import clip_notes
from tests.support import repository_config, write_core, write_ui

RELEASE = Path(__file__).resolve().parents[1] / "release.py"
CHANGELOG_URL = "https://github.com/Countly/countly-sdk-java/blob/{tag}/{changelog}"


def run_cli(*args, output="", script=RELEASE):
    """Runs release.py like the workflow does; GitHub's step output file is written only when `output` names one."""
    env = dict(os.environ, GITHUB_OUTPUT=output, GITHUB_STEP_SUMMARY="")
    return subprocess.run([sys.executable, str(script), *args], capture_output=True, text=True, env=env)


def read_outputs(text):
    """Parses a GitHub step output file, where a multiline value sits between `key<<DELIMITER` and `DELIMITER` lines."""
    values = {}
    lines = iter(text.splitlines())
    for line in lines:
        key, separator, delimiter = line.partition("<<")
        if not separator:
            key, _, values[key] = line.partition("=")
            continue
        body = []
        for body_line in lines:
            if body_line == delimiter:
                break
            body.append(body_line)
        values[key] = "\n".join(body)
    return values


class ReleaseCliTest(unittest.TestCase):
    def setUp(self):
        self.folder = Path(tempfile.mkdtemp())

    def release_copy(self, name, changelog, ui_changelog):
        """Copies the release tools into a throwaway checkout of core 26.9.0 and UI 26.8.1 with the given changelogs,
        the core changelog being left out when None, and returns the copy of release.py."""
        repo = self.folder / name
        shutil.copytree(RELEASE.parent, repo / ".github/release", ignore=shutil.ignore_patterns("tests", "__pycache__"))
        write_core(repo, "26.9.0", "26.9.0", "26.9.0", changelog or "")
        write_ui(repo, "26.8.1", ui_changelog)
        if changelog is None:
            (repo / "CHANGELOG.md").unlink()
        return repo / ".github/release/release.py"

    def run_notes(self, tag, script):
        """Runs the notes step of the release.py copy on the tag's plan; returns the step's result and its outputs."""
        plan = self.folder / "plan.json"
        plan.write_text(json.dumps(plan_for_tag(repository_config(), tag).to_json()), encoding="utf-8")
        output = self.folder / "output"
        output.write_bytes(b"")
        result = run_cli("notes", "--plan", str(plan), output=str(output), script=script)
        return result, read_outputs(output.read_text(encoding="utf-8"))

    def test_plan_writes_plan_json_and_the_task_lists(self):
        cases = [
            ("26.8.1", ["java"], ":sdk-java:check", ":sdk-java:publishAllPublicationsToReleaseStagingRepository :sdk-java:cyclonedxDirectBom"),
            ("ui-26.8.1", ["java-ui"], ":sdk-java-ui:check", ":sdk-java-ui:publishAllPublicationsToReleaseStagingRepository :sdk-java-ui:cyclonedxDirectBom"),
        ]
        for tag, artifacts, check_tasks, publish_tasks in cases:
            with self.subTest(tag=tag):
                out = self.folder / "plan.json"
                output = self.folder / "output"
                output.write_bytes(b"")
                result = run_cli("plan", "--tag", tag, "--target", "test", "--out", str(out), output=str(output))
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertEqual(json.loads(out.read_text(encoding="utf-8"))["artifacts"], artifacts)
                lines = dict(line.split("=", 1) for line in output.read_text(encoding="utf-8").splitlines())
                self.assertEqual(lines["environment"], "maven-test")
                self.assertEqual(lines["check_tasks"], check_tasks)
                self.assertEqual(lines["publish_tasks"], publish_tasks)
                self.assertEqual(lines["published_modules"], ":sdk-java,:sdk-java-ui")

    def test_plan_refuses_an_unknown_tag(self):
        result = run_cli("plan", "--tag", "v1", "--target", "test", "--out", str(self.folder / "plan.json"))
        self.assertEqual(result.returncode, 1)
        self.assertIn("::error::", result.stdout)

    def test_checkout_tags_are_a_json_list_the_matrix_can_read(self):
        output = self.folder / "output"
        output.write_bytes(b"")
        result = run_cli("checkout-tags", "--branch", "staging", output=str(output))
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        line = output.read_text(encoding="utf-8").strip()
        self.assertTrue(line.startswith("tags="), line)
        tags = json.loads(line[len("tags="):])
        self.assertEqual(len(tags), 2)
        self.assertTrue(tags[1].startswith("ui-"), tags)

    def test_a_branch_without_releases_gets_the_empty_list_the_workflow_skips_on(self):
        output = self.folder / "output"
        output.write_bytes(b"")
        result = run_cli("checkout-tags", "--branch", "master", output=str(output))
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(output.read_text(encoding="utf-8").strip(), "tags=[]")

    def test_pending_creates_nothing_when_the_merge_does_not_contain_the_head(self):
        out = self.folder / "pending.json"
        result = run_cli("pending", "--head", "0" * 40, "--merge", "HEAD", "--branch", "staging", "--out", str(out), "--notes", str(self.folder / "notes"))
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("::error::", result.stdout)
        self.assertFalse(out.exists())

    def test_pending_writes_the_untagged_releases_and_their_notes_for_the_workflow(self):
        """Runs a copy of the release tools in a throwaway repository whose core version has no tag yet."""
        repo = self.folder / "repo"
        shutil.copytree(RELEASE.parent, repo / ".github/release", ignore=shutil.ignore_patterns("tests", "__pycache__"))
        write_core(repo, "26.9.0", "26.9.0", "26.9.0", "## 26.9.0\n* Core change.\n\n## 26.8.0\n* Old.\n")
        write_ui(repo, "26.8.0", "## 26.8.0\n* Old UI.\n")
        git = ["git", "-C", str(repo), "-c", "user.name=Release test", "-c", "user.email=release@example.com", "-c", "commit.gpgsign=false", "-c", "tag.gpgSign=false"]
        subprocess.run(["git", "init", "-q", str(repo)], check=True)
        subprocess.run(git + ["add", "-A"], check=True)
        subprocess.run(git + ["commit", "-q", "-m", "Release 26.9.0"], check=True)
        subprocess.run(git + ["tag", "ui-26.8.0"], check=True)
        out = self.folder / "pending.json"
        notes = self.folder / "notes"
        result = run_cli("pending", "--head", "HEAD", "--merge", "HEAD", "--branch", "staging", "--out", str(out), "--notes", str(notes), script=repo / ".github/release/release.py")
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(json.loads(out.read_text(encoding="utf-8")), {"releases": [{"tag": "26.9.0", "prerelease": False, "latest": True}]})
        self.assertEqual(sorted(path.name for path in notes.iterdir()), ["26.9.0.md"])
        self.assertEqual((notes / "26.9.0.md").read_text(encoding="utf-8"), "* Core change.\n")

    def test_notes_send_the_changelog_section_and_slack_a_clipped_copy_linking_the_changelog_of_the_tag(self):
        """The section of the tag's own changelog becomes the notes of both channels whatever its line endings, each
        clipped to its limit; the Slack copy ends with the link to that changelog at the tag, which Discord links too."""
        section = "\n".join(f"* Fixed the issue number {number} of a long release." for number in range(1, 101))
        changelog = f"## 26.9.0\n\n{section}\n\n## 26.8.0\n* Old.\n".replace("\n", "\r\n")
        script = self.release_copy("repo", changelog, f"## 26.8.1\n{section}\n\n## 26.8.0\n* Old UI.\n")
        for tag, path in (("26.9.0", "CHANGELOG.md"), ("ui-26.8.1", "sdk-java-ui/CHANGELOG.md")):
            with self.subTest(tag=tag):
                result, values = self.run_notes(tag, script)
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                url = CHANGELOG_URL.format(tag=tag, changelog=path)
                tail = f"...\nFull changelog: {url}"
                self.assertEqual(values, {"changelog_url": url, "discord_notes": clip_notes(section, DISCORD_NOTES_LIMIT, "..."), "slack_notes": clip_notes(section, SLACK_NOTES_LIMIT, tail)})
                self.assertTrue(values["slack_notes"].endswith(f"\n{tail}"))
                self.assertLessEqual(len(values["slack_notes"]), SLACK_NOTES_LIMIT)
                self.assertTrue(values["discord_notes"].endswith("\n..."))
                self.assertLessEqual(len(values["discord_notes"]), DISCORD_NOTES_LIMIT)

    def test_an_artifact_without_a_changelog_is_left_to_the_github_release_text(self):
        """The changelog of an artifact is optional, so the notes step passes without one."""
        script = self.release_copy("repo", "## 26.9.0\n* Added a.\n", "## 26.8.1\n* UI.\n")
        path = script.parent / "config.json"
        config = json.loads(path.read_text(encoding="utf-8"))
        for artifact in config["artifacts"].values():
            artifact.pop("changelog", None)
        path.write_text(json.dumps(config), encoding="utf-8")
        result, values = self.run_notes("26.9.0", script)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(values, {"changelog_url": CHANGELOG_URL.format(tag="26.9.0", changelog="")})

    def test_without_a_changelog_section_the_notes_step_warns_and_writes_only_the_changelog_link(self):
        """An empty section, a missing heading or a missing changelog leave the announcement to the GitHub release text."""
        cases = {"empty-section": "## 26.9.0\n\n## 26.8.0\n* Old.\n", "no-heading": "## 26.8.0\n* Old.\n", "no-changelog": None}
        for name, changelog in cases.items():
            with self.subTest(name):
                result, values = self.run_notes("26.9.0", self.release_copy(name, changelog, "## 26.8.1\n* UI.\n"))
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertEqual(values, {"changelog_url": CHANGELOG_URL.format(tag="26.9.0", changelog="CHANGELOG.md")})
                self.assertIn("::warning::no changelog section for 26.9.0", result.stdout)

    def test_prerelease_flag_must_match(self):
        cases = [("26.8.1", "true", 1), ("26.8.1-rc1", "false", 1), ("26.8.1", "unknown", 1), ("26.8.1-rc1", "true", 0), ("26.8.1", "false", 0)]
        for tag, prerelease, code in cases:
            with self.subTest(tag=tag, prerelease=prerelease):
                result = run_cli("plan", "--tag", tag, "--target", "production", "--prerelease", prerelease, "--out", str(self.folder / "plan.json"))
                self.assertEqual(result.returncode, code, result.stdout)

    def test_check_environment_reads_the_api_answer_and_fails_an_unprotected_environment(self):
        """The workflow saves the environments API answer and passes its path; an unprotected environment fails the step."""
        protected = {"name": "maven-release", "protection_rules": [{"type": "required_reviewers", "reviewers": [{"type": "User"}]}],
                     "deployment_branch_policy": {"protected_branches": False, "custom_branch_policies": True}}
        unprotected = {"name": "maven-release", "protection_rules": [], "deployment_branch_policy": None}
        for environment, code in ((protected, 0), (unprotected, 1)):
            with self.subTest(code=code):
                path = self.folder / "environment.json"
                path.write_text(json.dumps(environment), encoding="utf-8")
                result = run_cli("check-environment", "--environment", str(path))
                self.assertEqual(result.returncode, code, result.stdout + result.stderr)


if __name__ == "__main__":
    unittest.main()
