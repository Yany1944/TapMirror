using System;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO;
using System.Runtime.CompilerServices;
using System.Threading;

namespace TapMirror
{
    /// <summary>
    /// What plays on the PC and control of it, through the Windows media controls (Windows 10 1809+):
    /// the same source as the media overlay of the volume keys. Works with any app that reports
    /// to Windows (Spotify, browsers, YouTube, the Media Player...). Can seek only where the app allows it.
    /// </summary>
    static class Media
    {
        static bool? supported;

        /// <summary>False on older Windows, where the WinRT types don't exist.</summary>
        public static bool Supported
        {
            get
            {
                if (supported == null)
                {
                    try { Probe(); supported = true; }
                    catch (Exception e) { supported = false; Log.Write("media controls not available: " + e.Message); }
                }
                return supported.Value;
            }
        }

        // in their own methods: the JIT loads the WinRT types only when it compiles these
        [MethodImpl(MethodImplOptions.NoInlining)]
        static void Probe() { WinRt.Manager(); }

        /// <summary>The current state as protocol key/value pairs.</summary>
        public static string[] State()
        {
            if (!Supported) return new[] { "st", "unsupported" };
            try { return WinRt.State(); }
            catch (Exception e) { Log.Write("media state: " + e.Message); return new[] { "st", "none" }; }
        }

        /// <summary>a = play, pause, toggle, next, prev, seek (to ms), rel (by ms).</summary>
        public static void Control(string a, long ms)
        {
            if (!Supported) return;
            try { WinRt.Control(a, ms); }
            catch (Exception e) { Log.Write("media control " + a + ": " + e.Message); }
        }

        /// <summary>
        /// Volume: overall (target "master") or of one app (target = its process name, from the list).
        /// </summary>
        public static bool SetVolume(string target, int percent)
        {
            try { return target == "master" ? AppVolume.SetMaster(percent) : AppVolume.SetApp(target, percent); }
            catch (Exception e) { Log.Write("volume: " + e.Message); return false; }
        }

        public static bool ToggleMute(string target)
        {
            try { return target == "master" ? AppVolume.ToggleMasterMute() : AppVolume.ToggleAppMute(target); }
            catch (Exception e) { Log.Write("mute: " + e.Message); return false; }
        }

        /// <summary>Overall volume, and with {@code apps} the list of apps with sound and their volumes.</summary>
        public static string[] Volumes(bool apps)
        {
            var kv = new List<string>();
            try
            {
                bool m;
                int v = AppVolume.GetMaster(out m);
                kv.AddRange(new[] { "mvol", v.ToString(), "mmuted", m ? "1" : "0" });
                if (apps)
                {
                    string playing = null;
                    if (Supported) { try { string id = WinRt.CurrentApp(); if (id != null) playing = AppVolume.KeyOf(id); } catch { } }
                    var list = AppVolume.Apps();
                    kv.AddRange(new[] { "vn", list.Count.ToString(), "vplay", playing ?? "" });
                    for (int i = 0; i < list.Count; i++)
                    {
                        kv.AddRange(new[] { "v" + i + "k", list[i].Key, "v" + i + "n", list[i].Name,
                                            "v" + i + "v", list[i].Volume.ToString(), "v" + i + "m", list[i].Muted ? "1" : "0" });
                    }
                }
            }
            catch (Exception e) { Log.Write("volumes: " + e.Message); }
            return kv.ToArray();
        }

        /// <summary>Cover of the current track as a small JPEG, or null.</summary>
        public static byte[] Art()
        {
            if (!Supported) return null;
            try { return WinRt.Art(); }
            catch (Exception e) { Log.Write("media art: " + e.Message); return null; }
        }

        static class WinRt
        {
            static Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager manager;

