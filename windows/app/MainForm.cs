using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace ContinuityBridge
{
    /// <summary>Вікно програми та значок біля годинника.</summary>
    public class MainForm : Form, IBridgeHost
    {
        private const int PairingMinutes = 2;
        private const int MaxNotifications = 30;

        [DllImport("user32.dll", SetLastError = true)]
        private static extern bool LockWorkStation();

        private readonly Label status = NewLabel(11);
        private readonly Label address = NewLabel(9);
        private readonly Label transfer = NewLabel(9);
        private readonly Button addPhone = NewButton("Додати телефон");
        private readonly Button sendFiles = NewButton("Надіслати файли на телефон");
        private readonly Button sendClipboard = NewButton("Надіслати буфер на телефон");
        private readonly CheckBox autostart = new CheckBox
            { Text = "Запускати разом із Windows", AutoSize = true, Margin = new Padding(5, 8, 3, 8) };
        private readonly ListBox notifications = new ListBox
            { Width = 380, Height = 130, HorizontalScrollbar = true, IntegralHeight = false };
        private readonly CallForm callForm = new CallForm();
        private readonly NotifyIcon tray = new NotifyIcon();
        private readonly Timer pairingTimer = new Timer();
        private PcServer server;
        private PhoneSession callingPhone;
        private bool startHidden;
        private bool started;
        private bool exiting;
        private volatile bool pairingAllowed;

        public string DownloadFolder { get; private set; }
        public bool PairingAllowed { get { return pairingAllowed; } }

        public MainForm(bool startHidden)
        {
            this.startHidden = startHidden;
            DownloadFolder = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads", "Continuity Bridge");

            Text = "Continuity Bridge";
            Icon = SystemIcons.Application;
            Font = new Font("Segoe UI", 9);
            ClientSize = new Size(420, 590);
            FormBorderStyle = FormBorderStyle.FixedSingle;
            MaximizeBox = false;
            StartPosition = FormStartPosition.CenterScreen;
            AllowDrop = true;

            Button openFolder = NewButton("Відкрити отримані файли");
            Button forget = NewButton("Забути всі телефони");
            var layout = new FlowLayoutPanel
            {
                Dock = DockStyle.Fill, FlowDirection = FlowDirection.TopDown, WrapContents = false,
                Padding = new Padding(16), AutoScroll = true
            };
            layout.Controls.AddRange(new Control[]
                { status, address, addPhone, sendFiles, sendClipboard, openFolder, forget, autostart, transfer, notifications });
            Controls.Add(layout);

            addPhone.Click += delegate { StartPairing(); };
            sendFiles.Click += delegate { ChooseFiles(); };
            sendClipboard.Click += delegate { SendClipboard(); };
            openFolder.Click += delegate
            {
                Directory.CreateDirectory(DownloadFolder);
                Process.Start(DownloadFolder);
            };
            forget.Click += delegate { ForgetPhones(); };
            callForm.Command += SendCallCommand;
            DragEnter += (sender, e) =>
            {
                if (e.Data.GetDataPresent(DataFormats.FileDrop)) e.Effect = DragDropEffects.Copy;
            };
            DragDrop += (sender, e) => SendFiles((string[])e.Data.GetData(DataFormats.FileDrop));

            pairingTimer.Interval = PairingMinutes * 60 * 1000;
            pairingTimer.Tick += delegate { StopPairing(); };

            tray.Icon = SystemIcons.Application;
            tray.Text = "Continuity Bridge";
            tray.DoubleClick += delegate { ShowWindow(); };
            tray.ContextMenuStrip = new ContextMenuStrip();
            tray.ContextMenuStrip.Items.Add("Відкрити", null, delegate { ShowWindow(); });
            tray.ContextMenuStrip.Items.Add("Вийти", null, delegate { exiting = true; Close(); });
            tray.Visible = true;
        }

        protected override void SetVisibleCore(bool value)
        {
            // Автозапуск: працюємо без вікна, але воно потрібне для повідомлень з інших потоків
            if (startHidden)
            {
                startHidden = false;
                value = false;
                CreateHandle();
                StartBridge();
            }
            base.SetVisibleCore(value);
        }

        protected override void OnLoad(EventArgs e)
        {
            base.OnLoad(e);
            StartBridge();
        }

        private void StartBridge()
        {
            if (started) return;
            started = true;
            string folder = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "ContinuityBridge");
            try
            {
                server = new PcServer(new DeviceStore(folder), this, IPAddress.Any, PcServer.DefaultPort);
                server.Start();
                SetUpAutostart(folder);
                UpdateState();
            }
            catch (SocketException)
            {
                server = null;
                UpdateState();
                status.Text = "Порт " + PcServer.DefaultPort + " зайнятий іншою програмою";
            }
        }

        /// <summary>Першого разу автозапуск вмикається сам, далі вирішує лише користувач.</summary>
        private void SetUpAutostart(string folder)
        {
            string marker = Path.Combine(folder, "autostart-configured");
            if (File.Exists(marker)) Autostart.Refresh();
            else
            {
                Autostart.Enabled = true;
                File.WriteAllText(marker, "");
            }
            autostart.Checked = Autostart.Enabled;
            autostart.CheckedChanged += delegate { Autostart.Enabled = autostart.Checked; };
        }

        protected override void OnFormClosing(FormClosingEventArgs e)
        {
            if (!exiting && e.CloseReason == CloseReason.UserClosing)
            {
                e.Cancel = true;
                Hide();
                tray.ShowBalloonTip(3000, Text, "Програма працює далі біля годинника", ToolTipIcon.None);
                return;
            }
            tray.Visible = false;
            callForm.Dispose();
            if (server != null) server.Stop();
            base.OnFormClosing(e);
        }

        private static Label NewLabel(float size)
        {
            return new Label
            {
                AutoSize = true, MaximumSize = new Size(380, 0), Margin = new Padding(3, 3, 3, 10),
                Font = new Font("Segoe UI", size)
            };
        }

        private static Button NewButton(string text)
        {
            return new Button { Text = text, Width = 380, Height = 34 };
        }

        private void ShowWindow()
        {
            Show();
            WindowState = FormWindowState.Normal;
            Activate();
        }

        private PhoneSession[] ReadyPhones()
        {
            return server == null ? new PhoneSession[0] : server.ReadySessions;
        }

        private void UpdateState()
        {
            PhoneSession[] ready = ReadyPhones();
            if (ready.Length > 0)
                status.Text = "Підключено: " + string.Join(", ", ready.Select(s => s.PhoneName));
            else if (server != null && server.Store.Names.Length > 0)
                status.Text = "Очікуємо: " + string.Join(", ", server.Store.Names);
            else
                status.Text = "Телефон ще не додано";

            List<string> addresses = PcServer.LocalAddresses();
            address.Text = "Адреса цього комп'ютера: " +
                (addresses.Count > 0 ? string.Join(" або ", addresses) : "немає мережі");
            addPhone.Enabled = server != null && !pairingAllowed;
            addPhone.Text = pairingAllowed
                ? "На телефоні натисніть «Знайти комп'ютер» (" + PairingMinutes + " хв)..."
                : "Додати телефон";
            sendFiles.Enabled = sendClipboard.Enabled = ready.Length > 0;
        }

        private void StartPairing()
        {
            pairingAllowed = true;
            pairingTimer.Start();
            UpdateState();
        }

        private void StopPairing()
        {
            pairingAllowed = false;
            pairingTimer.Stop();
            UpdateState();
        }

        private void ForgetPhones()
        {
            if (server == null) return;
            if (MessageBox.Show(this, "Усі телефони доведеться додавати заново. Забути їх?", Text,
                MessageBoxButtons.YesNo) != DialogResult.Yes) return;
            server.Store.Clear();
            server.DisconnectAll();
            UpdateState();
        }

        private void SendClipboard()
        {
            string text;
            try { text = Clipboard.GetText(); }
            catch (ExternalException) { text = ""; }
            if (text.Length == 0)
            {
                transfer.Text = "У буфері немає тексту";
                return;
            }
            ToPhones(session =>
            {
                session.SendClipboard(text);
                TransferChanged("Буфер надіслано");
            });
        }

        private void ChooseFiles()
        {
            using (var dialog = new OpenFileDialog { Multiselect = true, Title = "Надіслати на телефон" })
                if (dialog.ShowDialog(this) == DialogResult.OK) SendFiles(dialog.FileNames);
        }

        private void SendFiles(string[] paths)
        {
            string[] files = paths.Where(File.Exists).ToArray();
            if (files.Length == 0) return;
            ToPhones(session => { foreach (string path in files) session.SendFile(path); });
        }

        private void ToPhones(Action<PhoneSession> action)
        {
            PhoneSession[] ready = ReadyPhones();
            if (ready.Length == 0) transfer.Text = "Телефон не підключено";
            foreach (PhoneSession session in ready)
            {
                PhoneSession target = session;
                Task.Run(() =>
                {
                    try { action(target); }
                    catch (InvalidDataException) { TransferChanged("Завеликий текст для буфера"); }
                    catch (Exception e) { TransferChanged("Не вдалося надіслати: " + e.Message); }
                });
            }
        }

        private void OnWindow(Action action)
        {
            if (IsDisposed || !IsHandleCreated) return;
            try { BeginInvoke(action); }
            catch (InvalidOperationException) { }
        }

        public bool ConfirmPairing(string phoneName, string code)
        {
            return (bool)Invoke(new Func<bool>(() =>
            {
                // Один запит за раз: наступний телефон треба дозволити знову
                if (!pairingAllowed) return false;
                StopPairing();
                ShowWindow();
                return MessageBox.Show(this,
                    "Телефон: " + phoneName + "\n\nКод:  " + code + "\n\nНа телефоні такий самий код?",
                    "Додати телефон", MessageBoxButtons.YesNo, MessageBoxIcon.Question,
                    MessageBoxDefaultButton.Button2) == DialogResult.Yes;
            }));
        }

        public void PhonesChanged() { OnWindow(UpdateState); }

        public void ClipboardReceived(string text)
        {
            OnWindow(() =>
            {
                try
                {
                    Clipboard.SetText(text);
                    transfer.Text = "Отримано буфер з телефону";
                }
                catch (ExternalException) { transfer.Text = "Буфер зайнятий іншою програмою"; }
            });
        }

        public void NotificationReceived(string title, string text)
        {
            OnWindow(() =>
            {
                string line = DateTime.Now.ToString("HH:mm") + "  " + title + ": " + text;
                notifications.Items.Insert(0, line.Replace("\r", " ").Replace("\n", " "));
                if (notifications.Items.Count > MaxNotifications) notifications.Items.RemoveAt(MaxNotifications);
                // Windows не приймає порожній текст і обрізає довгий
                tray.ShowBalloonTip(5000, Shorten(title, 60), Shorten(text.Length > 0 ? text : " ", 250), ToolTipIcon.None);
            });
        }

        private static string Shorten(string text, int length)
        {
            return text.Length <= length ? text : text.Substring(0, length - 1) + "…";
        }

        public void CallChanged(PhoneSession phone, string state, string caller)
        {
            OnWindow(() =>
            {
                // Від'єднання іншого телефону не має ховати поточний дзвінок
                if (state == CallState.Ended && callingPhone != phone) return;
                callingPhone = state == CallState.Ended ? null : phone;
                callForm.ShowCall(state, caller);
            });
        }

        private void SendCallCommand(string command)
        {
            PhoneSession phone = callingPhone;
            if (phone == null) return;
            Task.Run(() =>
            {
                try { phone.SendCommand(command); }
                catch (Exception e) { TransferChanged("Не вдалося надіслати команду: " + e.Message); }
            });
        }

        /// <summary>Заряд показує острівець, у цьому вікні для нього місця немає.</summary>
        public void BatteryChanged(PhoneSession phone, int percent, bool charging) { }

        public void LockRequested() { OnWindow(() => LockWorkStation()); }

        public void TransferChanged(string text, int percent = -1)
        {
            OnWindow(() => transfer.Text = percent < 0 ? text : text + " — " + percent + "%");
        }
    }
}
