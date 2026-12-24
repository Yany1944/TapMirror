using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Net.NetworkInformation;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Windows.Forms;

namespace TapMirror
{
    /// <summary>
    /// Remote control from a paired phone: mouse, keyboard, media, power, clipboard, links and quick apps.
    /// Pairing uses PAIR / PAIRKEY in the clear (the user compares a code), every command after that
    /// is a sealed SEC message. See docs/protocol.md.
    /// </summary>
    static class Remote
    {
        /// <summary>New on every start of TapMirror. Commands must carry it, so old ones can't be replayed.</summary>
        public static readonly string Boot = Crypto.RandomHex(8);

        public static readonly string AppsPath = Path.Combine(Config.AppData, "apps.txt");

        class Phone
        {
            public Crypto.Keys Keys;
            /// <summary>The same phone with its key from before the last pairing, until it uses the new one.</summary>
            public Phone Old;
            /// <summary>The old key right after it was dropped: repeats sealed with it may still be on the way.</summary>
            public Crypto.Keys Retired;
            public DateTime RetiredAt;
            public long LastSeq;
            // The latest answers, sent again if the phone repeats a command because its answer got lost. A repeat
            // may come another way (local network, then the router) and after other commands, so not only the last.
            public readonly Dictionary<long, byte[]> Replies = new Dictionary<long, byte[]>();
            public readonly Queue<long> ReplyOrder = new Queue<long>();
        }

        class PendingPair
        {
            public string Id, Name, Commit;
            public bool Revealed; // the phone showed the key it committed to, and the question is open
            public DateTime Started;
            public Crypto.Pairing Pairing;
            public byte[] Secret;
            public string Code;
            public IPEndPoint From;
            public System.Net.Sockets.UdpClient Via;
        }

        static readonly Dictionary<string, Phone> phones = new Dictionary<string, Phone>();
        static readonly object phoneLock = new object();
        // UI thread only
        static readonly Dictionary<string, PendingPair> pairing = new Dictionary<string, PendingPair>();
        // pairings answered in the last two minutes: a phone that missed the answer repeats its
        // request, and gets the same answer again instead of a new question on the PC
        static readonly Dictionary<string, PendingPair> answered = new Dictionary<string, PendingPair>();
        static readonly Dictionary<string, DateTime> answeredAt = new Dictionary<string, DateTime>();
        // When pairings started. An attacker who already showed the phone a code could start pairing after
        // pairing here until ours gives the same one; with 5 tries in 10 minutes that's 1 in 200 000.
        static readonly Queue<DateTime> pairStarts = new Queue<DateTime>();
        const int MaxPairStarts = 5;
        static bool oldPhoneWarned;
        static readonly BlockingCollection<Msg> queue = new BlockingCollection<Msg>(256);
        static SynchronizationContext ui;

        public static void Start(SynchronizationContext uiContext)
        {
            ui = uiContext;
            // one thread keeps commands in order; MTA, so the WinRT media calls complete without a message loop
            var t = new Thread(Work) { IsBackground = true, Name = "remote" };
            t.SetApartmentState(ApartmentState.MTA);
            t.Start();
        }

        /// <summary>From the socket threads. Full queue (a flood): drop.</summary>
        public static void Enqueue(Msg m)
        {
            queue.TryAdd(m);
        }

        public static void Forget(string id)
        {
            lock (phoneLock) phones.Remove(id);
        }

        /// <summary>MAC addresses of the wired and Wi-Fi adapters, for Wake-on-LAN from the phone. Wired first.</summary>
        public static string Macs()
        {
            var wired = new List<string>();
            var wifi = new List<string>();
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                string d = ni.Description + " " + ni.Name;
                if (d.Contains("Virtual") || d.Contains("VMware") || d.Contains("vEthernet") || d.Contains("Hyper-V")
                    || d.Contains("Bluetooth") || d.Contains("TAP-") || d.Contains("WAN Miniport")) continue;
                byte[] mac = ni.GetPhysicalAddress().GetAddressBytes();
                // locally administered addresses belong to virtual adapters (Wi-Fi Direct, VPNs), which can't wake the PC
                if (mac.Length != 6 || (mac[0] & 0x02) != 0) continue;
                string s = BitConverter.ToString(mac).Replace("-", ":");
                if (ni.NetworkInterfaceType == NetworkInterfaceType.Ethernet) wired.Add(s);
                else if (ni.NetworkInterfaceType == NetworkInterfaceType.Wireless80211) wifi.Add(s);
            }
            wired.AddRange(wifi);
            if (wired.Count > 4) wired.RemoveRange(4, wired.Count - 4);
            return string.Join(",", wired);
        }

