#!/usr/bin/env python3
"""What Relay knows of the programs a rule can be made for: programs.py, and
its twin on Linux."""

import ast
import base64
import json
import os
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)


def public(path):
    with open(os.path.join(HERE, *path), encoding='utf-8') as f:
        return {n.name: [a.arg for a in n.args.args] for n in ast.parse(f.read()).body
                if isinstance(n, ast.FunctionDef) and not n.name.startswith('_')}


class Twins(unittest.TestCase):
    def test_linux_answers_the_same_calls(self):
        ours, theirs = public(['programs.py']), public(['lin', 'programs.py'])
        for name, args in ours.items():
            self.assertEqual(theirs.get(name), args, name)


@unittest.skipUnless(os.name == 'nt', 'the Windows one')
class OnWindows(unittest.TestCase):
    def setUp(self):
        import programs
        self.p = programs
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        self.addCleanup(setattr, programs, 'KEPT', programs.KEPT)
        programs.KEPT = os.path.join(self.dir.name, 'programs.json')

    def test_lists_others_and_not_itself(self):
        child = subprocess.Popen(['cmd.exe'], stdin=subprocess.PIPE,
                                 stdout=subprocess.DEVNULL)
        try:
            names = [r['exe'] for r in self.p.running()]
        finally:
            child.communicate(b'exit\r\n')
        self.assertIn('cmd.exe', names)
        self.assertNotIn(os.path.basename(sys.executable).lower(), names)

    def test_name_and_picture(self):
        got = self.p.about(['explorer.exe', 'no-such-program.exe'])
        self.assertTrue(got['explorer.exe']['title'])
        head, _, body = got['explorer.exe']['icon'].partition(',')
        self.assertEqual(head, 'data:image/png;base64')
        self.assertTrue(base64.b64decode(body).startswith(b'\x89PNG'))
        self.assertEqual(got['no-such-program.exe'], {'title': '', 'icon': ''})

    def test_a_program_is_found_when_it_does_not_run(self):
        path = os.path.join(self.dir.name, 'Not Running.exe')
        open(path, 'wb').close()
        self.p.remember({'Not Running.exe': path})
        with open(self.p.KEPT, encoding='utf-8') as f:
            self.assertEqual(json.load(f), {'not running.exe': path})
        self.assertEqual(self.p.where(['not running.exe']), {'not running.exe': path})
        os.remove(path)
        self.assertEqual(self.p.where(['not running.exe']), {})


if __name__ == '__main__':
    unittest.main()
