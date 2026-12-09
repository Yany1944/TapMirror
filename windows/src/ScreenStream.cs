using System;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Imaging;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Threading;

namespace TapMirror
{
    /// <summary>
    /// The PC screen on the phone, for control with a picture. The phone asks with the sealed
    /// SCREEN command and gets a one-time token, then connects over TCP to the same port number and
    /// sends the token. Frames go out one at a time: the cursor position and a JPEG of the main screen,
    /// sealed with the phone's key, and the next one only after the phone says it has shown it, and
    /// only if the picture changed (a frame every 3 s keeps the connection alive).
    /// So a slow network lowers the frame rate instead of piling up delay. Nothing runs while no
    /// phone watches.
    /// </summary>
    static class ScreenStream
    {
        class Pending
        {
            public Crypto.Keys Keys;
            public int Width, Monitor, Fps;
            public DateTime Until;
        }

        static TcpListener listener;
        static readonly Dictionary<string, Pending> pending = new Dictionary<string, Pending>();
        static int watchers, connections;
        const int MaxConnections = 24;

        /// <summary>The monitors, left to right, in real pixels (the app is DPI aware).</summary>
        static System.Windows.Forms.Screen[] Monitors()
        {
            var all = System.Windows.Forms.Screen.AllScreens;
            Array.Sort(all, (a, b) => a.Bounds.X != b.Bounds.X ? a.Bounds.X.CompareTo(b.Bounds.X) : a.Bounds.Y.CompareTo(b.Bounds.Y));
            return all;
        }

        static Rectangle BoundsOf(int monitor)
        {
            var all = Monitors();
            if (monitor < 0 || monitor >= all.Length) return System.Windows.Forms.Screen.PrimaryScreen.Bounds;
            return all[monitor].Bounds;
        }

        [DllImport("user32.dll")] static extern bool SetCursorPos(int x, int y);
        [DllImport("user32.dll")] static extern bool GetCursorPos(out POINT p);

        /// <summary>
        /// Starts listening on the TCP port if not yet. From the start, not only for the screen: the phone
        /// reaches this PC through the home router's SSH (a forwarded TCP connection) when it's away from home.
        /// Null if listening, else why not.
        /// </summary>
        public static string Listen()
        {
            lock (pending)
            {
                if (listener != null) return null;
                try
                {
                    listener = new TcpListener(IPAddress.Any, Server.Port);
                    listener.Start();
                    Tools.NoInherit(listener.Server);
                    new Thread(Accept) { IsBackground = true, Name = "tcp accept" }.Start();
                    Log.Write("listening on TCP " + Server.Port);
                    return null;
                }
                catch (SocketException e)
                {
                    listener = null;
                    Log.Write("can't listen on TCP " + Server.Port + ": " + e.Message);
                    return e.Message;
                }
            }
        }

        /// <summary>
        /// Answers SCREEN: starts listening if needed, returns the token, the chosen monitor's size and
        /// the list of monitors. The cursor moves to the chosen monitor if it is on another one, so the
        /// touchpad works on what the phone shows.
        /// </summary>
        public static string[] Offer(Crypto.Keys keys, int width, int monitor, int fps)
        {
            string why = Listen();
            if (why != null) return new[] { "ERR", "err", "listen", "msg", why };
            lock (pending)
            {
                string token = Crypto.RandomHex(16);
                pending[token] = new Pending
                {
                    Keys = keys, Width = width, Fps = fps, Monitor = monitor, Until = DateTime.UtcNow.AddSeconds(15),
                };
                var mons = Monitors();
                // -1 (no choice yet) or a monitor that's gone: the main one
                if (monitor < 0 || monitor >= mons.Length) monitor = Math.Max(0, Array.FindIndex(mons, x => x.Primary));
                pending[token].Monitor = monitor;
                Rectangle b = mons[monitor].Bounds;
                POINT cur;
                if (GetCursorPos(out cur) && !b.Contains(cur.X, cur.Y)) SetCursorPos(b.X + b.Width / 2, b.Y + b.Height / 2);
                var a = new List<string> { "SCREEN", "port", Server.Port.ToString(), "token", token,
                                           "sw", b.Width.ToString(), "sh", b.Height.ToString(), "m", monitor.ToString(), "mn", mons.Length.ToString() };
                for (int i = 0; i < mons.Length; i++)
                {
                    a.Add("m" + i);
                    a.Add(mons[i].Bounds.Width + "×" + mons[i].Bounds.Height);
                    a.Add("m" + i + "p");
                    a.Add(mons[i].Primary ? "1" : "0");
                }
                return a.ToArray();
            }
        }

