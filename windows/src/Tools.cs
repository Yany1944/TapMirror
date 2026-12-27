using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Net;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text.RegularExpressions;
using System.Threading;

namespace TapMirror
{
    /// <summary>Finding and running scrcpy/adb, downloading scrcpy, firewall and window helpers.</summary>
    static class Tools
    {
        public const string PhonePackage = "io.github.yany1944.tapmirror";

        // ---------- scrcpy and adb ----------

        /// <summary>Folder that holds scrcpy.exe, or null.</summary>
        public static string ScrcpyDir()
        {
            var candidates = new List<string>();
            if (Config.ScrcpyDir != "") candidates.Add(Config.ScrcpyDir);
            string exeDir = AppDomain.CurrentDomain.BaseDirectory;
            candidates.Add(exeDir);
            candidates.Add(Path.Combine(exeDir, "scrcpy"));
            if (Directory.Exists(Config.LocalData))
            {
                // downloaded copies: newest version first
                candidates.AddRange(Directory.GetDirectories(Config.LocalData, "scrcpy-win64-*")
                    .OrderByDescending(d => d, StringComparer.OrdinalIgnoreCase));
            }
            string path = Environment.GetEnvironmentVariable("PATH") ?? "";
            candidates.AddRange(path.Split(';'));
            foreach (string d in candidates)
            {
                try
                {
                    if (d.Trim() != "" && File.Exists(Path.Combine(d.Trim(), "scrcpy.exe"))) return d.Trim();
                }
                catch (ArgumentException) { }
            }
            return null;
        }

        public static string AdbPath()
        {
            if (Config.Adb != "" && File.Exists(Config.Adb)) return Config.Adb;
            string dir = ScrcpyDir();
            if (dir != null && File.Exists(Path.Combine(dir, "adb.exe"))) return Path.Combine(dir, "adb.exe");
            return "adb.exe"; // from PATH, if any
        }

        [DllImport("user32.dll")] static extern int GetSystemMetrics(int index);
        [DllImport("kernel32.dll")] static extern bool SetHandleInformation(IntPtr h, uint mask, uint flags);

        static long endingSince; // ticks; 0 = no shutdown seen

        /// <summary>Windows is shutting down or signing out (or TapMirror itself started that).</summary>
        public static void MarkEnding() { Interlocked.Exchange(ref endingSince, DateTime.UtcNow.Ticks); }

        /// <summary>
        /// True while Windows shuts down. A program started then can't load its DLLs and Windows shows
        /// "adb.exe - Application Error 0xc0000142". Kept for 2 minutes after the signal, in case the
        /// shutdown is cancelled.
        /// </summary>
        public static bool Ending
        {
            get
            {
                if (GetSystemMetrics(0x2000 /* SM_SHUTTINGDOWN */) != 0) return true;
                long t = Interlocked.Read(ref endingSince);
                return t != 0 && DateTime.UtcNow.Ticks - t < TimeSpan.FromMinutes(2).Ticks;
            }
        }

        /// <summary>
        /// Child processes inherit sockets: without this the adb server that scrcpy starts keeps the
        /// port open after TapMirror exits, and a closed connection stays open for the phone.
        /// </summary>
        public static void NoInherit(System.Net.Sockets.Socket s)
        {
            SetHandleInformation(s.Handle, 1 /* HANDLE_FLAG_INHERIT */, 0);
        }

        /// <summary>Runs a console program without a window and returns stdout + stderr.</summary>
        public static string Run(string exe, string args, int timeoutMs)
        {
            return Run(exe, args, timeoutMs, false);
        }