        // ---------- pairing (UI thread) ----------

        public static void OnPair(Msg m)
        {
            string id = m["id"], commit = m["c"], name = m["name"] == "" ? "Phone" : m["name"];
            if (id == "") return;
            if (Config.Blocked.ContainsKey(id)) { Server.Send(m.Via, m.From, "PAIRNO", "id", id); return; }
            if (commit.Length != 43)
            {
                // up to 0.3.2 the phone sent its key at once, and then the code could be forged
                Server.Send(m.Via, m.From, "PAIRNO", "id", id);
                if (!oldPhoneWarned) Tray.Balloon("Update the TapMirror app on the phone to pair: older versions pair in an unsafe way.", ToolTipIcon.Warning);
                oldPhoneWarned = true;
                return;
            }

            PendingPair p, done;
            DateTime at;
            if (answered.TryGetValue(id, out done) && done.Commit == commit
                && answeredAt.TryGetValue(id, out at) && (DateTime.UtcNow - at).TotalMinutes < 2)
            {
                Answer(done, m);
                return;
            }
            if (pairing.TryGetValue(id, out p) && p.Commit == commit)
            {
                // the phone repeats its request until it sees our key
                p.From = m.From;
                p.Via = m.Via;
                Server.Send(m.Via, m.From, "PAIRKEY", "pc", Config.PcId, "c", commit, "pub", Crypto.B64(p.Pairing.Pub));
                return;
            }
            // one pairing at a time, whoever asks
            foreach (var other in new List<PendingPair>(pairing.Values))
            {
                // the same phone may start over (cancelled before its key came)
                if (other.Revealed || other.Id != id && (DateTime.UtcNow - other.Started).TotalSeconds < 20) return;
                pairing.Remove(other.Id);
            }
            while (pairStarts.Count > 0 && (DateTime.UtcNow - pairStarts.Peek()).TotalMinutes > 10) pairStarts.Dequeue();
            if (pairStarts.Count >= MaxPairStarts)
            {
                Log.Write("too many pairing attempts, refused " + m.From.Address);
                Server.Send(m.Via, m.From, "PAIRNO", "id", id, "why", "many");
                return;
            }
            pairStarts.Enqueue(DateTime.UtcNow);

            p = new PendingPair { Id = id, Name = name, Commit = commit, Pairing = Crypto.NewPairing(), Started = DateTime.UtcNow, From = m.From, Via = m.Via };
            pairing[id] = p;
            Server.Send(m.Via, m.From, "PAIRKEY", "pc", Config.PcId, "c", commit, "pub", Crypto.B64(p.Pairing.Pub));
            Log.Write("pairing request from " + name + " (" + m.From.Address + ")");
        }

        /// <summary>The answer already given, again: the phone missed it.</summary>
        static void Answer(PendingPair done, Msg m)
        {
            done.From = m.From;
            done.Via = m.Via;
            string key;
            lock (Config.Keys) Config.Keys.TryGetValue(done.Id, out key);
            if (done.Secret != null && key == Crypto.B64(done.Secret)) SendPairOk(done);
            else Server.Send(m.Via, m.From, "PAIRNO", "id", done.Id, "c", done.Commit);
        }

