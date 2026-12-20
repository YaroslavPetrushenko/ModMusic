# ModMusic: захват звука одного приложения (или всего, кроме Minecraft) через WASAPI Process Loopback.
# Не требует «Стерео микшера» и виртуальных кабелей. Windows 10 2004+ / Windows 11.
# Вывод: сырой PCM 48000 Гц, 16 бит, стерео в stdout.
param([int]$TargetPid, [string]$Mode = "include")

$ErrorActionPreference = "Stop"

Add-Type -TypeDefinition @"
using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Threading;

namespace ModMusic {
    [ComImport, Guid("1CB9AD4C-DBFA-4c32-B178-C2F568A703B2"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    public interface IAudioClient {
        [PreserveSig] int Initialize(int shareMode, uint streamFlags, long hnsBufferDuration, long hnsPeriodicity, IntPtr pFormat, IntPtr audioSessionGuid);
        [PreserveSig] int GetBufferSize(out uint size);
        [PreserveSig] int GetStreamLatency(out long latency);
        [PreserveSig] int GetCurrentPadding(out uint padding);
        [PreserveSig] int IsFormatSupported(int shareMode, IntPtr pFormat, out IntPtr closest);
        [PreserveSig] int GetMixFormat(out IntPtr format);
        [PreserveSig] int GetDevicePeriod(out long def, out long min);
        [PreserveSig] int Start();
        [PreserveSig] int Stop();
        [PreserveSig] int Reset();
        [PreserveSig] int SetEventHandle(IntPtr handle);
        [PreserveSig] int GetService([In] ref Guid riid, [MarshalAs(UnmanagedType.IUnknown)] out object service);
    }

    [ComImport, Guid("C8ADBD64-E71E-48a0-A4DE-185C395CD317"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    public interface IAudioCaptureClient {
        [PreserveSig] int GetBuffer(out IntPtr data, out uint frames, out uint flags, out ulong devPos, out ulong qpcPos);
        [PreserveSig] int ReleaseBuffer(uint frames);
        [PreserveSig] int GetNextPacketSize(out uint frames);
    }

    [ComImport, Guid("72A22D78-CDE4-431D-B8CC-843A71199B6D"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    public interface IActivateAudioInterfaceAsyncOperation {
        void GetActivateResult(out int hr, [MarshalAs(UnmanagedType.IUnknown)] out object iface);
    }

    [ComImport, Guid("41D949AB-9862-444A-80F6-C261334DA5EB"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    public interface IActivateAudioInterfaceCompletionHandler {
        void ActivateCompleted(IActivateAudioInterfaceAsyncOperation op);
    }

    [ComImport, Guid("94ea2b94-e9cc-49e0-c0ff-ee64ca8f5b90"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    public interface IAgileObject { }

    [ClassInterface(ClassInterfaceType.None)]
    public class Handler : IActivateAudioInterfaceCompletionHandler, IAgileObject {
        public readonly ManualResetEvent Done = new ManualResetEvent(false);
        public int Hr;
        public object Client;
        public void ActivateCompleted(IActivateAudioInterfaceAsyncOperation op) {
            try { op.GetActivateResult(out Hr, out Client); } catch (Exception e) { Hr = Marshal.GetHRForException(e); }
            Done.Set();
        }
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct ActivationParams {
        public int ActivationType;      // 1 = PROCESS_LOOPBACK
        public uint TargetProcessId;
        public int LoopbackMode;        // 0 = include tree, 1 = exclude tree
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct PropVariantBlob {
        public ushort vt; public ushort r1; public ushort r2; public ushort r3;
        public uint cbSize; public IntPtr pBlobData;
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct WaveFormatEx {
        public ushort wFormatTag; public ushort nChannels; public uint nSamplesPerSec; public uint nAvgBytesPerSec;
        public ushort nBlockAlign; public ushort wBitsPerSample; public ushort cbSize;
    }

    public static class Loopback {
        [DllImport("Mmdevapi.dll", ExactSpelling = true, PreserveSig = false)]
        static extern void ActivateAudioInterfaceAsync([MarshalAs(UnmanagedType.LPWStr)] string path,
            [MarshalAs(UnmanagedType.LPStruct)] Guid riid, IntPtr activationParams,
            IActivateAudioInterfaceCompletionHandler handler, out IActivateAudioInterfaceAsyncOperation op);

        public static void Run(uint pid, bool include) {
            var ap = new ActivationParams { ActivationType = 1, TargetProcessId = pid, LoopbackMode = include ? 0 : 1 };
            IntPtr pAp = Marshal.AllocHGlobal(Marshal.SizeOf(ap));
            Marshal.StructureToPtr(ap, pAp, false);
            var pv = new PropVariantBlob { vt = 65, cbSize = (uint)Marshal.SizeOf(ap), pBlobData = pAp };
            IntPtr pPv = Marshal.AllocHGlobal(Marshal.SizeOf(pv));
            Marshal.StructureToPtr(pv, pPv, false);

            var handler = new Handler();
            IActivateAudioInterfaceAsyncOperation op;
            ActivateAudioInterfaceAsync("VAD\\Process_Loopback", new Guid("1CB9AD4C-DBFA-4c32-B178-C2F568A703B2"), pPv, handler, out op);
            handler.Done.WaitOne(5000);
            if (handler.Hr != 0 || handler.Client == null) throw new Exception("Activate failed 0x" + handler.Hr.ToString("X8"));
            var client = (IAudioClient)handler.Client;

            var fmt = new WaveFormatEx { wFormatTag = 1, nChannels = 2, nSamplesPerSec = 48000, wBitsPerSample = 16,
                nBlockAlign = 4, nAvgBytesPerSec = 48000 * 4, cbSize = 0 };
            IntPtr pFmt = Marshal.AllocHGlobal(Marshal.SizeOf(fmt));
            Marshal.StructureToPtr(fmt, pFmt, false);
            // LOOPBACK | AUTOCONVERTPCM | SRC_DEFAULT_QUALITY
            int hr = client.Initialize(0, 0x00020000u | 0x80000000u | 0x08000000u, 2000000, 0, pFmt, IntPtr.Zero);
            if (hr != 0) throw new Exception("Initialize failed 0x" + hr.ToString("X8"));
            Guid iidCapture = new Guid("C8ADBD64-E71E-48a0-A4DE-185C395CD317");
            object svc;
            hr = client.GetService(ref iidCapture, out svc);
            if (hr != 0) throw new Exception("GetService failed 0x" + hr.ToString("X8"));
            var capture = (IAudioCaptureClient)svc;
            hr = client.Start();
            if (hr != 0) throw new Exception("Start failed 0x" + hr.ToString("X8"));

            Stream stdout = Console.OpenStandardOutput();
            byte[] buf = new byte[48000 * 4];
            while (true) {
                Thread.Sleep(10);
                uint packet;
                capture.GetNextPacketSize(out packet);
                while (packet > 0) {
                    IntPtr data; uint frames, flags; ulong dp, qp;
                    hr = capture.GetBuffer(out data, out frames, out flags, out dp, out qp);
                    if (hr != 0) break;
                    int bytes = (int)frames * 4;
                    if (buf.Length < bytes) buf = new byte[bytes];
                    if ((flags & 2) != 0) Array.Clear(buf, 0, bytes); else Marshal.Copy(data, buf, 0, bytes);
                    capture.ReleaseBuffer(frames);
                    stdout.Write(buf, 0, bytes);
                    capture.GetNextPacketSize(out packet);
                }
                stdout.Flush();
            }
        }
    }
}
"@

[ModMusic.Loopback]::Run([uint32]$TargetPid, $Mode -eq "include")