        static void Accept()
        {
            while (true)
            {
                TcpClient c;
                try { c = listener.AcceptTcpClient(); }
                catch (Exception) { return; }
                try { Tools.NoInherit(c.Client); } catch (Exception) { }
                // anyone on the network can connect; they must not use up the PC's threads
                if (Interlocked.Increment(ref connections) > MaxConnections)
                {
                    Interlocked.Decrement(ref connections);
                    c.Close();
                    continue;
                }
                new Thread(() =>
                {
                    try { Serve(c); }
                    finally { Interlocked.Decrement(ref connections); }
                }) { IsBackground = true, Name = "screen" }.Start();
            }
        }

        static void Serve(TcpClient c)
        {
            Pending p = null;
            // whoever hasn't shown a token or a paired phone's message by then is cut off
            var limit = new Timer(x => c.Close(), null, 10000, Timeout.Infinite);
            try
            {
                c.NoDelay = true;
                c.SendBufferSize = 512 * 1024;
                var stream = c.GetStream();
                stream.ReadTimeout = 5000;
                // 'R': the phone's messages through the home router (see Relay); else the screen token
                int first = stream.ReadByte();
                if (first < 0) return;
                if (first == 'R') { Relay(c, stream, limit); return; }
                // the token: 32 hex characters and a newline
                var tok = new byte[33];
                tok[0] = (byte)first;
                int got = 1;
                while (got < tok.Length)
                {
                    int n = stream.Read(tok, got, tok.Length - got);
                    if (n <= 0) return;
                    got += n;
                }
                string token = System.Text.Encoding.ASCII.GetString(tok, 0, 32);
                lock (pending)
                {
                    if (pending.TryGetValue(token, out p)) pending.Remove(token);
                    foreach (var k in new List<string>(pending.Keys)) if (pending[k].Until < DateTime.UtcNow) pending.Remove(k);
                }
                if (p == null || p.Until < DateTime.UtcNow) return;
                limit.Dispose();
                Interlocked.Increment(ref watchers);
                Log.Write("screen: phone watching from " + c.Client.RemoteEndPoint);
                Stream(stream, p);
            }
            catch (Exception e)
            {
                if (!(e is IOException) && !(e is SocketException) && !(e is ObjectDisposedException)) Log.Write("screen: " + e.Message);
            }
            finally
            {
                limit.Dispose();
                if (p != null)
                {
                    Interlocked.Decrement(ref watchers);
                    Log.Write("screen: stopped");
                }
                c.Close();
            }
        }

        /// <summary>
        /// The phone away from home: its UDP messages come framed in a TCP connection that the home router
        /// opened for it over SSH (2 bytes of length, then the message; length 0 keeps the line alive).
        /// Each is passed to this PC's own UDP port from a loopback socket, and the answers to that socket
        /// go back the same way. Only sealed messages of paired phones go through: everything else (pairing,
        /// mirroring requests, looking for PCs) would look as if it came from this PC, and stays on the UDP port.
        /// </summary>
        static void Relay(TcpClient c, NetworkStream stream, Timer limit)
        {
            stream.ReadTimeout = 120000; // the phone closes it after a minute of nothing
            stream.WriteTimeout = 15000;
            bool paired = false;
            var sendLock = new object();
            using (var udp = new UdpClient(new IPEndPoint(IPAddress.Loopback, 0)))
            {
                var pc = new IPEndPoint(IPAddress.Loopback, Server.Port);
                var back = new Thread(() =>
                {
                    try
                    {
                        while (true)
                        {
                            var from = new IPEndPoint(IPAddress.Any, 0);
                            byte[] d = udp.Receive(ref from);
                            if (d.Length == 0 || d.Length > 65535 || !from.Equals(pc)) continue;
                            var frame = new byte[d.Length + 2];
                            frame[0] = (byte)(d.Length >> 8);
                            frame[1] = (byte)d.Length;
                            Buffer.BlockCopy(d, 0, frame, 2, d.Length);
                            lock (sendLock) stream.Write(frame, 0, frame.Length);
                        }
                    }
                    catch (Exception) { } // closed
                }) { IsBackground = true, Name = "relay back" };
                back.Start();
                var head = new byte[2];
                try
                {
                    while (ReadFull(stream, head, 2))
                    {
                        int len = (head[0] << 8) | head[1];
                        if (len == 0) continue;
                        var d = new byte[len];
                        if (!ReadFull(stream, d, len)) break;
                        var who = Remote.Check(d);
                        if (who == Remote.From.UnknownPhone)
                        {
                            // removed in the tray menu: the phone should know
                            byte[] u = Msg.Build("UNPAIRED", "pc", Config.PcId);
                            lock (sendLock)
                            {
                                stream.Write(new[] { (byte)(u.Length >> 8), (byte)u.Length }, 0, 2);
                                stream.Write(u, 0, u.Length);
                            }
                        }
                        if (who != Remote.From.Paired) break;
                        if (!paired)
                        {
                            paired = true;
                            limit.Dispose();
                            Log.Write("relay: phone through " + c.Client.RemoteEndPoint);
                        }
                        udp.Send(d, len, pc);
                    }
                }
                catch (Exception) { } // gone or silent
            }
            if (paired) Log.Write("relay: closed");
        }

