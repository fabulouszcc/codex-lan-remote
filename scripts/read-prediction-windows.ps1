# Windows PowerShell 5.1. One request over stdin. No UI actions or disk images.
# The desktop marks the prediction widget inert and aria-hidden. OCR is only
# useful with its explicit acceptance hint. Never mistake a draft for a hint.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$WarningPreference = 'SilentlyContinue'

function Get-HintedPrediction([string] $Raw) {
    # WinRT can insert spaces between individual CJK ideographs.
    if ($Raw.Length -gt 1024 -or $Raw -match '[\x00-\x1f\x7f\u200b-\u200f\u2028-\u202e\u2066-\u2069]') { return }
    $hint = '(?:Press\s+(?:Tab|Space)\s+to\s+accept|\u6309\s*(?:Tab|\u7a7a\s*\u683c)\s*[\u952e\u9375]\s*\u63a5\s*\u53d7)'
    $m = [regex]::Match($Raw, '\A(.+?)\s*' + $hint + '\s*\z')
    if (!$m.Success) { return }
    $prediction = $m.Groups[1].Value.Trim() -replace '(?<=[\u3400-\u9fff]) +(?=[\u3400-\u9fff])',''
    if ($prediction.Length -lt 2 -or $prediction.Length -gt 512 -or
        $prediction -match $hint -or $prediction -match '(?:\.\.\.|\u2026)$') { return }
    return $prediction
}

function Read-VisibleHint($Frame) {
    # Windows OCR and the matching language must already be available.
    # Do not install a language, request permissions or fall back to a cloud API.
    Add-Type -AssemblyName System.Runtime.WindowsRuntime
    $null = [Windows.Media.Ocr.OcrEngine,Windows.Foundation,ContentType=WindowsRuntime]
    $null = [Windows.Media.Ocr.OcrResult,Windows.Foundation,ContentType=WindowsRuntime]
    $null = [Windows.Graphics.Imaging.SoftwareBitmap,Windows.Graphics.Imaging,ContentType=WindowsRuntime]
    $null = [Windows.Graphics.Imaging.BitmapPixelFormat,Windows.Graphics.Imaging,ContentType=WindowsRuntime]
    $null = [Windows.Graphics.Imaging.BitmapAlphaMode,Windows.Graphics.Imaging,ContentType=WindowsRuntime]
    $engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromUserProfileLanguages()
    if (!$engine -or $Frame.Width -gt [Windows.Media.Ocr.OcrEngine]::MaxImageDimension) { return }
    $buffer = [System.Runtime.InteropServices.WindowsRuntime.WindowsRuntimeBufferExtensions]::AsBuffer($Frame.Pixels)
    $bitmap = [Windows.Graphics.Imaging.SoftwareBitmap]::CreateCopyFromBuffer(
        $buffer, [Windows.Graphics.Imaging.BitmapPixelFormat]::Bgra8, $Frame.Width, $Frame.Height,
        [Windows.Graphics.Imaging.BitmapAlphaMode]::Ignore)
    try {
        $asTask = [System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
            $_.Name -eq 'AsTask' -and $_.IsGenericMethodDefinition -and
            $_.GetGenericArguments().Length -eq 1 -and $_.GetParameters().Length -eq 1 -and
            $_.GetParameters()[0].ParameterType.Name -eq ('IAsyncOperation' + [char]96 + '1')
        } | Select-Object -First 1
        $operation = $engine.RecognizeAsync($bitmap)
        $task = $asTask.MakeGenericMethod([Windows.Media.Ocr.OcrResult]).Invoke($null,@($operation))
        if (!$task.Wait(2200)) { return }
        $lines = $task.Result.Lines
        if ($lines.Count -lt 1 -or $lines.Count -gt 5) { return }
        $words = $lines[0].Words
        if (!$words.Count -or $words[0].BoundingRect.X -gt 2 * $words[0].BoundingRect.Height) { return }
        return Get-HintedPrediction (($lines | ForEach-Object { $_.Text }) -join ' ')
    } finally {
        if ($bitmap -is [IDisposable]) { ([IDisposable]$bitmap).Dispose() }
    }
}

function Read-Prediction($Request) {
    if ($Request.title -isnot [string] -or !$Request.title.Trim() -or $Request.title.Length -gt 512 -or
        $Request.anchors -isnot [array] -or $Request.anchors.Count -lt 2 -or $Request.anchors.Count -gt 48) { return }
    foreach ($anchor in $Request.anchors) {
        if ($anchor -isnot [string] -or $anchor.Trim().Length -lt 8 -or $anchor.Length -gt 800) { return }
    }
    Initialize-PredictionFrame
    $frame = [PredictionFrame]::Read($Request.title,$Request.anchors)
    if (!$frame) { return }
    $text = Read-VisibleHint $frame
    if (!$text) { return }
    # Recheck both UIA identity and visible pixels after asynchronous recognition.
    if ($frame.Same([PredictionFrame]::Read($Request.title,$Request.anchors))) { return $text }
}

