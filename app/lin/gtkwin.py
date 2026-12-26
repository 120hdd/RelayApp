"""winwindow.py for GTK, and what pywebview's own GTK side needs to be told.

A "handle" here is pywebview's BrowserView for the window. GTK may only be
touched from its own thread, and half the callers are on others: everything
goes through on_main(), which calls straight in when it is already there.
That matters - the window's closing handler runs on GTK's thread, and
pywebview's own get_position() would wait there for itself.
"""

import atexit
import os
import subprocess
import sys
import threading

MIN_W = MIN_H = 200

_last = {}            # window uid: the last placement seen while on screen
_spot = {}            # window uid: where it belongs, for the speed window
_proxy = [None]       # the port the next window goes through, or None
_prepared = []


def _gui():
    return sys.modules.get('webview.platforms.gtk')


def on_main(call, wait=5.0):
    """Run it on GTK's thread and return what it returned, or None."""
    if threading.current_thread() is threading.main_thread():
        return call()
    from gi.repository import GLib
    box, done = [], threading.Event()

    def run():
        try:
            box.append(call())
        except Exception:
            import traceback
            traceback.print_exc()
        finally:
            done.set()
        return False

    GLib.idle_add(run)
    done.wait(wait)
    return box[0] if box else None


# -- before the first window -------------------------------------------------

ASK_EGL = """
import ctypes as c
egl = c.CDLL('libEGL.so.1')
egl.eglGetDisplay.restype = egl.eglGetProcAddress.restype = c.c_void_p
egl.eglGetDisplay.argtypes = [c.c_void_p]
egl.eglInitialize.argtypes = [c.c_void_p] * 3
egl.eglGetProcAddress.argtypes = [c.c_char_p]
display = egl.eglGetDisplay(None)
if not egl.eglInitialize(display, None, None):
    print('swrast')
else:
    ask = egl.eglGetProcAddress(b'eglGetDisplayDriverName')
    name = c.CFUNCTYPE(c.c_char_p, c.c_void_p)(ask)(display) if ask else b''
    print((name or b'').decode())
"""


def drawn_by_processor():
    """Whether there is no graphics chip to draw the window with: over remote
    desktop, in most virtual machines, without a driver. Asked by a process of
    its own, because a driver that crashes takes along whoever asked it."""
    try:
        done = subprocess.run([sys.executable, '-I', '-c', ASK_EGL],
                              capture_output=True, text=True, timeout=5,
                              stdin=subprocess.DEVNULL)
    except (OSError, subprocess.SubprocessError):
        return False
    return done.stdout.strip() in ('swrast', 'kms_swrast')


def leave():
    """The end of a process that had a window, and really the end of it.

    pywebview hands the page each answer on a thread of its own, and waits
    there until the page has it. With the window gone it waits for ever, and
    Python waits for the thread: the process stayed after Quit, still holding
    the one-copy lock, and Relay would not open again."""
    atexit._run_exitfuncs()
    for out in (sys.stdout, sys.stderr):
        try:
            out.flush()
        except (AttributeError, OSError, ValueError):
            pass
    os._exit(0)


def page_facts(soft, chrome):
    """What the page has to know before its first line runs."""
    return ((soft and "window.relaySoft = true;"
             "document.documentElement.dataset.soft = '';" or '')
            + ('' if chrome else 'window.relayChromeAside = true;'))