            /// <summary>Waits for a WinRT async call. Not awaited: the compiler that ships with Windows has no WinRT awaiter.</summary>
            static T Wait<T>(Windows.Foundation.IAsyncOperation<T> op)
            {
                var until = DateTime.UtcNow.AddSeconds(3);
                while (op.Status == Windows.Foundation.AsyncStatus.Started)
                {
                    if (DateTime.UtcNow > until) { op.Cancel(); throw new TimeoutException("media call timed out"); }
                    Thread.Sleep(2);
                }
                if (op.Status != Windows.Foundation.AsyncStatus.Completed) throw new Exception("media call " + op.Status);
                return op.GetResults();
            }

            public static Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager Manager()
            {
                if (manager == null)
                    manager = Wait(Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager.RequestAsync());
                return manager;
            }

            static Windows.Media.Control.GlobalSystemMediaTransportControlsSession Current()
            {
                var m = Manager();
                var s = m.GetCurrentSession();
                if (s != null) return s;
                // no "current" one: take one that plays
                foreach (var x in m.GetSessions())
                    if (x.GetPlaybackInfo().PlaybackStatus == Windows.Media.Control.GlobalSystemMediaTransportControlsSessionPlaybackStatus.Playing)
                        return x;
                return null;
            }

            /// <summary>Position now: apps report it only from time to time, so add the time since.</summary>
            static long PositionMs(Windows.Media.Control.GlobalSystemMediaTransportControlsSession s, out long durMs)
            {
                var t = s.GetTimelineProperties();
                durMs = (long)(t.EndTime - t.StartTime).TotalMilliseconds;
                long pos = (long)(t.Position - t.StartTime).TotalMilliseconds;
                var info = s.GetPlaybackInfo();
                if (info.PlaybackStatus == Windows.Media.Control.GlobalSystemMediaTransportControlsSessionPlaybackStatus.Playing
                    && t.LastUpdatedTime.Year > 2000)
                {
                    double rate = info.PlaybackRate.HasValue ? info.PlaybackRate.Value : 1.0;
                    pos += (long)((DateTimeOffset.Now - t.LastUpdatedTime).TotalMilliseconds * rate);
                }
                if (durMs > 0) pos = Math.Min(pos, durMs);
                return Math.Max(0, pos);
            }

            static string AppName(string aumid)
            {
                // "Spotify.exe", "chrome", "SpotifyAB.SpotifyMusic_zpdnekdrzrea0!Spotify", "Microsoft.ZuneMusic_8wekyb3d8bbwe!Microsoft.ZuneMusic"
                string s = aumid ?? "";
                int bang = s.IndexOf('!');
                if (bang >= 0)
                {
                    string pkg = s.Substring(0, bang);
                    int us = pkg.IndexOf('_');
                    if (us > 0) pkg = pkg.Substring(0, us);
                    int dot = pkg.LastIndexOf('.');
                    s = dot >= 0 ? pkg.Substring(dot + 1) : pkg;
                }
                if (s.EndsWith(".exe", StringComparison.OrdinalIgnoreCase)) s = s.Substring(0, s.Length - 4);
                if (s == "ZuneMusic") s = "Media Player";
                if (s == "msedge") s = "Edge";
                if (s.Length > 0) s = char.ToUpperInvariant(s[0]) + s.Substring(1);
                return s;
            }

            public static string CurrentApp()
            {
                var s = Current();
                return s == null ? null : s.SourceAppUserModelId;
            }

            public static string[] State()
            {
                var s = Current();
                if (s == null) return new[] { "st", "none" };
                var p = Wait(s.TryGetMediaPropertiesAsync());
                var info = s.GetPlaybackInfo();
                var c = info.Controls;
                long dur;
                long pos = PositionMs(s, out dur);
                string st;
                switch (info.PlaybackStatus)
                {
                    case Windows.Media.Control.GlobalSystemMediaTransportControlsSessionPlaybackStatus.Playing: st = "playing"; break;
                    case Windows.Media.Control.GlobalSystemMediaTransportControlsSessionPlaybackStatus.Paused: st = "paused"; break;
                    default: st = "stopped"; break;
                }
                string title = p.Title ?? "", artist = p.Artist ?? "", album = p.AlbumTitle ?? "";
                return new[]
                {
                    "st", st, "title", Cut(title), "artist", Cut(artist), "album", Cut(album),
                    "app", AppName(s.SourceAppUserModelId),
                    "pos", pos.ToString(), "dur", dur.ToString(),
                    "seek", c.IsPlaybackPositionEnabled ? "1" : "0",
                    "next", c.IsNextEnabled ? "1" : "0", "prev", c.IsPreviousEnabled ? "1" : "0",
                    // changes with the track: the phone asks for the cover again only then
                    "art", p.Thumbnail != null ? ((uint)(title + "\n" + artist + "\n" + album).GetHashCode()).ToString("x8") : "",
                };
            }