        static bool ReadFull(NetworkStream s, byte[] buf, int len)
        {
            int got = 0;
            while (got < len)
            {
                int n = s.Read(buf, got, len - got);
                if (n <= 0) return false;
                got += n;
            }
            return true;
        }

        static void Stream(NetworkStream stream, Pending p)
        {
            // capture in real pixels on scaled displays
            try { SetThreadDpiAwarenessContext(new IntPtr(-4) /* PER_MONITOR_AWARE_V2 */); } catch { }
            ImageCodecInfo jpeg = null;
            foreach (var codec in ImageCodecInfo.GetImageEncoders()) if (codec.MimeType == "image/jpeg") jpeg = codec;
            var ep = new EncoderParameters(1);
            ep.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, 62L);
            var ack = new byte[1];
            stream.ReadTimeout = 10000; // the phone answers each frame; silence means it's gone
            byte[] last = null, now = null;
            var lastSent = DateTime.MinValue;
            var clock = System.Diagnostics.Stopwatch.StartNew();
            double every = 1000.0 / Math.Max(1, p.Fps), due = 0;
            Duplication dup = null;
            DateTime retryDup = DateTime.MinValue;
            int oldCx = -1, oldCy = -1;
            IntPtr oldCursor = IntPtr.Zero;
            int frames = 0;
            double waited = 0; // for the phone and the network, ms
            timeBeginPeriod(1); // Sleep is 15 ms coarse otherwise, too much for 60 frames a second
            try
            {
                while (true)
                {
                    double wait = due - clock.Elapsed.TotalMilliseconds;
                    if (wait >= 1) Thread.Sleep((int)wait);
                    Rectangle r = BoundsOf(p.Monitor); // read each frame: monitors can change while watching
                    if (dup != null && dup.Bounds != r) { dup.Dispose(); dup = null; retryDup = DateTime.MinValue; }
                    if (dup == null && DateTime.UtcNow > retryDup)
                    {
                        dup = Duplication.Open(r);
                        retryDup = DateTime.UtcNow.AddSeconds(2); // lock screen, remote session: GDI meanwhile
                    }
                    bool changed = true, keepAlive = (DateTime.UtcNow - lastSent).TotalSeconds >= 3;
                    if (dup != null)
                    {
                        try
                        {
                            changed = dup.Next(dup.Have ? 0 : 200);
                        }
                        catch (Exception)
                        {
                            dup.Dispose(); // lost: mode change, lock screen, fullscreen game
                            dup = null;
                            retryDup = DateTime.UtcNow.AddMilliseconds(500); // GDI meanwhile, if it can
                            due = clock.Elapsed.TotalMilliseconds + 100;
                            continue;
                        }
                        if (!dup.Have) { dup.Dispose(); dup = null; }
                        else
                        {
                            int px, py;
                            IntPtr pc;
                            CursorNow(r, out px, out py, out pc);
                            if (!changed && px == oldCx && py == oldCy && pc == oldCursor && !keepAlive)
                            {
                                due = clock.Elapsed.TotalMilliseconds + Math.Min(every, 16);
                                continue;
                            }
                            oldCx = px; oldCy = py; oldCursor = pc;
                            last = null; // an older GDI picture says nothing about what the phone shows now
                        }
                    }
                    byte[] frame;
                    int cx, cy;
                    using (var bmp = Capture(p.Width, r, dup, out cx, out cy))
                    using (var ms = new MemoryStream())
                    {
                        if (dup == null)
                        {
                            // GDI doesn't say whether anything changed (the cursor is drawn in, so it counts)
                            now = Pixels(bmp, now);
                            if (last != null && now.Length == last.Length && memcmp(now, last, (UIntPtr)now.Length) == 0 && !keepAlive)
                            {
                                due = clock.Elapsed.TotalMilliseconds + 60;
                                continue;
                            }
                            var t = last; last = now; now = t; // keep this one to compare with the next
                        }
                        // one frame every 3 s even when nothing changes, so the phone knows the PC is there
                        lastSent = DateTime.UtcNow;
                        // the cursor position first (0..10000 across the screen, 65535 = hidden),
                        // so the phone can keep a zoomed picture on it; then the JPEG
                        ms.WriteByte((byte)(cx >> 8)); ms.WriteByte((byte)cx);
                        ms.WriteByte((byte)(cy >> 8)); ms.WriteByte((byte)cy);
                        bmp.Save(ms, jpeg, ep);
                        frame = Crypto.Seal(p.Keys, ms.ToArray());
                    }
                    // from the planned time, so the rate is kept; not if we are far behind
                    due = Math.Max(due + every, clock.Elapsed.TotalMilliseconds - every);
                    double sending = clock.Elapsed.TotalMilliseconds;
                    var len = new byte[] { (byte)(frame.Length >> 24), (byte)(frame.Length >> 16), (byte)(frame.Length >> 8), (byte)frame.Length };
                    stream.Write(len, 0, 4);
                    stream.Write(frame, 0, frame.Length);
                    // the phone has shown it and wants the next (or closed the connection)
                    if (stream.Read(ack, 0, 1) <= 0) return;
                    waited += clock.Elapsed.TotalMilliseconds - sending;
                    frames++;
                }
            }
            finally
            {
                timeEndPeriod(1);
                if (frames > 0)
                    Log.Write("screen: " + frames + " frames, " + (frames / Math.Max(0.001, clock.Elapsed.TotalSeconds)).ToString("0.0") + " per second (asked for " +
                              p.Fps + " at width " + p.Width + "), " + (waited / frames).ToString("0.0") + " ms each on the network and the phone");
                if (dup != null) dup.Dispose();
            }
        }