        /// <summary>PAIRPUB: the phone shows the key it committed to. Only now there is a code to compare.</summary>
        public static void OnPairPub(Msg m)
        {
            string id = m["id"];
            byte[] pub = Crypto.UnB64(m["pub"]), nonce = Crypto.UnB64(m["n"]);
            if (pub == null || pub.Length != 64 || nonce == null || nonce.Length != 32) return;
            string commit = Crypto.Commit(pub, nonce);
            PendingPair p;
            if (!pairing.TryGetValue(id, out p))
            {
                PendingPair done;
                DateTime at;
                if (answered.TryGetValue(id, out done) && done.Commit == commit
                    && answeredAt.TryGetValue(id, out at) && (DateTime.UtcNow - at).TotalMinutes < 2) Answer(done, m);
                return;
            }
            if (p.Commit != commit) return; // not the key it committed to
            p.From = m.From;
            p.Via = m.Via;
            if (p.Revealed) return;
            byte[] secret = Crypto.Secret(p.Pairing, pub);
            if (secret == null) return;
            p.Secret = secret;
            p.Code = Crypto.Code(pub, p.Pairing.Pub);
            p.Revealed = true;
            string name = p.Name;

            string code = p.Code.Substring(0, 3) + " " + p.Code.Substring(3);
            var t = new Thread(() =>
            {
                var r = MessageBox.Show(
                    "The phone \"" + name + "\" (" + m.From.Address + ") wants to control this PC: mouse, keyboard, media, " +
                    "clipboard, quick apps, sleep and shut down.\n\n" +
                    "Only if the phone shows the same code:\n\n" +
                    "        " + code + "\n\n" +
                    "Yes: the codes are the same, pair (it can also mirror without asking).\n" +
                    "No: the codes differ, or it wasn't you.",
                    "TapMirror: pair a phone", MessageBoxButtons.YesNo, MessageBoxIcon.Question,
                    MessageBoxDefaultButton.Button2, MessageBoxOptions.DefaultDesktopOnly);
                ui.Post(_ => Paired(id, r == DialogResult.Yes), null);
            });
            t.SetApartmentState(ApartmentState.STA);
            t.IsBackground = true;
            t.Start();
        }

        static void Paired(string id, bool yes)
        {
            PendingPair p;
            if (!pairing.TryGetValue(id, out p)) return;
            pairing.Remove(id);
            answered[id] = p;
            answeredAt[id] = DateTime.UtcNow;
            if (!yes)
            {
                Log.Write("pairing refused for " + p.Name);
                for (int i = 0; i < 3; i++) Server.Send(p.Via, p.From, "PAIRNO", "id", id, "c", p.Commit);
                return;
            }
            SetKey(id, Crypto.B64(p.Secret));
            Config.Allowed[id] = p.Name;
            Config.Blocked.Remove(id);
            Config.Save();
            Log.Write("paired " + p.Name);
            SendPairOk(p);
            Tray.Balloon("Paired with " + p.Name + ". It can now control this PC (tray menu → Phones to remove it).", ToolTipIcon.Info);
        }

        /// <summary>PAIROK, sealed, so only the phone that holds the key believes it.</summary>
        static void SendPairOk(PendingPair p)
        {
            byte[] ok = Seal(Crypto.Derive(p.Secret), Msg.Build("PAIROK", "name", Environment.MachineName, "boot", Boot, "mac", Macs()));
            for (int i = 0; i < 3; i++) Server.SendRaw(p.Via, p.From, Msg.Build("SEC", "pc", Config.PcId, "d", Crypto.B64(ok)));
        }

        // ---------- sealed commands (remote thread) ----------

        static byte[] Seal(Crypto.Keys k, byte[] plain) { return Crypto.Seal(k, plain); }

        static Phone PhoneOf(string id)
        {
            lock (phoneLock)
            {
                Phone ph;
                if (phones.TryGetValue(id, out ph)) return ph;
                string secret;
                lock (Config.Keys) if (!Config.Keys.TryGetValue(id, out secret)) return null;
                byte[] s = Crypto.UnB64(secret);
                if (s == null) return null;
                ph = new Phone { Keys = Crypto.Derive(s) };
                lock (Config.Keys) if (!Config.OldKeys.TryGetValue(id, out secret)) secret = null;
                s = secret == null ? null : Crypto.UnB64(secret);
                if (s != null) ph.Old = new Phone { Keys = Crypto.Derive(s) };
                phones[id] = ph;
                return ph;
            }
        }

        /// <summary>
        /// Opens a sealed message with the phone's key, or with the one from before the last pairing.
        /// ph becomes the one whose key fits. Null if neither does.
        /// </summary>
        static byte[] Open(ref Phone ph, byte[] data)
        {
            if (data == null) return null;
            byte[] plain = Crypto.Open(ph.Keys, data);
            if (plain != null) return plain;
            Phone old = ph.Old;
            plain = old == null ? null : Crypto.Open(old.Keys, data);
            if (plain != null) ph = old;
            return plain;
        }

