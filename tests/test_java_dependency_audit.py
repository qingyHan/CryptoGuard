import json
from pathlib import Path
import runpy
from tempfile import TemporaryDirectory
import unittest


audit = runpy.run_path(str(Path(__file__).resolve().parents[1] / "tools/quality/audit_java_dependencies.py"))


class JavaDependencyAuditTest(unittest.TestCase):
    def setUp(self):
        scratch = TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.root = Path(scratch.name)
        self.output = self.root / "output"
        self.output.mkdir()

    def write_project(self, module, artifact, packaging="jar", children=(), pom_body=""):
        directory = self.root / module
        target = directory / "target"
        target.mkdir(parents=True)
        (directory / "pom.xml").write_text(
            f'<project xmlns="http://maven.apache.org/POM/4.0.0">'
            f"<groupId>com.crypto</groupId><artifactId>{artifact}</artifactId>"
            f"<version>1.0.0</version><packaging>{packaging}</packaging>{pom_body}</project>",
            encoding="utf-8",
        )
        tree = target / "maven-audit-tree.json"
        tree.write_text(json.dumps({
            "groupId": "com.crypto", "artifactId": artifact, "version": "1.0.0",
            "type": packaging, "children": list(children),
        }), encoding="utf-8")
        return tree

    def test_reactor_discovers_nested_module_and_retains_scopes(self):
        library = {
            "groupId": "com.crypto", "artifactId": "library", "version": "2.0.0",
            "type": "jar", "scope": "test", "classifier": "tests",
        }
        local = {
            "groupId": "com.crypto", "artifactId": "library", "version": "1.0.0",
            "type": "jar", "scope": "compile", "children": [library],
        }
        self.write_project(".", "root", "pom", [local], "<modules><module>group</module></modules>")
        self.write_project("group", "group", "pom", pom_body="<modules><module>core</module></modules>")
        inner_tree = self.write_project("group/core", "library", children=[library])

        _, coordinates = audit["prepare_input"](self.root, self.output)
        inventory = json.loads((self.output / "resolved-inventory.json").read_bytes())
        self.assertEqual(coordinates, {("com.crypto:library", "2.0.0")})
        self.assertEqual({entry["module"] for entry in inventory["sources"]}, {".", "group", "group/core"})
        occurrences = inventory["packages"][0]["occurrences"]
        self.assertEqual({entry["module"] for entry in occurrences}, {".", "group/core"})
        self.assertEqual({entry["scope"] for entry in occurrences}, {"test"})
        self.assertEqual({entry["classifier"] for entry in occurrences}, {"tests"})

        inner_tree.unlink()
        self.assertEqual(audit["audit"](self.root, self.output, self.root / "unused-scanner"), 2)
        result = json.loads((self.output / "audit-result.json").read_bytes())
        self.assertIn("maven-audit-tree.json", result["error"])

    def test_tree_must_match_declared_project(self):
        tree = self.write_project(".", "root", "pom")
        wrong_tree = json.loads(tree.read_bytes())
        wrong_tree["version"] = "2.0.0"
        tree.write_text(json.dumps(wrong_tree), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "identity mismatch"):
            audit["prepare_input"](self.root, self.output)

    def test_osv_requires_complete_report_and_consistent_status(self):
        expected = {("example:library", "1.0.0")}
        sbom = self.output / "tree.cdx.json"
        report = self.output / "report.json"
        for status, found, items, valid in [
            (0, False, 1, True), (1, True, 1, True),
            (0, True, 1, False), (1, False, 1, False),
            (0, False, 0, False), (0, False, 2, False),
            (127, False, 1, False), (128, False, 0, False),
        ]:
            with self.subTest(status=status, found=found, items=items):
                item = {"package": {"ecosystem": "Maven", "name": "example:library", "version": "1.0.0"}}
                if found:
                    item["vulnerabilities"] = [{"id": "GHSA-example"}]
                report.write_text(json.dumps({"results": [{
                    "source": {"type": "sbom", "path": str(sbom)},
                    "packages": [item] * items,
                }]}), encoding="utf-8")
                if valid:
                    self.assertEqual(bool(audit["check_report"](sbom, expected, report, status)), found)
                else:
                    with self.assertRaises(ValueError):
                        audit["check_report"](sbom, expected, report, status)

        report.write_text("", encoding="utf-8")
        with self.assertRaises(json.JSONDecodeError):
            audit["check_report"](sbom, expected, report, 0)