        static string Run(string exe, string args, int timeoutMs, bool adb)
        {
            if (Ending) return "error: Windows is shutting down";
            var psi = new ProcessStartInfo(exe, args)
            {
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true,
            };
            if (adb) UseOurAdbServer(psi);
            try
            {
                using (var p = Process.Start(psi))
                {
                    var err = p.StandardError.ReadToEndAsync();
                    var outp = p.StandardOutput.ReadToEndAsync();
                    if (!p.WaitForExit(timeoutMs)) { try { p.Kill(); } catch { } }
                    return outp.Result + err.Result;
                }
            }
            catch (Exception e)
            {
                return "error: " + e.Message;
            }
        }

        public static string Adb(string args, int timeoutMs)
        {
            return Run(AdbPath(), args, timeoutMs, true);
        }

        // ---------- which adb server ----------

        const int DefaultAdbPort = 5037;
        const int OwnAdbPort = 27198; // next to TapMirror's own 27199

        static int adbPort;            // 0 = not chosen yet
        static DateTime adbPortChecked;

        /// <summary>
        /// adb commands go to the adb server on port 5037, whoever started it. Other programs (phone
        /// managers, emulators) ship old adb builds, and since their protocol version is the same (41)
        /// our adb uses their server instead of restarting it. An adb older than 30 has no Wireless
        /// debugging: "pair" says "unknown host service", mDNS finds nothing and connecting to the
        /// phone's TLS port gets no answer. Then TapMirror runs its own server on another port.
        /// </summary>
        public static int AdbServerPort()
        {
            if (usbPort != 0) return usbPort;
            if (adbPort == OwnAdbPort) return adbPort; // the other server usually comes back: stay apart
            if (adbPort != 0 && (DateTime.Now - adbPortChecked).TotalSeconds < 20) return adbPort;
            adbPortChecked = DateTime.Now;
            string exe;
            int version;
            if (OtherAdbServer(out exe, out version))
            {
                Log.Write("another program's adb server is on port " + DefaultAdbPort + " (" + exe + ", version " +
                    (version > 0 ? version.ToString() : "unknown") + "), too old for Wireless debugging; " +
                    "TapMirror uses its own on port " + OwnAdbPort);
                adbPort = OwnAdbPort;
            }
            else adbPort = DefaultAdbPort;
            return adbPort;
        }

        // ---------- a phone on the cable ----------

        // The adb server this thread's cable session uses, when it isn't the one TapMirror chose: only one
        // server can hold the phone's USB connection, and another program's old one works fine over a cable.
        [ThreadStatic] static int usbPort;

        /// <summary>The cable session on this thread is over: back to the chosen adb server.</summary>
        public static void UsbDone() { usbPort = 0; }

        /// <summary>
        /// The adb serial of the phone that has this address on the network and is also connected to this PC
        /// by cable, or null. Waits a little: USB debugging may have been turned on just now, and the first
        /// time the phone asks its user to allow this PC (unauthorized is true if that didn't happen).
        /// restartAdb is called once if nothing shows up: an adb server can lose a phone on USB for good
        /// (another adb server took it for a moment, the PC slept) and sees it again only after a restart.
        /// </summary>
        public static string FindUsb(string ip, string model, int waitMs, int allowMs, Func<bool> cancelled, Action restartAdb, out bool unauthorized)
        {
            bool restarted = false;
            var sw = Stopwatch.StartNew();
            while (true)
            {
                unauthorized = false;
                usbPort = 0;
                if (AdbServerPort() != DefaultAdbPort)
                {
                    // the other program's server has the phone; two servers asking for it cut each other off
                    usbPort = DefaultAdbPort;
                    if (!AdbServerRunning()) usbPort = 0;
                }
                string serial = UsbPhone(ip, model, out unauthorized);
                if (serial != null) return serial;
                usbPort = 0;
                if (cancelled() || sw.ElapsedMilliseconds > (unauthorized ? allowMs : waitMs)) return null;
                if (!restarted && !unauthorized && sw.ElapsedMilliseconds > 2500)
                {
                    restarted = true;
                    restartAdb();
                }
                Thread.Sleep(500);
            }
        }