        /// <summary>
        /// A late repeat from just before the phone switched to its new key. It gets no answer: "pair again"
        /// would make the phone forget the new key.
        /// </summary>
        static bool LateRepeat(Phone ph, byte[] data)
        {
            Crypto.Keys k = ph.Retired;
            return k != null && DateTime.UtcNow - ph.RetiredAt < TimeSpan.FromSeconds(15) && Crypto.Open(k, data) != null;
        }

        /// <summary>
        /// Saves the key of a new pairing. The phone takes it only when the user confirms the code there too;
        /// if that doesn't happen it goes on with the old key, so that one works until the new one is used.
        /// </summary>
        static void SetKey(string id, string secret)
        {
            lock (phoneLock)
            {
                Phone was = PhoneOf(id);
                lock (Config.Keys)
                {
                    string cur;
                    // an old key that is still there is the one the phone really uses: keep that one
                    if (Config.Keys.TryGetValue(id, out cur) && cur != secret && !Config.OldKeys.ContainsKey(id)) Config.OldKeys[id] = cur;
                    Config.Keys[id] = secret;
                }
                phones.Remove(id);
                Phone now = PhoneOf(id);
                // not a fresh one: it remembers the numbers it has seen, so old commands can't be replayed
                if (was != null && now != null && now.Old != null) now.Old = was.Old ?? was;
            }
        }

        /// <summary>The phone used its new key: the old one is over.</summary>
        static void DropOldKey(string id, Phone ph)
        {
            ph.RetiredAt = DateTime.UtcNow;
            ph.Retired = ph.Old.Keys;
            ph.Old = null;
            lock (Config.Keys) Config.OldKeys.Remove(id);
            ui.Post(_ => Config.Save(), null);
        }

        static void Work()
        {
            foreach (Msg m in queue.GetConsumingEnumerable())
            {
                try { OnSealed(m); }
                catch (Exception e) { Log.Write("remote: " + e); }
            }
        }

        public enum From { Nobody, UnknownPhone, Paired }

        /// <summary>Who a datagram is from, for the relay: only sealed messages of paired phones go through it.</summary>
        public static From Check(byte[] d)
        {
            Msg m = Msg.Parse(d, null);
            if (m == null || m.Type != "SEC") return From.Nobody;
            Phone ph = PhoneOf(m["id"]);
            if (ph == null) return From.UnknownPhone;
            byte[] data = Crypto.UnB64(m["d"]);
            if (data == null) return From.Nobody;
            if (Open(ref ph, data) != null) return From.Paired;
            return LateRepeat(ph, data) ? From.Nobody : From.UnknownPhone; // another key: it has to pair again
        }

        static DateTime badKeyLogged;

        static void OnSealed(Msg m)
        {
            string id = m["id"];
            Phone ph = PhoneOf(id);
            if (ph == null)
            {
                // the phone has a key we don't (removed in the tray menu): tell it to pair again
                Server.Send(m.Via, m.From, "UNPAIRED", "pc", Config.PcId);
                return;
            }
            byte[] data = Crypto.UnB64(m["d"]);
            if (data == null) return;
            Phone current = ph;
            byte[] plain = Open(ref ph, data);
            if (plain == null)
            {
                if (LateRepeat(ph, data)) return;
                // Sealed with a key this PC doesn't have. Without an answer the phone would try forever and
                // show "connecting"; so it hears that it has to pair again.
                if (DateTime.UtcNow - badKeyLogged > TimeSpan.FromMinutes(1))
                {
                    badKeyLogged = DateTime.UtcNow;
                    Log.Write("commands from " + m.From.Address + " have another key: asking it to pair again");
                }
                Server.Send(m.Via, m.From, "UNPAIRED", "pc", Config.PcId);
                return;
            }
            if (ph == current && ph.Old != null) DropOldKey(id, ph);
            Msg c = Msg.Parse(plain, m.From);
            if (c == null) return;
            long seq;
            long.TryParse(c["seq"], out seq);

            if (c["boot"] != Boot) { Reply(m, ph, seq, "ERR", "err", "boot", "boot", Boot); return; }
            byte[] again;
            if (ph.Replies.TryGetValue(seq, out again)) { Server.SendRaw(m.Via, m.From, again); return; }
            if (seq <= ph.LastSeq) { Reply(m, ph, seq, "ERR", "err", "seq", "last", ph.LastSeq.ToString()); return; }
            ph.LastSeq = seq;

            string[] answer;
            try { answer = Run(c, ph); }
            catch (Exception e)
            {
                Log.Write("remote " + c.Type + ": " + e.Message);
                answer = new[] { "ERR", "err", "failed", "msg", e.Message };
            }
            if (answer == null) return;
            ph.Replies[seq] = Reply(m, ph, seq, answer[0], Tail(answer));
            ph.ReplyOrder.Enqueue(seq);
            if (ph.ReplyOrder.Count > 64) ph.Replies.Remove(ph.ReplyOrder.Dequeue());
        }

