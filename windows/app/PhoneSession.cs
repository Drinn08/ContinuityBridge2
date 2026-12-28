using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.IO;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Threading;

namespace ContinuityBridge
{
    /// <summary>Що з'єднанню потрібно від програми. Методи викликаються з фонових потоків.</summary>
    public interface IBridgeHost
    {
        string DownloadFolder { get; }
        bool PairingAllowed { get; }
        /// <summary>Показує код і чекає на відповідь користувача.</summary>
        bool ConfirmPairing(string phoneName, string code);
        void PhonesChanged();
        void ClipboardReceived(string text);
        void LockRequested();
        void NotificationReceived(string title, string text);
        void CallChanged(PhoneSession phone, string state, string caller);
        /// <param name="percent">0–100, поки файл іде; -1, коли повідомлення остаточне.</param>
        void TransferChanged(string text, int percent = -1);
        void BatteryChanged(PhoneSession phone, int percent, bool charging);
    }

    /// <summary>Одне з'єднання з телефоном: перевірка, а потім обмін повідомленнями й файлами.</summary>
    public class PhoneSession
    {
        private const int HandshakeTimeoutMs = 15000;
        private const int PairingTimeoutMs = 120000;
        private const int IdleTimeoutMs = 60000;
        private const int MaxIncomingFiles = 4;

        private readonly TcpClient client;
        private readonly PcServer server;
        private readonly Dictionary<int, IncomingFile> incoming = new Dictionary<int, IncomingFile>();
        private readonly ConcurrentDictionary<int, string> outgoing = new ConcurrentDictionary<int, string>();
        private readonly object sendFileLock = new object();
        private FrameChannel channel;
        private int nextFileId;

        public volatile bool IsReady;
        public string PhoneId { get; private set; }
        public string PhoneName { get; private set; }

        public PhoneSession(TcpClient client, PcServer server)
        {
            this.client = client;
            this.server = server;
        }

        public void Run()
        {
            // Хто не пройшов перевірку за цей час, того відключаємо
            using (new Timer(_ => { if (!IsReady) Close(); }, null, PairingTimeoutMs, Timeout.Infinite))
            {
                try
                {
                    client.NoDelay = true;
                    client.ReceiveTimeout = HandshakeTimeoutMs;
                    client.SendTimeout = IdleTimeoutMs;
                    var tls = new SslStream(client.GetStream(), false);
                    tls.AuthenticateAsServer(server.Store.Certificate, false, SslProtocols.Tls12, false);
                    channel = new FrameChannel(tls);

                    if (!Handshake()) return;
                    channel.ReadLimit = FrameChannel.MaxFrame;
                    client.ReceiveTimeout = IdleTimeoutMs;
                    IsReady = true;
                    server.SessionReady(this);
                    while (true) Handle(channel.Read());
                }
                catch (IOException) { }
                catch (InvalidDataException) { }
                catch (AuthenticationException) { }
                catch (InvalidOperationException) { }
                catch (FormatException) { }
                finally
                {
                    IsReady = false;
                    Close();
                    foreach (IncomingFile file in incoming.Values) file.Dispose();
                    server.SessionClosed(this);
                }
            }
        }

        public void Close() { client.Close(); }

        private bool Handshake()
        {
            Message first = channel.Read().Message;
            if (first == null) return false;
            if (first.type == MessageType.Auth) return Authenticate(first);
            if (first.type == MessageType.PairStart) return Pair(first);
            return false;
        }

        private bool Deny()
        {
            channel.Write(new Message(MessageType.Denied));
            return false;
        }

        private bool Authenticate(Message request)
        {
            PairedPhone phone = server.Store.Verify(request.deviceId, request.text);
            if (phone == null) return Deny();
            PhoneId = phone.id;
            PhoneName = phone.name;
            channel.Write(Welcome(MessageType.Ready, ""));
            return true;
        }

        private bool Pair(Message request)
        {
            if (!server.Host.PairingAllowed || string.IsNullOrEmpty(request.deviceId)) return Deny();

            byte[] commitment = Convert.FromBase64String(request.text ?? "");
            byte[] pcNonce = Pairing.Random(32);
            channel.Write(new Message(MessageType.PairNonce) { text = Convert.ToBase64String(pcNonce) });

            byte[] phoneNonce = Convert.FromBase64String(channel.Expect(MessageType.PairReveal).text ?? "");
            if (phoneNonce.Length != 32 || !Pairing.SameBytes(Pairing.Hash(phoneNonce), commitment)) return false;

            string name = string.IsNullOrWhiteSpace(request.name) ? "Телефон" : request.name.Trim();
            if (name.Length > 40) name = name.Substring(0, 40);
            string code = Pairing.Code(server.Store.CertificateHash, phoneNonce, pcNonce);
            if (!server.Host.ConfirmPairing(name, code)) return Deny();

            client.ReceiveTimeout = PairingTimeoutMs;
            channel.Expect(MessageType.PairConfirm);

            PhoneId = request.deviceId;
            PhoneName = name;
            channel.Write(Welcome(MessageType.Paired, server.Store.Add(PhoneId, name)));
            return true;
        }

        /// <summary>Разом з відповіддю телефон дізнається всі адреси комп'ютера, зокрема Tailscale.</summary>
        private static Message Welcome(string type, string token)
        {
            return new Message(type)
            {
                name = Environment.MachineName, text = token, items = PcServer.LocalAddresses()
            };
        }

