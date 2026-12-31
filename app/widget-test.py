#!/usr/bin/env python3
"""Where the desktop widget stands among the windows (winwindow.settle)."""

import os
import sys
import time
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import winwindow                                               # noqa: E402

CARD, DESKTOP, OTHER = 11, 22, 33


class Step(unittest.TestCase):
    def test_already_there(self):
        self.assertIsNone(winwindow._step(CARD, DESKTOP, CARD, False))

    def test_right_above_the_desktop(self):
        """Wherever the desktop is: last of all, or in front after Win+D."""
        self.assertEqual(winwindow._step(CARD, DESKTOP, OTHER, False), OTHER)

    def test_never_topmost(self):
        self.assertEqual(winwindow._step(CARD, DESKTOP, OTHER, True),
                         winwindow.HWND_TOP)
        self.assertEqual(winwindow._step(CARD, DESKTOP, None, False),
                         winwindow.HWND_TOP)

    def test_no_explorer(self):
        self.assertEqual(winwindow._step(CARD, None, None, False),
                         winwindow.HWND_BOTTOM)


@unittest.skipUnless(os.name == 'nt', 'Windows only')
class Keeper(unittest.TestCase):
    def test_no_window(self):
        self.assertFalse(winwindow.settle(None))
        self.assertFalse(winwindow.keep_on_desktop(None))
        winwindow.let_go()

    def test_stops_when_told(self):
        """Even told at once, before its thread has got going."""
        for wait in (0, 0.2):
            keeper = winwindow._Keeper(None)
            alive, winwindow.alive = winwindow.alive, lambda _: True
            settle, winwindow.settle = winwindow.settle, lambda _: True
            try:
                keeper.start()
                time.sleep(wait)
                keeper.stop()
                keeper.join(3)
                self.assertFalse(keeper.is_alive())
            finally:
                winwindow.alive, winwindow.settle = alive, settle


if __name__ == '__main__':
    unittest.main()