        static string[] Tail(string[] a)
        {
            var t = new string[a.Length - 1];
            Array.Copy(a, 1, t, 0, t.Length);
            return t;
        }

        static byte[] Reply(Msg to, Phone ph, long seq, string type, params string[] kv)
        {
            var all = new List<string>(kv) { "re", seq.ToString() };
            byte[] sealedMsg = Msg.Build("SEC", "pc", Config.PcId, "d", Crypto.B64(Seal(ph.Keys, Msg.Build(type, all.ToArray()))));
            Server.SendRaw(to.Via, to.From, sealedMsg);
            return sealedMsg;
        }

        static int Int(Msg c, string k, int min, int max)
        {
            int v;
            int.TryParse(c[k], out v);
            return Math.Max(min, Math.Min(max, v));
        }

        /// <summary>Runs one command. Returns the answer (type, then key/value pairs), or null for none.</summary>
        static string[] Run(Msg c, Phone ph)
        {
            switch (c.Type)
            {
                // the screen picture: a one-time token for the TCP connection that carries it
                case "SCREEN":
                    return ScreenStream.Offer(ph.Keys, Int(c, "w", 480, 3840), Int(c, "m", -1, 16), c["f"] == "" ? 30 : Int(c, "f", 1, 90));
                case "MOVETO": Input.MoveTo(Int(c, "x", 0, 10000), Int(c, "y", 0, 10000)); return null;

                case "PING":
                    return new[] { "PONG", "name", Environment.MachineName, "media", Media.Supported ? "1" : "0", "mac", Macs() };

                // realtime input: no answer, the phone sends the next one anyway
                case "MOVE": Input.Move(Int(c, "dx", -2000, 2000), Int(c, "dy", -2000, 2000)); return null;
                case "SCROLL": Input.Scroll(Int(c, "dy", -2400, 2400), Int(c, "dx", -2400, 2400)); return null;
                case "BTN":
                    {
                        string b = c["b"], s = c["s"];
                        if ((b == "l" || b == "r" || b == "m" || b == "x1" || b == "x2") && (s == "click" || s == "double" || s == "down" || s == "up"))
                            Input.Button(b, s);
                        return null;
                    }

                case "ZOOM": Input.Zoom(Int(c, "d", -2400, 2400)); return null;
                case "KEYS":
                    {
                        string st = c["s"];
                        if (st != "down" && st != "up") return new[] { "ERR", "err", "key" };
                        return Input.Hold(c["k"], st == "down") ? null : new[] { "ERR", "err", "key" };
                    }

                case "TEXT":
                    {
                        string t = c["t"];
                        if (t.Length > 2000) t = t.Substring(0, 2000);
                        Input.Text(t);
                        return new[] { "OK" };
                    }
                case "KEY":
                    return Input.Press(c["k"], c["mods"]) ? new[] { "OK" } : new[] { "ERR", "err", "key" };

                case "POWER": return Power(c["a"]);

                case "CLIP":
                    {
                        string t = c["t"];
                        if (t == "") return new[] { "ERR", "err", "empty" };
                        Sta(() => Clipboard.SetText(t));
                        return new[] { "OK" };
                    }
                case "CLIPGET":
                    {
                        string t = "";
                        Sta(() => { if (Clipboard.ContainsText()) t = Clipboard.GetText(); });
                        // one datagram: keep the sealed message well under 64 KB
                        if (t.Length > 12000) t = t.Substring(0, 12000);
                        return new[] { "CLIP", "t", t };
                    }
                case "URL":
                    {
                        Uri u;
                        if (!Uri.TryCreate(c["u"], UriKind.Absolute, out u) || (u.Scheme != "http" && u.Scheme != "https"))
                            return new[] { "ERR", "err", "url" };
                        Process.Start(u.AbsoluteUri);
                        return new[] { "OK" };
                    }

                case "APPS":
                    {
                        var list = LoadApps();
                        var a = new List<string> { "APPS", "n", list.Count.ToString() };
                        for (int i = 0; i < list.Count; i++) { a.Add("a" + i); a.Add(list[i].Key); }
                        return a.ToArray();
                    }
                case "RUN":
                    {
                        var list = LoadApps();
                        int i;
                        if (!int.TryParse(c["i"], out i) || i < 0 || i >= list.Count || list[i].Key != c["name"])
                            return new[] { "ERR", "err", "app" };
                        return Launch(list[i].Value) ? new[] { "OK" } : new[] { "ERR", "err", "start" };
                    }

                case "WINS":
                    {
                        var list = WinList.List();
                        var a = new List<string> { "WINS", "n", list.Count.ToString() };
                        for (int i = 0; i < list.Count; i++)
                        {
                            var w = list[i];
                            a.AddRange(new[] { "w" + i + "h", w.Handle.ToInt64().ToString(), "w" + i + "t", w.Title,
                                               "w" + i + "a", w.App, "w" + i + "k", w.Key,
                                               "w" + i + "s", (w.Front ? "f" : "") + (w.Minimized ? "m" : "") });
                        }
                        return a.ToArray();
                    }
                case "WIN":
                    {
                        long hv;
                        if (!long.TryParse(c["h"], out hv)) return new[] { "ERR", "err", "win" };
                        var h = new IntPtr(hv);
                        bool ok;
                        switch (c["a"])
                        {
                            case "focus": ok = WinList.Focus(h); break;
                            case "min": ok = WinList.Minimize(h); break;
                            case "close": ok = WinList.Close(h); break;
                            case "kill": ok = WinList.Kill(h); break;
                            default: ok = false; break;
                        }
                        return ok ? new[] { "OK" } : new[] { "ERR", "err", "win" };
                    }
                case "ICON":
                    {
                        byte[] png = WinList.Icon(c["k"]);
                        return new[] { "ICON", "k", c["k"], "d", png == null ? "" : Crypto.B64(png) };
                    }

                case "MEDIA":
                    return MediaAnswer(c["apps"] == "1");
                case "MCTL":
                    {
                        long ms;
                        long.TryParse(c["ms"], out ms);
                        string a = c["a"];
                        if (a == "volup" || a == "voldown" || a == "mute") { Input.Press(a, ""); return new[] { "OK" }; }
                        // volume: overall ("master") or of one app from the list (its process name)
                        if (a == "setvol" || a == "togglemute")
                        {
                            int v;
                            int.TryParse(c["v"], out v);
                            string target = c["t"] == "" ? "master" : c["t"];
                            bool ok = a == "setvol" ? Media.SetVolume(target, v) : Media.ToggleMute(target);
                            if (!ok) return new[] { "ERR", "err", "vol" };
                            return MediaAnswer(c["apps"] == "1");
                        }
                        Media.Control(a, ms);
                        // let the app report its new state before reading it
                        Thread.Sleep(a == "next" || a == "prev" ? 350 : 120);
                        return MediaAnswer(c["apps"] == "1");
                    }
                case "ART":
                    {
                        byte[] jpg = Media.Art();
                        return new[] { "ART", "h", c["h"], "d", jpg == null ? "" : Crypto.B64(jpg) };
                    }
            }
            return new[] { "ERR", "err", "unknown" };
        }