function Initialize-PredictionFrame {
    Add-Type -AssemblyName UIAutomationClient,UIAutomationTypes,WindowsBase,System.Drawing
    $references = @(
        'System.dll','System.Core.dll',
        [System.Windows.Automation.AutomationElement].Assembly.Location,
        [System.Windows.Automation.ControlType].Assembly.Location,
        [System.Windows.Rect].Assembly.Location,
        [System.Drawing.Bitmap].Assembly.Location
    )
    Add-Type -ReferencedAssemblies $references -TypeDefinition @'
using System;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Imaging;
using System.Linq;
using System.Runtime.InteropServices;
using System.Windows.Automation;
using System.Windows.Automation.Text;

public sealed class PredictionFrame {
    public byte[] Pixels;
    public int Width, Height;
    IntPtr window;
    Rectangle region;
    AutomationElement page, editor;

    [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, out int id);
    [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
    [DllImport("user32.dll")] static extern bool IsIconic(IntPtr h);
    [DllImport("user32.dll")] static extern IntPtr GetWindow(IntPtr h, uint command);
    [DllImport("user32.dll")] static extern bool GetWindowRect(IntPtr h, out Bounds rect);
    [DllImport("user32.dll")] static extern IntPtr SetThreadDpiAwarenessContext(IntPtr context);
    [StructLayout(LayoutKind.Sequential)] struct Bounds { public int Left, Top, Right, Bottom; }

    static bool Uncovered(IntPtr hwnd, Rectangle crop) {
        if (hwnd != GetForegroundWindow() || !IsWindowVisible(hwnd) || IsIconic(hwnd)) return false;
        // Reject overlaps including floating menus and tooltips.
        IntPtr prev = hwnd;
        for (int i = 0; i < 128; ++i) {
            prev = GetWindow(prev, 3); // GW_HWNDPREV
            if (prev == IntPtr.Zero) return true;
            if (!IsWindowVisible(prev) || IsIconic(prev)) continue;
            Bounds b;
            if (!GetWindowRect(prev, out b) || crop.IntersectsWith(
                Rectangle.FromLTRB(b.Left, b.Top, b.Right, b.Bottom))) return false;
        }
        return false;
    }

    static bool HasClass(AutomationElement e, string name) {
        return (e.Current.ClassName ?? "").Split(' ').Contains(name);
    }

    static bool Matches(AutomationElement doc, string[] anchors) {
        var tests = anchors.Select(a => (Condition)new PropertyCondition(AutomationElement.NameProperty, a));
        var hits = doc.FindAll(TreeScope.Descendants, new AndCondition(
            new PropertyCondition(AutomationElement.ControlTypeProperty, ControlType.Text),
            new OrCondition(tests.ToArray())));
        int previous = -1, count = 0;
        AutomationElement transcript = null;
        foreach (AutomationElement hit in hits) {
            if (hit.Current.IsOffscreen) continue;
            var node = hit;
            bool paragraph = false;
            for (int i = 0; i < 28; ++i) {
                node = TreeWalker.RawViewWalker.GetParent(node);
                if (node == null || node.Equals(doc) || node.Current.ControlType == ControlType.Edit) break;
                if (HasClass(node, "markdown-prose-text")) paragraph = true;
                if (!paragraph || !HasClass(node, "electron:transcript-description-color")) continue;
                if (transcript != null && !transcript.Equals(node)) return false;
                transcript = node;
                int pos = Array.IndexOf(anchors, hit.Current.Name);
                if (pos <= previous) return false;
                previous = pos;
                ++count;
                break;
            }
        }
        return count >= 2;
    }

    static bool Empty(AutomationElement edit) {
        if (edit.Current.IsOffscreen || edit.Current.IsPassword || !edit.Current.IsEnabled ||
            !HasClass(edit, "ProseMirror")) return false;
        // The separately actionable inline prompt is a different feature.
        if (edit.FindFirst(TreeScope.Descendants, new PropertyCondition(
            AutomationElement.ControlTypeProperty, ControlType.Button)) != null) return false;
        // The accessible range must collapse. Never use the draft's Value or
        // GetText to infer a suggestion, even if it contains the hint string.
        object pattern;
        if (!edit.TryGetCurrentPattern(TextPattern.Pattern, out pattern)) return false;
        var range = ((TextPattern)pattern).DocumentRange;
        return range.CompareEndpoints(TextPatternRangeEndpoint.Start, range, TextPatternRangeEndpoint.End) == 0;
    }

    public static PredictionFrame Read(string title, string[] anchors) {
        IntPtr hwnd = GetForegroundWindow();
        int id;
        if (hwnd == IntPtr.Zero || GetWindowThreadProcessId(hwnd, out id) == 0) return null;
        using (var p = Process.GetProcessById(id)) {
            if (p.ProcessName != "Codex" && p.ProcessName != "ChatGPT") return null;
        }
        // UIA returns physical coordinates. Limit DPI awareness to this call
        // on this helper thread, then restore it, including error paths.
        IntPtr old = SetThreadDpiAwarenessContext(new IntPtr(-4));
        if (old == IntPtr.Zero) return null;
        try {
            var root = AutomationElement.FromHandle(hwnd);
            if (root.Current.ProcessId != id || !root.Current.ClassName.StartsWith("Chrome_WidgetWin_")) return null;
            var docs = root.FindAll(TreeScope.Descendants, new AndCondition(
                new PropertyCondition(AutomationElement.ControlTypeProperty, ControlType.Document),
                new PropertyCondition(AutomationElement.NameProperty, title)));
            if (docs.Count != 1) return null;
            var doc = docs[0];
            if (doc.Current.IsOffscreen || doc.Current.Name != title) return null;
            var edits = doc.FindAll(TreeScope.Descendants,
                new PropertyCondition(AutomationElement.ControlTypeProperty, ControlType.Edit));
            AutomationElement edit = null;
            foreach (AutomationElement e in edits) {
                if (e.Current.IsOffscreen || !HasClass(e, "ProseMirror")) continue;
                if (edit != null) return null;
                edit = e;
            }
            if (edit == null || !Empty(edit) || !Matches(doc, anchors)) return null;
            var b = edit.Current.BoundingRectangle;
            if (b.IsEmpty || b.Width < 110 || b.Height < 12 || b.Width > 3000 || b.Height > 250 ||
                !doc.Current.BoundingRectangle.Contains(b) || !root.Current.BoundingRectangle.Contains(b)) return null;
            var r = Rectangle.FromLTRB((int)Math.Ceiling(b.Left), (int)Math.Ceiling(b.Top),
                (int)Math.Floor(b.Right), (int)Math.Floor(b.Bottom));
            if (!Uncovered(hwnd, r) || doc.Current.Name != title || !Empty(edit)) return null;
            var f = new PredictionFrame { window = hwnd, region = r, page = doc, editor = edit };
            using (var src = new Bitmap(r.Width, r.Height, PixelFormat.Format32bppRgb)) {
                using (var g = Graphics.FromImage(src)) g.CopyFromScreen(r.Location, Point.Empty, r.Size);
                if (!Uncovered(hwnd, r) || !Empty(edit) || edit.Current.BoundingRectangle != b ||
                    doc.Current.Name != title) return null;
                int scale = r.Width < 1800 ? 2 : 1;
                f.Width = r.Width * scale;
                f.Height = r.Height * scale;
                using (var pixels = new Bitmap(src, f.Width, f.Height)) {
                    var data = pixels.LockBits(new Rectangle(0, 0, f.Width, f.Height),
                        ImageLockMode.ReadOnly, PixelFormat.Format32bppArgb);
                    try {
                        if (data.Stride != 4 * f.Width) return null;
                        f.Pixels = new byte[data.Stride * f.Height];
                        Marshal.Copy(data.Scan0, f.Pixels, 0, f.Pixels.Length);
                    } finally { pixels.UnlockBits(data); }
                }
            }
            return f;
        } finally { SetThreadDpiAwarenessContext(old); }
    }

    public bool Same(PredictionFrame other) {
        return other != null && window == other.window && region == other.region &&
            editor.Equals(other.editor) && page.Equals(other.page) && Pixels.SequenceEqual(other.Pixels);
    }
}
'@
}

$result = '{}'
try {
    $encoding = [Text.UTF8Encoding]::new($false,$true)
    $reader = [IO.StreamReader]::new([Console]::OpenStandardInput(), $encoding)
    $line = $reader.ReadLine()
    if ($line -and $line.Length -le 65536) {
        $value = Read-Prediction (ConvertFrom-Json -InputObject $line)
        if ($value -is [string] -and $value) { $result = ConvertTo-Json -Compress -InputObject @{text=$value} }
    }
} catch { $result = '{}' }
$bytes = [Text.Encoding]::UTF8.GetBytes($result + [char]10)
[Console]::OpenStandardOutput().Write($bytes,0,$bytes.Length)
