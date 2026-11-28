using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Imaging;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;

namespace TapMirror
{
    /// <summary>
    /// The windows Alt+Tab shows, for the phone's window manager: bring one to the front,
    /// minimize it, close it, or end its task.
    /// </summary>
    static class WinList
    {
        delegate bool EnumProc(IntPtr h, IntPtr l);
        [DllImport("user32.dll")] static extern bool EnumWindows(EnumProc f, IntPtr l);
        [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
        [DllImport("user32.dll")] static extern bool IsWindow(IntPtr h);
        [DllImport("user32.dll")] static extern bool IsIconic(IntPtr h);
        [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
        [DllImport("user32.dll")] static extern int GetWindowTextLength(IntPtr h);
        [DllImport("user32.dll")] static extern IntPtr GetWindow(IntPtr h, uint cmd);
        [DllImport("user32.dll", EntryPoint = "GetWindowLongPtrW")] static extern IntPtr GetWindowLongPtr(IntPtr h, int index);
        [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
        [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();
        [DllImport("user32.dll")] static extern bool ShowWindow(IntPtr h, int cmd);
        [DllImport("user32.dll")] static extern bool PostMessage(IntPtr h, uint msg, IntPtr w, IntPtr l);
        [DllImport("dwmapi.dll")] static extern int DwmGetWindowAttribute(IntPtr h, int attr, out int value, int size);

        const int GWL_EXSTYLE = -20;
        const long WS_EX_TOOLWINDOW = 0x80, WS_EX_APPWINDOW = 0x40000, WS_EX_NOACTIVATE = 0x8000000;

        public class Win
        {
            public IntPtr Handle;
            public string Title, App, Key;
            public int Pid;
            public bool Minimized, Front;
        }

        /// <summary>Like Alt+Tab: visible, titled, not cloaked (other desktops, suspended Store apps), not tool windows.</summary>
        static bool IsAltTab(IntPtr h)
        {
            if (!IsWindowVisible(h) || GetWindowTextLength(h) == 0) return false;
            if (GetWindow(h, 4 /* GW_OWNER */) != IntPtr.Zero) return false;
            long ex = GetWindowLongPtr(h, GWL_EXSTYLE).ToInt64();
            if ((ex & WS_EX_APPWINDOW) == 0 && ((ex & WS_EX_TOOLWINDOW) != 0 || (ex & WS_EX_NOACTIVATE) != 0)) return false;
            int cloaked;
            if (DwmGetWindowAttribute(h, 14 /* DWMWA_CLOAKED */, out cloaked, 4) == 0 && cloaked != 0) return false;
            return true;
        }

        public static List<Win> List()
        {
            var list = new List<Win>();
            IntPtr front = GetForegroundWindow();
            uint self = (uint)Process.GetCurrentProcess().Id;
            EnumWindows((h, l) =>
            {
                if (!IsAltTab(h)) return true;
                uint pid;
                GetWindowThreadProcessId(h, out pid);
                if (pid == self) return true;
                var sb = new StringBuilder(GetWindowTextLength(h) + 1);
                GetWindowText(h, sb, sb.Capacity);
                string title = sb.ToString().Trim();
                if (title == "" || title == "Program Manager") return true;
                string key = "", app = "";
                try
                {
                    var p = Process.GetProcessById((int)pid);
                    key = p.ProcessName.ToLowerInvariant();
                    app = AppVolume.NameOf(key, (int)pid);
                }
                catch { }
                list.Add(new Win
                {
                    Handle = h, Title = title.Length > 120 ? title.Substring(0, 120) : title,
                    App = app, Key = key, Pid = (int)pid, Minimized = IsIconic(h), Front = h == front,
                });
                return list.Count < 30;
            }, IntPtr.Zero);
            return list; // EnumWindows goes top to bottom: the same order as Alt+Tab
        }

        /// <summary>Accepts only a window Alt+Tab would show, so the phone can't touch hidden or system windows.</summary>
        static bool Valid(IntPtr h)
        {
            return h != IntPtr.Zero && IsWindow(h) && IsAltTab(h);
        }

        public static bool Focus(IntPtr h)
        {
            if (!Valid(h)) return false;
            Tools.BringToFront(h); // restores it if minimized, keeps it maximized if it was
            return true;
        }

        public static bool Minimize(IntPtr h)
        {
            if (!Valid(h)) return false;
            ShowWindow(h, 6 /* SW_MINIMIZE */);
            return true;
        }

        /// <summary>Asks the window to close, as its X button does (the app may ask to save first).</summary>
        public static bool Close(IntPtr h)
        {
            if (!Valid(h)) return false;
            PostMessage(h, 0x0010 /* WM_CLOSE */, IntPtr.Zero, IntPtr.Zero);
            return true;
        }

        /// <summary>Ends the window's process, as Task Manager's "End task" does. Unsaved work is lost.</summary>
        public static bool Kill(IntPtr h)
        {
            if (!Valid(h)) return false;
            uint pid;
            GetWindowThreadProcessId(h, out pid);
            if (pid == 0 || pid == (uint)Process.GetCurrentProcess().Id) return false;
            using (var p = Process.GetProcessById((int)pid))
            {
                string name = p.ProcessName.ToLowerInvariant();
                // never the shell or session processes: that would break the desktop
                if (name == "explorer" || name == "dwm" || name == "csrss" || name == "winlogon" || name == "svchost") return false;
                Log.Write("end task: " + p.ProcessName + " (" + pid + ")");
                p.Kill();
            }
            return true;
        }

        // process name -> small PNG of its icon; icons of a running program don't change
        static readonly Dictionary<string, byte[]> icons = new Dictionary<string, byte[]>();

        /// <summary>The program's icon as a 48 px PNG, or null.</summary>
        public static byte[] Icon(string key)
        {
            byte[] png;
            if (icons.TryGetValue(key, out png)) return png;
            png = null;
            try
            {
                foreach (var p in Process.GetProcessesByName(key))
                {
                    string path;
                    try { path = p.MainModule.FileName; } catch { continue; }
                    using (var ico = System.Drawing.Icon.ExtractAssociatedIcon(path))
                    using (var bmp = new Bitmap(48, 48))
                    {
                        using (var g = Graphics.FromImage(bmp))
                        {
                            g.InterpolationMode = System.Drawing.Drawing2D.InterpolationMode.HighQualityBicubic;
                            using (var big = ico.ToBitmap()) g.DrawImage(big, 0, 0, 48, 48);
                        }
                        using (var ms = new MemoryStream())
                        {
                            bmp.Save(ms, ImageFormat.Png);
                            png = ms.ToArray();
                        }
                    }
                    break;
                }
            }
            catch (Exception e) { Log.Write("icon " + key + ": " + e.Message); }
            if (png != null && png.Length > 20000) png = null;
            icons[key] = png;
            return png;
        }
    }
}