        /// <summary>Runs on a short-lived STA thread, as the clipboard wants. Rethrows its error.</summary>
        static void Sta(Action a)
        {
            Exception err = null;
            var t = new Thread(() => { try { a(); } catch (Exception e) { err = e; } });
            t.SetApartmentState(ApartmentState.STA);
            t.Start();
            if (!t.Join(3000)) throw new TimeoutException("clipboard is busy");
            if (err != null) throw err;
        }

        static string[] MediaAnswer(bool apps)
        {
            var all = new List<string>(Media.State());
            all.AddRange(Media.Volumes(apps));
            return Prepend("MEDIA", all.ToArray());
        }

        static string[] Prepend(string type, string[] kv)
        {
            var a = new string[kv.Length + 1];
            a[0] = type;
            Array.Copy(kv, 0, a, 1, kv.Length);
            return a;
        }

        [DllImport("user32.dll")] static extern bool LockWorkStation();
        [DllImport("user32.dll")] static extern bool PostMessage(IntPtr h, uint msg, IntPtr w, IntPtr l);

        static string[] Power(string a)
        {
            Action act;
            switch (a)
            {
                case "lock": act = () => LockWorkStation(); break;
                case "display": act = () => PostMessage(new IntPtr(0xFFFF), 0x0112 /* WM_SYSCOMMAND */, new IntPtr(0xF170 /* SC_MONITORPOWER */), new IntPtr(2)); break;
                case "sleep": act = () => Application.SetSuspendState(PowerState.Suspend, false, false); break;
                case "restart": act = () => Shutdown("/r /t 0"); break;
                case "shutdown": act = () => Shutdown("/s /t 0"); break;
                default: return new[] { "ERR", "err", "power" };
            }
            Log.Write("power: " + a);
            // after the answer is out
            new Thread(() => { Thread.Sleep(300); try { act(); } catch (Exception e) { Log.Write("power " + a + ": " + e.Message); } }) { IsBackground = true }.Start();
            return new[] { "OK" };
        }

