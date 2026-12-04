#if WINDOWS
using System.Drawing;
using System.Drawing.Imaging;
using System.Runtime.InteropServices;

namespace PhoneBox.Agent;

public sealed partial class AppCatalog
{
    private const string WindowsAppsFolder = "shell:AppsFolder";
    private const string WindowsAppIdProperty = "System.AppUserModel.ID";

    private static IReadOnlyList<AppEntry> WindowsApps() =>
        OnShellThread<IReadOnlyList<AppEntry>>(() =>
        {
            object? shell = null, folder = null, items = null;
            var apps = new List<AppEntry>();
            try
            {
                shell = CreateWindowsShell();
                folder = ((dynamic)shell).NameSpace(WindowsAppsFolder);
                if (folder is null) return apps;
                items = ((dynamic)folder).Items();
                int count = ((dynamic)items!).Count;
                for (var index = 0; index < count; index++)
                {
                    object? item = null;
                    try
                    {
                        item = ((dynamic)items!).Item(index);
                        if (item is null || (bool)((dynamic)item).IsFolder) continue;
                        string? name = ((dynamic)item).Name;
                        string? identity = ((dynamic)item).ExtendedProperty(WindowsAppIdProperty);
                        if (string.IsNullOrWhiteSpace(name) || string.IsNullOrWhiteSpace(identity)) continue;
                        apps.Add(new AppEntry(IdOf("windows:" + identity.ToUpperInvariant()), name, identity));
                    }
                    catch (Exception e) when (IsShellFailure(e)) { }
                    finally { ReleaseWindowsCom(item); }
                }
                return apps;
            }
            finally
            {
                ReleaseWindowsCom(items);
                ReleaseWindowsCom(folder);
                ReleaseWindowsCom(shell);
            }
        }, TimeSpan.FromSeconds(5)) ?? [];

    private static bool OpenWindows(AppEntry app, CancellationToken ct) =>
        OnShellThread(() =>
        {
            object? shell = null, folder = null, item = null;
            try
            {
                shell = CreateWindowsShell();
                folder = ((dynamic)shell).NameSpace(WindowsAppsFolder);
                // The path is the Windows-assigned identity from the scan. Resolve it again so an uninstalled
                // application is never replaced by a fallback command or another launch target.
                if (folder is null) return false;
                item = ((dynamic)folder).ParseName(app.Path);
                if (item is null || ct.IsCancellationRequested ||
                    !string.Equals((string?)((dynamic)item).ExtendedProperty(WindowsAppIdProperty), app.Path,
                        StringComparison.OrdinalIgnoreCase)) return false;
                ((dynamic)item).InvokeVerb();
                return true;
            }
            finally
            {
                ReleaseWindowsCom(item);
                ReleaseWindowsCom(folder);
                ReleaseWindowsCom(shell);
            }
        }, TimeSpan.FromSeconds(3), ct);

    private static byte[]? WindowsIcon(AppEntry app) =>
        OnShellThread(() =>
        {
            ShellItemImageFactory? item = null;
            nint bitmap = 0;
            try
            {
                var iid = typeof(ShellItemImageFactory).GUID;
                if (SHCreateItemFromParsingName($"{WindowsAppsFolder}\\{app.Path}", 0, ref iid, out item) < 0 ||
                    item is null || item.GetImage(new ShellSize(96, 96), 0x5, out bitmap) < 0 || bitmap == 0)
                    return null;
                using var image = ReadWindowsIconPixels(bitmap) ?? Image.FromHbitmap(bitmap);
                using var output = new MemoryStream();
                image.Save(output, ImageFormat.Png);
                return output.ToArray();
            }
            finally
            {
                if (bitmap != 0) DeleteObject(bitmap);
                ReleaseWindowsCom(item);
            }
        }, TimeSpan.FromSeconds(3));

    private static object CreateWindowsShell() =>
        Activator.CreateInstance(Type.GetTypeFromProgID("Shell.Application", throwOnError: true)!)!;