def prepare(proxy_port=None):
    """Put pywebview's GTK side right. Called before any window is made."""
    _proxy[0] = proxy_port or None
    if _prepared:
        return
    _prepared.append(True)
    # Called before Python starts waiting for threads; atexit is after.
    threading._register_atexit(leave)
    import paths
    import webview
    import webview.platforms.gtk as gui
    from gi.repository import Gdk, GLib

    # What the dock matches the window to relay.desktop by.
    GLib.set_prgname('relay')
    Gdk.set_program_class('RelayDemo' if paths.DEMO else 'Relay')

    # linux.js moves the window, through the window manager.
    webview.settings['DRAG_REGION_SELECTOR'] = '#no-such-drag-region'

    def view(uid):
        return gui.BrowserView.instances.get(uid)

    gui.get_position = lambda uid: on_main(
        lambda: tuple(view(uid).window.get_position()) if view(uid) else None)
    gui.get_size = lambda uid: on_main(
        lambda: tuple(view(uid).window.get_size()) if view(uid) else None)

    ask = gui.evaluate_js

    def evaluate_js(script, uid, parse_json=True):
        if threading.current_thread() is not threading.main_thread():
            return ask(script, uid, parse_json)
        # From GTK's thread the answer can never come: say it and go on.
        i = view(uid)
        if i:
            i.webview.evaluate_javascript(script, -1, None, None, None, None)
        return None

    gui.evaluate_js = evaluate_js

    webkit = gui.webkit
    fresh = webkit.WebContext.new_ephemeral

    def new_ephemeral():
        context = fresh()
        manager = context.get_website_data_manager()
        if _proxy[0]:
            manager.set_network_proxy_settings(
                webkit.NetworkProxyMode.CUSTOM,
                webkit.NetworkProxySettings.new(
                    f'http://127.0.0.1:{int(_proxy[0])}', None))
        elif _proxy[0] is None and not _signing_in[0]:
            # The app's own page comes from this machine; whatever proxy the
            # desktop is on has no part in it.
            manager.set_network_proxy_settings(
                webkit.NetworkProxyMode.NO_PROXY, None)
        return context

    webkit.WebContext.new_ephemeral = staticmethod(new_ephemeral)

    from lin import gproxy
    soft = drawn_by_processor()
    # Not for a provider's sign-in page, whose window this also makes.
    facts = '' if _signing_in[0] else page_facts(soft, gproxy.chrome_follows())

    make = webview.create_window

    def create_window(*args, **kw):
        window = make(*args, **kw)

        def before_show():
            # pywebview turns this off for a private window. The page keeps
            # its theme there, and Mozilla's sign-in its answer.
            i = view(window.uid)
            if not i:
                return
            settings = i.webview.get_settings()
            settings.set_enable_html5_local_storage(True)
            if soft:
                # Without a chip, "accelerated" is the slow way round: the
                # whole window is put together again for every small change.
                settings.set_hardware_acceleration_policy(
                    webkit.HardwareAccelerationPolicy.NEVER)
            if facts:
                i.manager.add_script(webkit.UserScript.new(
                    facts, webkit.UserContentInjectedFrames.TOP_FRAME,
                    webkit.UserScriptInjectionTime.START, None, None))

        window.events.before_show += before_show
        return window

    webview.create_window = create_window


_signing_in = [False]


def sign_in_through(port):
    """nordwindow.proxy_argument: Chromium takes its proxy as an argument,
    WebKitGTK on its context. Nothing for the command line."""
    _signing_in[0] = True
    prepare(int(port or 0))
    return ''


# -- winwindow's names -------------------------------------------------------

def find(title):
    gui = _gui()
    if gui:
        for i in list(gui.BrowserView.instances.values()):
            if i.pywebview_window.title == title:
                return i
    return None


def alive(h):
    gui = _gui()
    return bool(h and gui and gui.BrowserView.instances.get(h.uid) is h)


def _work(x=None, y=None):
    """(left, top, width, height) of the usable part of a screen: the one
    nearest that point, or the main one."""
    import gi
    gi.require_version('Gtk', '3.0')
    from gi.repository import Gdk, Gtk
    Gtk.init_check()
    display = Gdk.Display.get_default()
    if display is None:
        return None
    monitor = (display.get_monitor_at_point(int(x), int(y)) if x is not None
               else display.get_primary_monitor() or display.get_monitor(0))
    if monitor is None:
        return None
    r = monitor.get_workarea()
    return r.x, r.y, r.width, r.height


