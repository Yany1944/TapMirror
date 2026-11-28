using System;
using System.Drawing;
using System.Runtime.InteropServices;

namespace TapMirror
{
    /// <summary>
    /// Screen capture through DXGI Desktop Duplication (Windows 8+): finished frames from the GPU, several
    /// times faster than GDI, and Windows says when nothing changed. COM by vtable index, because the
    /// compiler that ships with Windows has no headers for it. One thread only. Where it can't work
    /// (rotated screen, remote session, secure desktop, second viewer) Open returns null or Next throws,
    /// and the caller uses GDI.
    /// </summary>
    sealed class Duplication : IDisposable
    {
        [DllImport("dxgi.dll")] static extern int CreateDXGIFactory1(ref Guid iid, out IntPtr factory);
        [DllImport("d3d11.dll")]
        static extern int D3D11CreateDevice(IntPtr adapter, int driver, IntPtr software, uint flags, IntPtr levels, uint n,
                                            uint sdk, out IntPtr device, out int level, out IntPtr context);

        [StructLayout(LayoutKind.Sequential)] struct RECT { public int L, T, R, B; }
        [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
        struct OutputDesc
        {
            [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 32)] public string Name;
            public RECT Rect;
            public int Attached, Rotation;
            public IntPtr Monitor;
        }
        [StructLayout(LayoutKind.Sequential)]
        struct FrameInfo
        {
            public long LastPresent, LastMouse;
            public uint Frames;
            public int Coalesced, Protected, X, Y, Visible;
            public uint Meta, Shape;
        }
        [StructLayout(LayoutKind.Sequential)]
        struct TexDesc { public uint W, H, Mips, Array, Format, Samples, Quality, Usage, Bind, Cpu, Misc; }
        [StructLayout(LayoutKind.Sequential)] struct Mapped { public IntPtr Data; public uint Pitch, Depth; }