        [DllImport("winmm.dll")] static extern uint timeBeginPeriod(uint ms);
        [DllImport("winmm.dll")] static extern uint timeEndPeriod(uint ms);

        static void CursorNow(Rectangle r, out int x, out int y, out IntPtr cursor)
        {
            x = y = -1;
            cursor = IntPtr.Zero;
            var ci = new CURSORINFO { cbSize = Marshal.SizeOf(typeof(CURSORINFO)) };
            if (!GetCursorInfo(ref ci) || (ci.flags & 1) == 0 || !r.Contains(ci.pt.X, ci.pt.Y)) return;
            x = ci.pt.X;
            y = ci.pt.Y;
            cursor = ci.hCursor;
        }

        [DllImport("msvcrt.dll", CallingConvention = CallingConvention.Cdecl)] static extern int memcmp(byte[] a, byte[] b, UIntPtr n);

        /// <summary>The picture's bytes, into {@code reuse} if it has the right size.</summary>
        static byte[] Pixels(Bitmap bmp, byte[] reuse)
        {
            var d = bmp.LockBits(new Rectangle(0, 0, bmp.Width, bmp.Height), ImageLockMode.ReadOnly, bmp.PixelFormat);
            try
            {
                int n = Math.Abs(d.Stride) * d.Height;
                if (reuse == null || reuse.Length != n) reuse = new byte[n];
                Marshal.Copy(d.Scan0, reuse, 0, n);
                return reuse;
            }
            finally { bmp.UnlockBits(d); }
        }

        [DllImport("user32.dll")] static extern IntPtr SetThreadDpiAwarenessContext(IntPtr ctx);
        [DllImport("user32.dll")] static extern int GetSystemMetrics(int i);
        [DllImport("user32.dll")] static extern IntPtr GetDC(IntPtr h);
        [DllImport("user32.dll")] static extern int ReleaseDC(IntPtr h, IntPtr dc);
        [DllImport("gdi32.dll")] static extern bool StretchBlt(IntPtr dst, int x, int y, int w, int h, IntPtr src, int sx, int sy, int sw, int sh, uint rop);
        [DllImport("gdi32.dll")] static extern int SetStretchBltMode(IntPtr dc, int mode);
        [DllImport("gdi32.dll")] static extern bool SetBrushOrgEx(IntPtr dc, int x, int y, IntPtr old);