            static string Cut(string s) { return s.Length > 200 ? s.Substring(0, 200) : s; }

            public static void Control(string a, long ms)
            {
                var s = Current();
                if (s == null) return;
                switch (a)
                {
                    case "play": Wait(s.TryPlayAsync()); break;
                    case "pause": Wait(s.TryPauseAsync()); break;
                    case "toggle": Wait(s.TryTogglePlayPauseAsync()); break;
                    case "next": Wait(s.TrySkipNextAsync()); break;
                    case "prev": Wait(s.TrySkipPreviousAsync()); break;
                    case "seek":
                    case "rel":
                        {
                            long dur;
                            long cur = PositionMs(s, out dur);
                            long to = a == "seek" ? ms : cur + ms;
                            if (dur > 0) to = Math.Min(to, dur - 500);
                            to = Math.Max(0, to);
                            var start = s.GetTimelineProperties().StartTime;
                            Wait(s.TryChangePlaybackPositionAsync(start.Ticks + to * TimeSpan.TicksPerMillisecond));
                            break;
                        }
                }
            }

            public static byte[] Art()
            {
                var s = Current();
                if (s == null) return null;
                var p = Wait(s.TryGetMediaPropertiesAsync());
                if (p.Thumbnail == null) return null;
                byte[] raw;
                using (var stream = Wait(p.Thumbnail.OpenReadAsync()))
                {
                    ulong size = stream.Size;
                    if (size == 0 || size > 8 * 1024 * 1024) return null;
                    using (var r = new Windows.Storage.Streams.DataReader(stream))
                    {
                        uint got = Wait(r.LoadAsync((uint)size));
                        raw = new byte[got];
                        r.ReadBytes(raw);
                    }
                }
                return Shrink(raw);
            }

            /// <summary>Square JPEG small enough for one datagram after encryption and base64.</summary>
            static byte[] Shrink(byte[] raw)
            {
                using (var src = Image.FromStream(new MemoryStream(raw)))
                {
                    // covers from browsers often come with bars around the picture: crop to the middle square
                    int side = Math.Min(src.Width, src.Height);
                    var crop = new Rectangle((src.Width - side) / 2, (src.Height - side) / 2, side, side);
                    int px = Math.Min(320, side);
                    using (var bmp = new Bitmap(px, px))
                    {
                        using (var g = Graphics.FromImage(bmp))
                        {
                            g.InterpolationMode = InterpolationMode.HighQualityBicubic;
                            g.PixelOffsetMode = PixelOffsetMode.HighQuality;
                            g.DrawImage(src, new Rectangle(0, 0, px, px), crop, GraphicsUnit.Pixel);
                        }
                        ImageCodecInfo jpeg = null;
                        foreach (var codec in ImageCodecInfo.GetImageEncoders()) if (codec.MimeType == "image/jpeg") jpeg = codec;
                        foreach (long q in new long[] { 85, 70, 55, 40 })
                        {
                            using (var ms = new MemoryStream())
                            {
                                var ep = new EncoderParameters(1);
                                ep.Param[0] = new EncoderParameter(Encoder.Quality, q);
                                bmp.Save(ms, jpeg, ep);
                                if (ms.Length <= 30 * 1024) return ms.ToArray();
                            }
                        }
                    }
                }
                return null;
            }
        }
    }
}