        [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int DEnum(IntPtr self, uint i, out IntPtr o);
        [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int DDesc(IntPtr self, out OutputDesc d);
        [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int DDuplicate(IntPtr self, IntPtr device, out IntPtr dup);
        [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int DAcquire(IntPtr self, uint ms, out FrameInfo info, out IntPtr res);
        [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int DRelease(IntPtr self);
        [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int DTexture(IntPtr self, ref TexDesc d, IntPtr init, out IntPtr tex);
        [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate void DCopy(IntPtr self, IntPtr dst, IntPtr src);
        [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int DMap(IntPtr self, IntPtr res, uint sub, int type, uint flags, out Mapped m);
        [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate void DUnmap(IntPtr self, IntPtr res, uint sub);

        static T Fn<T>(IntPtr obj, int index)
        {
            IntPtr f = Marshal.ReadIntPtr(Marshal.ReadIntPtr(obj), index * IntPtr.Size);
            return (T)(object)Marshal.GetDelegateForFunctionPointer(f, typeof(T));
        }

        static void Free(ref IntPtr p)
        {
            if (p != IntPtr.Zero) Marshal.Release(p);
            p = IntPtr.Zero;
        }

        IntPtr device, context, dup, staging;
        DAcquire acquire;
        DRelease release;
        DCopy copy;
        DMap map;
        DUnmap unmap;
        bool mapped, have;

        public Rectangle Bounds;

        // the latest picture: 32-bit BGRA rows, top to bottom. Valid until the next call of Next.
        public IntPtr Data;
        public int Pitch;

        /// <summary>For the monitor with exactly these bounds (real pixels), or null.</summary>
        public static Duplication Open(Rectangle bounds)
        {
            IntPtr factory = IntPtr.Zero;
            try
            {
                Guid iid = new Guid("770aae78-f26f-4dba-a829-253c83d1b387"); // IDXGIFactory1
                if (CreateDXGIFactory1(ref iid, out factory) < 0) return null;
                for (uint a = 0; ; a++)
                {
                    IntPtr adapter;
                    if (Fn<DEnum>(factory, 12 /* EnumAdapters1 */)(factory, a, out adapter) < 0) return null;
                    try
                    {
                        for (uint o = 0; ; o++)
                        {
                            IntPtr output;
                            if (Fn<DEnum>(adapter, 7 /* EnumOutputs */)(adapter, o, out output) < 0) break;
                            try
                            {
                                OutputDesc d;
                                if (Fn<DDesc>(output, 7 /* GetDesc */)(output, out d) < 0) continue;
                                if (Rectangle.FromLTRB(d.Rect.L, d.Rect.T, d.Rect.R, d.Rect.B) != bounds) continue;
                                if (d.Rotation > 1) return null; // comes unrotated; GDI handles it
                                var x = new Duplication { Bounds = bounds };
                                if (x.Init(adapter, output)) return x;
                                x.Dispose();
                                return null;
                            }
                            finally { Marshal.Release(output); }
                        }
                    }
                    finally { Marshal.Release(adapter); }
                }
            }
            catch (Exception e)
            {
                Log.Write("screen: no desktop duplication: " + e.Message);
                return null;
            }
            finally { Free(ref factory); }
        }

        bool Init(IntPtr adapter, IntPtr output)
        {
            int level;
            if (D3D11CreateDevice(adapter, 0, IntPtr.Zero, 0x20 /* BGRA */, IntPtr.Zero, 0, 7, out device, out level, out context) < 0) return false;
            Guid iid = new Guid("00cddea8-939b-4b83-a340-a685226666cc"); // IDXGIOutput1
            IntPtr out1;
            if (Marshal.QueryInterface(output, ref iid, out out1) < 0) return false;
            int hr = Fn<DDuplicate>(out1, 22 /* DuplicateOutput */)(out1, device, out dup);
            Marshal.Release(out1);
            if (hr < 0) { Log.Write("screen: DuplicateOutput 0x" + hr.ToString("x8")); return false; }
            var t = new TexDesc
            {
                W = (uint)Bounds.Width, H = (uint)Bounds.Height, Mips = 1, Array = 1, Format = 87 /* B8G8R8A8 */,
                Samples = 1, Usage = 3 /* staging */, Cpu = 0x20000 /* read */,
            };
            if (Fn<DTexture>(device, 5 /* CreateTexture2D */)(device, ref t, IntPtr.Zero, out staging) < 0) return false;
            acquire = Fn<DAcquire>(dup, 8);
            release = Fn<DRelease>(dup, 14);
            copy = Fn<DCopy>(context, 47);
            map = Fn<DMap>(context, 14);
            unmap = Fn<DUnmap>(context, 15);
            return true;
        }

        /// <summary>
        /// Waits up to {ms} for a new picture. True: there is one. False: the old one still stands.
        /// Throws when the duplication is lost (mode change, lock screen) and must be opened again.
        /// </summary>
        public bool Next(int ms)
        {
            FrameInfo info;
            IntPtr res;
            int hr = acquire(dup, (uint)Math.Max(0, ms), out info, out res);
            if (hr == unchecked((int)0x887A0027)) return false; // timeout: nothing changed
            if (hr < 0) throw new Exception("AcquireNextFrame 0x" + hr.ToString("x8"));
            try
            {
                if (info.LastPresent == 0 && have) return false; // only the pointer moved
                Guid iid = new Guid("6f15aaf2-d208-4e89-9ab4-489535d34f9c"); // ID3D11Texture2D
                IntPtr tex;
                if (Marshal.QueryInterface(res, ref iid, out tex) < 0) throw new Exception("no texture");
                Unmap();
                copy(context, staging, tex);
                Marshal.Release(tex);
            }
            finally
            {
                Marshal.Release(res);
                release(dup);
            }
            Mapped m;
            if (map(context, staging, 0, 1 /* read */, 0, out m) < 0) throw new Exception("can't map the picture");
            mapped = have = true;
            Data = m.Data;
            Pitch = (int)m.Pitch;
            return true;
        }

        public bool Have { get { return have; } }

        void Unmap()
        {
            if (mapped) unmap(context, staging, 0);
            mapped = false;
        }

        public void Dispose()
        {
            Unmap();
            Free(ref staging);
            Free(ref dup);
            Free(ref context);
            Free(ref device);
        }
    }
}
