// Prova Discord (Prime Broadcaster): prova di fattibilità, tutta in locale sul PC.
// Cattura la finestra di Discord, trova i riquadri delle webcam, legge i nomi con l'OCR di Windows
// e mostra cosa ha capito. Non tocca Discord e non manda niente su internet.
// Il resoconto (testo + immagine sfocata, senza volti riconoscibili) si salva sul Desktop.
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Imaging;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Runtime.InteropServices.WindowsRuntime;
using System.Text;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace ProvaDiscord
{
    static class Program
    {
        [STAThread]
        static void Main()
        {
            ApplicationConfiguration.Initialize();
            Application.Run(new MainForm());
        }
    }

    static class Win
    {
        public delegate bool EnumProc(IntPtr h, IntPtr p);
        [DllImport("user32.dll")] public static extern bool EnumWindows(EnumProc f, IntPtr p);
        [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
        [DllImport("user32.dll")] public static extern bool IsIconic(IntPtr h);
        [DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
        [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
        [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h, out RECT r);
        [DllImport("user32.dll")] public static extern bool PrintWindow(IntPtr h, IntPtr hdc, uint flags);
        [StructLayout(LayoutKind.Sequential)] public struct RECT { public int L, T, R, B; }

        public static string Title(IntPtr h) { var sb = new StringBuilder(256); GetWindowText(h, sb, 256); return sb.ToString(); }

        // Finestre visibili dei programmi di Discord (anche Canary/PTB), le più grandi per prime
        public static List<(IntPtr h, string title, int w, int hgt)> DiscordWindows()
        {
            var list = new List<(IntPtr, string, int, int)>();
            EnumWindows((h, p) =>
            {
                if (!IsWindowVisible(h)) return true;
                GetWindowThreadProcessId(h, out uint pid);
                string name;
                try { name = Process.GetProcessById((int)pid).ProcessName; } catch { return true; }
                if (!name.StartsWith("Discord", StringComparison.OrdinalIgnoreCase)) return true;
                GetWindowRect(h, out RECT r);
                int w = r.R - r.L, hh = r.B - r.T;
                if (w < 300 || hh < 200) return true;
                list.Add((h, Title(h), w, hh));
                return true;
            }, IntPtr.Zero);
            return list.OrderByDescending(x => x.Item3 * x.Item4).ToList();
        }

        // Copia della finestra anche se è dietro altre finestre (non se è ridotta a icona)
        public static Bitmap Capture(IntPtr h)
        {
            if (IsIconic(h)) return null;
            GetWindowRect(h, out RECT r);
            int w = r.R - r.L, hh = r.B - r.T;
            if (w <= 0 || hh <= 0) return null;
            var bmp = new Bitmap(w, hh, PixelFormat.Format32bppArgb);
            using (var g = Graphics.FromImage(bmp))
            {
                IntPtr dc = g.GetHdc();
                bool ok = PrintWindow(h, dc, 2); // PW_RENDERFULLCONTENT: serve per le finestre disegnate dalla scheda video
                g.ReleaseHdc(dc);
                if (!ok) { bmp.Dispose(); return null; }
            }
            return bmp;
        }
    }

    class Tile
    {
        public Rectangle R;      // in pixel della finestra
        public string Name = ""; // nome letto sotto il riquadro
        public string Person = ""; // persona configurata riconosciuta
        public double Score;
        public string Source = ""; // "nome" (letto), "accessibilità", "seguito" (inseguimento)
        public float[] Thumb;      // miniatura 8×8 a colori del riquadro (solo per riconoscerlo quando si sposta)
        public bool HasAvatar;     // Discord descrive un cerchio (avatar o webcam) col nome della persona
        public List<(string name, Rectangle r)> Texts = new List<(string, Rectangle)>(); // scritte dell'accessibilità dentro il riquadro
    }

    // Una persona riconosciuta almeno una volta: dove sta e com'è il suo riquadro (miniatura dei colori,
    // non la faccia: nessun riconoscimento facciale). Serve a seguirla quando il nome sparisce.
    class Track
    {
        public string Person;
        public Rectangle R;
        public float[] Thumb;
        public DateTime Seen;
    }

    static class Thumbs
    {
        public static float[] Of(Bitmap src, Rectangle r)
        {
            var c = Rectangle.Intersect(r, new Rectangle(0, 0, src.Width, src.Height));
            if (c.Width < 8 || c.Height < 8) return null;
            // si tiene la parte centrale (i bordi cambiano quando qualcuno parla o col mouse sopra)
            c.Inflate(-c.Width / 8, -c.Height / 6);
            using var t = new Bitmap(8, 8);
            using (var g = Graphics.FromImage(t))
            {
                g.InterpolationMode = System.Drawing.Drawing2D.InterpolationMode.HighQualityBilinear;
                g.DrawImage(src, new Rectangle(0, 0, 8, 8), c, GraphicsUnit.Pixel);
            }
            var v = new float[8 * 8 * 3];
            for (int y = 0; y < 8; y++)
                for (int x = 0; x < 8; x++)
                {
                    var p = t.GetPixel(x, y);
                    int i = (y * 8 + x) * 3;
                    v[i] = p.R; v[i + 1] = p.G; v[i + 2] = p.B;
                }
            return v;
        }

        public static double Dist(float[] a, float[] b)
        {
            if (a == null || b == null) return double.MaxValue;
            double s = 0;
            for (int i = 0; i < a.Length; i++) { double d = a[i] - b[i]; s += d * d; }
            return Math.Sqrt(s / a.Length);
        }

        public static double Overlap(Rectangle a, Rectangle b)
        {
            var i = Rectangle.Intersect(a, b);
            if (i.IsEmpty) return 0;
            double inter = i.Width * (double)i.Height;
            return inter / (a.Width * (double)a.Height + b.Width * (double)b.Height - inter);
        }
    }

    static class Detector
    {
        // Riquadri: si cerca il colore di fondo più comune, poi le fasce orizzontali e, dentro ogni fascia,
        // le colonne con contenuto. Lavora su un'immagine rimpicciolita (veloce).
        public static List<Rectangle> FindTiles(Bitmap src)
        {
            int W = Math.Min(640, src.Width);
            double sc = (double)src.Width / W;
            int H = Math.Max(1, (int)(src.Height / sc));
            using var small = new Bitmap(src, new Size(W, H));
            var data = small.LockBits(new Rectangle(0, 0, W, H), ImageLockMode.ReadOnly, PixelFormat.Format32bppArgb);
            var px = new byte[data.Stride * H];
            Marshal.Copy(data.Scan0, px, 0, px.Length);
            small.UnlockBits(data);
            int stride = data.Stride;

            var hist = new Dictionary<int, int>();
            for (int y = 0; y < H; y += 2)
                for (int x = 0; x < W; x += 2)
                {
                    int i = y * stride + x * 4;
                    int key = (px[i] >> 3) | ((px[i + 1] >> 3) << 5) | ((px[i + 2] >> 3) << 10);
                    hist[key] = hist.TryGetValue(key, out int c) ? c + 1 : 1;
                }
            int bg = hist.OrderByDescending(k => k.Value).First().Key;
            int bb = (bg & 31) << 3, bgG = ((bg >> 5) & 31) << 3, br = ((bg >> 10) & 31) << 3;
            var mask = new bool[W * H];
            for (int y = 0; y < H; y++)
                for (int x = 0; x < W; x++)
                {
                    int i = y * stride + x * 4;
                    mask[y * W + x] = Math.Abs(px[i] - bb) + Math.Abs(px[i + 1] - bgG) + Math.Abs(px[i + 2] - br) > 30;
                }

            var tiles = new List<Rectangle>();
            foreach (var (y0, y1) in Runs(H, y => Frac(mask, W, 0, W, y), 0.05, (int)(H * 0.06)))
            {
                foreach (var (x0, x1) in Runs(W, x => FracCol(mask, W, x, y0, y1), 0.30, (int)(W * 0.08)))
                {
                    // altezza vera dentro la colonna
                    var rows = Runs(y1 - y0, yy => Frac(mask, W, x0, x1, y0 + yy), 0.30, (int)(H * 0.05)).ToList();
                    foreach (var (a, b) in rows)
                    {
                        var r = new Rectangle(x0, y0 + a, x1 - x0, b - a);
                        double ar = (double)r.Width / Math.Max(1, r.Height);
                        if (ar < 0.9 || ar > 2.6) continue;
                        if (r.Width * r.Height < W * H * 0.015) continue;
                        tiles.Add(new Rectangle((int)(r.X * sc), (int)(r.Y * sc), (int)(r.Width * sc), (int)(r.Height * sc)));
                    }
                }
            }
            return tiles;
        }

        static double Frac(bool[] m, int W, int x0, int x1, int y)
        {
            int n = 0; for (int x = x0; x < x1; x++) if (m[y * W + x]) n++;
            return (double)n / Math.Max(1, x1 - x0);
        }
        static double FracCol(bool[] m, int W, int x, int y0, int y1)
        {
            int n = 0; for (int y = y0; y < y1; y++) if (m[y * W + x]) n++;
            return (double)n / Math.Max(1, y1 - y0);
        }
        static IEnumerable<(int, int)> Runs(int n, Func<int, double> f, double thr, int minLen)
        {
            int start = -1;
            for (int i = 0; i <= n; i++)
            {
                bool on = i < n && f(i) > thr;
                if (on && start < 0) start = i;
                if (!on && start >= 0) { if (i - start >= minLen) yield return (start, i); start = -1; }
            }
        }

        // Somiglianza tra due nomi (0..1), senza maiuscole, spazi e simboli
        public static string Norm(string s) => new string((s ?? "").ToLowerInvariant().Where(char.IsLetterOrDigit).ToArray());
        public static double Similar(string a, string b)
        {
            a = Norm(a); b = Norm(b);
            if (a.Length == 0 || b.Length == 0) return 0;
            if (a == b) return 1;
            if (a.Contains(b) || b.Contains(a)) return 0.9 * Math.Min(a.Length, b.Length) / Math.Max(a.Length, b.Length) + 0.1;
            var d = new int[a.Length + 1, b.Length + 1];
            for (int i = 0; i <= a.Length; i++) d[i, 0] = i;
            for (int j = 0; j <= b.Length; j++) d[0, j] = j;
            for (int i = 1; i <= a.Length; i++)
                for (int j = 1; j <= b.Length; j++)
                    d[i, j] = Math.Min(Math.Min(d[i - 1, j] + 1, d[i, j - 1] + 1), d[i - 1, j - 1] + (a[i - 1] == b[j - 1] ? 0 : 1));
            return 1.0 - (double)d[a.Length, b.Length] / Math.Max(a.Length, b.Length);
        }
    }

    static class Ocr
    {
        static global::Windows.Media.Ocr.OcrEngine engine;
        public static bool Available => (engine ??= global::Windows.Media.Ocr.OcrEngine.TryCreateFromUserProfileLanguages()) != null;

        public static async Task<List<(string text, Rectangle r)>> Read(Bitmap bmp)
        {
            var outList = new List<(string, Rectangle)>();
            if (!Available) return outList;
            // l'OCR di Windows accetta immagini fino a una certa misura: si rimpicciolisce se serve
            double sc = 1;
            int max = (int)global::Windows.Media.Ocr.OcrEngine.MaxImageDimension;
            Bitmap use = bmp;
            if (bmp.Width > max || bmp.Height > max)
            {
                sc = Math.Max((double)bmp.Width / max, (double)bmp.Height / max);
                use = new Bitmap(bmp, new Size((int)(bmp.Width / sc), (int)(bmp.Height / sc)));
            }
            var data = use.LockBits(new Rectangle(0, 0, use.Width, use.Height), ImageLockMode.ReadOnly, PixelFormat.Format32bppArgb);
            var bytes = new byte[data.Stride * use.Height];
            Marshal.Copy(data.Scan0, bytes, 0, bytes.Length);
            int w = use.Width, h = use.Height, stride = data.Stride;
            use.UnlockBits(data);
            if (use != bmp) use.Dispose();
            if (stride != w * 4)
            {
                var packed = new byte[w * 4 * h];
                for (int y = 0; y < h; y++) Buffer.BlockCopy(bytes, y * stride, packed, y * w * 4, w * 4);
                bytes = packed;
            }
            using var sb = global::Windows.Graphics.Imaging.SoftwareBitmap.CreateCopyFromBuffer(bytes.AsBuffer(), global::Windows.Graphics.Imaging.BitmapPixelFormat.Bgra8, w, h);
            var res = await engine.RecognizeAsync(sb);
            foreach (var line in res.Lines)
            {
                double x0 = double.MaxValue, y0 = double.MaxValue, x1 = 0, y1 = 0;
                foreach (var wd in line.Words)
                {
                    var r = wd.BoundingRect;
                    x0 = Math.Min(x0, r.X); y0 = Math.Min(y0, r.Y); x1 = Math.Max(x1, r.X + r.Width); y1 = Math.Max(y1, r.Y + r.Height);
                }
                if (x0 == double.MaxValue) continue;
                outList.Add((line.Text, new Rectangle((int)(x0 * sc), (int)(y0 * sc), (int)((x1 - x0) * sc), (int)((y1 - y0) * sc))));
            }
            return outList;
        }
    }

    class MainForm : Form
    {
        readonly ComboBox windows = new ComboBox { DropDownStyle = ComboBoxStyle.DropDownList, Width = 320 };
        readonly Button refreshBtn = new Button { Text = "Aggiorna elenco", AutoSize = true };
        readonly Button startBtn = new Button { Text = "Avvia la prova", AutoSize = true };
        readonly Button uiaBtn = new Button { Text = "Prova accessibilità", AutoSize = true };
        readonly Button saveBtn = new Button { Text = "Salva resoconto", AutoSize = true };
        readonly PictureBox view = new PictureBox { Dock = DockStyle.Fill, SizeMode = PictureBoxSizeMode.Zoom, BackColor = Color.Black };
        readonly TextBox people = new TextBox { Multiline = true, Height = 130, Dock = DockStyle.Top, ScrollBars = ScrollBars.Vertical };
        readonly TextBox info = new TextBox { Multiline = true, ReadOnly = true, Dock = DockStyle.Fill, ScrollBars = ScrollBars.Vertical, Font = new Font("Consolas", 9) };
        readonly Timer timer = new Timer { Interval = 1000 };
        bool busy;
        Bitmap lastFrame;
        List<Tile> lastTiles = new List<Tile>();

        // statistiche della prova
        int frames, framesWithTiles, captureFails, layoutChanges;
        readonly Dictionary<string, int> personSeen = new Dictionary<string, int>();
        readonly Dictionary<string, int> personTwice = new Dictionary<string, int>(); // stessa persona in due riquadri: dubbio
        readonly List<string> events = new List<string>();
        string lastLayoutKey = "";
        double totalMs;
        DateTime started;
        string uiaReport = "(non provata)";
        readonly Dictionary<string, Track> tracks = new Dictionary<string, Track>();
        readonly Dictionary<string, int> personTracked = new Dictionary<string, int>();
        readonly Dictionary<string, int> personUia = new Dictionary<string, int>();
        int trackErrors; // l'inseguimento diceva una persona, il nome letto un'altra
        readonly List<string> errorLog = new List<string>();
        // accessibilità: nomi e rettangoli che Discord dice ai lettori di schermo (aggiornati in sottofondo)
        List<(string name, Rectangle r)> uiaItems = new List<(string, Rectangle)>();
        DateTime uiaAt = DateTime.MinValue;
        bool uiaBusy;
        int uiaRuns, uiaUseful;
        string lastGeo = "";
        int uiaLastMs;
        // «miu (condivisione)», «miu schermo», «miu share»: la condivisione dello schermo di miu
        static bool IsShare(string p) => p.ToLowerInvariant().Contains("condivision") || p.ToLowerInvariant().Contains("schermo") || p.ToLowerInvariant().Contains("share");
        static string ShareBase(string p) => System.Text.RegularExpressions.Regex.Replace(p, @"\s*[\(\-·]?\s*(condivisione|schermo|share)\s*\)?\s*$", "", System.Text.RegularExpressions.RegexOptions.IgnoreCase).Trim();

        public MainForm()
        {
            Text = "Prova Discord 3 · Prime Broadcaster";
            Width = 1280; Height = 800;
            BackColor = Color.FromArgb(22, 23, 29); ForeColor = Color.FromArgb(230, 231, 238);
            var top = new FlowLayoutPanel { Dock = DockStyle.Top, AutoSize = true, Padding = new Padding(6) };
            top.Controls.AddRange(new Control[] { new Label { Text = "Finestra di Discord:", AutoSize = true, Padding = new Padding(0, 6, 0, 0) }, windows, refreshBtn, startBtn, uiaBtn, saveBtn });
            var right = new Panel { Dock = DockStyle.Right, Width = 380, Padding = new Padding(6) };
            right.Controls.Add(info);
            right.Controls.Add(new Label { Text = "Cosa vedo (aggiornato ogni secondo):", Dock = DockStyle.Top, Height = 22 });
            right.Controls.Add(people);
            right.Controls.Add(new Label { Text = "Persone da riconoscere, in ordine di posizione (un nome per riga, come compare su Discord):", Dock = DockStyle.Top, Height = 36 });
            Controls.Add(view);
            Controls.Add(right);
            Controls.Add(top);
            foreach (var b in new[] { refreshBtn, startBtn, uiaBtn, saveBtn }) { b.BackColor = Color.FromArgb(39, 42, 52); b.FlatStyle = FlatStyle.Flat; }
            startBtn.BackColor = Color.FromArgb(255, 200, 61); startBtn.ForeColor = Color.FromArgb(20, 17, 10);
            people.BackColor = info.BackColor = Color.FromArgb(30, 32, 40); people.ForeColor = info.ForeColor = ForeColor;

            refreshBtn.Click += (s, e) => LoadWindows();
            startBtn.Click += (s, e) => Toggle();
            uiaBtn.Click += async (s, e) => await TryAccessibility();
            saveBtn.Click += (s, e) => SaveReport();
            timer.Tick += async (s, e) => await Tick();
            LoadWindows();
            info.Text = Ocr.Available
                ? "1. Apri la chiamata di Discord (meglio staccata in una finestra grande: tasto «Apri in una finestra»).\r\n2. Scegli la finestra qui sopra.\r\n3. Scrivi a destra i nomi delle persone.\r\n4. Premi «Avvia la prova» e lasciala andare mentre la gente entra, esce, accende e spegne la webcam.\r\n5. Alla fine premi «Salva resoconto»: il file va sul Desktop."
                : "L'OCR di Windows non è disponibile per la lingua del PC: installa la lingua italiana o inglese da Impostazioni › Ora e lingua.";
        }

        void LoadWindows()
        {
            windows.Items.Clear();
            foreach (var w in Win.DiscordWindows()) windows.Items.Add(new WinItem { H = w.h, Text = $"{(string.IsNullOrEmpty(w.title) ? "Discord" : w.title)}  ({w.w}×{w.hgt})" });
            if (windows.Items.Count > 0) windows.SelectedIndex = 0;
            else info.Text = "Non trovo finestre di Discord aperte. Apri Discord (non ridotto a icona) e premi «Aggiorna elenco».";
        }
        class WinItem { public IntPtr H; public string Text; public override string ToString() => Text; }

        void Toggle()
        {
            if (timer.Enabled) { timer.Stop(); startBtn.Text = "Riprendi la prova"; return; }
            if (windows.SelectedItem == null) { MessageBox.Show("Scegli prima la finestra di Discord."); return; }
            if (started == default) started = DateTime.Now;
            timer.Start(); startBtn.Text = "Ferma la prova";
        }

        List<string> People() => people.Lines.Select(l => l.Trim()).Where(l => l.Length > 0).ToList();

        async Task Tick()
        {
            if (busy || windows.SelectedItem == null) return;
            busy = true;
            var sw = Stopwatch.StartNew();
            try
            {
                var h = ((WinItem)windows.SelectedItem).H;
                var bmp = Win.Capture(h);
                frames++;
                if (bmp == null) { captureFails++; info.Text = "Non riesco a catturare la finestra (è ridotta a icona o chiusa?)."; return; }
                var rects = await Task.Run(() => Detector.FindTiles(bmp));
                var lines = await Ocr.Read(bmp);
                var tiles = rects.Select(r => new Tile { R = r }).ToList();
                // nome di un riquadro: la scritta nella sua parte bassa (dove Discord mette il nome)
                foreach (var t in tiles)
                {
                    var inside = lines.Where(l => t.R.Contains(new Point(l.r.X + l.r.Width / 2, l.r.Y + l.r.Height / 2)) && l.r.Y > t.R.Y + t.R.Height * 0.6)
                                      .OrderByDescending(l => l.r.Y).ToList();
                    if (inside.Count > 0) t.Name = inside[0].text;
                }
                var ppl = People();
                foreach (var t in tiles)
                {
                    if (t.Name.Length == 0) continue;
                    var best = ppl.Select(p => (p, s: Detector.Similar(p, t.Name))).OrderByDescending(x => x.s).FirstOrDefault();
                    if (best.p != null && best.s >= 0.7) { t.Person = best.p; t.Score = best.s; }
                }
                // accessibilità: si rilegge in sottofondo ogni 15 secondi (e subito la prima volta)
                // accessibilità: subito quando la griglia cambia, e comunque ogni 5 secondi
                string geo = string.Join("|", tiles.Select(t => $"{t.R.X / 40},{t.R.Y / 40}"));
                if (!uiaBusy && (geo != lastGeo || DateTime.Now - uiaAt > TimeSpan.FromSeconds(5))) { lastGeo = geo; _ = RefreshUia(h); }
                var items = uiaItems;
                var basePeople = ppl.Where(p => !IsShare(p)).ToList();
                foreach (var t in tiles)
                {
                    t.Texts = items.Where(x => t.R.Contains(new Point(x.r.X + x.r.Width / 2, x.r.Y + x.r.Height / 2))).ToList();
                    if (t.Person.Length > 0) { t.Source = "nome"; continue; }
                    var best = t.Texts.SelectMany(x => basePeople.Select(p => (p, s: Detector.Similar(p, x.name), avatar: Math.Abs(x.r.Width - x.r.Height) < 12 && x.r.Width > 30)))
                                      .OrderByDescending(x => x.s).FirstOrDefault();
                    if (best.p != null && best.s >= 0.7) { t.Person = best.p; t.Score = best.s; t.Source = "accessibilità"; t.HasAvatar = best.avatar || t.Texts.Any(x => Detector.Similar(best.p, x.name) >= 0.7 && Math.Abs(x.r.Width - x.r.Height) < 12 && x.r.Width > 30); }
                }
                // condivisione dello schermo: la stessa persona in due riquadri; quello senza la «faccina»
                // (il cerchio dell'avatar o della webcam che Discord descrive) è la condivisione
                foreach (var g in tiles.Where(t => t.Person.Length > 0).GroupBy(t => t.Person).Where(g => g.Count() > 1).ToList())
                {
                    string share = ppl.FirstOrDefault(p => IsShare(p) && Detector.Similar(ShareBase(p), g.Key) >= 0.7);
                    if (share == null) continue;
                    var noAvatar = g.Where(t => !t.HasAvatar).ToList();
                    if (noAvatar.Count == 1) { noAvatar[0].Person = share; noAvatar[0].Source = "accessibilità"; }
                }
                // condivisione senza nome nell'accessibilità: l'unico riquadro libero che parla di diretta/condivisione
                foreach (var share in ppl.Where(IsShare).Where(p => tiles.All(t => t.Person != p)))
                {
                    string b = ShareBase(share);
                    var cand = tiles.Where(t => t.Person.Length == 0 && (Detector.Similar(b, t.Name) >= 0.7 ||
                        t.Texts.Any(x => Detector.Similar(b, x.name) >= 0.7 || System.Text.RegularExpressions.Regex.IsMatch(x.name, "diretta|condivi|stream|schermo|live", System.Text.RegularExpressions.RegexOptions.IgnoreCase)))).ToList();
                    if (cand.Count == 1) { cand[0].Person = share; cand[0].Source = "accessibilità"; }
                }
                // inseguimento: i riquadri senza nome prendono la persona che era lì (stesso posto)
                // o che è stata spostata (stessa miniatura dei colori), solo se non ci sono dubbi
                foreach (var t in tiles) t.Thumb = Thumbs.Of(bmp, t.R);
                foreach (var t in tiles.Where(t => t.Person.Length > 0))
                {
                    if (tracks.ContainsKey(t.Person) && t.Source == "nome")
                    {
                        // controllo: la persona che l'inseguimento metteva in questo riquadro è quella giusta?
                        var claimed = tracks.Values.FirstOrDefault(k => k.Person != t.Person && Thumbs.Overlap(k.R, t.R) > 0.6 && (DateTime.Now - k.Seen).TotalSeconds < 3);
                        if (claimed != null && lastTiles.Any(lt => lt.Source == "seguito" && lt.Person == claimed.Person && Thumbs.Overlap(lt.R, t.R) > 0.6))
                        {
                            trackErrors++;
                            errorLog.Add($"{DateTime.Now:HH:mm:ss}  l'inseguimento diceva {claimed.Person}, il nome letto è {t.Person}");
                        }
                    }
                    tracks[t.Person] = new Track { Person = t.Person, R = t.R, Thumb = t.Thumb, Seen = DateTime.Now };
                }
                var free = tracks.Values.Where(k => !tiles.Any(t => t.Person == k.Person)).ToList();
                foreach (var t in tiles.Where(t => t.Person.Length == 0))
                {
                    // 1) stesso posto e miniatura simile
                    var same = free.Where(k => Thumbs.Overlap(k.R, t.R) > 0.6 && Thumbs.Dist(k.Thumb, t.Thumb) < 40).ToList();
                    Track pick = same.Count == 1 ? same[0] : null;
                    if (pick == null)
                    {
                        // 2) spostato: la miniatura più simile, solo se è chiaramente la più simile
                        var c = free.Select(k => (k, d: Thumbs.Dist(k.Thumb, t.Thumb))).OrderBy(x => x.d).ToList();
                        if (c.Count > 0 && c[0].d < 28 && (c.Count == 1 || c[1].d > c[0].d * 1.6)) pick = c[0].k;
                    }
                    if (pick == null) continue;
                    t.Person = pick.Person; t.Source = "seguito";
                    free.Remove(pick);
                    tracks[pick.Person] = new Track { Person = pick.Person, R = t.R, Thumb = t.Thumb, Seen = DateTime.Now };
                }
                foreach (var t in tiles.Where(t => t.Person.Length > 0))
                {
                    var dict = t.Source == "seguito" ? personTracked : t.Source == "accessibilità" ? personUia : null;
                    if (dict != null) dict[t.Person] = dict.TryGetValue(t.Person, out int v0) ? v0 + 1 : 1;
                }
                if (tiles.Count > 0) framesWithTiles++;
                foreach (var g in tiles.Where(t => t.Person.Length > 0 && t.Source == "nome").GroupBy(t => t.Person))
                {
                    personSeen[g.Key] = personSeen.TryGetValue(g.Key, out int c) ? c + 1 : 1;
                    if (g.Count() > 1) personTwice[g.Key] = personTwice.TryGetValue(g.Key, out int c2) ? c2 + 1 : 1;
                }
                // la griglia di Discord è cambiata?
                string key = string.Join("|", tiles.OrderBy(t => t.R.Y / 40).ThenBy(t => t.R.X).Select(t => $"{t.R.X / 40},{t.R.Y / 40},{t.R.Width / 40}"));
                if (key != lastLayoutKey)
                {
                    if (lastLayoutKey.Length > 0) { layoutChanges++; events.Add($"{DateTime.Now:HH:mm:ss}  griglia cambiata: {tiles.Count} riquadri · " + string.Join(", ", tiles.Select(t => t.Person.Length > 0 ? t.Person : (t.Name.Length > 0 ? "?" + t.Name : "?")))); }
                    lastLayoutKey = key;
                }
                lastFrame?.Dispose();
                lastFrame = bmp;
                lastTiles = tiles;
                view.Image?.Dispose();
                view.Image = Draw(bmp, tiles, false);
                totalMs += sw.Elapsed.TotalMilliseconds;
                ShowInfo(tiles, lines.Count, sw.Elapsed.TotalMilliseconds);
            }
            catch (Exception ex) { info.Text = "Errore: " + ex.Message; }
            finally { busy = false; }
        }

        Bitmap Draw(Bitmap src, List<Tile> tiles, bool blur)
        {
            Bitmap outB;
            if (blur)
            {
                // immagine sfocata per il resoconto: si vede la griglia, non le persone
                using var tiny = new Bitmap(src, new Size(Math.Max(1, src.Width / 24), Math.Max(1, src.Height / 24)));
                outB = new Bitmap(src.Width, src.Height);
                using var g0 = Graphics.FromImage(outB);
                g0.InterpolationMode = System.Drawing.Drawing2D.InterpolationMode.NearestNeighbor;
                g0.DrawImage(tiny, 0, 0, src.Width, src.Height);
            }
            else outB = new Bitmap(src);
            using var g = Graphics.FromImage(outB);
            var ppl = People();
            using var font = new Font("Segoe UI", Math.Max(12, src.Width / 70f), FontStyle.Bold);
            foreach (var t in tiles)
            {
                bool ok = t.Person.Length > 0;
                var col = !ok ? Color.FromArgb(255, 200, 61) : t.Source == "seguito" ? Color.FromArgb(77, 163, 255) : Color.FromArgb(60, 220, 140);
                using var pen = new Pen(col, Math.Max(3, src.Width / 400f));
                g.DrawRectangle(pen, t.R);
                int pos = ok ? ppl.IndexOf(t.Person) + 1 : 0;
                string how = t.Source == "seguito" ? " (seguito)" : t.Source == "accessibilità" ? " (accessibilità)" : "";
                string label = ok ? $"Posizione {pos} · {t.Person}{how}" : (t.Name.Length > 0 ? $"? «{t.Name}»" : "? nome non letto");
                var size = g.MeasureString(label, font);
                g.FillRectangle(new SolidBrush(Color.FromArgb(200, 0, 0, 0)), t.R.X + 6, t.R.Y + 6, size.Width + 8, size.Height + 4);
                g.DrawString(label, font, ok ? Brushes.LightGreen : Brushes.Gold, t.R.X + 10, t.R.Y + 8);
            }
            return outB;
        }

        void ShowInfo(List<Tile> tiles, int ocrLines, double ms)
        {
            var sb = new StringBuilder();
            sb.AppendLine($"Riquadri trovati: {tiles.Count}   (scritte lette: {ocrLines}, {ms:0} ms)");
            int i = 1;
            foreach (var t in tiles.OrderBy(t => t.R.Y / 40).ThenBy(t => t.R.X))
                sb.AppendLine($"  {i++}. {(t.Person.Length > 0 ? t.Person + $"  [{t.Source}]" : "?")}   letto: «{t.Name}»");
            sb.AppendLine();
            sb.AppendLine("Posizioni assegnate:");
            int n = 1;
            foreach (var p in People())
            {
                var hit = tiles.FirstOrDefault(t => t.Person == p);
                sb.AppendLine($"  Posizione {n++} → {p}: {(hit != null ? "in chiamata, riquadro trovato" : "non trovato (assente o webcam spenta)")}");
            }
            sb.AppendLine();
            sb.AppendLine($"Durata della prova: {(DateTime.Now - started):hh\\:mm\\:ss} · fotogrammi analizzati: {frames}");
            sb.AppendLine($"Cambi della griglia visti: {layoutChanges} · errori dell'inseguimento: {trackErrors}");
            sb.AppendLine($"Accessibilità: {uiaRuns} letture, {uiaUseful} con nomi utili ({uiaItems.Count} scritte ora)");
            foreach (var e in events.Skip(Math.Max(0, events.Count - 8))) sb.AppendLine("  " + e);
            info.Text = sb.ToString();
        }

        // Lettura in sottofondo di quello che Discord dice ai lettori di schermo: scritte con il loro rettangolo
        async Task RefreshUia(IntPtr h)
        {
            uiaBusy = true;
            var uiaStart = DateTime.Now;
            try
            {
                Win.GetWindowRect(h, out Win.RECT wr);
                var ppl = People();
                var list = await Task.Run(() =>
                {
                    var outL = new List<(string, Rectangle)>();
                    try
                    {
                        var root = System.Windows.Automation.AutomationElement.FromHandle(h);
                        var walker = System.Windows.Automation.TreeWalker.RawViewWalker;
                        var stack = new Stack<(System.Windows.Automation.AutomationElement, int)>();
                        stack.Push((root, 0));
                        int count = 0;
                        var swt = Stopwatch.StartNew();
                        while (stack.Count > 0 && count < 8000 && swt.ElapsedMilliseconds < 4000)
                        {
                            var (el, depth) = stack.Pop();
                            count++;
                            try
                            {
                                string name = el.Current.Name;
                                var r = el.Current.BoundingRectangle;
                                if (!string.IsNullOrWhiteSpace(name) && r.Width > 0 && !double.IsInfinity(r.Width))
                                    outL.Add((name, new Rectangle((int)r.X - wr.L, (int)r.Y - wr.T, (int)r.Width, (int)r.Height)));
                            }
                            catch { }
                            if (depth > 45) continue;
                            var child = walker.GetFirstChild(el);
                            while (child != null) { stack.Push((child, depth + 1)); child = walker.GetNextSibling(child); }
                        }
                    }
                    catch { }
                    return outL;
                });
                uiaRuns++;
                uiaLastMs = (int)(DateTime.Now - uiaStart).TotalMilliseconds;
                if (list.Any(x => ppl.Any(p => Detector.Similar(p, x.Item1) >= 0.7))) uiaUseful++;
                uiaItems = list;
                uiaReport = $"{uiaRuns} letture, {uiaUseful} con nomi delle persone. Ultima: {list.Count} scritte; con nomi delle persone:\r\n" +
                    string.Join("\r\n", list.Where(x => ppl.Any(p => Detector.Similar(p, x.Item1) >= 0.7)).Take(40).Select(x => $"  «{x.Item1}» {x.Item2}"));
            }
            finally { uiaAt = DateTime.Now; uiaBusy = false; }
        }

        async Task TryAccessibility()
        {
            if (windows.SelectedItem == null) return;
            var h = ((WinItem)windows.SelectedItem).H;
            uiaBtn.Enabled = false; uiaBtn.Text = "Leggo…";
            uiaReport = await Task.Run(() =>
            {
                var sb = new StringBuilder();
                try
                {
                    var root = System.Windows.Automation.AutomationElement.FromHandle(h);
                    var walker = System.Windows.Automation.TreeWalker.RawViewWalker;
                    var stack = new Stack<(System.Windows.Automation.AutomationElement, int)>();
                    stack.Push((root, 0));
                    int count = 0, named = 0;
                    var swt = Stopwatch.StartNew();
                    while (stack.Count > 0 && count < 6000 && swt.ElapsedMilliseconds < 20000)
                    {
                        var (el, depth) = stack.Pop();
                        count++;
                        try
                        {
                            string name = el.Current.Name;
                            var r = el.Current.BoundingRectangle;
                            if (!string.IsNullOrWhiteSpace(name) && r.Width >= 120 && r.Height >= 70)
                            {
                                named++;
                                if (named <= 80) sb.AppendLine($"  [{el.Current.ControlType.ProgrammaticName.Replace("ControlType.", "")}] «{name}»  {r.Width:0}×{r.Height:0} a {r.X:0},{r.Y:0}");
                            }
                        }
                        catch { }
                        if (depth > 40) continue;
                        var child = walker.GetFirstChild(el);
                        while (child != null) { stack.Push((child, depth + 1)); child = walker.GetNextSibling(child); }
                    }
                    sb.Insert(0, $"Elementi letti: {count} in {swt.ElapsedMilliseconds} ms; grandi e con nome: {named}\r\n");
                }
                catch (Exception ex) { sb.AppendLine("Errore: " + ex.Message); }
                return sb.ToString();
            });
            uiaBtn.Enabled = true; uiaBtn.Text = "Prova accessibilità";
            MessageBox.Show(uiaReport.Length > 3000 ? uiaReport.Substring(0, 3000) + "\r\n…" : uiaReport, "Accessibilità di Discord");
        }

        void SaveReport()
        {
            var desk = Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory);
            string stamp = DateTime.Now.ToString("yyyy-MM-dd_HH-mm");
            var sb = new StringBuilder();
            sb.AppendLine("Prova Discord · Prime Broadcaster · " + DateTime.Now);
            sb.AppendLine($"Finestra: {windows.SelectedItem}");
            sb.AppendLine($"Durata: {(started == default ? TimeSpan.Zero : DateTime.Now - started):hh\\:mm\\:ss} · fotogrammi: {frames} · catture fallite: {captureFails} · con riquadri: {framesWithTiles}");
            sb.AppendLine($"Tempo medio per analisi: {(frames > 0 ? totalMs / Math.Max(1, frames - captureFails) : 0):0} ms");
            sb.AppendLine($"Cambi della griglia: {layoutChanges}");
            sb.AppendLine();
            sb.AppendLine("Persone (fotogrammi in cui è stata riconosciuta / dubbi = trovata in due riquadri):");
            foreach (var p in People())
                sb.AppendLine($"  {p}: nome letto {(personSeen.TryGetValue(p, out int c) ? c : 0)} · accessibilità {(personUia.TryGetValue(p, out int u) ? u : 0)} · seguito {(personTracked.TryGetValue(p, out int tr) ? tr : 0)} · su {frames} · dubbi: {(personTwice.TryGetValue(p, out int d) ? d : 0)}");
            sb.AppendLine();
            sb.AppendLine($"Errori dell'inseguimento (persona sbagliata): {trackErrors}");
            foreach (var e in errorLog) sb.AppendLine("  " + e);
            sb.AppendLine($"Accessibilità: {uiaRuns} letture, {uiaUseful} con nomi delle persone, l'ultima in {uiaLastMs} ms");
            sb.AppendLine();
            sb.AppendLine("Ultimo fotogramma (con tutto quello che Discord dice dentro ogni riquadro):");
            foreach (var t in lastTiles)
            {
                sb.AppendLine($"  {t.R}  letto «{t.Name}» → {(t.Person.Length > 0 ? t.Person + " [" + t.Source + "]" : "?")}{(t.HasAvatar ? " · cerchio col nome" : "")}");
                foreach (var x in t.Texts.Take(20)) sb.AppendLine($"      «{x.name}» {x.r.Width}×{x.r.Height}");
            }
            sb.AppendLine();
            sb.AppendLine("Cambi della griglia:");
            foreach (var e in events) sb.AppendLine("  " + e);
            sb.AppendLine();
            sb.AppendLine("Accessibilità:");
            sb.AppendLine(uiaReport);
            string txt = Path.Combine(desk, $"ProvaDiscord-{stamp}.txt");
            File.WriteAllText(txt, sb.ToString(), Encoding.UTF8);
            if (lastFrame != null)
                using (var img = Draw(lastFrame, lastTiles, true)) img.Save(Path.Combine(desk, $"ProvaDiscord-{stamp}.png"), ImageFormat.Png);
            MessageBox.Show("Resoconto salvato sul Desktop:\r\n" + txt + "\r\n\r\nL'immagine è sfocata: si vede la griglia, non le persone.", "Prova Discord");
        }
    }
}
