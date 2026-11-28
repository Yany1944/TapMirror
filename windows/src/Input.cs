using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;

namespace TapMirror
{
    /// <summary>
    /// Mouse and keyboard input from the phone, through SendInput. Windows doesn't let it reach
    /// windows of apps that run as administrator (unless TapMirror does too).
    /// </summary>
    static class Input
    {
        [StructLayout(LayoutKind.Sequential)]
        struct MOUSEINPUT { public int dx, dy; public uint mouseData, dwFlags, time; public IntPtr dwExtraInfo; }

        [StructLayout(LayoutKind.Sequential)]
        struct KEYBDINPUT { public ushort wVk, wScan; public uint dwFlags, time; public IntPtr dwExtraInfo; }

        [StructLayout(LayoutKind.Explicit)]
        struct InputUnion { [FieldOffset(0)] public MOUSEINPUT mi; [FieldOffset(0)] public KEYBDINPUT ki; }

        [StructLayout(LayoutKind.Sequential)]
        struct INPUT { public uint type; public InputUnion u; }

        [DllImport("user32.dll", SetLastError = true)]
        static extern uint SendInput(uint n, INPUT[] inputs, int size);

        const uint MOUSE = 0, KEYBOARD = 1;
        const uint MOVE = 0x0001, LEFTDOWN = 0x0002, LEFTUP = 0x0004, RIGHTDOWN = 0x0008, RIGHTUP = 0x0010,
                   MIDDLEDOWN = 0x0020, MIDDLEUP = 0x0040, XDOWN = 0x0080, XUP = 0x0100, WHEEL = 0x0800, HWHEEL = 0x1000;
        const uint KEYUP = 0x0002, UNICODE = 0x0004, EXTENDED = 0x0001;

        static void Send(List<INPUT> list)
        {
            if (list.Count > 0) SendInput((uint)list.Count, list.ToArray(), Marshal.SizeOf(typeof(INPUT)));
        }

        static INPUT Mouse(uint flags, int dx = 0, int dy = 0, int data = 0)
        {
            var i = new INPUT { type = MOUSE };
            i.u.mi = new MOUSEINPUT { dx = dx, dy = dy, mouseData = unchecked((uint)data), dwFlags = flags };
            return i;
        }

        static INPUT Key(ushort vk, ushort scan, uint flags)
        {
            var i = new INPUT { type = KEYBOARD };
            i.u.ki = new KEYBDINPUT { wVk = vk, wScan = scan, dwFlags = flags };
            return i;
        }

        public static void Move(int dx, int dy)
        {
            Send(new List<INPUT> { Mouse(MOVE, dx, dy) });
        }

        /// <summary>Puts the pointer on a point of the main screen: x and y from 0 to 10000 (its whole width / height).</summary>
        public static void MoveTo(int x, int y)
        {
            // absolute coordinates are 0..65535 across the main screen
            int ax = (int)(Math.Max(0, Math.Min(10000, x)) * 65535L / 10000);
            int ay = (int)(Math.Max(0, Math.Min(10000, y)) * 65535L / 10000);
            Send(new List<INPUT> { Mouse(MOVE | 0x8000 /* ABSOLUTE */, ax, ay) });
        }

        /// <summary>
        /// b = l, r, m, or x1 / x2 (the mouse's Back and Forward side buttons, which browsers and
        /// Explorer use for history); s = click, double, down or up.
        /// </summary>
        public static void Button(string b, string s)
        {
            bool x = b == "x1" || b == "x2";
            uint down = x ? XDOWN : b == "r" ? RIGHTDOWN : b == "m" ? MIDDLEDOWN : LEFTDOWN;
            uint up = x ? XUP : b == "r" ? RIGHTUP : b == "m" ? MIDDLEUP : LEFTUP;
            int data = b == "x1" ? 1 : b == "x2" ? 2 : 0;
            var l = new List<INPUT>();
            int times = s == "double" ? 2 : 1;
            for (int i = 0; i < times; i++)
            {
                if (s != "up") l.Add(Mouse(down, 0, 0, data));
                if (s != "down") l.Add(Mouse(up, 0, 0, data));
            }
            Send(l);
        }

        /// <summary>In wheel units: 120 is one notch. Positive dy scrolls up, positive dx right.</summary>
        public static void Scroll(int dy, int dx)
        {
            var l = new List<INPUT>();
            if (dy != 0) l.Add(Mouse(WHEEL, 0, 0, dy));
            if (dx != 0) l.Add(Mouse(HWHEEL, 0, 0, dx));
            Send(l);
        }

        public static void Text(string text)
        {
            var l = new List<INPUT>();
            foreach (char c in text)
            {
                if (c == '\r') continue;
                if (c == '\n')
                {
                    l.Add(Key(0x0D, 0, 0));
                    l.Add(Key(0x0D, 0, KEYUP));
                    continue;
                }
                l.Add(Key(0, c, UNICODE));
                l.Add(Key(0, c, UNICODE | KEYUP));
            }
            Send(l);
        }

