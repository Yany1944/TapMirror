using System;
using System.Drawing;
using System.Drawing.Imaging;
using System.Threading.Tasks;

namespace TapMirror
{
    /// <summary>
    /// Makes a picture smaller by averaging the area under each new pixel, parts of pixels included, so
    /// text stays readable. Split over a few cores, it's several times faster than GDI's smooth scaling.
    /// </summary>
    static class Scaler
    {
        /// <summary>For each target pixel: the first source pixel and the weights (sum 256) from there.</summary>
        sealed class Axis
        {
            public int From, To, Taps;
            public int[] Start, Weight;

            public Axis(int from, int to)
            {
                From = from;
                To = to;
                double step = (double)from / to;
                Taps = Math.Min(from, (int)Math.Ceiling(step) + 1);
                Start = new int[to];
                Weight = new int[to * Taps];
                for (int i = 0; i < to; i++)
                {
                    double a = i * step, b = a + step;
                    int first = Math.Min((int)a, from - Taps), sum = 0, big = 0;
                    Start[i] = first;
                    for (int t = 0; t < Taps; t++)
                    {
                        double part = Math.Max(0, Math.Min(b, first + t + 1) - Math.Max(a, first + t));
                        int w = (int)Math.Round(part * 256 / step);
                        Weight[i * Taps + t] = w;
                        sum += w;
                        if (w > Weight[i * Taps + big]) big = t;
                    }
                    Weight[i * Taps + big] += 256 - sum; // rounding
                }
            }
        }

        [ThreadStatic] static Axis xAxis, yAxis; // each stream has its own thread and size
        static readonly ParallelOptions cores = new ParallelOptions { MaxDegreeOfParallelism = Math.Max(1, Math.Min(6, Environment.ProcessorCount - 1)) };

        /// <summary>32-bit BGRA source of this size into a 24-bit bitmap not larger than it.</summary>
        public static unsafe void Scale(IntPtr src, int pitch, Size from, Bitmap to)
        {
            int w = to.Width, h = to.Height;
            if (xAxis == null || xAxis.From != from.Width || xAxis.To != w) xAxis = new Axis(from.Width, w);
            if (yAxis == null || yAxis.From != from.Height || yAxis.To != h) yAxis = new Axis(from.Height, h);
            Axis ax = xAxis, ay = yAxis;
            bool same = from.Width == w && from.Height == h;
            BitmapData d = to.LockBits(new Rectangle(0, 0, w, h), ImageLockMode.WriteOnly, PixelFormat.Format24bppRgb);
            try
            {
                Parallel.For(0, h, cores, y =>
                {
                    byte* o = (byte*)d.Scan0 + (long)y * d.Stride;
                    if (same)
                    {
                        byte* p = (byte*)src + (long)y * pitch;
                        for (int x = 0; x < w; x++, p += 4, o += 3) { o[0] = p[0]; o[1] = p[1]; o[2] = p[2]; }
                        return;
                    }
                    fixed (int* xs = ax.Start, xw = ax.Weight, yw = ay.Weight)
                    {
                        byte* top = (byte*)src + (long)ay.Start[y] * pitch;
                        int* v = yw + y * ay.Taps;
                        int* u = xw;
                        for (int x = 0; x < w; x++, u += ax.Taps, o += 3)
                        {
                            int b = 32768, g = 32768, r = 32768;
                            byte* row = top + xs[x] * 4;
                            for (int t = 0; t < ay.Taps; t++, row += pitch)
                            {
                                if (v[t] == 0) continue;
                                int rb = 0, rg = 0, rr = 0;
                                byte* p = row;
                                for (int k = 0; k < ax.Taps; k++, p += 4)
                                {
                                    int m = u[k];
                                    rb += p[0] * m;
                                    rg += p[1] * m;
                                    rr += p[2] * m;
                                }
                                b += rb * v[t];
                                g += rg * v[t];
                                r += rr * v[t];
                            }
                            o[0] = (byte)(b >> 16);
                            o[1] = (byte)(g >> 16);
                            o[2] = (byte)(r >> 16);
                        }
                    }
                });
            }
            finally { to.UnlockBits(d); }
        }
    }
}