        private void Handle(Frame frame)
        {
            if (frame.Message == null)
            {
                ReceiveChunk(frame);
                return;
            }

            Message message = frame.Message;
            string name;
            switch (message.type)
            {
                case MessageType.Ping:
                    channel.Write(new Message(MessageType.Ping));
                    break;
                case MessageType.Battery:
                    if (message.size >= 0 && message.size <= 100)
                        server.Host.BatteryChanged(this, (int)message.size, message.text == "CHARGING");
                    break;
                case MessageType.Clipboard:
                    if (!string.IsNullOrEmpty(message.text)) server.Host.ClipboardReceived(message.text);
                    break;
                case MessageType.Lock:
                    server.Host.LockRequested();
                    break;
                case MessageType.Notification:
                    server.Host.NotificationReceived(message.name ?? "", message.text ?? "");
                    break;
                case MessageType.Call:
                    server.Host.CallChanged(this, message.text ?? "", message.name ?? "");
                    break;
                case MessageType.FileStart:
                    StartIncoming(message);
                    break;
                case MessageType.FileEnd:
                    FinishIncoming(message.fileId);
                    break;
                case MessageType.FileCancel:
                    CancelIncoming(message.fileId);
                    break;
                case MessageType.FileDone:
                    if (outgoing.TryRemove(message.fileId, out name))
                        server.Host.TransferChanged("Надіслано: " + name);
                    break;
                case MessageType.FileFailed:
                    if (outgoing.TryRemove(message.fileId, out name))
                        server.Host.TransferChanged("Телефон не зміг зберегти: " + name);
                    break;
            }
        }

        // Отримання файлів

        private void StartIncoming(Message message)
        {
            if (incoming.ContainsKey(message.fileId)) return;
            GuardFile(message.fileId, message.name, () =>
            {
                if (incoming.Count >= MaxIncomingFiles) throw new IOException("Too many files");
                var file = new IncomingFile(server.Host.DownloadFolder, message.name, message.size);
                incoming[message.fileId] = file;
                server.Host.TransferChanged("Отримання: " + file.Name, 0);
            });
        }

        private void ReceiveChunk(Frame frame)
        {
            IncomingFile file;
            if (!incoming.TryGetValue(frame.FileId, out file)) return;
            GuardFile(frame.FileId, file.Name, () =>
            {
                int before = file.Percent;
                file.Write(frame.Data);
                if (file.Percent != before)
                    server.Host.TransferChanged("Отримання: " + file.Name, file.Percent);
            });
        }

        private void FinishIncoming(int id)
        {
            IncomingFile file;
            if (!incoming.TryGetValue(id, out file)) return;
            string path = null;
            GuardFile(id, file.Name, () => path = file.Finish());
            if (path == null) return;
            incoming.Remove(id);
            server.Host.TransferChanged("Отримано: " + Path.GetFileName(path));
            channel.Write(new Message(MessageType.FileDone) { fileId = id });
        }

        private void CancelIncoming(int id)
        {
            IncomingFile file;
            if (!incoming.TryGetValue(id, out file)) return;
            file.Dispose();
            incoming.Remove(id);
            server.Host.TransferChanged("Телефон скасував: " + file.Name);
        }

        /// <summary>Помилка з одним файлом (наприклад, брак місця) не має розривати з'єднання.</summary>
        private void GuardFile(int id, string name, Action action)
        {
            try
            {
                action();
                return;
            }
            catch (IOException) { }
            catch (InvalidDataException) { }
            catch (UnauthorizedAccessException) { }

            IncomingFile file;
            if (incoming.TryGetValue(id, out file)) file.Dispose();
            incoming.Remove(id);
            server.Host.TransferChanged("Не вдалося отримати: " + name);
            channel.Write(new Message(MessageType.FileFailed) { fileId = id });
        }

        // Надсилання на телефон

        public void SendClipboard(string text)
        {
            channel.Write(new Message(MessageType.Clipboard) { text = text });
        }

        public void SendCommand(string type) { channel.Write(new Message(type)); }

        /// <summary>Надсилає файл; викликати з фонового потоку. Файли йдуть по черзі.</summary>
        public void SendFile(string path)
        {
            lock (sendFileLock)
            using (var input = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read))
            {
                int id = ++nextFileId;
                string name = Path.GetFileName(path);
                long total = input.Length;
                long sent = 0;
                int percent = -1;
                outgoing[id] = name;
                channel.Write(new Message(MessageType.FileStart) { fileId = id, name = name, size = total });

                byte[] buffer = new byte[FrameChannel.ChunkSize];
                int read;
                while ((read = input.Read(buffer, 0, buffer.Length)) > 0)
                {
                    // Телефон повідомив про помилку, далі надсилати немає сенсу
                    if (!outgoing.ContainsKey(id)) return;
                    channel.WriteChunk(id, buffer, read);
                    sent += read;
                    int now = (int)(sent * 100 / Math.Max(total, 1));
                    if (now == percent) continue;
                    percent = now;
                    server.Host.TransferChanged("Надсилання: " + name, percent);
                }
                channel.Write(new Message(MessageType.FileEnd) { fileId = id });
            }
        }
    }
}
