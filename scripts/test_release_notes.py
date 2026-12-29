import pathlib
import subprocess
import tempfile
import unittest

from check_french import release_note
from french import is_french
from release_notes import DEFAULT, notes


class ReleaseNotesTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = pathlib.Path(folder.name)
        self.git("init", "-q")
        self.commit("chore: start", {"CHANGEMENTS-VERSION.txt": "- Ancienne note.", "nouveautes/a.txt": "- Ancienne nouveauté."})
        self.previous = self.git("rev-parse", "HEAD")

    def git(self, *args):
        identity = ["-c", "user.name=Test", "-c", "user.email=test@example.com", "-c", "commit.gpgsign=false"]
        return subprocess.check_output(["git", *identity, *args], cwd=self.root, text=True).strip()

    def commit(self, subject, files):
        for name, text in files.items():
            path = self.root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding="utf-8")
        self.git("add", "-A")
        self.git("commit", "-q", "-m", subject)

    def lines(self):
        return notes(self.previous, self.root).splitlines()[2:]

    def test_only_new_note_files_are_published(self):
        self.commit("feat: add sizes", {"nouveautes/tailles.txt": "- La taille des fichiers est affichée.\n", "nouveautes/LISEZ-MOI.txt": "Aide"})
        self.assertEqual(["- La taille des fichiers est affichée."], self.lines())

    def test_english_and_internal_commits_are_never_shown(self):
        self.commit("feat(player): enlarge the video", {"x": "1"})
        self.commit("test(ui): lire la liste une fois stable", {"x": "2"})
        self.assertEqual([DEFAULT], self.lines())
        self.commit("fix(player): agrandir la vidéo", {"x": "3"})
        self.assertEqual(["- Agrandir la vidéo"], self.lines())

    def test_app_change_needs_a_french_note(self):
        self.commit("feat: x", {"app/src/main/A.kt": "1"})
        self.assertEqual(1, len(release_note(self.root, self.previous)))
        self.commit("feat: y", {"nouveautes/b.txt": "- Show the file size."})
        self.assertIn("pas en français", release_note(self.root, self.previous)[0])
        self.commit("feat: z", {"nouveautes/b.txt": "- La taille du fichier est affichée."})
        self.assertEqual([], release_note(self.root, self.previous))

    def test_language_detection(self):
        for text in ("Fichier audio enregistré", "Réessayer", "Annuler", "Pochette de %1$s", "Mode « Shuffle the songs » activé"):
            self.assertTrue(is_french(text), text)
        for text in ("Top result", "Other", "No recognition history", "keep the app and the account in step"):
            self.assertFalse(is_french(text), text)


if __name__ == "__main__":
    unittest.main()
