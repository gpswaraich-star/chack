# Gives a screenless mutter (Ubuntu's window system) a keyboard. Without one no window gets the focus, and wl-copy waits for it.
import gi
from gi.repository import Gio, GLib

bus = Gio.bus_get_sync(Gio.BusType.SESSION)
name = "org.gnome.Mutter.RemoteDesktop"
call = lambda path, iface, method, args=None: bus.call_sync(name, path, iface, method, args, None, Gio.DBusCallFlags.NONE, 5000, None)
session = call("/org/gnome/Mutter/RemoteDesktop", name, "CreateSession").unpack()[0]
call(session, name + ".Session", "Start")
for down in (True, False):
    call(session, name + ".Session", "NotifyKeyboardKeycode", GLib.Variant("(ub)", (42, down)))
print("keyboard ready", flush=True)
GLib.MainLoop().run()