        static readonly Dictionary<string, ushort> Vk = new Dictionary<string, ushort>
        {
            { "enter", 0x0D }, { "backspace", 0x08 }, { "tab", 0x09 }, { "esc", 0x1B }, { "space", 0x20 },
            { "pgup", 0x21 }, { "pgdn", 0x22 }, { "end", 0x23 }, { "home", 0x24 },
            { "left", 0x25 }, { "up", 0x26 }, { "right", 0x27 }, { "down", 0x28 },
            { "delete", 0x2E }, { "win", 0x5B }, { "apps", 0x5D }, { "prtsc", 0x2C },
            { "mute", 0xAD }, { "voldown", 0xAE }, { "volup", 0xAF },
            { "next", 0xB0 }, { "prev", 0xB1 }, { "playpause", 0xB3 },
            { "ctrl", 0x11 }, { "shift", 0x10 }, { "alt", 0x12 },
        };

        // keys that need the "extended" flag, or Windows reads them as the numpad ones
        static readonly HashSet<ushort> Extended = new HashSet<ushort>
        {
            0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27, 0x28, 0x2E, 0x5B, 0x5D, 0x2C, 0xAD, 0xAE, 0xAF, 0xB0, 0xB1, 0xB3,
        };

        static ushort VkOf(string name)
        {
            ushort v;
            if (Vk.TryGetValue(name, out v)) return v;
            if (name.Length == 1 && name[0] >= 'a' && name[0] <= 'z') return (ushort)char.ToUpperInvariant(name[0]);
            if (name.Length == 1 && name[0] >= '0' && name[0] <= '9') return name[0];
            int f;
            if (name.StartsWith("f") && int.TryParse(name.Substring(1), out f) && f >= 1 && f <= 12) return (ushort)(0x70 + f - 1);
            return 0;
        }

        /// <summary>Pinch zoom: Ctrl + wheel, which browsers, viewers and Office understand. Positive zooms in.</summary>
        public static void Zoom(int delta)
        {
            Send(new List<INPUT> { Key(0x11, 0, 0), Mouse(WHEEL, 0, 0, delta), Key(0x11, 0, KEYUP) });
        }

        // keys held down by a gesture (Alt for the app switcher), with the time of the last news about them
        static readonly Dictionary<ushort, DateTime> held = new Dictionary<ushort, DateTime>();
        static System.Threading.Timer watchdog;

        /// <summary>
        /// Holds a key down or lets it go, for gestures that keep a key down (three fingers: Alt stays
        /// down while the app switcher is open). A key held 8 s with no news is let go, in case the
        /// "up" got lost on the network.
        /// </summary>
        public static bool Hold(string key, bool down)
        {
            ushort vk = VkOf(key);
            if (vk == 0) return false;
            uint ext = Extended.Contains(vk) ? EXTENDED : 0;
            lock (held)
            {
                if (down)
                {
                    if (!held.ContainsKey(vk)) Send(new List<INPUT> { Key(vk, 0, ext) });
                    held[vk] = DateTime.UtcNow;
                    if (watchdog == null) watchdog = new System.Threading.Timer(_ => ReleaseStale(), null, 2000, 2000);
                }
                else if (held.Remove(vk))
                {
                    Send(new List<INPUT> { Key(vk, 0, ext | KEYUP) });
                }
            }
            return true;
        }

        static void ReleaseStale()
        {
            lock (held)
            {
                foreach (var vk in new List<ushort>(held.Keys))
                {
                    if ((DateTime.UtcNow - held[vk]).TotalSeconds < 8) continue;
                    held.Remove(vk);
                    Send(new List<INPUT> { Key(vk, 0, (Extended.Contains(vk) ? EXTENDED : 0) | KEYUP) });
                }
                if (held.Count == 0 && watchdog != null) { watchdog.Dispose(); watchdog = null; }
            }
        }

        /// <summary>Presses one key with modifiers, e.g. key "c" with mods "ctrl". Unknown names do nothing.</summary>
        public static bool Press(string key, string mods)
        {
            ushort vk = VkOf(key);
            if (vk == 0) return false;
            var held = new List<ushort>();
            foreach (string m in (mods ?? "").Split(','))
            {
                ushort mv = m == "ctrl" ? (ushort)0x11 : m == "shift" ? (ushort)0x10 : m == "alt" ? (ushort)0x12 : m == "win" ? (ushort)0x5B : (ushort)0;
                if (mv != 0 && !held.Contains(mv)) held.Add(mv);
            }
            var l = new List<INPUT>();
            foreach (ushort m in held) l.Add(Key(m, 0, Extended.Contains(m) ? EXTENDED : 0));
            uint ext = Extended.Contains(vk) ? EXTENDED : 0;
            l.Add(Key(vk, 0, ext));
            l.Add(Key(vk, 0, ext | KEYUP));
            for (int i = held.Count - 1; i >= 0; i--) l.Add(Key(held[i], 0, (Extended.Contains(held[i]) ? EXTENDED : 0) | KEYUP));
            Send(l);
            return true;
        }
    }
}