        static string UsbPhone(string ip, string model, out bool asking)
        {
            List<string> ready = UsbSerials(Adb("devices", 8000), out asking);
            foreach (string serial in ready)
                if (Adb("-s " + serial + " shell ip -o -4 addr show", 4000).Contains(" " + ip + "/")) return serial;
            // the address differs behind a VPN or a second router: then the model has to do, if only one fits
            var same = ready.Where(x => Adb("-s " + x + " shell getprop ro.product.model", 4000).Trim() == model).ToList();
            return same.Count == 1 ? same[0] : null;
        }

        /// <summary>Phones on USB in the output of "adb devices". asking: one waits for "Allow USB debugging?".</summary>
        public static List<string> UsbSerials(string devices, out bool asking)
        {
            var ready = new List<string>();
            asking = false;
            foreach (string line in devices.Split('\n'))
            {
                string[] f = line.Trim().Split('\t');
                // network ones are ip:port or mDNS names
                if (f.Length < 2 || f[0].Contains(":") || f[0].Contains("._adb") || f[0].StartsWith("emulator-")) continue;
                if (f[1] == "device") ready.Add(f[0]);
                else if (f[1] == "unauthorized" || f[1] == "authorizing") asking = true;
            }
            return ready;
        }

        /// <summary>For adb and scrcpy (which runs adb): talk to the server TapMirror chose.</summary>
        public static void UseOurAdbServer(ProcessStartInfo psi)
        {
            int port = AdbServerPort();
            if (port != DefaultAdbPort) psi.EnvironmentVariables["ANDROID_ADB_SERVER_PORT"] = port.ToString();
        }

        /// <summary>
        /// True if the adb server on port 5037 is another program's adb older than 30 (or one whose
        /// version can't be read). exe and version describe it, also when false.
        /// </summary>
        public static bool OtherAdbServer(out string exe, out int version)
        {
            exe = null;
            version = 0;
            int pid = ListeningPid(DefaultAdbPort);
            if (pid == 0) return false;
            exe = ProcessPath(pid);
            if (exe == null) { exe = "process " + pid; return false; } // can't tell: keep the old behaviour
            if (string.Equals(Path.GetFullPath(exe), FullPath(AdbPath()), StringComparison.OrdinalIgnoreCase)) return false;
            // only an adb is asked its version; anything else on the port isn't usable anyway
            if (Path.GetFileName(exe).IndexOf("adb", StringComparison.OrdinalIgnoreCase) < 0) return true;
            var m = Regex.Match(Run(exe, "version", 5000), @"Version (\d+)\.");
            if (m.Success) version = int.Parse(m.Groups[1].Value);
            return version < 30;
        }

        static string FullPath(string exe)
        {
            try { return Path.GetFullPath(exe); } catch { return exe; }
        }

        /// <summary>The process listening on a local TCP port, or 0. netstat's state names are translated, so they aren't read.</summary>
        static int ListeningPid(int port)
        {
            string netstat = Run(Path.Combine(Environment.SystemDirectory, "netstat.exe"), "-ano -p TCP", 10000);
            foreach (string line in netstat.Split('\n'))
            {
                var m = Regex.Match(line, @"^\s*TCP\s+\S+:" + port + @"\s+\S+:0\s+\S+\s+(\d+)\s*$");
                if (m.Success) return int.Parse(m.Groups[1].Value);
            }
            return 0;
        }