    // GDI+'s FromHbitmap ignores alpha. The shell returns 32-bit DIBs for modern icons; copy their
    // premultiplied pixels so transparent corners keep the PhoneBox background visible.
    private static Bitmap? ReadWindowsIconPixels(nint bitmap)
    {
        if (GetObjectW(bitmap, Marshal.SizeOf<DibSection>(), out var dib) != Marshal.SizeOf<DibSection>() ||
            dib.Bitmap.BitsPerPixel != 32 || dib.Bitmap.Pixels == 0 || dib.Bitmap.Width is < 1 or > 512 ||
            dib.Bitmap.Height is < 1 or > 512 || dib.Bitmap.Stride < dib.Bitmap.Width * 4)
            return null;
        var width = dib.Bitmap.Width;
        var height = dib.Bitmap.Height;
        var row = new byte[width * 4];
        var result = new Bitmap(width, height, PixelFormat.Format32bppPArgb);
        var data = result.LockBits(new Rectangle(0, 0, width, height), ImageLockMode.WriteOnly, PixelFormat.Format32bppPArgb);
        var hasAlpha = false;
        try
        {
            for (var y = 0; y < height; y++)
            {
                var sourceY = dib.Header.Height < 0 ? y : height - 1 - y;
                Marshal.Copy(dib.Bitmap.Pixels + sourceY * dib.Bitmap.Stride, row, 0, row.Length);
                if (!hasAlpha)
                    for (var x = 3; x < row.Length; x += 4)
                        if (row[x] != 0) { hasAlpha = true; break; }
                Marshal.Copy(row, 0, data.Scan0 + y * data.Stride, row.Length);
            }
        }
        finally { result.UnlockBits(data); }
        if (hasAlpha) return result;
        result.Dispose(); // older icons may use the fourth byte only as padding
        return null;
    }

    private static bool IsShellFailure(Exception error) =>
        error is COMException or InvalidCastException or Microsoft.CSharp.RuntimeBinder.RuntimeBinderException;

    private static void ReleaseWindowsCom(object? value)
    {
        if (value is not null && Marshal.IsComObject(value)) Marshal.ReleaseComObject(value);
    }

    private static T? OnShellThread<T>(Func<T> action, TimeSpan timeout, CancellationToken ct = default)
    {
        if (ct.IsCancellationRequested) return default;
        var result = new TaskCompletionSource<T>(TaskCreationOptions.RunContinuationsAsynchronously);
        var worker = new Thread(() =>
        {
            try { result.TrySetResult(ct.IsCancellationRequested ? default! : action()); }
            catch (Exception) { result.TrySetResult(default!); }
        }) { IsBackground = true };
        worker.SetApartmentState(ApartmentState.STA);
        worker.Start();
        try { return result.Task.WaitAsync(timeout, ct).GetAwaiter().GetResult(); }
        catch (TimeoutException) { return default; }
        catch (OperationCanceledException) { return default; }
    }

    [StructLayout(LayoutKind.Sequential)]
    private readonly struct ShellSize(int width, int height)
    {
        public readonly int Width = width;
        public readonly int Height = height;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct BitmapHandle
    {
        public int Type, Width, Height, Stride;
        public ushort Planes, BitsPerPixel;
        public nint Pixels;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct BitmapHeader
    {
        public uint Size;
        public int Width, Height;
        public ushort Planes, BitsPerPixel;
        public uint Compression, ImageSize;
        public int XResolution, YResolution;
        public uint ColorsUsed, ColorsImportant;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct DibSection
    {
        public BitmapHandle Bitmap;
        public BitmapHeader Header;
        public uint RedMask, GreenMask, BlueMask;
        public nint Section;
        public uint Offset;
    }

    [ComImport, Guid("BCC18B79-BA16-442F-80C4-8A59C30C463B"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface ShellItemImageFactory
    {
        [PreserveSig]
        int GetImage(ShellSize size, uint flags, out nint bitmap);
    }

    [DllImport("shell32.dll", CharSet = CharSet.Unicode)]
    private static extern int SHCreateItemFromParsingName(string path, nint bindContext, ref Guid iid,
        [MarshalAs(UnmanagedType.Interface)] out ShellItemImageFactory? item);

    [DllImport("gdi32.dll", ExactSpelling = true)]
    private static extern int GetObjectW(nint value, int size, out DibSection section);

    [DllImport("gdi32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool DeleteObject(nint value);
}
#endif
