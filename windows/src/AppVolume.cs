using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Runtime.InteropServices;

namespace TapMirror
{
    /// <summary>
    /// Volume of one app, like the Windows Volume Mixer does it: the audio sessions of the app's
    /// processes on the default output device. The app is the one the media controls report
    /// (Spotify, a browser playing YouTube...).
    /// </summary>
    static class AppVolume
    {
        [ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")]
        class MMDeviceEnumerator { }

        [Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        interface IMMDeviceEnumerator
        {
            int EnumAudioEndpoints(); // not used, keeps the vtable order
            [PreserveSig] int GetDefaultAudioEndpoint(int dataFlow, int role, out IMMDevice device);
        }

        [Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        interface IMMDevice
        {
            [PreserveSig] int Activate(ref Guid iid, int clsCtx, IntPtr activationParams, [MarshalAs(UnmanagedType.IUnknown)] out object iface);
        }

        [Guid("77AA99A0-1BD6-484F-8BC7-2C654C9A9B6F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        interface IAudioSessionManager2
        {
            int GetAudioSessionControl();
            int GetSimpleAudioVolume();
            [PreserveSig] int GetSessionEnumerator(out IAudioSessionEnumerator e);
        }

        [Guid("E2F5BB11-0570-40CA-ACDD-3AA01277DEE8"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        interface IAudioSessionEnumerator
        {
            [PreserveSig] int GetCount(out int count);
            [PreserveSig] int GetSession(int index, out IAudioSessionControl2 session);
        }

        [Guid("bfb7ff88-7239-4fc9-8fa2-07c950be9c6d"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        interface IAudioSessionControl2
        {
            // IAudioSessionControl
            [PreserveSig] int GetState(out int state);
            int GetDisplayName();
            int SetDisplayName();
            int GetIconPath();
            int SetIconPath();
            int GetGroupingParam();
            int SetGroupingParam();
            int RegisterAudioSessionNotification();
            int UnregisterAudioSessionNotification();
            // IAudioSessionControl2
            int GetSessionIdentifier();
            int GetSessionInstanceIdentifier();
            [PreserveSig] int GetProcessId(out uint pid);
            [PreserveSig] int IsSystemSoundsSession();
        }

        [Guid("87CE5498-68D6-44E5-9215-6DA47EF883D8"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        interface ISimpleAudioVolume
        {
            [PreserveSig] int SetMasterVolume(float level, ref Guid context);
            [PreserveSig] int GetMasterVolume(out float level);
            [PreserveSig] int SetMute(bool mute, ref Guid context);
            [PreserveSig] int GetMute(out bool mute);
        }

        [Guid("5CDF2C82-841E-4546-9722-0CF74078229A"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        interface IAudioEndpointVolume
        {
            int RegisterControlChangeNotify();
            int UnregisterControlChangeNotify();
            int GetChannelCount();
            int SetMasterVolumeLevel();
            [PreserveSig] int SetMasterVolumeLevelScalar(float level, ref Guid context);
            int GetMasterVolumeLevel();
            [PreserveSig] int GetMasterVolumeLevelScalar(out float level);
            int SetChannelVolumeLevel();
            int SetChannelVolumeLevelScalar();
            int GetChannelVolumeLevel();
            int GetChannelVolumeLevelScalar();
            [PreserveSig] int SetMute(bool mute, ref Guid context);
            [PreserveSig] int GetMute(out bool mute);
        }

        class Session
        {
            public ISimpleAudioVolume Volume;
            public string Process;
            public int Pid;
            public bool Active;
        }

        static IMMDevice Device()
        {
            var en = (IMMDeviceEnumerator)new MMDeviceEnumerator();
            IMMDevice dev;
            if (en.GetDefaultAudioEndpoint(0 /* render */, 1 /* multimedia */, out dev) != 0) return null;
            return dev;
        }

        static IAudioEndpointVolume Endpoint()
        {
            IMMDevice dev = Device();
            if (dev == null) return null;
            Guid iid = typeof(IAudioEndpointVolume).GUID;
            object o;
            if (dev.Activate(ref iid, 23, IntPtr.Zero, out o) != 0) return null;
            return (IAudioEndpointVolume)o;
        }

        /// <summary>The PC's overall volume 0–100 (the speaker icon in the taskbar), or -1 without an output device.</summary>
        public static int GetMaster(out bool muted)
        {
            muted = false;
            var e = Endpoint();
            if (e == null) return -1;
            float v;
            e.GetMasterVolumeLevelScalar(out v);
            e.GetMute(out muted);
            return (int)Math.Round(v * 100);
        }

        public static bool SetMaster(int percent)
        {
            var e = Endpoint();
            if (e == null) return false;
            Guid ctx = Guid.Empty;
            float v = Math.Max(0, Math.Min(100, percent)) / 100f;
            e.SetMasterVolumeLevelScalar(v, ref ctx);
            if (v > 0) e.SetMute(false, ref ctx);
            return true;
        }

        public static bool ToggleMasterMute()
        {
            var e = Endpoint();
            if (e == null) return false;
            bool m;
            e.GetMute(out m);
            Guid ctx = Guid.Empty;
            e.SetMute(!m, ref ctx);
            return true;
        }

        public class App
        {
            public string Key, Name;
            public int Volume;
            public bool Muted, Active;
        }

        // process name -> name people know ("chrome" -> "Google Chrome"), from the exe's description
        static readonly Dictionary<string, string> names = new Dictionary<string, string>();

        /// <summary>The name people know for a process ("chrome" -> "Google Chrome"), cached.</summary>
        public static string NameOf(string key, int pid)
        {
            return NiceName(new Session { Process = key, Pid = pid });
        }

        static string NiceName(Session x)
        {
            string n;
            if (names.TryGetValue(x.Process, out n)) return n;
            n = null;
            try
            {
                string d = Process.GetProcessById(x.Pid).MainModule.FileVersionInfo.FileDescription;
                if (!string.IsNullOrEmpty(d) && d.Length <= 40) n = d.Trim();
            }
            catch { } // protected, elevated or another bitness: try the window title
            if (n == null)
            {
                try
                {
                    string t = Process.GetProcessById(x.Pid).MainWindowTitle.Trim();
                    if (t.Length > 0 && t.Length <= 30) n = t;
                }
                catch { }
            }
            if (n != null && n.EndsWith(".exe", StringComparison.OrdinalIgnoreCase)) n = n.Substring(0, n.Length - 4);
            if (n == null) n = x.Process.Length > 0 ? char.ToUpperInvariant(x.Process[0]) + x.Process.Substring(1) : "?";
            names[x.Process] = n;
            return n;
        }

        /// <summary>Apps with sound sessions, one entry per process name, those playing first.</summary>
        public static List<App> Apps()
        {
            var byKey = new Dictionary<string, App>();
            var order = new List<App>();
            foreach (var x in Sessions())
            {
                App a;
                if (!byKey.TryGetValue(x.Process, out a))
                {
                    float v;
                    bool m;
                    x.Volume.GetMasterVolume(out v);
                    x.Volume.GetMute(out m);
                    a = new App { Key = x.Process, Name = NiceName(x), Volume = (int)Math.Round(v * 100), Muted = m };
                    byKey[x.Process] = a;
                    order.Add(a);
                }
                a.Active |= x.Active;
            }
            order.Sort((p, q) => q.Active.CompareTo(p.Active));
            if (order.Count > 12) order.RemoveRange(12, order.Count - 12);
            return order;
        }

        /// <summary>Process name of the app with this media id, or null.</summary>
        public static string KeyOf(string aumid)
        {
            var s = Of(aumid);
            return s.Count > 0 ? s[0].Process : null;
        }

        public static bool SetApp(string key, int percent)
        {
            Guid ctx = Guid.Empty;
            float v = Math.Max(0, Math.Min(100, percent)) / 100f;
            bool any = false;
            foreach (var x in Sessions())
            {
                if (x.Process != key) continue;
                x.Volume.SetMasterVolume(v, ref ctx);
                if (v > 0) x.Volume.SetMute(false, ref ctx);
                any = true;
            }
            return any;
        }

        public static bool ToggleAppMute(string key)
        {
            var s = Sessions().FindAll(x => x.Process == key);
            if (s.Count == 0) return false;
            bool m;
            s[0].Volume.GetMute(out m);
            Guid ctx = Guid.Empty;
            foreach (var x in s) x.Volume.SetMute(!m, ref ctx);
            return true;
        }

        static List<Session> Sessions()
        {
            var list = new List<Session>();
            IMMDevice dev = Device();
            if (dev == null) return list;
            Guid iid = typeof(IAudioSessionManager2).GUID;
            object o;
            if (dev.Activate(ref iid, 23 /* CLSCTX_ALL */, IntPtr.Zero, out o) != 0) return list;
            IAudioSessionEnumerator se;
            if (((IAudioSessionManager2)o).GetSessionEnumerator(out se) != 0) return list;
            int n;
            se.GetCount(out n);
            for (int i = 0; i < n; i++)
            {
                IAudioSessionControl2 c;
                if (se.GetSession(i, out c) != 0 || c == null) continue;
                if (c.IsSystemSoundsSession() == 0) continue; // S_OK means it is the system sounds
                uint pid;
                c.GetProcessId(out pid);
                string name = "";
                try { name = Process.GetProcessById((int)pid).ProcessName; } catch { continue; }
                int state;
                c.GetState(out state);
                list.Add(new Session { Volume = (ISimpleAudioVolume)c, Process = name.ToLowerInvariant(), Pid = (int)pid, Active = state == 1 });
            }
            return list;
        }

        /// <summary>Names a process of the app may have, from its media id ("Spotify.exe", "Chrome", "SpotifyAB.SpotifyMusic_x!Spotify").</summary>
        static List<string> Candidates(string aumid)
        {
            var c = new List<string>();
            string s = (aumid ?? "").ToLowerInvariant();
            if (s == "") return c;
            int bang = s.IndexOf('!');
            if (bang >= 0)
            {
                c.Add(s.Substring(bang + 1));
                string pkg = s.Substring(0, bang);
                int us = pkg.IndexOf('_');
                if (us > 0) pkg = pkg.Substring(0, us);
                c.Add(pkg.Substring(pkg.LastIndexOf('.') + 1));
            }
            else
            {
                if (s.EndsWith(".exe")) s = s.Substring(0, s.Length - 4);
                c.Add(s.Substring(s.LastIndexOfAny(new[] { '\\', '/' }) + 1));
            }
            return c;
        }

        /// <summary>The sessions of the app with this media id. If none match by name, the one app that is playing sound.</summary>
        static List<Session> Of(string aumid)
        {
            var all = Sessions();
            var cand = Candidates(aumid);
            var match = all.FindAll(x => cand.Exists(k => k != "" && (x.Process == k || x.Process.Contains(k) || k.Contains(x.Process))));
            if (match.Count > 0) return match;
            // Firefox reports a hash as its id: then take the app that plays sound, if there is exactly one.
            // Not for other ids: that could change the volume of a different app.
            string id = aumid ?? "";
            if (id.Length < 12 || id.Contains(".") || id.Contains("!") || !System.Text.RegularExpressions.Regex.IsMatch(id, "^[0-9A-Fa-f]+$"))
                return new List<Session>();
            var active = all.FindAll(x => x.Active);
            var procs = new HashSet<string>();
            foreach (var x in active) procs.Add(x.Process);
            return procs.Count == 1 ? active : new List<Session>();
        }
    }
}