        [DllImport("kernel32.dll", SetLastError = true)] static extern IntPtr OpenProcess(uint access, bool inherit, int pid);
        [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr h);
        [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
        static extern bool QueryFullProcessImageName(IntPtr h, int flags, System.Text.StringBuilder name, ref int size);

        static string ProcessPath(int pid)
        {
            IntPtr h = OpenProcess(0x1000 /* PROCESS_QUERY_LIMITED_INFORMATION */, false, pid);
            if (h == IntPtr.Zero) return null;
            try
            {
                var sb = new System.Text.StringBuilder(1024);
                int size = sb.Capacity;
                return QueryFullProcessImageName(h, 0, sb, ref size) ? sb.ToString() : null;
            }
            finally { CloseHandle(h); }
        }

        /// <summary>Wireless debugging uses a random port; find it over mDNS by the phone's IP.</summary>
        public static int FindTlsPort(string ip, int timeoutMs)
        {
            var until = DateTime.Now.AddMilliseconds(timeoutMs);
            while (true)
            {
                foreach (string line in Adb("mdns services", 5000).Split('\n'))
                {
                    if (!line.Contains("_adb-tls-connect._tcp")) continue;
                    var m = Regex.Match(line, Regex.Escape(ip) + @":(\d+)");
                    if (m.Success) return int.Parse(m.Groups[1].Value);
                }
                if (DateTime.Now > until) return 0;
                Thread.Sleep(700);
            }
        }

        /// <summary>
        /// Address of the "Pair device with pairing code" dialog open on a phone, found over mDNS, or null.
        /// Without an ip, only if exactly one phone shows the dialog.
        /// </summary>
        public static string FindPairing(string ip)
        {
            var found = new List<string>();
            foreach (string line in Adb("mdns services", 5000).Split('\n'))
            {
                if (!line.Contains("_adb-tls-pairing._tcp")) continue;
                var m = Regex.Match(line, @"(\d+(?:\.\d+){3}):\d+");
                if (m.Success && (ip == null || m.Groups[1].Value == ip) && !found.Contains(m.Value)) found.Add(m.Value);
            }
            return found.Count == 1 ? found[0] : null;
        }

        public static bool Connect(string serial, out string output)
        {
            bool rejected;
            return Connect(serial, out output, out rejected);
        }

        /// <summary>
        /// rejected: the phone answers but doesn't accept this PC's adb key (never paired, or a new key
        /// after reinstalling Windows). adb has no message of its own for that: it says "failed to connect
        /// to" at once, while a silent phone takes 10 s and a closed port says "cannot connect to".
        /// </summary>
        public static bool Connect(string serial, out string output, out bool rejected, Func<bool> cancelled = null)
        {
            rejected = false;
            int fast = 0;
            output = "";
            Adb("disconnect " + serial, 3000);
            for (int i = 0; i < 6; i++)
            {
                if (i > 0) Thread.Sleep(700);
                if (cancelled != null && cancelled()) return false;
                var sw = Stopwatch.StartNew();
                output = Adb("connect " + serial, 6000).Trim();
                if (output.Contains("connected to") && !output.Contains("failed"))
                {
                    // "already connected" also covers an earlier attempt that is still hanging
                    if (!output.Contains("already") || Adb("-s " + serial + " get-state", 3000).Trim() == "device") return true;
                    output = "no answer from " + serial;
                }
                fast = output.Contains("failed to connect to") && sw.ElapsedMilliseconds < 4000 ? fast + 1 : 0;
            }
            rejected = fast >= 3; // adbd just starting can fail once or twice
            return false;
        }

        public static bool AdbServerRunning()
        {
            try
            {
                using (var c = new System.Net.Sockets.TcpClient())
                    return c.ConnectAsync("127.0.0.1", AdbServerPort()).Wait(300) && c.Connected;
            }
            catch { return false; }
        }

        /// <summary>Stops the adb server if no device uses it. True if it was stopped.</summary>
        public static bool StopAdbServer()
        {
            string devices = Adb("devices", 5000);
            if (devices.Split('\n').Count(l => l.Contains("\t")) != 0) return false;
            Adb("kill-server", 5000);
            return true;
        }

        // ---------- downloading scrcpy ----------

        /// <summary>Downloads the latest official scrcpy for Windows from GitHub, checks its SHA-256 and unpacks it.</summary>
        public static string DownloadScrcpy(Action<string> progress)
        {
            ServicePointManager.SecurityProtocol |= SecurityProtocolType.Tls12 | (SecurityProtocolType)12288; // TLS 1.3
            string json;
            using (var wc = new WebClient())
            {
                wc.Headers[HttpRequestHeader.UserAgent] = "TapMirror";
                json = wc.DownloadString("https://api.github.com/repos/Genymobile/scrcpy/releases/latest");
            }
            var zipMatch = Regex.Match(json, "\"browser_download_url\"\\s*:\\s*\"([^\"]*/(scrcpy-win64-v[^\"/]*\\.zip))\"");
            if (!zipMatch.Success) throw new Exception("No Windows build in the latest scrcpy release.");
            string zipUrl = zipMatch.Groups[1].Value, zipName = zipMatch.Groups[2].Value;
            var sumsMatch = Regex.Match(json, "\"browser_download_url\"\\s*:\\s*\"([^\"]*/SHA256SUMS\\.txt)\"");

            Directory.CreateDirectory(Config.LocalData);
            string zipPath = Path.Combine(Path.GetTempPath(), zipName);
            using (var wc = new WebClient())
            {
                wc.Headers[HttpRequestHeader.UserAgent] = "TapMirror";
                wc.DownloadProgressChanged += (s, e) => progress("Downloading " + zipName + ": " + e.ProgressPercentage + "%");
                wc.DownloadFileTaskAsync(zipUrl, zipPath).Wait();
                if (sumsMatch.Success)
                {
                    wc.Headers[HttpRequestHeader.UserAgent] = "TapMirror";
                    string sums = wc.DownloadString(sumsMatch.Groups[1].Value);
                    var line = sums.Split('\n').FirstOrDefault(l => l.Contains(zipName));
                    if (line == null) throw new Exception("No checksum for " + zipName + ".");
                    string expected = line.Trim().Split(' ')[0].ToLowerInvariant();
                    string actual;
                    using (var sha = SHA256.Create())
                    using (var f = File.OpenRead(zipPath))
                        actual = BitConverter.ToString(sha.ComputeHash(f)).Replace("-", "").ToLowerInvariant();
                    if (actual != expected) throw new Exception("Checksum mismatch for " + zipName + ".");
                }
            }

            progress("Unpacking " + zipName);
            string tmp = Path.Combine(Config.LocalData, "unpack-" + Guid.NewGuid().ToString("N"));
            ZipFile.ExtractToDirectory(zipPath, tmp);
            File.Delete(zipPath);
            string exe = Directory.GetFiles(tmp, "scrcpy.exe", SearchOption.AllDirectories).FirstOrDefault();
            if (exe == null) throw new Exception("scrcpy.exe not found in " + zipName + ".");
            string target = Path.Combine(Config.LocalData, Path.GetFileNameWithoutExtension(zipName));
            if (Directory.Exists(target)) Directory.Delete(target, true);
            Directory.Move(Path.GetDirectoryName(exe), target);
            if (Directory.Exists(tmp)) Directory.Delete(tmp, true);
            return target;
        }

        // ---------- Windows Firewall ----------

        const string RuleName = "TapMirror";

        /// <summary>True if the firewall is on for the active network and has no TapMirror rule.</summary>
        public static bool FirewallMayBlock()
        {
            try
            {
                Type t = Type.GetTypeFromProgID("HNetCfg.FwPolicy2");
                object fw = Activator.CreateInstance(t);
                int profiles = (int)t.InvokeMember("CurrentProfileTypes", BindingFlags.GetProperty, null, fw, null);
                bool on = false;
                foreach (int bit in new[] { 1, 2, 4 })
                {
                    if ((profiles & bit) != 0 &&
                        (bool)t.InvokeMember("FirewallEnabled", BindingFlags.GetProperty, null, fw, new object[] { bit }))
                        on = true;
                }
                if (!on) return false;
                object rules = t.InvokeMember("Rules", BindingFlags.GetProperty, null, fw, null);
                try
                {
                    // both: UDP for the phone's messages, TCP for the screen picture
                    rules.GetType().InvokeMember("Item", BindingFlags.InvokeMethod, null, rules, new object[] { RuleName });
                    rules.GetType().InvokeMember("Item", BindingFlags.InvokeMethod, null, rules, new object[] { RuleName + " screen" });
                    return false;
                }
                catch { return true; }
            }
            catch { return false; }
        }

        /// <summary>Adds inbound rules for the TapMirror port: UDP for messages, TCP for the screen picture (shows the UAC prompt).</summary>
        public static bool AddFirewallRule()
        {
            string exe = System.Windows.Forms.Application.ExecutablePath;
            string cmd = "/c netsh advfirewall firewall delete rule name=\"" + RuleName + "\" >nul & " +
                         "netsh advfirewall firewall delete rule name=\"" + RuleName + " screen\" >nul & " +
                         "netsh advfirewall firewall add rule name=\"" + RuleName + "\" dir=in action=allow enable=yes " +
                         "profile=any protocol=UDP localport=" + Server.Port + " program=\"" + exe + "\" && " +
                         "netsh advfirewall firewall add rule name=\"" + RuleName + " screen\" dir=in action=allow enable=yes " +
                         "profile=any protocol=TCP localport=" + Server.Port + " program=\"" + exe + "\"";
            try
            {
                var p = Process.Start(new ProcessStartInfo("cmd.exe", cmd)
                {
                    Verb = "runas",
                    UseShellExecute = true,
                    WindowStyle = ProcessWindowStyle.Hidden,
                });
                p.WaitForExit();
                return p.ExitCode == 0;
            }
            catch { return false; } // UAC cancelled
        }

        // ---------- windows ----------

        [DllImport("user32.dll")] static extern bool SetForegroundWindow(IntPtr h);
        [DllImport("user32.dll")] static extern bool ShowWindow(IntPtr h, int cmd);
        [DllImport("user32.dll")] static extern bool BringWindowToTop(IntPtr h);
        [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();
        [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, IntPtr pid);
        [DllImport("user32.dll")] static extern bool AttachThreadInput(uint from, uint to, bool attach);
        [DllImport("user32.dll")] static extern bool SetWindowPos(IntPtr h, IntPtr after, int x, int y, int cx, int cy, uint flags);
        [DllImport("kernel32.dll")] static extern uint GetCurrentThreadId();
        [DllImport("user32.dll")] static extern bool IsIconic(IntPtr h);

        public static IntPtr WindowOf(Process p)
        {
            try
            {
                if (p == null || p.HasExited) return IntPtr.Zero;
                p.Refresh();
                return p.MainWindowHandle;
            }
            catch { return IntPtr.Zero; }
        }

        /// <summary>
        /// Windows refuses SetForegroundWindow from background apps; attaching to the foreground
        /// thread's input lifts that, and a topmost flip makes the window visible either way.
        /// </summary>
        public static void BringToFront(IntPtr h)
        {
            // restore only a minimized window: SW_RESTORE would also un-maximize a maximized one
            if (IsIconic(h)) ShowWindow(h, 9); // SW_RESTORE
            uint fgThread = GetWindowThreadProcessId(GetForegroundWindow(), IntPtr.Zero);
            uint me = GetCurrentThreadId();
            bool attached = fgThread != 0 && fgThread != me && AttachThreadInput(me, fgThread, true);
            SetWindowPos(h, new IntPtr(-1), 0, 0, 0, 0, 0x0003); // HWND_TOPMOST, keep size and position
            SetWindowPos(h, new IntPtr(-2), 0, 0, 0, 0, 0x0003); // HWND_NOTOPMOST
            BringWindowToTop(h);
            SetForegroundWindow(h);
            if (attached) AttachThreadInput(me, fgThread, false);
        }
    }
}