        static void Shutdown(string args)
        {
            Tools.MarkEnding(); // the mirror's clean-up must not start adb now
            Process.Start(new ProcessStartInfo("shutdown.exe", args) { UseShellExecute = false, CreateNoWindow = true });
        }

        // ---------- quick apps ----------

        const string AppsHeader =
            "# TapMirror quick apps: one per line, \"Name = what to start\".\r\n" +
            "# The phone shows the names and can start only what is in this file.\r\n" +
            "# What to start: a program (with arguments), a shortcut (.lnk), a folder, a document or a link.\r\n" +
            "# Save the file: the phone sees the change the next time it opens the PC tab.\r\n" +
            "#\r\n" +
            "# Examples:\r\n" +
            "# Steam = \"C:\\Program Files (x86)\\Steam\\steam.exe\"\r\n" +
            "# Downloads = %USERPROFILE%\\Downloads\r\n" +
            "# YouTube = https://www.youtube.com\r\n" +
            "\r\n";

        static List<KeyValuePair<string, string>> LoadApps()
        {
            if (!File.Exists(AppsPath))
            {
                try
                {
                    Directory.CreateDirectory(Config.AppData);
                    File.WriteAllText(AppsPath, AppsHeader +
                        "Explorer = explorer.exe\r\nTask Manager = taskmgr.exe\r\nCalculator = calc.exe\r\nNotepad = notepad.exe\r\n",
                        new UTF8Encoding(false));
                }
                catch (Exception e) { Log.Write("can't write " + AppsPath + ": " + e.Message); }
            }
            var list = new List<KeyValuePair<string, string>>();
            try
            {
                foreach (string raw in File.ReadAllLines(AppsPath, Encoding.UTF8))
                {
                    string line = raw.Trim();
                    int eq = line.IndexOf('=');
                    if (line.StartsWith("#") || eq <= 0) continue;
                    string name = line.Substring(0, eq).Trim(), what = line.Substring(eq + 1).Trim();
                    if (name == "" || what == "") continue;
                    list.Add(new KeyValuePair<string, string>(name.Length > 40 ? name.Substring(0, 40) : name, what));
                    if (list.Count == 24) break;
                }
            }
            catch (Exception e) { Log.Write("can't read " + AppsPath + ": " + e.Message); }
            return list;
        }

        static bool Launch(string what)
        {
            try
            {
                what = Environment.ExpandEnvironmentVariables(what);
                string file = what, args = "";
                if (what.StartsWith("\""))
                {
                    int end = what.IndexOf('"', 1);
                    if (end > 0) { file = what.Substring(1, end - 1); args = what.Substring(end + 1).Trim(); }
                }
                else if (!File.Exists(what) && !Directory.Exists(what) && !what.Contains("://"))
                {
                    int sp = what.IndexOf(' ');
                    if (sp > 0) { file = what.Substring(0, sp); args = what.Substring(sp + 1).Trim(); }
                }
                Process.Start(new ProcessStartInfo(file, args) { UseShellExecute = true });
                return true;
            }
            catch (Exception e)
            {
                Log.Write("quick app \"" + what + "\": " + e.Message);
                return false;
            }
        }

        public static void EditApps()
        {
            LoadApps(); // writes the file with examples the first time
            Process.Start("notepad.exe", "\"" + AppsPath + "\"");
        }
    }
}