def placement(h):
    def look():
        if not h.window.get_mapped():
            return _last.get(h.uid)
        (x, y), (w, t) = h.window.get_position(), h.window.get_size()
        work = _work(x + w // 2, y + t // 2)
        if w < MIN_W or t < MIN_H or not work:
            return None
        _last[h.uid] = {'left': x, 'top': y, 'right': x + w, 'bottom': y + t,
                        'screen': [work[2], work[3]]}
        return _last[h.uid]
    return on_main(look) if alive(h) else None


def restored(saved, size, work_at):
    """Where a saved placement goes on the screen as it is now: (x, y), or
    None. work_at(x, y) answers for the screen nearest that point."""
    try:
        left, top, right, bottom = (int(saved[k]) for k in
                                    ('left', 'top', 'right', 'bottom'))
        was_w, was_h = (int(v) for v in saved['screen'])
    except (KeyError, TypeError, ValueError):
        return None
    if was_w <= 0 or was_h <= 0 or right - left < MIN_W or bottom - top < MIN_H:
        return None
    work = work_at((left + right) // 2, (top + bottom) // 2)
    if not work:
        return None
    wx, wy, ww, wh = work
    x = wx + round((left - wx) * ww / was_w)
    y = wy + round((top - wy) * wh / was_h)
    return (min(max(x, wx), max(wx, wx + ww - size[0])),
            min(max(y, wy), max(wy, wy + wh - size[1])))


def fit(work, aspect, share, floor):
    """winwindow.opening's arithmetic: the same share of any screen."""
    ww, wh = work[2], work[3]
    least = min(floor[0], ww), min(floor[1], wh)
    h = wh * share
    w = min(max(h * aspect, least[0]), ww)
    h = min(max(h, least[1]), wh)
    return (round(w), round(h)), (int(least[0]), int(least[1]))


def opening(saved, aspect, share, floor):
    try:
        work = _work()
        return fit(work, aspect, share, floor) if work else None
    except Exception:
        return None


def place(h, saved, size=None):
    def put():
        now = size or tuple(h.window.get_size())
        at = restored(saved, now, _work)
        if not at:
            return False
        h.window.set_size_request(int(now[0]), int(now[1]))
        h.window.move(*at)
        return True
    return bool(alive(h) and on_main(put))


def on_top(h, want):
    if not alive(h):
        return False
    on_main(lambda: h.window.set_keep_above(bool(want)))
    return True


def borderless(h):
    if not alive(h):
        return False
    on_main(lambda: h.window.set_decorated(False))
    return True


def menus(dark):
    """The tray's menu is drawn by the desktop, in the desktop's theme."""


def overlay(h, width, height, alpha=236, gap=8):
    """The speed window: top centre, above everything, no taskbar entry, never
    focused, and clicks go through it."""
    def dress():
        import cairo
        from gi.repository import Gdk
        win = h.window
        win.set_type_hint(Gdk.WindowTypeHint.NOTIFICATION)
        win.set_skip_taskbar_hint(True)
        win.set_skip_pager_hint(True)
        win.set_accept_focus(False)
        win.set_focus_on_map(False)
        win.set_keep_above(True)
        win.stick()
        win.set_size_request(width, height)
        win.set_opacity(alpha / 255)
        win.input_shape_combine_region(cairo.Region())
        work = _work()
        if work:
            _spot[h.uid] = (work[0] + (work[2] - width) // 2, work[1] + gap)
        return True
    return bool(alive(h) and on_main(dress))


def set_alpha(h, alpha):
    if not alive(h):
        return False
    on_main(lambda: h.window.set_opacity(min(255, max(64, int(alpha))) / 255))
    return True


def show_quietly(h, show=True):
    def go():
        if not show:
            h.window.hide()
            return
        # Before and after: a window manager may put a window that was hidden
        # wherever it likes when it comes back - Xfce, in the middle.
        spot = _spot.get(h.uid)
        if spot:
            h.window.move(*spot)
        h.window.show_all()
        if spot:
            h.window.move(*spot)
    if not alive(h):
        return False
    on_main(go)
    return True


def start_drag(h):
    """Hand the move to the window manager, with the button still down: it
    then behaves as any title bar does, edges and all.

    After a quick flick the button can be up again by the time this is asked.
    On X11 the window would then follow the pointer about until the next
    click, so it is left where it is. (Wayland refuses that by itself.)"""
    def go():
        from gi.repository import Gdk
        display = Gdk.Display.get_default()
        pointer = display.get_default_seat().get_pointer()
        if not display.get_name().startswith('wayland'):
            held = h.window.get_window().get_device_position(pointer).mask
            if not held & Gdk.ModifierType.BUTTON1_MASK:
                return False
        _, x, y = pointer.get_position()
        h.window.begin_move_drag(1, x, y, Gdk.CURRENT_TIME)
        return True
    return bool(alive(h) and on_main(go))


def come_forward(h):
    def go():
        import time
        h.window.present_with_time(int(time.monotonic() * 1000) & 0xffffffff)
    if alive(h):
        on_main(go)
