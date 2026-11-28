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
            public int Width, Monitor;
            public DateTime Until;
        }

        static TcpListener listener;
        static readonly Dictionary<string, Pending> pending = new Dictionary<string, Pending>();
        static int watchers;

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
        /// Answers SCREEN: starts listening if needed, returns the token, the chosen monitor's size and
        /// the list of monitors. The cursor moves to the chosen monitor if it is on another one, so the
        /// touchpad works on what the phone shows.
        /// </summary>
        public static string[] Offer(Crypto.Keys keys, int width, int monitor)
        {
            lock (pending)
            {
                if (listener == null)
                {
                    try
                    {
                        listener = new TcpListener(IPAddress.Any, Server.Port);
                        listener.Start();
                        new Thread(Accept) { IsBackground = true, Name = "screen accept" }.Start();
                    }
                    catch (SocketException e)
                    {
                        listener = null;
                        Log.Write("screen: can't listen on TCP " + Server.Port + ": " + e.Message);
                        return new[] { "ERR", "err", "listen", "msg", e.Message };
                    }
                }
                string token = Crypto.RandomHex(16);
                pending[token] = new Pending
                {
                    Keys = keys, Width = Math.Max(480, Math.Min(1920, width)), Monitor = monitor, Until = DateTime.UtcNow.AddSeconds(15),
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
                new Thread(() => Serve(c)) { IsBackground = true, Name = "screen" }.Start();
            }
        }

        static void Serve(TcpClient c)
        {
            Pending p = null;
            try
            {
                c.NoDelay = true;
                c.SendBufferSize = 512 * 1024;
                var stream = c.GetStream();
                stream.ReadTimeout = 5000;
                // the token: 32 hex characters and a newline
                var tok = new byte[33];
                int got = 0;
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
                if (p != null)
                {
                    Interlocked.Decrement(ref watchers);
                    Log.Write("screen: stopped");
                }
                c.Close();
            }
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
            while (true)
            {
                byte[] frame;
                int cx, cy;
                using (var bmp = Capture(p.Width, p.Monitor, out cx, out cy))
                using (var ms = new MemoryStream())
                {
                    // nothing changed (the cursor is drawn in, so it counts): send nothing and look again
                    // a little later. One frame every 3 s anyway, so the phone knows the PC is there.
                    now = Pixels(bmp, now);
                    if (last != null && now.Length == last.Length && memcmp(now, last, (UIntPtr)now.Length) == 0
                        && (DateTime.UtcNow - lastSent).TotalSeconds < 3)
                    {
                        Thread.Sleep(60);
                        continue;
                    }
                    var t = last; last = now; now = t; // keep this one to compare with the next
                    lastSent = DateTime.UtcNow;
                    // the cursor position first (0..10000 across the screen, 65535 = hidden),
                    // so the phone can keep a zoomed picture on it; then the JPEG
                    ms.WriteByte((byte)(cx >> 8)); ms.WriteByte((byte)cx);
                    ms.WriteByte((byte)(cy >> 8)); ms.WriteByte((byte)cy);
                    bmp.Save(ms, jpeg, ep);
                    frame = Crypto.Seal(p.Keys, ms.ToArray());
                }
                var len = new byte[] { (byte)(frame.Length >> 24), (byte)(frame.Length >> 16), (byte)(frame.Length >> 8), (byte)frame.Length };
                stream.Write(len, 0, 4);
                stream.Write(frame, 0, frame.Length);
                // the phone has shown it and wants the next (or closed the connection)
                if (stream.Read(ack, 0, 1) <= 0) return;
            }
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

        /// <summary>The main screen scaled to {@code width}, with the mouse cursor drawn on it.</summary>
        static Bitmap Capture(int width, int monitor, out int cursorX, out int cursorY)
        {
            cursorX = cursorY = 65535;
            Rectangle r = BoundsOf(monitor); // read each frame: monitors can change while watching
            Size s = r.Size;
            int w = Math.Min(width, s.Width);
            int h = (int)((long)s.Height * w / s.Width);
            var bmp = new Bitmap(w, h, PixelFormat.Format24bppRgb);
            using (var g = Graphics.FromImage(bmp))
            {
                IntPtr dst = g.GetHdc();
                IntPtr src = GetDC(IntPtr.Zero);
                try
                {
                    // one step from the screen to the small picture, smoothed (HALFTONE)
                    SetStretchBltMode(dst, 4);
                    SetBrushOrgEx(dst, 0, 0, IntPtr.Zero);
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