        [StructLayout(LayoutKind.Sequential)] struct POINT { public int X, Y; }
        [StructLayout(LayoutKind.Sequential)] struct CURSORINFO { public int cbSize, flags; public IntPtr hCursor; public POINT pt; }
        [StructLayout(LayoutKind.Sequential)] struct ICONINFO { public bool fIcon; public int xHotspot, yHotspot; public IntPtr hbmMask, hbmColor; }
        [DllImport("user32.dll")] static extern bool GetCursorInfo(ref CURSORINFO ci);
        [DllImport("user32.dll")] static extern bool GetIconInfo(IntPtr h, out ICONINFO ii);
        [DllImport("user32.dll")] static extern bool DrawIconEx(IntPtr dc, int x, int y, IntPtr icon, int w, int h, int step, IntPtr brush, int flags);
        [DllImport("gdi32.dll")] static extern bool DeleteObject(IntPtr o);

        /// <summary>The main screen in real pixels.</summary>
        public static Size ScreenSize()
        {
            return new Size(GetSystemMetrics(0 /* SM_CXSCREEN */), GetSystemMetrics(1 /* SM_CYSCREEN */));
        }

        /// <summary>The monitor scaled to the width, with the mouse cursor drawn on it: from the duplication, or with GDI without one.</summary>
        static Bitmap Capture(int width, Rectangle r, Duplication dup, out int cursorX, out int cursorY)
        {
            cursorX = cursorY = 65535;
            Size s = r.Size;
            int w = Math.Min(width, s.Width);
            int h = (int)((long)s.Height * w / s.Width);
            var bmp = new Bitmap(w, h, PixelFormat.Format24bppRgb);
            if (dup != null) Scaler.Scale(dup.Data, dup.Pitch, s, bmp);
            using (var g = Graphics.FromImage(bmp))
            {
                IntPtr dst = g.GetHdc();
                IntPtr src = GetDC(IntPtr.Zero);
                try
                {
                    // one step from the screen to the small picture, smoothed (HALFTONE)
                    SetStretchBltMode(dst, 4);
                    SetBrushOrgEx(dst, 0, 0, IntPtr.Zero);
                    if (dup == null)
                        StretchBlt(dst, 0, 0, w, h, src, r.X, r.Y, s.Width, s.Height, 0x00CC0020 /* SRCCOPY */);
                    // no CAPTUREBLT: it hides the PC's mouse cursor during each capture, so the cursor
                    // flickers on the PC; with the desktop composited, layered windows show up without it

                    var ci = new CURSORINFO { cbSize = Marshal.SizeOf(typeof(CURSORINFO)) };
                    if (GetCursorInfo(ref ci) && (ci.flags & 1) != 0 && r.Contains(ci.pt.X, ci.pt.Y))
                    {
                        // position on this monitor
                        ci.pt.X -= r.X;
                        ci.pt.Y -= r.Y;
                        cursorX = (int)Math.Max(0, Math.Min(10000, (long)ci.pt.X * 10000 / Math.Max(1, s.Width)));
                        cursorY = (int)Math.Max(0, Math.Min(10000, (long)ci.pt.Y * 10000 / Math.Max(1, s.Height)));
                        ICONINFO ii;
                        int hx = 0, hy = 0;
                        if (GetIconInfo(ci.hCursor, out ii))
                        {
                            hx = ii.xHotspot;
                            hy = ii.yHotspot;
                            if (ii.hbmMask != IntPtr.Zero) DeleteObject(ii.hbmMask);
                            if (ii.hbmColor != IntPtr.Zero) DeleteObject(ii.hbmColor);
                        }
                        // the cursor a bit bigger than to scale, so it stays visible on the phone
                        double k = (double)w / s.Width;
                        int size = Math.Max(16, (int)(32 * k * 1.4));
                        int x = (int)(ci.pt.X * k) - hx * size / 32, y = (int)(ci.pt.Y * k) - hy * size / 32;
                        DrawIconEx(dst, x, y, ci.hCursor, size, size, 0, IntPtr.Zero, 3 /* DI_NORMAL */);
                    }
                }
                finally
                {
                    ReleaseDC(IntPtr.Zero, src);
                    g.ReleaseHdc(dst);
                }
            }
            return bmp;
        }
    }
}
